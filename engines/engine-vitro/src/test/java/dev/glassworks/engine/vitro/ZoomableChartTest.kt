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
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.ChartTapWords
import dev.glassworks.engine.vitro.cards.ChartTaps
import dev.glassworks.engine.vitro.cards.ChartTip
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
        for ((v, zoomed, swipes) in listOf(Triple("2026.10.3", true, false), Triple("2026.10.3", false, true), Triple("2026.12.1", true, true), Triple("2026.12.1", false, true))) {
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
            assertNull("$v, zoomed $zoomed: nor a box", ChartTips.showing)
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
            assertEquals("$v: the first finger has the box again", v == "2026.12.1", ChartTips.showing != null)
            // The second alone does nothing.
            pinch(line.chart)
            touch(line.chart, MotionEvent.ACTION_POINTER_UP, 140f to 30f, 320f to 30f)
            ChartTips.close()
            for (i in 1..3) touch(line.chart, MotionEvent.ACTION_MOVE, (320f - 20 * i) to 40f)
            touch(line.chart, MotionEvent.ACTION_UP, 260f to 40f)
            idle()
            assertNull(v, ChartTips.showing)
        }
    }

    /** One finger on [v] from [from], 15 px a step for [steps] steps, [degrees] off straight down; still down at the end. */
    private fun go(v: View, degrees: Double, steps: Int = 6, from: Pair<Float, Float> = 240f to 100f): Pair<Float, Float> {
        fun at(i: Int) = (from.first + 15 * i * kotlin.math.sin(Math.toRadians(degrees)).toFloat()) to (from.second + 15 * i * kotlin.math.cos(Math.toRadians(degrees)).toFloat())
        touch(v, MotionEvent.ACTION_DOWN, from, after = 1_000)
        for (i in 1..steps) { touch(v, MotionEvent.ACTION_MOVE, at(i)); idle() }
        return at(steps)
    }
    private fun box() = ChartTips.showing?.words

    @Test fun aSidewaysFingerTakesTheBoxAlongFrom202611ZoomedOrNot() {
        for ((v, moves) in listOf("2026.10.3" to false, "2026.11.0" to true, "2026.12.1" to true)) for (zoomed in listOf(false, true)) {
            version = v
            val line = hosts(both())[1]
            if (zoomed && moves) line.show(40.0, 60.0)
            idle()
            val z = line.zoom
            go(line.chart, 90.0, steps = 2)
            val first = box()
            assertEquals("$v, zoomed $zoomed", moves, first != null)
            for (i in 1..4) { touch(line.chart, MotionEvent.ACTION_MOVE, (270f + 40 * i) to 60f); idle() }
            if (moves) assertNotEquals("$v: it goes along", first, box())
            touch(line.chart, MotionEvent.ACTION_UP, 430f to 60f)
            idle()
            assertEquals("$v: it stays as the finger lifts", moves, box() != null)
            assertEquals("$v: nothing moves the chart", z, line.zoom)
            assertEquals(v, 0, scroll.scrollY)
            ChartTips.close()
        }
    }

    /** `touch-action: pan-y`: Firefox scrolls within 60 degrees of straight up or down. */
    @Test fun theFirstWayAFingerGoesDecides() {
        val line = hosts(both())[1]
        for ((degrees, drags) in listOf(50.0 to false, 58.0 to false, 62.0 to true, 90.0 to true, 118.0 to true, 130.0 to false)) {
            go(line.chart, degrees)
            assertEquals("$degrees", drags, box() != null)
            touch(line.chart, MotionEvent.ACTION_CANCEL, 240f to 60f)
            idle()
            assertNull("$degrees: a touch that's taken away takes the box", box())
        }
        scroll.scrollTo(0, 0)
        // Once it's the chart's it stays so, also up and down.
        val (x, _) = go(line.chart, 90.0, steps = 2)
        for (i in 1..8) { touch(line.chart, MotionEvent.ACTION_MOVE, x to 100f - 8 * i); idle() }
        assertNotNull(box())
        touch(line.chart, MotionEvent.ACTION_UP, x to 36f)
        assertEquals(0, scroll.scrollY)
    }

    @Test fun outOfThePlotTheBoxGoesAndItsBackWithTheFinger() {
        val line = hosts(both())[1]
        val plot = line.chart.builtScene!!.plot!!
        go(line.chart, 90.0, steps = 2)
        assertNotNull(box())
        touch(line.chart, MotionEvent.ACTION_MOVE, (plot.left - 5) to 60f)
        idle()
        assertNull(box())
        touch(line.chart, MotionEvent.ACTION_MOVE, (plot.left + 30) to 60f)
        idle()
        assertNotNull(box())
        touch(line.chart, MotionEvent.ACTION_UP, (plot.left + 30) to 60f)
    }

    @Test fun aSecondFingerPinchesAndTheBoxGoes() {
        val line = hosts(both())[1]
        val (x, y) = go(line.chart, 90.0, steps = 2)
        touch(line.chart, secondDown, x to y, (x + 60) to y)
        for (i in 1..4) { touch(line.chart, MotionEvent.ACTION_MOVE, (x - 12 * i) to y, (x + 60 + 12 * i) to y); idle() }
        assertTrue(line.zoom.isZoomed)
        assertNull(box())
        touch(line.chart, MotionEvent.ACTION_CANCEL, x to y, (x + 60) to y)
    }

    /** `_handleChartPointerCancel`: whichever finger is taken away, the box goes. Also one the first finger opened before a second landed. */
    @Test fun aTouchThatsTakenAwayAsASecondFingerLandsTakesTheBox() {
        val line = hosts(both())[1]
        val (x, y) = go(line.chart, 90.0, steps = 2)
        touch(line.chart, secondDown, x to y, (x + 60) to y)
        idle()
        assertNotNull("the fingers haven't zoomed yet", box())
        touch(line.chart, MotionEvent.ACTION_CANCEL, x to y, (x + 60) to y)
        idle()
        assertNull("taken away", box())
        // Two that lift leave it, as one does.
        val (x2, y2) = go(line.chart, 90.0, steps = 2)
        touch(line.chart, secondDown, x2 to y2, (x2 + 60) to y2)
        touch(line.chart, secondUp, x2 to y2, (x2 + 60) to y2)
        touch(line.chart, MotionEvent.ACTION_UP, x2 to y2)
        idle()
        assertNotNull("lifted", box())
    }

    /** New data keeps the box for the chart that comes. A touch taken away before it has followed takes it, and it stays away. */
    @Test fun aTouchThatsTakenAwayAsNewDataComesTakesTheBox() {
        store.putLocal(EntityState("sensor.in", "44", mapOf("friendly_name" to "Inside", "unit_of_measurement" to "°C")))
        val drawn = hosts(graph("sensor.in")).single().chart.builtScene!!
        val taps = ChartTaps(ctx)
        val words = object : ChartTapWords {
            override fun at(scene: ChartScene, x: Float, y: Float) = ChartTapWords.Tapped(ChartTip(listOf(ChartTip.Part("20 °C", emptyList()))), ChartScene(), false)
            override fun last(scene: ChartScene) = at(scene, 0f, 0f)
        }
        fun draw(host: ZoomableChart, place: () -> Unit = {}) {
            taps.begin()
            place()
            host.draw(200f) { _, _, _ -> drawn }
            host.says(taps, "line") { words }
            taps.done()
        }
        val host = show(ZoomableChart(ctx))
        draw(host)
        idle()
        go(host.chart, 90.0, steps = 2)
        assertNotNull(box())
        draw(host)
        touch(host.chart, MotionEvent.ACTION_CANCEL, 270f to 100f)
        assertNull("at once", box())
        idle()
        assertNull("and it doesn't come back", box())
        // Its chart gone for another one, though: that's no finger taken away, and the box waits for the new one.
        go(host.chart, 90.0, steps = 2)
        val next = ZoomableChart(ctx)
        draw(next) { (host.parent as ViewGroup).let { page -> page.removeView(host); page.addView(next, 0, LinearLayout.LayoutParams(500, ViewGroup.LayoutParams.WRAP_CONTENT)) } }
        idle()
        assertNotNull("on the chart that came", box())
    }

    /** The finger can move once more before the box has followed: it has the box then, and the next new data finds it. */
    @Test fun aMoveBeforeTheBoxFollowsNewDataDoesntLoseIt() {
        store.putLocal(EntityState("sensor.in", "44", mapOf("friendly_name" to "Inside", "unit_of_measurement" to "°C")))
        val drawn = hosts(graph("sensor.in")).single().chart.builtScene!!
        val taps = ChartTaps(ctx)
        val host = show(ZoomableChart(ctx))
        fun draw(says: String) {
            taps.begin()
            host.draw(200f) { _, _, _ -> drawn }
            host.says(taps, "line") {
                object : ChartTapWords {
                    override fun at(scene: ChartScene, x: Float, y: Float) = ChartTapWords.Tapped(ChartTip(listOf(ChartTip.Part(says, emptyList()))), ChartScene(), false)
                }
            }
            taps.done()
        }
        draw("20 °C")
        idle()
        go(host.chart, 90.0, steps = 2)
        assertEquals("20 °C", box())
        draw("21 °C")
        touch(host.chart, MotionEvent.ACTION_MOVE, 290f to 100f)
        idle()
        touch(host.chart, MotionEvent.ACTION_UP, 290f to 100f)
        assertEquals("21 °C", box())
        draw("22 °C")
        idle()
        assertEquals("the lifted finger's box", "22 °C", box())
    }

    @Test fun newDataLeavesTheBoxAndTheFinger() {
        val card = both()
        val line = hosts(card)[1]
        val (x, y) = go(line.chart, 90.0, steps = 2)
        val before = hosts(card)[0].chart.builtScene
        send(false, "sensor.in", 0.01 to "80")
        waitFor { hosts(card)[0].chart.builtScene !== before }
        val said = box()
        assertNotNull(said)
        touch(line.chart, MotionEvent.ACTION_MOVE, (x + 120) to y)
        idle()
        assertNotEquals("the finger still has it", said, box())
        touch(line.chart, MotionEvent.ACTION_UP, (x + 120) to y)
    }

    /** A dashboard kept from the last start is drawn before Home Assistant has said its release, and isn't drawn again for that. */
    @Test fun aChartThatWasThereBeforeTheReleaseGoesByIt() {
        version = ""
        val card = both()
        val line = hosts(card)[1]
        version = "2026.10.3"
        val (x, y) = go(line.chart, 90.0)
        assertNull("no box goes along on 2026.10", box())
        touch(line.chart, MotionEvent.ACTION_UP, x to y)
        line.show(40.0, 60.0)
        idle()
        assertNull("no slider", slider(card))
        assertNotNull(reset(card))
        val z = line.zoom
        val (x2, y2) = go(line.chart, 90.0)
        assertNotEquals("the finger moves the chart", z, line.zoom)
        touch(line.chart, MotionEvent.ACTION_UP, x2 to y2)
        version = "2026.11.0"
        line.show(0.0, 100.0)
        val (x3, y3) = go(line.chart, 90.0)
        assertNotNull("and the box from 2026.11", box())
        touch(line.chart, MotionEvent.ACTION_UP, x3 to y3)
    }

    /** A timeline's names open their entity on a tap, never under a finger that passes. */
    @Test fun aDragOpensNothingAndIsNoTap() {
        val (timeline, line) = hosts(both())
        go(timeline.chart, 90.0, from = 200f to timeline.chart.builtScene!!.plot!!.centerY())
        assertNotNull("a timeline's too", box())
        touch(timeline.chart, MotionEvent.ACTION_UP, 290f to 20f)
        val (x, y) = go(line.chart, 90.0)
        touch(line.chart, MotionEvent.ACTION_UP, x to y)
        tap(line.chart, x, y, after = 100)
        assertEquals("a tap after it is a first one", ChartZoom.WHOLE, line.zoom)
    }

    @Test fun newDataKeepsTheZoomTheChartAndThePinchOnIt() {
        val card = both()
        val line = hosts(card)[1]
        pinch(line.chart)
        val half = line.zoom
        // Past the end of what shows, so only the chart's words change: the answer has come once the timeline's scene is another.
        val before = hosts(card)[0].chart.builtScene
        send(false, "sensor.in", 0.01 to "80")
        waitFor { hosts(card)[0].chart.builtScene !== before }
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
        val before = line.chart.builtScene
        send(false, "sensor.in", 0.01 to "31")
        waitFor { line.chart.builtScene !== before }
        assertSame(line, hosts(view).single())
        assertEquals(z, line.zoom)
        // The dialog's views go with it, so what's left to forget is what outlives them: the same view, closed and opened.
        val parent = view.parent as ViewGroup
        parent.removeView(view)
        idle()
        assertNull("no box stays behind", ChartTips.showing)
        val next = open()
        assertTrue(all(next).none { it is ChartZoomSlider })
        assertEquals(ChartZoom.WHOLE, hosts(next).single().zoom)
        assertEquals("nor does the next one touch the last", z, line.zoom)
    }

    /** Two line charts: 2,500 W with 10 to 40 in the middle of the graph, and 20 to 44 °C. */
    private fun twoLines(): HistoryGraphCardView {
        store.putLocal(EntityState("sensor.power", "2500", mapOf("friendly_name" to "Power", "unit_of_measurement" to "W")))
        store.putLocal(EntityState("sensor.in", "44", mapOf("friendly_name" to "Inside", "unit_of_measurement" to "°C")))
        val card = HistoryGraphCardView(ctx, LovelaceParser.parseCard(JSONObject().put("type", "history-graph").put("hours_to_show", 4).put("entities", JSONArray(listOf("sensor.power", "sensor.in")))))
        show(card)
        send(true, mapOf("sensor.power" to (0..48).map { (4 - it / 12.0) to (if (it in 16..32) 10 + it % 2 * 30 else 2500).toString() }, "sensor.in" to (0..24).map { (4 - it / 6.0) to (20 + it).toString() }))
        waitFor { hosts(card).size == 2 && hosts(card).all { it.chart.builtScene?.plot != null } }
        return card
    }

    /** ECharts leaves 8 px beside a label where `_yWidth` counts 5: the chart with the widest ones is that much further in. */
    private val labelGap = 3.01f

    private fun lefts(card: View) = hosts(card).map { it.chart.builtScene!!.plot!!.left }
    private fun values(c: ZoomableChart) = c.chart.builtScene!!.texts.map { it.text }.filter { it.first().isDigit() && ":" !in it }

    @Test fun aZoomDoesntMoveThePlots() {
        val card = twoLines()
        val power = hosts(card).single { "2,500" in values(it) || "3,000" in values(it) }
        val other = hosts(card).single { it !== power }
        val before = lefts(card)
        assertTrue("2,500 needs more than the least width: $before", before.min() > 30f)
        assertTrue("and they line up: $before", before.max() - before.min() < labelGap)
        val at = other.chart.builtScene!!.plot!!.left
        power.show(40.0, 60.0)
        idle()
        assertTrue("${values(power)}", values(power).all { it.toDouble() <= 50 })
        assertEquals("the other one hasn't moved", at, other.chart.builtScene!!.plot!!.left, 0f)
        assertTrue("nor has this one: ${lefts(card)}", lefts(card).max() - lefts(card).min() < labelGap)
        power.show(0.0, 100.0)
        idle()
        assertEquals(before, lefts(card))
    }

    @Test fun moreDecimalsMeasureTheAxisAgainAndTheChartsStillLineUp() {
        val card = twoLines()
        val (wide, inside) = hosts(card).sortedBy { "44" in values(it) || "45" in values(it) }.let { it[0] to it[1] }
        val before = lefts(card)
        // A part of a step or two, whose labels have decimals.
        for (z in listOf(wide, inside)) {
            z.show(50.0, 51.0)
            idle()
            assertTrue("${lefts(card)}", lefts(card).max() - lefts(card).min() < labelGap)
        }
        assertTrue("${values(inside)}", values(inside).any { "." in it })
        for (z in listOf(wide, inside)) z.show(0.0, 100.0)
        idle()
        assertEquals("as at first", before, lefts(card))
    }

    /** How often [line] is drawn anew ([ZoomableChart.draw]) after [what], over a fifth of a second. */
    private fun drawnAnew(line: ZoomableChart, what: () -> Unit): Int {
        fun drawn(): Any = org.robolectric.util.ReflectionHelpers.getField(line, "scene")
        var last = drawn()
        var n = 0
        what()
        repeat(12) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            Thread.sleep(2)
            if (drawn() !== last) { n++; last = drawn() }
        }
        return n
    }

    /** Going through a week's values takes a second on an S1: a zoom, which changes none of them, never does. */
    @Test fun aZoomNeverGoesThroughTheHistoryAgain() {
        val card = both(JSONObject().put("grid_options", JSONObject().put("rows", 8)), height = 500)
        val line = hosts(card)[1]
        assertEquals("a pinch on its way", 0, drawnAnew(line) { pinch(line.chart) })
        assertTrue(line.zoom.isZoomed)
        assertEquals("the fingers go", 0, drawnAnew(line) { touch(line.chart, secondUp, 140f to 30f, 320f to 30f); touch(line.chart, MotionEvent.ACTION_UP, 140f to 30f) })
        assertTrue("and no layout is waited for", !card.isLayoutRequested && !scroll.isLayoutRequested)
    }

    /** Decimals make the value axis wider: the chart is drawn again for that, from the lines it has. More Info's too, from its first drawing on. */
    @Test fun aWiderAxisIsDrawnFromTheLinesThereAre() {
        store.putLocal(EntityState("sensor.in", "44", mapOf("friendly_name" to "Inside", "unit_of_measurement" to "°C")))
        fun content(v: View) = requireNotNull(org.robolectric.util.ReflectionHelpers.getField<Any?>(v, "content"))
        for (view in listOf({ graph("sensor.in") }, {
            show(MoreInfoHistoryView(ctx, "sensor.in", {})).also { v ->
                send(true, mapOf("sensor.in" to (0..24).map { (4 - it / 6.0) to (20 + it).toString() }))
                waitFor { hosts(v).singleOrNull()?.chart?.builtScene?.plot != null }
            }
        })) {
            val v: View = view()
            val line = hosts(v).single()
            val lines = content(v)
            assertEquals("only drawn, at once", 1, drawnAnew(line) { line.show(50.0, 51.0) })
            assertTrue("${values(line)}", values(line).any { "." in it })
            assertSame(lines, content(v))
        }
    }

    @Test fun aLineChartInAFixedSlotGivesTheSliderItsRoomToo() {
        val card = both(JSONObject().put("grid_options", JSONObject().put("rows", 8)), height = 500)
        val line = hosts(card)[1]
        val (tall, plot) = line.height to line.chart.builtScene!!.plot!!.bottom
        line.show(40.0, 60.0)
        idle()
        assertEquals(500 to tall, card.height to line.height)
        assertEquals(36f, plot - line.chart.builtScene!!.plot!!.bottom, 0.01f)
    }

    @Test fun aStepDrawsTheChartOnceAndDoesntLayThePageOut() {
        var drawn = 0
        val line = show(ZoomableChart(ctx).apply { draw(233f) { _, _, _ -> drawn++; dev.glassworks.engine.vitro.cards.ChartScene() } })
        fun step(from: Double, to: Double): Int { drawn = 0; line.show(from, to); idle(); return drawn }
        assertEquals("the first", 1, step(40.0, 60.0))
        assertEquals("the next", 1, step(41.0, 61.0))
        line.show(42.0, 62.0)
        val s = all(line).filterIsInstance<ChartZoomSlider>().single()
        assertTrue("only the slider's own parts move", !s.isLayoutRequested && !line.isLayoutRequested && !scroll.isLayoutRequested)
        idle()
        assertEquals("all of it again", 1, step(0.0, 100.0))
    }

    @Test fun talkBackHearsAPictureNotAButton() {
        for (host in hosts(both())) {
            val info = host.chart.createAccessibilityNodeInfo()
            assertEquals("android.widget.ImageView", info.className)
            assertTrue("that can be tapped", info.isClickable)
        }
    }

    /** Whether the page has been told to leave the touch alone, and how often it was. */
    private class Page(context: android.content.Context) : FrameLayout(context) {
        val asked = ArrayList<Boolean>()
        override fun requestDisallowInterceptTouchEvent(disallow: Boolean) { asked += disallow; super.requestDisallowInterceptTouchEvent(disallow) }
    }

    private fun paged(v: String, zoomed: Boolean): Pair<Page, ZoomableChart> {
        version = v
        val card = both()
        (card.parent as ViewGroup).removeView(card)
        val page = Page(activity).also { it.addView(card) }
        show(page)
        val line = hosts(card)[1]
        if (zoomed) line.show(40.0, 60.0)
        idle()
        page.asked.clear()
        return page to line
    }

    @Test fun aTouchGivesBackOnlyWhatItTook() {
        // Up or down on a zoomed chart of 2026.10, which holds a touch until its way is known.
        paged("2026.10.3", zoomed = true).let { (page, line) ->
            touch(line.chart, MotionEvent.ACTION_DOWN, 240f to 90f, after = 1_000)
            for (i in 1..4) touch(line.chart, MotionEvent.ACTION_MOVE, 240f to 90f + 15 * i)
            assertEquals(listOf(true, false), page.asked)
        }
        // It took nothing on one that isn't zoomed: what another finger holds stays held.
        paged("2026.10.3", zoomed = false).let { (page, line) ->
            touch(line.chart, MotionEvent.ACTION_DOWN, 240f to 90f, after = 1_000)
            line.requestDisallowInterceptTouchEvent(true)
            for (i in 1..4) touch(line.chart, MotionEvent.ACTION_MOVE, (240f - 15 * i) to 90f)
            assertEquals(listOf(true), page.asked)
        }
    }

    @Test fun aTouchTakenAwayLeavesTheChartReadyForTheNext() {
        val ways = listOf<Pair<String, (View) -> Unit>>(
            "a finger down" to { },
            "a pinch" to { v -> touch(v, secondDown, 200f to 90f, 260f to 90f); touch(v, MotionEvent.ACTION_MOVE, 180f to 90f, 280f to 90f) },
            "a finger along it" to { v -> for (i in 1..4) touch(v, MotionEvent.ACTION_MOVE, (200f - 20 * i) to 90f) },
            "a finger down the page" to { v -> for (i in 1..4) touch(v, MotionEvent.ACTION_MOVE, 200f to 90f + 3 * i) },
        )
        for (v in listOf("2026.10.3", "2026.12.1")) for ((what, way) in ways) {
            version = v
            val line = hosts(both())[1]
            line.show(40.0, 60.0)
            idle()
            touch(line.chart, MotionEvent.ACTION_DOWN, 200f to 90f, after = 1_000)
            way(line.chart)
            touch(line.chart, MotionEvent.ACTION_CANCEL, 200f to 90f)
            idle()
            assertNull("$v, $what: no box", ChartTips.showing)
            val z = line.zoom
            tap(line.chart, 240f, after = 100)
            assertEquals("$v, $what: the next tap isn't its second", z, line.zoom)
            assertNotNull("$v, $what", ChartTips.showing)
            pinch(line.chart)
            touch(line.chart, secondUp, 140f to 30f, 320f to 30f)
            touch(line.chart, MotionEvent.ACTION_UP, 140f to 30f)
            idle()
            assertNotEquals("$v, $what: a pinch works", z, line.zoom)
        }
    }

    @Test fun aThirdFingerEndsThePinch() {
        val line = hosts(both())[1]
        pinch(line.chart)
        val z = line.zoom
        touch(line.chart, MotionEvent.ACTION_POINTER_DOWN or (2 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 140f to 30f, 320f to 30f, 400f to 90f)
        for (i in 1..4) touch(line.chart, MotionEvent.ACTION_MOVE, (140f - 10 * i) to 30f, (320f + 10 * i) to 30f, 400f to 90f + 10 * i)
        touch(line.chart, MotionEvent.ACTION_CANCEL, 100f to 30f, 360f to 30f, 400f to 130f)
        idle()
        assertEquals(z, line.zoom)
        assertEquals(0, scroll.scrollY)
        assertNull(ChartTips.showing)
    }

    @Test fun aViewThatComesBackShowsAllOfItsChartsBefore202611() {
        for ((v, kept) in listOf("2026.10.3" to false, "2026.11.0" to true, "2026.12.1" to true)) {
            version = v
            val card = both()
            for (h in hosts(card)) h.show(40.0, 60.0)
            idle()
            scroll.visibility = View.GONE
            idle()
            scroll.visibility = View.VISIBLE
            idle()
            for (h in hosts(card)) assertEquals(v, if (kept) ChartZoom(40.0, 60.0) else ChartZoom.WHOLE, h.zoom)
            assertEquals("$v: nothing of it is left over them", kept, all(card).any { it.isShown && (it is ChartZoomSlider || it.contentDescription == HaText.ui("ui.components.history_charts.zoom_reset")) })
        }
    }

    /** The lines' own layer takes no room: laid out again after a pinch, the card has its legend, slider and button as before it. */
    @Test fun aPinchLeavesTheLegendTheSliderAndTheButtonWhereTheyAre() {
        for (height in listOf(ViewGroup.LayoutParams.WRAP_CONTENT, 500)) {
            val card = if (height > 0) both(JSONObject().put("grid_options", JSONObject().put("rows", 8)), height = height) else twoLines()
            val line = hosts(card).last()
            val legend = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.ChartLegendView>().last()
            fun again() { card.requestLayout(); all(card).forEach { it.forceLayout() }; idle() }
            fun bounds(v: View) = android.graphics.Rect(0, 0, v.width, v.height).also { card.offsetDescendantRectToMyCoords(v, it) }
            val before = Triple(card.height, line.height, bounds(legend))
            pinch(line.chart)
            again()
            assertEquals("fingers down, $height", before, Triple(card.height, line.height, bounds(legend)))
            touch(line.chart, secondUp, 140f to 30f, 320f to 30f)
            touch(line.chart, MotionEvent.ACTION_UP, 140f to 30f)
            idle()
            again()
            assertEquals("the fingers gone, $height", before, Triple(card.height, line.height, bounds(legend)))
            assertTrue(line.zoom.isZoomed)
            val (bar, button) = slider(line)!! to reset(line)!!
            for (v in listOf(bar, button)) assertTrue("in the card, $height: ${bounds(v)}", bounds(v).let { it.height() > 0 && it.bottom <= before.third.top + 1 })
            button.performClick()
            idle()
            assertTrue("the button still works", !line.zoom.isZoomed)
        }
    }

    /** Zooming out, no line is ever cut off at the axis: they're drawn anew as the first value would leave it, and no more often. */
    @Test fun aLineThatWouldLeaveTheAxisIsDrawnAnewAtOnce() {
        val line = hosts(twoLines()).last()
        line.show(45.0, 55.0)
        idle()
        val v = line.chart
        touch(v, MotionEvent.ACTION_DOWN, 100f to 90f, after = 1_000)
        touch(v, secondDown, 100f to 90f, 400f to 90f)
        val said = ArrayList<String>()
        for (i in 1..30) {
            touch(v, MotionEvent.ACTION_MOVE, (100f + 4 * i) to 90f, (400f - 4 * i) to 90f)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            val layer = (0 until line.childCount).map { line.getChildAt(it) }.filterIsInstance<dev.glassworks.engine.vitro.cards.ChartStretch>().single()
            if (!layer.shows) continue
            // 20 to 44 over the four hours, a value every ten minutes.
            val (low, high) = listOf(line.zoom.start, line.zoom.end).map { 20 + Math.floor(it / 100 * 24) }
            val axis = layer.axis!!.first
            if (low < axis.min || high > axis.max) said += "step $i: $low to $high on ${axis.min} to ${axis.max}"
        }
        assertEquals(emptyList<String>(), said)
        val drawn = (0 until line.childCount).map { line.getChildAt(it) }.filterIsInstance<dev.glassworks.engine.vitro.cards.ChartStretch>().single().drawings
        assertTrue("drawn $drawn times in 30 steps", drawn in 3..12)
    }

    /** The trial of #4221: pictures of a pinch, of a rest in it and of its end, to look at. */
    @Test fun picturesOfAPinch() {
        val dir = java.io.File("build/stretch").apply { mkdirs() }
        val said = StringBuilder()
        for (out in listOf(false, true)) {
            val card = twoLines()
            val line = hosts(card)[1]
            if (out) { line.show(40.0, 60.0); idle() }
            fun frame() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            fun picture(name: String) = android.graphics.Bitmap.createBitmap(card.width, card.height, android.graphics.Bitmap.Config.ARGB_8888).also {
                it.eraseColor(-1)
                card.draw(android.graphics.Canvas(it))
                java.io.File(dir, "$name-${if (out) "out" else "in"}.png").outputStream().use { f -> it.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, f) }
            }
            val v = line.chart
            val (a, b) = if (out) 100f to 400f else 230f to 270f
            touch(v, MotionEvent.ACTION_DOWN, a to 90f, after = 1_000)
            touch(v, secondDown, a to 90f, b to 90f)
            val step = if (out) -8 else 5
            for (i in 1..14) {
                touch(v, MotionEvent.ACTION_MOVE, (a - step * i) to 90f, (b + step * i) to 90f)
                frame()
                val layer = (0 until line.childCount).map { line.getChildAt(it) }.filterIsInstance<dev.glassworks.engine.vitro.cards.ChartStretch>().singleOrNull()
                said.append("out=$out step $i ${line.zoom} shows=${layer?.shows} k=${(layer?.getChildAt(0))?.scaleX} x=${layer?.getChildAt(0)?.translationX} clipped=${v.builtScene!!.strokes.count { it.clip != null }}\n")
                if (i == 8 || i == 14) picture("step$i")
            }
            val before = times(v)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150))
            assertEquals("a rest changes no times", before, times(v))
            picture("rest")
            touch(v, secondUp, a to 90f, b to 90f)
            touch(v, MotionEvent.ACTION_UP, a to 90f)
            idle()
            picture("end")
            said.append("end clipped=${v.builtScene!!.strokes.count { it.clip != null }}\n")
        }
        java.io.File(dir, "said.txt").writeText(said.toString())
    }
}
