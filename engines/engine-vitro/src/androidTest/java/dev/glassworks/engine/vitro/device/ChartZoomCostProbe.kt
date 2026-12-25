/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.content.Intent
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.vitro.cards.ChartLine
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.ChartZoom
import dev.glassworks.engine.vitro.cards.HaGraph
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.HaTimelineChart
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.cards.LineChartSpec
import dev.glassworks.engine.vitro.cards.StatisticsChartData
import dev.glassworks.engine.vitro.cards.TimeAxis
import dev.glassworks.engine.vitro.cards.TimelineBars
import dev.glassworks.engine.vitro.cards.TimelineRow
import dev.glassworks.engine.vitro.cards.inWindow
import dev.glassworks.engine.vitro.cards.plotted
import dev.glassworks.engine.vitro.cards.timeLabelsOf
import dev.glassworks.engine.vitro.cards.TimelineState
import dev.glassworks.engine.vitro.cards.ZoomableChart
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sin
import kotlin.random.Random

/**
 * What one step of zooming the History panel's charts costs the main thread (#3783): a week of four sensors, a value a
 * minute, and a timeline, in a scroller. No Home Assistant, no network, nothing written but the log.
 *
 * Each step gives every chart on screen a new window, once per frame: 60 steps in to 15% of the week, 60 along it. The
 * whole step is the main thread's CPU time from the frame's callback to the end of its layout and drawing; `build` is the
 * part that makes the scenes. `exact` draws the labels as GeckoView's stretched canvas shows them, `plain` straight.
 * Three rounds; the first only warms up. Opt in with `-e chart_zoom true`.
 */
class ChartZoomCostProbe {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val end = 1_800_000_000_000L
    private val start = end - 7 * 86_400_000L

    private fun values(seed: Int): List<DoubleArray> {
        val r = Random(seed)
        var v = 20.0 + seed
        return List(10_080) { i ->
            v += r.nextDouble() - 0.5 + 0.05 * sin(i / 230.0)
            doubleArrayOf((start + i * 60_000L).toDouble(), Math.round(v * 10) / 10.0)
        }
    }

    private fun statistics(bars: Boolean, widthCss: Float, density: Float): StatisticsChartData.Prepared {
        val r = Random(1)
        val step = 300_000L
        val rows = JSONArray(List(8_640) { i ->
            val v = 20 + 4 * sin(i / 230.0) + r.nextDouble()
            JSONObject().put("start", end - (8_640 - i) * step).put("end", end - (8_639 - i) * step).put("mean", v).put("min", v - 1).put("max", v + 1)
        })
        val id = "sensor.t"
        return StatisticsChartData.prepare(StatisticsChartData.Input(
            ids = listOf(id), result = JSONObject().put(id, rows), statTypes = listOf("mean", "min", "max"), hideLegend = true, names = mapOf(id to "T"),
            current = mapOf(id to null), statUnits = mapOf(id to "°C"), unit = "°C", colors = listOf(0xFF4269D0.toInt()), nowMs = end,
            minYAxis = null, maxYAxis = null, fitYData = false, period = "5minute", bars = bars,
        ), widthCss, density)
    }

    private fun chartIn(v: View): ZoomableChart? =
        v as? ZoomableChart ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { chartIn(g.getChildAt(it)) } }

    private fun line(seed: Int, widthPx: Double): ChartLine {
        val kept = HaGraph.downSample(values(seed), widthPx, start.toDouble(), end.toDouble(), false, true)
        return ChartLine(DoubleArray(kept.size) { kept[it][0] }, DoubleArray(kept.size) { kept[it][1] }, 0xFF4269D0.toInt(), 1.5f, step = true)
    }

    /**
     * The same for a card's own chart (#3784), as its touch drives it: four sensors' week in one [ZoomableChart]. A step is the
     * main thread's CPU time from one frame's callback to the next one's. `first` is the first zoom, which makes the slider and
     * takes its room from the plot, and `last` the one that shows all of it again. A finger is on the chart from the first step
     * to the last, as in a pinch: without one each step would count as a zoom that's over, and a card draws itself anew then.
     * `lift` is that, once, as the finger goes. Five rounds, each on a chart of its own,
     * then five of a history graph card in a slot of 8 rows (`slot`), which measures its chart twice whenever it's laid out,
     * and of a statistics graph of 30 days in five-minute steps, its bands (`bands`) and as bars (`bars`): both are sampled
     * again from all their points for each window.
     */
    @Test fun oneStepOfACard() {
        assumeTrue("-e chart_zoom true", InstrumentationRegistry.getArguments().getString("chart_zoom") == "true")
        val activity = ins.startActivitySync(Intent(ins.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ParityActivity
        try {
            for (kind in listOf("card", "slot", "bands", "bars")) for (round in 0..4) {
                lateinit var root: ViewGroup
                ins.runOnMainSync {
                    var stream: ((JSONObject, Boolean) -> Unit)? = null
                    val ctx = VitroCardContext(
                        context = activity, haBase = "http://192.0.2.10:8123", store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), true),
                        resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { end }, subscribeWsFresh = { _, onEvent, _ -> stream = onEvent; { } },
                    )
                    val width = minOf(activity.resources.displayMetrics.widthPixels, ctx.px(500f))
                    activity.root.removeAllViews()
                    if (kind == "slot") {
                        val ids = (1..4).map { "sensor.t$it" }
                        for (id in ids) ctx.store.putLocal(EntityState(id, "20", mapOf("unit_of_measurement" to "°C")))
                        root = HistoryGraphCardView(ctx, LovelaceParser.parseCard(JSONObject().put("type", "history-graph").put("hours_to_show", 168)
                            .put("entities", JSONArray(ids)).put("grid_options", JSONObject().put("rows", 8))))
                        activity.root.addView(root, FrameLayout.LayoutParams(width, ctx.px(500f)))
                        val states = JSONObject()
                        ids.forEachIndexed { i, id -> states.put(id, JSONArray(values(i + 1).map { JSONObject().put("s", it[1].toString()).put("lu", it[0] / 1000) })) }
                        checkNotNull(stream) { "the card asked for no history" }(JSONObject().put("states", states), true)
                    } else if (kind != "card") {
                        val out = statistics(bars = kind == "bars", width / ctx.dp, ctx.dp)
                        root = ZoomableChart(ctx).apply { draw(250f) { z, w, h -> out.bars?.scene(w, h, ctx, z) ?: HaLineChart.scene(out.spec(250f, z), w, ctx, h) } }
                        activity.root.addView(root, FrameLayout.LayoutParams(width, WRAP_CONTENT))
                    } else {
                        val spec = LineChartSpec((1..4).map { line(it, width.toDouble()) }, start, end, "°C", 250f, false)
                        root = ZoomableChart(ctx).apply { draw(spec.heightCss) { z, w, h -> HaLineChart.scene(spec.at(z), w, ctx, h) } }
                        activity.root.addView(root, FrameLayout.LayoutParams(width, WRAP_CONTENT))
                    }
                }
                var chart: ZoomableChart? = null
                for (i in 0 until 200) {
                    ins.waitForIdleSync()
                    ins.runOnMainSync { chart = chartIn(root)?.takeIf { it.chart.plotted } }
                    if (chart != null) break
                    Thread.sleep(50)
                }
                val host = checkNotNull(chart) { "no chart was drawn" }
                val times = ArrayList<Double>()
                val done = CountDownLatch(1)
                fun touch(action: Int) = MotionEvent.obtain(0, 0, action, host.width / 2f, host.height / 2f, 0).let { host.chart.dispatchTouchEvent(it); it.recycle() }
                ins.runOnMainSync {
                    var step = 0
                    var before = 0L
                    Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
                        override fun doFrame(now: Long) {
                            val t = Debug.threadCpuTimeNanos()
                            if (step > 0) times += (t - before) / 1e6
                            before = t
                            if (step == 0) touch(MotionEvent.ACTION_DOWN)
                            // One more frame each for the last window's drawing, then the lift and three for what it brings.
                            if (step == STEPS + 2) touch(MotionEvent.ACTION_CANCEL)
                            if (step == STEPS + 5) return done.countDown()
                            val share = if (step < STEPS / 2) 0.95 - 0.8 * step / (STEPS / 2) else 0.15
                            val from = if (step < STEPS / 2) (1 - share) / 2 else 0.85 * (step - STEPS / 2) / (STEPS / 2)
                            if (step == STEPS) host.show(0.0, 100.0) else if (step < STEPS) host.show(from * 100, (from + share) * 100)
                            step++
                            Choreographer.getInstance().postFrameCallback(this)
                        }
                    })
                }
                check(done.await(60, TimeUnit.SECONDS)) { "the steps never ended" }
                val lift = times.takeLast(3).max()
                val steps = times.drop(2).dropLast(5).sorted()
                Log.i("ChartZoomCost", "$kind round $round: first %.1f, median %.1f, p95 %.1f, max %.1f, last %.1f, lift %.1f ms".format(java.util.Locale.ROOT,
                    times.take(2).max(), steps[steps.size / 2], steps[steps.size * 95 / 100], steps.last(), times.dropLast(3).takeLast(2).max(), lift))
            }
        } finally {
            ins.runOnMainSync { activity.finish() }
        }
    }

    @Test fun oneStep() {
        assumeTrue("-e chart_zoom true", InstrumentationRegistry.getArguments().getString("chart_zoom") == "true")
        val activity = ins.startActivitySync(Intent(ins.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ParityActivity
        val out = ArrayList<String>()
        try {
            lateinit var charts: List<ChartView>
            lateinit var specs: List<LineChartSpec>
            lateinit var rows: List<TimelineRow>
            lateinit var bars: TimelineBars
            lateinit var ctx: VitroCardContext
            ins.runOnMainSync {
                ctx = VitroCardContext(
                    context = activity, haBase = "http://192.0.2.10:8123", store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), true),
                    resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                    fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
                )
                val dp = ctx.dp
                // The panel's results column: beside the sources pane where there's room for it.
                val screen = activity.resources.displayMetrics.widthPixels
                val width = if (screen / dp > 870) screen - ctx.px(340f) - ctx.px(32f) else screen - ctx.px(16f)
                val r = Random(9)
                var at = start.toDouble()
                val door = ArrayList<TimelineState>()
                while (at < end) { door += TimelineState(if (door.size % 2 == 0) "off" else "on", if (door.size % 2 == 0) "Closed" else "Open", at); at += r.nextDouble() * 3_600_000 }
                rows = listOf(TimelineRow("binary_sensor.door", "Front Door", door))
                bars = TimelineBars(ctx, rows, start, end)
                specs = (1..4).map { LineChartSpec(listOf(line(it, width.toDouble())), start, end, "°C", 300f, false) }
                val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                charts = (0..4).map { ChartView(activity, dp).apply { heightCss = if (it == 0) HaTimelineChart.height(1, insideLabels = true) else 300f } }
                for (c in charts) column.addView(c, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                activity.root.addView(ScrollView(activity).apply { addView(column) }, FrameLayout.LayoutParams(width, MATCH_PARENT))
            }
            ins.waitForIdleSync()
            for (plain in listOf(false, true)) for (round in 0..2) {
                val whole = ArrayList<Double>()
                val build = ArrayList<Double>()
                val done = CountDownLatch(1)
                var shown = 0
                var rasterized = 0
                ins.runOnMainSync {
                    val main = Handler(Looper.getMainLooper())
                    val height = activity.resources.displayMetrics.heightPixels
                    val visible = charts.filter { c -> IntArray(2).also(c::getLocationInWindow)[1].let { it < height && it + c.height > 0 } }
                    shown = visible.size
                    val before = visible.sumOf { it.labelsRasterized }
                    var step = 0
                    fun scene(i: Int, w: Float, h: Float, zoom: ChartZoom): ChartScene {
                        val t = Debug.threadCpuTimeNanos()
                        val s = if (i == 0) HaTimelineChart.scene(rows, emptyMap(), start, end, 25f, w, ctx, true, insideLabels = true, zoom = zoom, bars = bars)
                            else specs[i - 1].let { HaLineChart.scene(LineChartSpec(it.lines, start, end, it.unit, it.heightCss, false, paddingYAxis = 25f, zoom = zoom), w, ctx, h) }
                        built += Debug.threadCpuTimeNanos() - t
                        return s.also { it.straight = plain }
                    }
                    val frame = object : Choreographer.FrameCallback {
                        override fun doFrame(now: Long) {
                            val t0 = Debug.threadCpuTimeNanos()
                            built = 0
                            val share = if (step < 60) 1.0 - 0.85 * step / 59 else 0.15
                            val from = if (step < 60) (1 - share) / 2 else 0.85 * (step - 60) / 59
                            val zoom = ChartZoom(from * 100, (from + share) * 100)
                            for (c in visible) { val i = charts.indexOf(c); c.setSizedScene { w, h -> scene(i, w, h, zoom) } }
                            // Asynchronous messages aside, this runs once the frame's layout and drawing are over.
                            main.post {
                                whole += (Debug.threadCpuTimeNanos() - t0) / 1e6
                                build += built / 1e6
                                if (++step < 120) Choreographer.getInstance().postFrameCallback(this) else {
                                    rasterized = visible.sumOf { it.labelsRasterized } - before
                                    done.countDown()
                                }
                            }
                        }
                    }
                    Choreographer.getInstance().postFrameCallback(frame)
                }
                check(done.await(120, TimeUnit.SECONDS)) { "the steps never ended" }
                fun List<Double>.at(p: Double) = sorted()[((size - 1) * p).toInt()]
                // The first 20 steps show more than 70 % of the week, the last 60 always 15 %.
                fun part(name: String, steps: IntRange) = "%s: step median %.1f, p90 %.1f, max %.1f; build median %.1f, p90 %.1f".format(java.util.Locale.ROOT, name,
                    whole.slice(steps).at(0.5), whole.slice(steps).at(0.9), whole.slice(steps).at(1.0), build.slice(steps).at(0.5), build.slice(steps).at(0.9))
                if (round > 0) out += "%s labels, round %d, %d charts of up to %d points, %.1f label bitmaps a step (ms) | %s | %s | %s".format(java.util.Locale.ROOT,
                    if (plain) "plain" else "exact", round, shown, specs.maxOf { it.lines[0].xs.size }, rasterized / 120.0,
                    part("wide", 0..19), part("narrow", 60..119), part("all", 0..119))
            }
            // What the parts of a scene cost by themselves, at each end of the zoom: the median of 41 each, after as many to warm up.
            ins.runOnMainSync {
                for ((name, zoom) in listOf("wide" to ChartZoom(5.0, 95.0), "narrow" to ChartZoom(40.0, 55.0))) {
                    val w = charts[1].width / ctx.dp
                    val spec = specs[0].let { LineChartSpec(it.lines, start, end, it.unit, it.heightCss, false, paddingYAxis = 25f, zoom = zoom) }
                    val (lo, hi) = zoom.times(start, end)
                    val (from, to) = zoom.axis(start, end)
                    val ticks = TimeAxis.timeTicks(from, to, minInterval = TimeAxis.minInterval(10_080.0))
                    val parts = listOf<Pair<String, () -> Any?>>(
                        "timeline" to { HaTimelineChart.scene(rows, emptyMap(), start, end, 25f, w, ctx, true, insideLabels = true, zoom = zoom, bars = bars) },
                        "line chart" to { HaLineChart.scene(spec, w, ctx, 300f) },
                        "its window" to { spec.lines[0].inWindow(lo, hi, edges = true) },
                        "its value axis" to { HaLineChart.yAxis(spec) },
                        "its time marks" to { TimeAxis.timeTicks(from, to, minInterval = TimeAxis.minInterval(10_080.0)) },
                        "its time labels" to { timeLabelsOf(ticks, zoom.share * 10_080.0) },
                    )
                    out += "parts, $name (ms) | " + parts.joinToString(" | ") { (part, run) ->
                        val took = (0 until 82).map { val t = Debug.threadCpuTimeNanos(); run(); (Debug.threadCpuTimeNanos() - t) / 1e6 }.drop(41).sorted()
                        "%s %.2f".format(java.util.Locale.ROOT, part, took[20])
                    }
                }
            }
        } finally {
            ins.runOnMainSync { activity.finish() }
        }
        for (l in out) Log.i("ChartZoomCost", l)
        ins.sendStatus(0, Bundle().apply { putString("stream", out.joinToString("\n", "\n", "\n")) })
    }

    /** The scenes' part of the step in progress, ns. */
    private var built = 0L

    private companion object {
        /** A card's steps: half of them in, half along. */
        const val STEPS = 120
    }
}
