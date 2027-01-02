/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.ChartTips
import dev.glassworks.engine.vitro.cards.ChartZoom
import dev.glassworks.engine.vitro.cards.ChartZoomSlider
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.StatisticsBarChart
import dev.glassworks.engine.vitro.cards.StatisticsChartData
import dev.glassworks.engine.vitro.cards.StatisticsGraphCardView
import dev.glassworks.engine.vitro.cards.StatisticsWords
import dev.glassworks.engine.vitro.cards.ZoomableChart
import dev.glassworks.engine.vitro.cards.linesShown
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** A zoomed statistics graph (#3784), against `ha-chart-base.ts` and ECharts 6.1.0's `AxisProxy.ts` and `scaleRawExtentInfo.ts`. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h700dp-mdpi")
class StatisticsZoomTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val hour = 3_600_000L
    private val start = 1_790_000_000_000L / hour * hour

    @After fun home() = ChartTips.close()

    private fun rows(n: Int, step: Long = hour, value: (Int) -> Map<String, Double>) = JSONArray(List(n) { i ->
        JSONObject().put("start", start + i * step).put("end", start + (i + 1) * step).also { o -> value(i).forEach { (k, v) -> o.put(k, v) } }
    })

    private fun prepare(rows: JSONArray, types: List<String>, bars: Boolean, period: String = "day", width: Float = 466f) = StatisticsChartData.prepare(StatisticsChartData.Input(
        ids = listOf("sensor.t"), result = JSONObject().put("sensor.t", rows), statTypes = types, hideLegend = true, names = mapOf("sensor.t" to "T"),
        current = mapOf("sensor.t" to null), statUnits = mapOf("sensor.t" to "kWh"), unit = "kWh", colors = listOf(0xFF4269D0.toInt()),
        nowMs = start + 9_000 * hour, minYAxis = null, maxYAxis = null, fitYData = false, period = period, bars = bars,
    ), width, 1.5f)

    private fun StatisticsBarChart.at(zoom: ChartZoom) = scene(466f, 233f, chartTestContext(start), zoom)
    private fun box(s: ChartScene) = RectF().also { @Suppress("DEPRECATION") s.fills.single().path.computeBounds(it, true) }

    /** Ten bars of a day each, from day 0 to 9. */
    private val ten = prepare(rows(10, 24 * hour) { mapOf("change" to it + 1.0) }, listOf("change"), bars = true).bars!!

    @Test fun aZoomedEndCutsTheBarsWhereTheWindowEnds() {
        val whole = ten.at(ChartZoom.WHOLE)
        val from = whole.plot!!
        assertTrue("half a place's room at both ends", box(whole).left > from.left + 2 && box(whole).right < from.right - 2)
        // From day 3 to 6: the first and the last stand on the ends, and half of each is cut.
        val s = ten.at(ChartZoom(100 / 3.0, 200 / 3.0))
        assertEquals(listOf(4.0, 5.0, 6.0, 7.0), ten.shown(ChartZoom(100 / 3.0, 200 / 3.0)).single().ys.toList())
        val plot = s.plot!!
        assertEquals(plot.left, box(s).left, 0.01f)
        assertEquals(plot.right, box(s).right, 0.01f)
        assertEquals("the plot is the window", (start + 72 * hour).toDouble(), s.timeAt(plot.left), 1.0)
        assertEquals((start + 144 * hour).toDouble(), s.timeAt(plot.right), 1.0)
    }

    @Test fun anEndTheZoomLeavesAloneKeepsItsRoom() {
        val s = ten.at(ChartZoom(0.0, 50.0))
        assertEquals((start - 12 * hour).toDouble(), s.timeAt(s.plot!!.left), 1.0)
        assertEquals((start + 108 * hour).toDouble(), s.timeAt(s.plot!!.right), 1.0)
        // The bar of day 5 begins inside the window, but its place is outside.
        assertEquals(5, ten.shown(ChartZoom(0.0, 50.0)).single().xs.size)
    }

    @Test fun barsAreAsWideAsAllTheDataSays() {
        // Two days, then one by itself: only the first two say how wide a place is.
        val chart = prepare(JSONArray(listOf(0, 1, 9).map { JSONObject().put("start", start + it * 24 * hour).put("end", start + (it + 1) * 24 * hour).put("change", 5.0) }), listOf("change"), bars = true).bars!!
        val s = chart.at(ChartZoom(50.0, 100.0))
        assertEquals(1, chart.shown(ChartZoom(50.0, 100.0)).single().xs.size)
        val day = s.plot!!.width() / 5f
        assertTrue("${box(s).width()} of $day", box(s).width() in day * 0.5f..day)
    }

    @Test fun theValuesAxisFitsTheBarsThatShow() {
        fun top(z: ChartZoom) = ten.at(z).texts.mapNotNull { it.text.toDoubleOrNull() }.max()
        assertEquals(10.0, top(ChartZoom.WHOLE), 0.0)
        assertTrue(top(ChartZoom(0.0, 20.0)) <= 3.0)
    }

    @Test fun aChartOfOneMomentShowsItAtAnyZoom() {
        val parts = listOf(ChartZoom(0.0, 30.0), ChartZoom(35.0, 65.0), ChartZoom(70.0, 100.0))
        val one = rows(1, 24 * hour) { mapOf("change" to 5.0) }
        val chart = prepare(one, listOf("change"), bars = true).bars!!
        for (z in listOf(ChartZoom.WHOLE) + parts) {
            assertEquals("$z", listOf(5.0), chart.shown(z).single().ys.toList())
            val s = chart.at(z)
            assertEquals("$z", 1, s.fills.size)
            // The day before and the one after, with the bar's room only at an end that isn't zoomed.
            val length = 48 * hour.toDouble()
            assertEquals("$z", start - 24 * hour - (if (z.start == 0.0) 0.4 * length else 0.0), s.timeAt(s.plot!!.left), 1.0)
            assertEquals("$z", start + 24 * hour + (if (z.end == 100.0) 0.4 * length else 0.0), s.timeAt(s.plot!!.right), 1.0)
        }
        // A band's edges and a line, of a row that has only begun: one point each.
        val line = StatisticsChartData.Input(
            ids = listOf("sensor.t"), result = JSONObject().put("sensor.t", rows(1) { mapOf("mean" to 5.0, "min" to 1.0, "max" to 9.0) }), statTypes = listOf("mean", "min", "max"),
            hideLegend = true, names = emptyMap(), current = emptyMap(), statUnits = emptyMap(), unit = "kWh", colors = listOf(-1), nowMs = start, minYAxis = null, maxYAxis = null, fitYData = false,
        ).let { StatisticsChartData.prepare(it, 466f, 1.5f) }
        assertEquals("one moment", line.minX, line.maxX)
        for (z in parts) {
            assertTrue("$z", line.spec(200f, z).linesShown().all { it.xs.isNotEmpty() && it.xs.all { x -> x == start.toDouble() } })
            val s = dev.glassworks.engine.vitro.cards.HaLineChart.scene(line.spec(200f, z), 466f, chartTestContext(start))
            assertEquals("$z", start.toDouble(), s.timeAt(s.plot!!.centerX()), 1.0)
        }
    }

    @Test fun samplingStartsWhereEChartsDoes() {
        // It rounds the points per device pixel of the chart less 2 px, its labels still in there: 1.5 of 696 is 1,044.
        fun kept(n: Int, bars: Boolean) = prepare(rows(n, hour / 12) { mapOf("min" to it % 5.0, "max" to 10.0 + it % 5) }, listOf("min", "max"), bars, "5minute")
            .let { out -> out.bars?.series?.map { it.xs.size } ?: out.lines.map { it.xs.size } }
        // A line's edge has one more point than it has rows: the last one's end.
        assertEquals(listOf(1_043, 1_043), kept(1_042, bars = false))
        assertTrue(kept(1_043, bars = false).all { it < 1_044 })
        assertEquals(listOf(1_043, 1_043), kept(1_043, bars = true))
        assertTrue(kept(1_044, bars = true).all { it < 1_044 })
    }

    @Test fun aWindowBetweenTwoBarsIsEmpty() {
        val z = ChartZoom(1.0, 5.0)
        assertEquals(0, ten.shown(z).single().xs.size)
        assertTrue(ten.at(z).fills.isEmpty())
    }

    @Test fun aZoomedChartShowsTheBarsLeftOutBefore() {
        val out = prepare(rows(4_000) { mapOf("change" to (it % 7).toDouble()) }, listOf("change"), bars = true, period = "hour")
        val chart = out.bars!!
        assertTrue(chart.series.single().xs.size < 2_000)
        val shown = chart.shown(ChartZoom(40.0, 45.0)).single()
        assertTrue("every one of them: ${shown.xs.size}", shown.xs.size in 199..201)
        assertSame("the same window isn't worked out twice", shown, chart.shown(ChartZoom(40.0, 45.0)).single())
    }

    @Test fun aBandIsSampledAgainAndALineIsnt() {
        val out = prepare(rows(4_000, hour / 12) { mapOf("mean" to 5.0 + it % 5, "min" to it % 5.0, "max" to 10.0 + it % 5) }, listOf("mean", "min", "max"), bars = false, period = "5minute")
        val z = ChartZoom(40.0, 45.0)
        fun counts(zoom: ChartZoom) = out.spec(200f, zoom).linesShown().map { it.xs.size }
        val (min, mean, max) = counts(ChartZoom.WHOLE)
        assertTrue("$min $mean $max", min < 2_500 && max < 2_500)
        val (zoomedMin, zoomedMean, zoomedMax) = counts(z)
        // 200 of them, and the one past each end.
        assertTrue("$zoomedMin", zoomedMin in 201..203)
        assertEquals(zoomedMin, zoomedMax)
        assertTrue("$zoomedMean", zoomedMean < 180)
        val top = out.spec(200f, z).lines.last()
        assertEquals("its bottom has the same rows", top.xs.size, top.bandBottom!!.ys.size)
        assertTrue(top.ys.indices.all { top.ys[it] - top.bandBottom!!.ys[it] == 10.0 })
    }

    @Test fun aChartWithRoomForAllKeepsNoSecondCopy() {
        val xs = doubleArrayOf(1.0, 2.0, 3.0)
        val bars = StatisticsBarChart.Bars(xs, xs, 0, 0)
        assertSame(bars, bars.within(1, 3).sampled(100f))
        val out = prepare(rows(50) { mapOf("mean" to 5.0, "min" to 1.0, "max" to 9.0) }, listOf("mean", "min", "max"), bars = false)
        assertSame(out.lines[0].xs, out.spec(200f, ChartZoom(0.0, 100.0)).lines[0].xs)
        val built = StatisticsChartData.build(out.input).series.first { it.lttb }
        assertSame(built.xs, StatisticsChartData.Band(built, 700f).at().xs)
    }

    // --- the card ---

    private val now = start + 48 * hour
    private val store = EntityStore()
    private var answer = JSONObject()
    private var answers = 0
    private var version = "2026.12.1"
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val ctx by lazy {
        testContext(activity, store, session = testSession(store = store, now = { now }, haConfig = { JSONObject().put("version", version) },
            callWs = { msg, done ->
                if (msg.optString("type") == "recorder/statistics_during_period") {
                    answers++
                    done(true, answer, null)
                } else done(false, null, null)
            }), viewIndex = -1)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun host(card: View) = all(card).filterIsInstance<ZoomableChart>().single()
    private fun settle(what: () -> Boolean) {
        val until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
        while (true) {
            awaitGraphWork(graphWork.before)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            awaitGraphWork(graphWork.before)
            if (what()) return
            if (System.nanoTime() > until) error("never came")
            Thread.sleep(5)
        }
    }

    /** A zoom or a legend change can leave the same height and labels. Wait for the replacement scene. */
    private fun redraw(card: View, change: () -> Unit) {
        val before = host(card).chart.builtScene
        change()
        settle {
            val scene = host(card).chart.builtScene
            scene !== before && scene?.plot != null && !card.isLayoutRequested
        }
    }

    private fun card(type: String, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT, more: JSONObject = JSONObject()): StatisticsGraphCardView {
        store.putLocal(EntityState("sensor.t", "44", mapOf("friendly_name" to "T", "unit_of_measurement" to "kWh")))
        answer = JSONObject().put("sensor.t", rows(48) { mapOf("mean" to 5.0 + it, "min" to it.toDouble(), "max" to 9.0 + it) })
        val card = StatisticsGraphCardView(ctx, LovelaceParser.parseCard(more.put("type", "statistics-graph").put("chart_type", type).put("days_to_show", 2).put("entities", JSONArray(listOf("sensor.t")))))
        activity.setContentView(FrameLayout(activity).also { it.addView(card, FrameLayout.LayoutParams(500, height)) })
        settle { host(card).chart.builtScene?.plot != null }
        return card
    }

    /** The card asks again as it comes back, once it has been away long enough to stop. */
    private fun again(card: StatisticsGraphCardView) {
        card.visibility = View.GONE
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(dev.glassworks.engine.vitro.ui.CardGate.KEEP_MS + 1))
        val before = answers
        val previous = host(card).chart.builtScene
        card.visibility = View.VISIBLE
        settle {
            val chart = host(card).chart
            if (answers == before) return@settle false
            if (answer.length() == 0) !chart.isShown else chart.isShown && chart.builtScene !== previous && chart.builtScene?.plot != null
        }
    }

    @Test fun bothKindsZoomAndKeepTheirHeight() {
        for (type in listOf("line", "bar")) {
            val card = card(type)
            val tall = card.height
            val chart = host(card)
            val plot = chart.chart.builtScene!!.plot!!.bottom
            assertTrue(type, all(card).none { it is ChartZoomSlider })
            redraw(card) { chart.show(40.0, 60.0) }
            assertEquals(type, tall, card.height)
            assertEquals("$type: the slider's room", 36f, plot - chart.chart.builtScene!!.plot!!.bottom, 0.01f)
            assertNotNull(type, all(card).singleOrNull { it is ChartZoomSlider && it.isShown })
            val lo = chart.chart.builtScene!!.let { it.timeAt(it.plot!!.left) }
            assertTrue("$type: 40 % on", lo > start + 15 * hour)
        }
    }

    /** Two fingers a tenth of the way apart, then all the way: from 2027.1 at least a quarter of the bars shows. */
    private fun pinchedSpan(type: String): Double {
        val chart = host(card(type))
        ChartPinches(chart, chart, type) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)) }.run {
            move(230f to 270f, 60f to 440f)
            lift()
        }
        return chart.zoom.end - chart.zoom.start
    }

    @Test fun aPinchLeavesAlmostNoBarsUntilJanuary() {
        assertTrue(pinchedSpan("bar") < 20)
    }

    @Test fun aPinchLeavesAQuarterOfTheBarsFromJanuary() {
        version = "2027.1.0"
        assertEquals(25.0, pinchedSpan("bar"), 1e-6)
    }

    @Test fun aPinchOnALineStaysFree() {
        version = "2027.1.0"
        assertTrue(pinchedSpan("line") < 20)
    }

    @Test fun theBarUnderTheBarsStopsAtAQuarterToo() {
        for ((v, least) in listOf("2026.12.1" to 1f, "2027.1.0" to 25f)) {
            version = v
            val fresh = testContext(activity, store, session = testSession(store = store, now = { now }, haConfig = { JSONObject().put("version", v) }), viewIndex = -1)
            val chart = ZoomableChart(fresh).apply { bars = true }
            chart.show(40.0, 80.0)
            val end = all(chart).filterIsInstance<ChartZoomSlider>().single().let { s -> (0 until s.childCount).map(s::getChildAt).single { it.contentDescription == HaText.ui("ui.components.history_charts.zoom_end") } }
            assertEquals(v, 40f + least, end.createAccessibilityNodeInfo().rangeInfo.min, 0.01f)
        }
    }

    @Test fun fingersOnAStatisticsGraphLeaveAllAroundItAsItIs() {
        for (type in listOf("line", "bar")) {
            val card = card(type)
            ChartPinches(card, host(card), "statistics, $type") { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)) }.check()
        }
    }

    /** The layer is just where the chart itself would draw its bars and lines, also where its end has a bar's room and where not. */
    @Test fun whatIsDrawnApartIsWhereItWouldBe() {
        for (type in listOf("line", "bar")) {
            val card = card(type)
            val chart = host(card)
            // From its middle out to both ends.
            redraw(card) { chart.show(42.0, 58.0) }
            val fingers = ChartPinches(card, chart, type) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)) }
            var drawings = 0
            var compared = 0
            fingers.move(100f to 400f, 230f to 270f, steps = 20) {
                val l = fingers.layer?.takeIf { it.shows && it.drawings != drawings } ?: return@move
                drawings = l.drawings
                val apart = fingers.picture()
                val zoom = chart.zoom
                val scene = chart.chart.builtScene!!
                val whole = Bitmap.createBitmap(apart.width, apart.height, Bitmap.Config.ARGB_8888).also { it.eraseColor(-1) }
                // The same frame, with all of it in the one scene.
                scene.series.forEach { if (it is ChartScene.Fill) scene.fill(it) }
                scene.series.forEach { if (it is ChartScene.Stroke) scene.stroke(it) else if (it is ChartScene.Lines) scene.lines(it) }
                l.visibility = View.INVISIBLE
                Canvas(whole).let { c -> c.save(); chart.draw(c); c.restore() }
                l.visibility = View.VISIBLE
                val p = scene.plot!!
                val inside = { b: Bitmap -> Bitmap.createBitmap(b, p.left.toInt() + 3, p.top.toInt() + 3, p.width().toInt() - 6, p.height().toInt() - 6) }
                val off = ChartPinches.differ(inside(apart), inside(whole), by = 60)
                assertTrue("$type at $zoom: $off px differ", off < p.width() * p.height() / 100)
                compared++
            }
            assertTrue("$type: compared $compared", compared >= 2)
        }
    }

    @Test fun newStatisticsKeepTheZoomAndNoneForgetIt() {
        for (type in listOf("line", "bar")) {
            val card = card(type)
            val chart = host(card)
            redraw(card) { chart.show(40.0, 60.0) }
            answer = JSONObject().put("sensor.t", rows(48) { mapOf("mean" to 50.0 + it, "min" to 40.0, "max" to 99.0) })
            again(card)
            assertSame("$type: a finger on it stays", chart, host(card))
            assertEquals(ChartZoom(40.0, 60.0), chart.zoom)
            assertTrue("$type: with the new values", chart.chart.builtScene!!.texts.any { (it.text.toDoubleOrNull() ?: 0.0) >= 80 })
            answer = JSONObject()
            again(card)
            answer = JSONObject().put("sensor.t", rows(48) { mapOf("mean" to 5.0 + it) })
            again(card)
            settle { host(card).chart.builtScene?.plot != null }
            assertNotSame(type, chart, host(card))
            assertEquals("$type: nothing of it is left", ChartZoom.WHOLE, host(card).zoom)
            assertTrue(type, all(card).none { it is ChartZoomSlider })
        }
    }

    @Test fun inAFixedSlotTheCardKeepsItsHeight() {
        val card = card("bar", height = 400, more = JSONObject().put("grid_options", JSONObject().put("rows", 6)))
        val before = host(card).height
        redraw(card) { host(card).show(40.0, 60.0) }
        assertEquals(400 to before, card.height to host(card).height)
    }

    @Test fun aTapSaysTheBarsThatShow() {
        val out = prepare(rows(10, 24 * hour) { mapOf("change" to it + 1.0) }, listOf("change"), bars = true)
        // It ends at day 4.77: day 5 is nearer there than day 4, but isn't shown.
        val z = ChartZoom(0.0, 53.0)
        val s = out.bars!!.at(z)
        val said = StatisticsWords(chartTestContext(start), out, z).at(s, s.plot!!.right - 1, 100f)!!.tip.parts.single().rows.last()
        assertEquals("5\u00A0kWh", said.value)
    }

    // --- the legend's circle (#4220) --------------------------------------------------------------------------------

    /** Statistics `a` from the start and `b` from hour 10 on, twenty hours of each. */
    private fun two(types: List<String> = listOf("mean")) = StatisticsChartData.Input(
        ids = listOf("sensor.a", "sensor.b"), statTypes = types, hideLegend = false, names = mapOf("sensor.a" to "A", "sensor.b" to "B"),
        result = JSONObject().put("sensor.a", rows(20) { mapOf("mean" to 1.0 + it) })
            .put("sensor.b", JSONArray((10 until 30).map { JSONObject().put("start", start + it * hour).put("end", start + (it + 1) * hour).put("mean", 500.0 + it) })),
        current = emptyMap(), statUnits = emptyMap(), unit = "kWh", colors = listOf(0xFF4269D0.toInt(), 0xFFF4BD4A.toInt()),
        nowMs = start + 9_000 * hour, minYAxis = null, maxYAxis = null, fitYData = false,
    )

    @Test fun oneOfSeveralStatisticsGoesWithItsTime() {
        fun of(vararg hidden: String) = StatisticsChartData.prepare(two(), 466f, 1f, hidden.toSet())
        val all = of()
        assertEquals(listOf("sensor.a", "sensor.b"), all.legend.map { it.id })
        val b = of("sensor.a")
        assertEquals("the legend keeps it", listOf("sensor.a", "sensor.b"), b.legend.map { it.id })
        assertEquals(listOf(true, false), b.lines.map { it.xs.isEmpty() })
        assertEquals("from where the other starts", start + 10 * hour to all.maxX, b.minX to b.maxX)
        assertEquals("its color stays", all.lines[1].color, b.lines[1].color)
        val none = of("sensor.a", "sensor.b")
        assertEquals(all.minX to all.maxX, none.minX to none.maxX)
        val scene = HaLineChart.scene(none.spec(233f), 466f, chartTestContext(start), 233f)
        assertTrue("no value axis: ${scene.texts.map { it.text }}", scene.texts.all { it.text.toDoubleOrNull() == null })
    }

    @Test fun aBandWithoutItsLowerEdgeIsALineAndWithoutItsUpperOneTheOther() {
        val rows = rows(20) { mapOf("mean" to 5.0 + it, "min" to it.toDouble(), "max" to 9.0 + it) }
        val input = prepare(rows, listOf("mean", "min", "max"), bars = false).input
        fun of(hidden: String) = StatisticsChartData.build(input, setOf("sensor.t-$hidden")).series.associateBy { it.type }
        assertTrue("a band", StatisticsChartData.build(input).series.single { it.type == "max" }.bandBottom != null)
        val low = of("min")
        assertTrue(low.getValue("min").xs.isEmpty() && low.getValue("max").bandBottom == null)
        assertEquals("the line is where it was", 28.0, low.getValue("max").ys.max(), 0.0)
        val high = of("max")
        assertTrue(high.getValue("max").xs.isEmpty())
        assertEquals(19.0, high.getValue("min").ys.max(), 0.0)
        val mean = of("mean")
        assertTrue("the band stays", mean.getValue("mean").xs.isEmpty() && mean.getValue("max").bandBottom != null)
    }

    @Test fun theCirclesOfAStatisticsGraphHideAndNewStatisticsKeepIt() {
        for (type in listOf("line", "bar")) {
            val card = card(type)
            fun labels() = host(card).chart.builtScene!!.texts.mapNotNull { it.text.toDoubleOrNull() }
            fun entry(of: String) = all(card).filterIsInstance<android.widget.TextView>().single { it.text.toString() == "T (${StatisticsGraphCardView.typeName(of)})" }.parent as View
            val top = labels().max()
            for (t in listOf("max", "mean")) { redraw(card) { entry(t).performClick() } }
            assertTrue("$type: only the lowest are left: ${labels()} of $top", labels().max() <= 50 && top > 50)
            again(card)
            assertTrue("$type: with new statistics too: ${labels()}", labels().max() <= 50)
            val s = host(card).chart
            s.performClick()
            settle { ChartTips.showing != null }
            val said = ChartTips.showing!!.words
            assertTrue(said, StatisticsGraphCardView.typeName("min") in said && StatisticsGraphCardView.typeName("max") !in said)
            ChartTips.close()
            for (t in listOf("max", "mean")) { redraw(card) { entry(t).performClick() } }
            assertEquals(type, top, labels().max(), 0.0)
        }
    }

    /** With every entry hidden there isn't one value to fit an axis to: the chart stays, blank, with its legend and its height. */
    @Test fun withAllOfAStatisticsGraphHiddenItStaysBlankUntilOneIsShown() {
        for (type in listOf("line", "bar")) for (more in listOf(JSONObject(), JSONObject().put("min_y_axis", 0).put("max_y_axis", 80))) {
            val card = card(type, more = more)
            val fixed = more.has("min_y_axis")
            fun scene() = host(card).chart.builtScene!!
            fun labels() = scene().texts.mapNotNull { it.text.toDoubleOrNull() }
            fun entry(of: String) = all(card).filterIsInstance<android.widget.TextView>().single { it.text.toString() == "T (${StatisticsGraphCardView.typeName(of)})" }.parent as View
            val (tall, before) = card.height to labels()
            fun times() = scene().let { s -> listOf(s.plot!!.left, s.plot!!.right).map { s.timeAt(it) / 60_000.0 } }
            val (from, to) = times()
            for (t in listOf("min", "mean", "max")) { redraw(card) { entry(t).performClick() } }
            assertTrue("$type: nothing is drawn", scene().fills.isEmpty() && scene().strokes.none { it.clip != null && !it.path.isEmpty })
            assertTrue("$type: ${labels()}", if (fixed) labels().isNotEmpty() else labels().isEmpty())
            // Without a bar there's no half a place's room at the ends either (`axisBand.ts`).
            val room = if (type == "bar") 30.0 else 0.0
            assertEquals("$type: from the same minute", from + room, times()[0], 1.0)
            assertEquals("$type: to the same minute", to - room, times()[1], 1.0)
            assertEquals(tall, card.height)
            redraw(card) { host(card).show(40.0, 60.0) }
            assertTrue("$type: zoomed as well", scene().fills.isEmpty())
            redraw(card) { host(card).show(0.0, 100.0) }
            host(card).chart.performClick()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(160))
            assertEquals("$type: a tap has nothing to say", null, ChartTips.showing)
            again(card)
            assertTrue("$type: with new statistics too", scene().fills.isEmpty())
            redraw(card) { entry("max").performClick() }
            assertTrue("$type: ${labels()}", labels().isNotEmpty())
            for (t in listOf("min", "mean")) { redraw(card) { entry(t).performClick() } }
            assertEquals(type, before, labels())
        }
    }
}
