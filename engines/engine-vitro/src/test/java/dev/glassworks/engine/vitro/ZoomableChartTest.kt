/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.ChartTips
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.ChartZoom
import dev.glassworks.engine.vitro.cards.ChartZoomSlider
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.cards.MoreInfoHistoryView
import dev.glassworks.engine.vitro.cards.ZoomableChart
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** The charts that zoom by themselves (#3784): a history graph card's and More Info's. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h700dp-mdpi")
class ZoomableChartTest {
    private val now = 1_765_382_400_000L
    private val hour = 3_600_000L
    private var version = "2026.12.1"
    private val store = EntityStore()
    private var stream: ((JSONObject, Boolean) -> Unit)? = null
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val ctx: VitroCardContext by lazy {
        testContext(activity, store, session = testSession(store = store, now = { now }, haConfig = { JSONObject().put("version", version) },
            subscribeWsFresh = { _, onEvent, _ -> stream = onEvent; { } }, callWs = { _, done -> done(false, null, null) }), viewIndex = -1)
    }
    private lateinit var scroll: ScrollView

    @After fun home() {
        ChartTips.close()
        HaLocale.set(FrontendLocale(), notify = false)
    }

    private fun idle() = repeat(6) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)) }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun hosts(v: View) = all(v).filterIsInstance<ZoomableChart>()
    private fun slider(v: View) = all(v).filterIsInstance<ChartZoomSlider>().singleOrNull { it.isShown }
    private fun reset(v: View) = all(v).singleOrNull { it.isShown && it.contentDescription == HaText.ui("ui.components.history_charts.zoom_reset") }
    private fun times(c: ChartView) = c.builtScene!!.texts.map { it.text }.filter { ":" in it }

    private fun waitFor(what: () -> Boolean) {
        repeat(200) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            if (what()) return idle()
            Thread.sleep(5)
        }
        error("never came")
    }

    private fun <T : View> show(v: T, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT): T {
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(v, LinearLayout.LayoutParams(500, height))
            addView(View(activity), LinearLayout.LayoutParams(500, 3_000))
        }
        scroll = ScrollView(activity).apply { addView(page) }
        activity.setContentView(FrameLayout(activity).also { it.addView(scroll) })
        idle()
        return v
    }

    private fun send(first: Boolean, id: String, vararg states: Pair<Double, String>) = send(first, mapOf(id to states.toList()))

    private fun send(first: Boolean, states: Map<String, List<Pair<Double, String>>>) {
        val s = JSONObject()
        for ((id, list) in states) s.put(id, JSONArray(list.map { (h, v) -> JSONObject().put("s", v).put("lu", (now - h * hour) / 1000.0) }))
        stream!!(JSONObject().put("states", s), first)
    }

    private fun graph(vararg ids: String, more: JSONObject = JSONObject(), height: Int = ViewGroup.LayoutParams.WRAP_CONTENT): HistoryGraphCardView {
        val card = HistoryGraphCardView(ctx, LovelaceParser.parseCard(more.put("type", "history-graph").put("hours_to_show", 4).put("entities", JSONArray(ids.toList()))))
        show(card, height)
        send(true, ids.associateWith { id -> if (id.startsWith("lock")) listOf(4.0 to "unlocked", 1.0 to "locked") else (0..24).map { (4 - it / 6.0) to (20 + it).toString() } })
        waitFor { hosts(card).size == ids.map { it.startsWith("lock") }.distinct().size && hosts(card).all { it.chart.builtScene?.plot != null } }
        return card
    }

    private fun both(more: JSONObject = JSONObject(), height: Int = ViewGroup.LayoutParams.WRAP_CONTENT): HistoryGraphCardView {
        store.putLocal(EntityState("sensor.in", "44", mapOf("friendly_name" to "Inside", "unit_of_measurement" to "°C")))
        store.putLocal(EntityState("lock.front", "locked", mapOf("friendly_name" to "Front door")))
        return graph("sensor.in", "lock.front", more = more, height = height)
    }

    private var clock = 10_000L

    /** Fingers at [at], px on [v], sent through the page. */
    private fun touch(v: View, action: Int, vararg at: Pair<Float, Float>, after: Long = 16) {
        clock += after
        if (action == MotionEvent.ACTION_DOWN) down = clock
        val spot = IntArray(2).also(v::getLocationInWindow)
        val root = IntArray(2).also(scroll::getLocationInWindow)
        val props = Array(at.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(at.size) { i -> MotionEvent.PointerCoords().apply { x = at[i].first + spot[0] - root[0]; y = at[i].second + spot[1] - root[1]; pressure = 1f; size = 1f } }
        MotionEvent.obtain(down, clock, action, at.size, props, coords, 0, 0, 1f, 1f, 0, 0, 0x1002, 0).let { scroll.dispatchTouchEvent(it); it.recycle() }
    }
    private var down = 0L

    private fun tap(v: View, x: Float, y: Float = 80f, after: Long = 1_000) {
        touch(v, MotionEvent.ACTION_DOWN, x to y, after = after)
        touch(v, MotionEvent.ACTION_UP, x to y)
        idle()
    }

    private val secondDown = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
    private val secondUp = MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

    private fun pinch(v: View) {
        touch(v, MotionEvent.ACTION_DOWN, 200f to 90f, after = 1_000)
        touch(v, secondDown, 200f to 90f, 260f to 90f)
        for (i in 1..5) { touch(v, MotionEvent.ACTION_MOVE, (200f - 12 * i) to (90f - 12 * i), (260f + 12 * i) to (90f - 12 * i)); idle() }
    }

    @Test fun twoTapsZoomOneChartAloneAndTheNextTwoShowAllOfIt() {
        for (v in listOf("2026.10.3", "2026.11.0", "2026.12.1")) {
            version = v
            val card = both()
            val (timeline, line) = hosts(card)
            val before = times(line.chart)
            tap(line.chart, 240f)
            assertNotNull("$v: the first tap's box is there at once", ChartTips.showing)
            tap(line.chart, 240f, after = 100)
            assertNull(v, ChartTips.showing)
            assertTrue(v, line.zoom.isZoomed)
            assertEquals("$v: alone", ChartZoom.WHOLE, timeline.zoom)
            assertNotEquals(v, before, times(line.chart))
            assertNotNull(v, reset(card))
            tap(line.chart, 240f)
            tap(line.chart, 240f, after = 100)
            assertEquals(v, ChartZoom.WHOLE, line.zoom)
            assertNull(v, reset(card))
            assertEquals(v, before, times(line.chart))
        }
    }

    @Test fun thereIsNoSliderUntilItsZoomed() {
        val card = both()
        assertTrue(all(card).none { it is ChartZoomSlider })
        hosts(card)[1].show(40.0, 60.0)
        idle()
        assertNotNull(slider(card))
    }

    @Test fun aLineChartKeepsItsHeightAndATimelineGrows() {
        val card = both()
        val (timeline, line) = hosts(card)
        val (tall, plot) = card.height to line.chart.builtScene!!.plot!!.bottom
        line.show(40.0, 60.0)
        idle()
        assertEquals("the plot gives the slider its room", 36f, plot - line.chart.builtScene!!.plot!!.bottom, 0.01f)
        assertEquals("nothing under the card moves", tall, card.height)
        val s = slider(card)!!
        assertEquals("28 px in, 4 px up, 24 high", listOf(28, line.width, line.height - 28, line.height - 4), listOf(s.left, s.right, s.top, s.bottom))
        line.show(0.0, 100.0)
        idle()
        assertNull(slider(card))
        assertEquals(plot, line.chart.builtScene!!.plot!!.bottom, 0.01f)
        val rows = timeline.chart.builtScene!!.plot!!.bottom
        timeline.show(40.0, 60.0)
        idle()
        assertEquals(tall + 26, card.height)
        assertEquals("its rows stay", rows, timeline.chart.builtScene!!.plot!!.bottom, 0.01f)
        reset(card)!!.performClick()
        idle()
        assertEquals(tall, card.height)
    }

    @Test fun inAFixedSlotTheCardKeepsItsHeight() {
        val card = both(JSONObject().put("grid_options", JSONObject().put("rows", 8)), height = 500)
        val (timeline, line) = hosts(card)
        val before = line.height
        timeline.show(40.0, 60.0)
        idle()
        assertEquals(500, card.height)
        assertEquals("the line chart gives the timeline its room", 26, before - line.height)
    }

    @Test fun before202611AButtonIsAtTheCornerAndAFingerMovesTheChart() {
        version = "2026.10.3"
        val card = both()
        val (timeline, line) = hosts(card)
        line.show(40.0, 60.0)
        idle()
        assertNull(slider(card))
        val b = reset(card)!!
        assertEquals("32 px, 4 px from the end and 16 down", listOf(line.width - 36, 16, 32, 32), listOf(b.left, b.top, b.width, b.height))
        touch(line.chart, MotionEvent.ACTION_DOWN, 240f to 90f, after = 1_000)
        for (i in 1..5) touch(line.chart, MotionEvent.ACTION_MOVE, (240f - 20 * i) to 92f)
        touch(line.chart, MotionEvent.ACTION_UP, 140f to 92f)
        idle()
        assertTrue("${line.zoom}", line.zoom.start > 41.0 && line.zoom.isZoomed)
        assertNull("no tap", ChartTips.showing)
        assertEquals(0, scroll.scrollY)
        reset(card)!!.performClick()
        timeline.show(40.0, 60.0)
        idle()
        assertEquals("a timeline's is small", 22, reset(card)!!.width)
    }

    /** What a swipe-card does: it takes a finger that goes sideways, the first chance it gets. */
    private class Swiper(context: android.content.Context) : FrameLayout(context) {
        private var x = 0f
        var took = false
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) { x = ev.x; took = false }
            if (ev.actionMasked == MotionEvent.ACTION_MOVE && kotlin.math.abs(ev.x - x) > 8) took = true
            return took
        }
        override fun onTouchEvent(ev: MotionEvent) = true
    }

    @Test fun inASwipeCardASidewaysFingerIsAZoomedChartsBefore202611AndElseTheCards() {
        for ((v, zoomed, swipes) in listOf(Triple("2026.10.3", true, false), Triple("2026.10.3", false, true), Triple("2026.12.1", true, true))) {
            version = v
            val card = both()
            val line = hosts(card)[1]
            (card.parent as ViewGroup).removeView(card)
            val swiper = Swiper(activity)
            swiper.addView(card)
            show(swiper)
            if (zoomed) line.show(40.0, 60.0)
            idle()
            val z = line.zoom
            touch(line.chart, MotionEvent.ACTION_DOWN, 240f to 90f, after = 1_000)
            for (i in 1..6) touch(line.chart, MotionEvent.ACTION_MOVE, (240f - 15 * i) to 90f)
            touch(line.chart, MotionEvent.ACTION_UP, 150f to 90f)
            idle()
            assertEquals("$v, zoomed $zoomed", swipes, swiper.took)
            assertEquals("$v, zoomed $zoomed", swipes, z == line.zoom)
        }
    }

    @Test fun aZoomKeepsNoCopyOfTheData() {
        val line = dev.glassworks.engine.vitro.cards.ChartLine(doubleArrayOf(0.0, 1.0), doubleArrayOf(1.0, 2.0), 0)
        val spec = dev.glassworks.engine.vitro.cards.LineChartSpec(listOf(line), 0, 1, "W", 200f, false, 1.0, 2.0, 30f, 4, 5.0, true, 0, "month")
        val at = spec.at(ChartZoom(40.0, 60.0))
        assertSame(spec.lines, at.lines)
        assertEquals(listOf<Any?>(0L, 1L, "W", 200f, false, 1.0, 2.0, 30f, 4L, 5.0, true, 0L, "month", ChartZoom(40.0, 60.0)),
            at.run { listOf(xMin, xMax, unit, heightCss, containLabel, minYAxis, maxYAxis, paddingYAxis, minInterval, labelMinutes, fitYData, windowStart, timeAxisPeriod, zoom) })
    }

    @Test fun aFingerUpOrDownScrollsThePageZoomedOrNot() {
        for (v in listOf("2026.10.3", "2026.12.1")) {
            version = v
            val card = both()
            val line = hosts(card)[1]
            for (zoomed in listOf(false, true)) {
                if (zoomed) line.show(40.0, 60.0)
                scroll.scrollTo(0, 0)
                idle()
                val z = line.zoom
                touch(line.chart, MotionEvent.ACTION_DOWN, 240f to 150f, after = 1_000)
                for (i in 1..8) touch(line.chart, MotionEvent.ACTION_MOVE, 240f to 150f - 15 * i)
                touch(line.chart, MotionEvent.ACTION_UP, 240f to 30f)
                idle()
                assertTrue("$v, zoomed $zoomed: ${scroll.scrollY}", scroll.scrollY > 0)
                assertEquals(z, line.zoom)
                assertNull(ChartTips.showing)
            }
        }
    }

    @Test fun aPinchNeverScrollsThePageNorDoesTheFingerItLeaves() {
        for (v in listOf("2026.10.3", "2026.12.1")) {
            version = v
            val card = both()
            val line = hosts(card)[1]
            pinch(line.chart)
            assertTrue(v, line.zoom.isZoomed)
            assertEquals(v, 0, scroll.scrollY)
            val z = line.zoom
            touch(line.chart, secondUp, 140f to 30f, 320f to 30f)
            for (i in 1..6) touch(line.chart, MotionEvent.ACTION_MOVE, 140f to 30f + 20 * i)
            touch(line.chart, MotionEvent.ACTION_UP, 140f to 150f)
            idle()
            assertEquals(v, 0, scroll.scrollY)
            assertEquals("$v: nor the chart", z, line.zoom)
            assertNull("$v: no box", ChartTips.showing)
        }
    }

    @Test fun newDataKeepsTheZoomTheChartAndThePinchOnIt() {
        val card = both()
        val line = hosts(card)[1]
        pinch(line.chart)
        val half = line.zoom
        send(false, "sensor.in", 0.01 to "80")
        idle()
        waitFor { hosts(card).size == 2 }
        assertSame("drawn in place", line, hosts(card)[1])
        assertEquals(half, line.zoom)
        touch(line.chart, MotionEvent.ACTION_MOVE, 100f to 30f, 360f to 30f)
        idle()
        assertTrue("the fingers still have it", line.zoom.end - line.zoom.start < half.end - half.start)
        touch(line.chart, secondUp, 100f to 30f, 360f to 30f)
        touch(line.chart, MotionEvent.ACTION_UP, 100f to 30f)
        idle()
        assertTrue(line.zoom.isZoomed)
    }

    @Test fun aNewSetOfChartsKeepsEachZoom() {
        val card = both()
        val (timeline, line) = hosts(card)
        timeline.show(40.0, 60.0)
        line.show(10.0, 30.0)
        idle()
        // The sensor's in another unit, so all the charts are made again.
        store.putLocal(EntityState("sensor.in", "111", mapOf("friendly_name" to "Inside", "unit_of_measurement" to "°F")))
        send(false, "sensor.in", 0.01 to "111")
        waitFor { hosts(card).size == 2 && hosts(card)[0] !== timeline }
        assertEquals(ChartZoom(40.0, 60.0), hosts(card)[0].zoom)
        assertEquals("another unit's chart is another chart", ChartZoom.WHOLE, hosts(card)[1].zoom)
        assertNotNull(slider(card))
    }

    @Test fun onARightToLeftPageTheSliderStaysAndTheButtonTurns() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        val card = both()
        hosts(card)[1].show(40.0, 60.0)
        idle()
        assertEquals(28, slider(card)!!.left)
        assertEquals(0, reset(card)!!.left)
    }

    @Test fun moreInfosChartZoomsAndForgetsItWithTheDialog() {
        store.putLocal(EntityState("sensor.in", "44", mapOf("friendly_name" to "Inside", "unit_of_measurement" to "°C")))
        fun open() = show(MoreInfoHistoryView(ctx, "sensor.in", {})).also { v ->
            send(true, "sensor.in", 4.0 to "20", 2.0 to "25", 1.0 to "30")
            waitFor { hosts(v).singleOrNull()?.chart?.builtScene?.plot != null }
        }
        val view = open()
        val line = hosts(view).single()
        tap(line.chart, 240f)
        assertNotNull(ChartTips.showing)
        tap(line.chart, 240f, after = 100)
        val z = line.zoom
        assertTrue(z.isZoomed)
        send(false, "sensor.in", 0.01 to "31")
        idle()
        assertSame(line, hosts(view).single())
        assertEquals(z, line.zoom)
        assertEquals(ChartZoom.WHOLE, hosts(open()).single().zoom)
    }
}
