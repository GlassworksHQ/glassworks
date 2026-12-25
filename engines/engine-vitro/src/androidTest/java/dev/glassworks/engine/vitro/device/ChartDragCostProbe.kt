/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.content.Intent
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.vitro.cards.ChartTips
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.cards.StatisticsGraphCardView
import dev.glassworks.engine.vitro.cards.plotted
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
 * What a finger that takes a chart's box along costs the main thread (#4045): a history graph card with a week of four
 * sensors, a value a minute, and a statistics graph card with a week of four, a value every five minutes. No Home Assistant,
 * no network, nothing written but the log.
 *
 * One move a frame for 120 frames, from one end of the chart to the other: a step is the main thread's CPU time from one
 * frame's callback to the next one's, and `first` the one that opens the box. Five rounds of each; the first only warms up.
 * Opt in with `-e chart_drag true`.
 */
class ChartDragCostProbe {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val end = 1_800_000_000_000L
    private val start = end - 7 * 86_400_000L
    private val ids = (1..4).map { "sensor.t$it" }

    /** Each value and when it was, [every] minutes apart. */
    private fun values(seed: Int, every: Int): List<Pair<Long, Double>> {
        val r = Random(seed)
        var v = 20.0 + seed
        return List(10_080 / every) { i ->
            v += r.nextDouble() - 0.5 + 0.05 * sin(i / 230.0)
            start + i * every * 60_000L to Math.round(v * 10) / 10.0
        }
    }

    private fun chartIn(v: View): ChartView? =
        v as? ChartView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { chartIn(g.getChildAt(it)) } }

    @Test fun oneMove() {
        assumeTrue("-e chart_drag true", InstrumentationRegistry.getArguments().getString("chart_drag") == "true")
        val activity = ins.startActivitySync(Intent(ins.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ParityActivity
        try {
            for (kind in listOf("history", "statistics")) for (round in 0..4) {
                lateinit var root: View
                ins.runOnMainSync { root = card(activity, kind) }
                var found: ChartView? = null
                for (i in 0 until 200) {
                    ins.waitForIdleSync()
                    ins.runOnMainSync { found = chartIn(root)?.takeIf { it.plotted } }
                    if (found != null) break
                    Thread.sleep(50)
                }
                val chart = checkNotNull(found) { "no $kind chart was drawn" }
                val times = ArrayList<Double>()
                var boxes = 0
                // The frame's work that opened the box: the move that did was sent at the end of the frame before.
                var opened = Double.NaN
                val done = CountDownLatch(1)
                val down = SystemClock.uptimeMillis()
                fun touch(action: Int, x: Float) = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, chart.height * 0.4f, 0).let { chart.dispatchTouchEvent(it); it.recycle() }
                ins.runOnMainSync {
                    var step = 0
                    var before = 0L
                    val from = chart.width * 0.15f
                    Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
                        override fun doFrame(now: Long) {
                            val t = Debug.threadCpuTimeNanos()
                            if (step > 1) times += (t - before) / 1e6
                            before = t
                            if (step > 1 && ChartTips.showing != null && boxes++ == 0) opened = times.last()
                            if (step == 0) touch(MotionEvent.ACTION_DOWN, from) else if (step <= STEPS) touch(MotionEvent.ACTION_MOVE, from + chart.width * 0.8f * step / STEPS)
                            if (step == STEPS + 1) {
                                touch(MotionEvent.ACTION_CANCEL, from)
                                return done.countDown()
                            }
                            step++
                            Choreographer.getInstance().postFrameCallback(this)
                        }
                    })
                }
                check(done.await(60, TimeUnit.SECONDS)) { "the moves never ended" }
                check(boxes > STEPS / 2) { "only $boxes of $STEPS moves had a box" }
                val steps = times.drop(5).sorted()
                Log.i("ChartDragCost", "$kind round $round: first %.1f, median %.1f, p95 %.1f, max %.1f ms, $boxes boxes".format(java.util.Locale.ROOT,
                    opened, steps[steps.size / 2], steps[steps.size * 95 / 100], steps.last()))
            }
        } finally {
            ins.runOnMainSync { activity.finish() }
        }
    }

    private fun card(activity: ParityActivity, kind: String): View {
        var stream: ((JSONObject, Boolean) -> Unit)? = null
        val statistics = JSONObject()
        if (kind == "statistics") ids.forEachIndexed { i, id ->
            statistics.put(id, JSONArray(values(i + 1, 5).map { (at, v) -> JSONObject().put("start", at).put("end", at + 300_000).put("mean", v) }))
        }
        val ctx = VitroCardContext(
            context = activity, haBase = "http://192.0.2.10:8123", store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { end }, subscribeWsFresh = { _, onEvent, _ -> stream = onEvent; { } },
            haConfig = { JSONObject().put("version", "2026.12.1") },
            callWs = { msg, done -> if (msg.optString("type") == "recorder/statistics_during_period") done(true, statistics, null) else done(false, null, null) },
        )
        for (id in ids) ctx.store.putLocal(EntityState(id, "20", mapOf("unit_of_measurement" to "°C")))
        val root = if (kind == "history") HistoryGraphCardView(ctx, LovelaceParser.parseCard(JSONObject().put("type", "history-graph").put("hours_to_show", 168).put("entities", JSONArray(ids))))
            else StatisticsGraphCardView(ctx, LovelaceParser.parseCard(JSONObject().put("type", "statistics-graph").put("days_to_show", 7).put("period", "5minute").put("stat_types", "mean").put("entities", JSONArray(ids))))
        activity.root.removeAllViews()
        activity.root.addView(root, FrameLayout.LayoutParams(minOf(activity.resources.displayMetrics.widthPixels, ctx.px(500f)), WRAP_CONTENT))
        if (kind == "history") {
            val states = JSONObject()
            ids.forEachIndexed { i, id -> states.put(id, JSONArray(values(i + 1, 1).map { (at, v) -> JSONObject().put("s", v.toString()).put("lu", at / 1000) })) }
            checkNotNull(stream) { "the card asked for no history" }(JSONObject().put("states", states), true)
        }
        return root
    }

    private companion object {
        const val STEPS = 120
    }
}
