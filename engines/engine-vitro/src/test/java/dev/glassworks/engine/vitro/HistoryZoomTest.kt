/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.ChartZoom
import dev.glassworks.engine.vitro.cards.ChartZoomSlider
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.panels.ChartZoomBar
import dev.glassworks.engine.vitro.panels.HistoryPanelView
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.HistoryZoom
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule

/** The History panel's zoom (#3783) as each release has it: what floats over the charts, and what it and a finger do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryZoomTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val nowMs = 1_765_382_400_000L // 2025-12-10T16:00:00Z
    private val sensors = listOf("temperature" to "°C", "humidity" to "%", "power" to "W")

    private inner class Panel(version: String, private val width: Int = 1000, private val height: Int = 800, wide: Boolean = false) {
        private val store = EntityStore()
        private var stream: ((JSONObject, Boolean) -> Unit)? = null
        private var stats: ((Boolean, Any?, JSONObject?) -> Unit)? = null
        private var time = SystemClock.uptimeMillis()
        private var down = 0L
        val view: HistoryPanelView

        init {
            for ((kind, unit) in sensors) store.putLocal(EntityState("sensor.$kind", "20", mapOf("friendly_name" to kind, "unit_of_measurement" to unit, "device_class" to kind)))
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val session = testSession(store = store, now = { nowMs }, haConfig = { JSONObject().put("version", version) },
                subscribeWsFresh = { _, onEvent, _ -> stream = onEvent; { } },
                callWs = { msg, done -> if (msg.optString("type") == "recorder/statistics_during_period") stats = done else done(false, null, null) })
            val ids = sensors.joinToString("%2C") { "sensor.${it.first}" }
            view = HistoryPanelView(testContext(activity, store, session = session, viewIndex = -1),
                HistoryQuery.of("/history?entity_id=$ids&start_date=2025-12-10T13%3A00%3A00.000Z&end_date=2025-12-10T16%3A00%3A00.000Z", nowMs),
                { }, { }, { }, wide, { null }, { it.run() })
            activity.setContentView(FrameLayout(activity).also { it.addView(view, ViewGroup.LayoutParams(width, height)) })
            settle()
            answer(20.0)
        }

        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
            shadowOf(Looper.getMainLooper()).idle()
        }

        /** HA's whole answer: a value every ten minutes, from [first] up. */
        fun answer(first: Double) {
            val states = JSONObject()
            for ((kind, _) in sensors) states.put("sensor.$kind", JSONArray((0..18).map {
                JSONObject().put("s", (first + it).toString()).put("lu", (nowMs - 10_800_000L + it * 600_000L) / 1000.0)
            }))
            stream!!(JSONObject().put("states", states), true)
            stats?.invoke(true, JSONObject(), null)
            stats = null
            settle()
        }

        val zoomer get() = all(view).filterIsInstance<HistoryZoom>().single()
        val charts get() = all(view).filterIsInstance<ChartView>().toList()
        val bar get() = all(view).filterIsInstance<ChartZoomBar>().singleOrNull()?.takeIf { it.isShown && !it.keysOnly }
        val slider get() = all(view).filterIsInstance<ChartZoomSlider>().single()
        val button get() = all(view).filterIsInstance<HaButton>().singleOrNull { it.contentDescription == HaText.ui("ui.components.history_charts.zoom_reset") && it.isShown }
        val scroll get() = zoomer.getChildAt(0) as ScrollView
        fun bottomRoom() = scroll.getChildAt(0).paddingBottom

        /** The first and last time label of the chart at [i]. */
        fun times(i: Int) = charts[i].builtScene!!.texts.map { it.text }.filter { ":" in it }

        /** The first chart's value labels. */
        fun values() = charts[0].builtScene!!.texts.mapNotNull { it.text.toDoubleOrNull() }

        /** Whether the first chart, all of it showing, goes up to the last value of an [answer] from [first] up. */
        fun reaches(first: Double) = values().max() in first + 15..first + 25

        /** A touch at each of [at], px on [target], through the whole panel. */
        fun send(target: View, action: Int, vararg at: Pair<Float, Float>, after: Long = 16, ids: List<Int> = at.indices.toList()) {
            time += after
            if (action == MotionEvent.ACTION_DOWN) down = time
            val spot = IntArray(2).also(target::getLocationInWindow)
            val root = IntArray(2).also(view::getLocationInWindow)
            val props = Array(at.size) { i -> MotionEvent.PointerProperties().apply { id = ids[i]; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(at.size) { i -> MotionEvent.PointerCoords().apply { x = at[i].first + spot[0] - root[0]; y = at[i].second + spot[1] - root[1]; pressure = 1f; size = 1f } }
            val ev = MotionEvent.obtain(down, time, action, at.size, props, coords, 0, 0, 1f, 1f, 0, 0, 0x1002, 0)
            view.dispatchTouchEvent(ev)
            ev.recycle()
        }

        /** Two fingers on the first chart, twice as far apart at the end; still down. */
        fun pinch() {
            val c = charts[0]
            val mid = c.width / 2f
            send(c, MotionEvent.ACTION_DOWN, mid - 50 to 100f, after = 1000)
            send(c, SECOND_DOWN, mid - 50 to 100f, mid + 50 to 100f)
            for (i in 1..5) send(c, MotionEvent.ACTION_MOVE, mid - 50 - 10 * i to 100f, mid + 50 + 10 * i to 100f)
        }

        fun lift() {
            val c = charts[0]
            val mid = c.width / 2f
            send(c, SECOND_UP, mid - 100 to 100f, mid + 100 to 100f)
            send(c, MotionEvent.ACTION_UP, mid - 100 to 100f)
        }
    }

    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    @Test fun eachReleaseShowsItsOwnControl() {
        val old = Panel("2026.10.3")
        assertEquals(null, old.bar)
        assertEquals(null, old.button)
        old.pinch()
        old.lift()
        old.settle()
        val button = old.button!!
        assertEquals(48, button.height)
        assertEquals("24 px from the corner", 24 to 24, (old.zoomer.width - button.right) to (old.zoomer.height - button.bottom))
        button.performClick()
        old.settle()
        assertEquals(ChartZoom.WHOLE, old.zoomer.zoom)
        assertEquals(null, old.button)

        val always = Panel("2026.11.0")
        assertTrue("there before any zoom", always.bar != null)
        assertEquals(null, always.button)

        val hides = Panel("2026.12.1")
        assertEquals(null, hides.bar)
        assertEquals(16, hides.bottomRoom())
        hides.pinch()
        hides.lift()
        hides.settle()
        assertTrue(hides.bar != null)
    }

    @Test fun theBarFloatsAsHasDoes() {
        val narrow = Panel("2026.11.0")
        val b = narrow.bar!!
        assertEquals("600 at most, in the middle", 200 to 800, b.left to b.right)
        assertEquals(56, b.height)
        assertEquals(8, narrow.zoomer.height - b.bottom)
        assertEquals("the last chart scrolls out from under it", 56 + 8 + 16, narrow.bottomRoom())
        val small = Panel("2026.11.0", width = 400)
        assertEquals(8 to 392, small.bar!!.let { it.left to it.right })
        val wide = Panel("2026.11.0", wide = true)
        assertEquals(40, wide.zoomer.height - wide.bar!!.bottom)
        assertEquals(56 + 40 + 16, wide.bottomRoom())
    }

    /** The audio tab, 200 x 56 px in the middle of the bottom edge (#3996). */
    @Test fun theControlsMoveUpFromUnderTheAudioTab() {
        fun tab(p: Panel, center: Int = p.view.width / 2) {
            val at = IntArray(2).also(p.view::getLocationInWindow)
            p.view.applyBottomCover(android.graphics.Rect(at[0] + center - 100, at[1] + p.view.height - 56, at[0] + center + 100, at[1] + p.view.height))
            p.settle()
        }
        fun over(p: Panel, v: View) = p.zoomer.height - v.bottom - v.translationY.toInt()
        val narrow = Panel("2026.11.0", width = 400)
        val room = narrow.bottomRoom()
        val end = narrow.scroll.getChildAt(0).height
        tab(narrow)
        assertEquals("right over the tab", 56, over(narrow, narrow.bar!!))
        assertEquals("the last chart scrolls clear of both", 56, narrow.scroll.paddingBottom)
        assertEquals("the charts keep their size", room to end, narrow.bottomRoom() to narrow.scroll.getChildAt(0).height)
        narrow.view.applyBottomCover(null)
        narrow.settle()
        assertEquals(8 to 0, over(narrow, narrow.bar!!) to narrow.scroll.paddingBottom)

        val wide = Panel("2026.11.0", wide = true)
        tab(wide)
        assertEquals("40 px up, and still under it", 56, over(wide, wide.bar!!))

        val old = Panel("2026.10.3")
        old.pinch()
        old.lift()
        old.settle()
        tab(old)
        assertEquals("a button in the corner stays", 24, over(old, old.button!!))
        tab(old, center = old.view.width - 100)
        assertEquals("the tab stands aside of a timer, over it", 56, over(old, old.button!!))
    }

    @Test fun aPinchZoomsEveryChartAndResetShowsAllAgain() {
        for (version in listOf("2026.10.0", "2026.11.0", "2026.12.0")) {
            val p = Panel(version)
            assertEquals(3, p.charts.size)
            val before = (0..2).map(p::times)
            p.pinch()
            p.lift()
            p.settle()
            assertTrue(p.zoomer.zoom.isZoomed)
            for (i in 0..2) assertTrue("$version, chart $i: ${p.times(i)}", p.times(i).isNotEmpty() && p.times(i) != before[i])
            assertEquals("their plots start together", 1, p.charts.map { it.builtScene!!.plot!!.left }.toSet().size)
            (p.button ?: all(p.bar!!).single { it.contentDescription == HaText.ui("ui.components.history_charts.zoom_reset") }).performClick()
            p.settle()
            assertEquals(version, before, (0..2).map(p::times))
        }
    }

    @Test fun newDataWaitsForTheFinger() {
        val p = Panel("2026.12.0")
        val whole = (0..2).map(p::times)
        p.pinch()
        val held = p.charts[0]
        val zoom = p.zoomer.zoom
        p.answer(30.0)
        assertSame("the chart under the finger stays", held, p.charts[0])
        p.lift()
        p.settle()
        assertNotSame(held, p.charts[0])
        assertEquals("and the new one is zoomed as it was", zoom, p.zoomer.zoom)
        assertTrue("the new values: ${p.values()}", p.values().isNotEmpty() && p.values().all { it >= 30 })
        // The touch is over for good: what comes later is drawn at once.
        p.answer(60.0)
        assertTrue("and the next ones: ${p.values()}", p.values().all { it >= 60 })
        all(p.bar!!).single { it.contentDescription == HaText.ui("ui.components.history_charts.zoom_reset") }.performClick()
        p.settle()
        assertEquals("every chart shows all of it again, on screen or not", whole, (0..2).map(p::times))
    }

    @Test fun dataThatComesDuringAScrollFromAChartIsDrawnAfterIt() {
        val p = Panel("2026.12.0")
        val c = p.charts[0]
        p.send(c, MotionEvent.ACTION_DOWN, 400f to 300f, after = 1000)
        p.answer(30.0)
        assertSame("a finger rests on it", c, p.charts[0])
        for (i in 1..5) p.send(p.zoomer, MotionEvent.ACTION_MOVE, 400f to 300f - 30 * i)
        p.send(p.zoomer, MotionEvent.ACTION_UP, 400f to 150f)
        p.settle()
        assertTrue("${p.values()}", p.reaches(30.0))
        p.answer(60.0)
        assertTrue("and the next ones: ${p.values()}", p.reaches(60.0))
    }

    /** Home Assistant's page draws new data during a scroll too. Here that's new charts, under a page that stays put. */
    @Test fun newDataDuringAScrollMovesNothing() {
        val p = Panel("2026.12.0")
        val c = p.charts[0]
        p.send(c, MotionEvent.ACTION_DOWN, 400f to 300f, after = 1000)
        for (i in 1..5) p.send(p.zoomer, MotionEvent.ACTION_MOVE, 400f to 400f - 30 * i)
        val at = p.scroll.scrollY
        val tall = p.scroll.getChildAt(0).height
        assertTrue("$at", at > 50)
        p.answer(30.0)
        assertNotSame("drawn while the finger scrolls", c, p.charts[0])
        assertEquals("the page is where it was", at, p.scroll.scrollY)
        assertEquals("and as tall", tall, p.scroll.getChildAt(0).height)
        p.send(p.zoomer, MotionEvent.ACTION_MOVE, 400f to 200f)
        assertEquals("the finger still scrolls it", at + 50, p.scroll.scrollY)
        p.send(p.zoomer, MotionEvent.ACTION_UP, 400f to 200f)
    }

    /** `ha-chart-zoom-slider`'s `_handleTrackPointerDown`: "The press ends here". */
    @Test fun theSecondTapOnTheSliderHoldsNothing() {
        val p = Panel("2026.12.0")
        p.pinch()
        p.lift()
        p.settle()
        val s = p.slider
        val x = s.width / 2f
        p.send(s, MotionEvent.ACTION_DOWN, x to 12f, after = 1000)
        p.send(s, MotionEvent.ACTION_UP, x to 12f)
        p.send(s, MotionEvent.ACTION_DOWN, x to 12f, after = 100)
        p.settle()
        assertEquals(ChartZoom.WHOLE, p.zoomer.zoom)
        assertEquals("its bar goes at once", null, p.bar)
        p.answer(30.0)
        assertTrue("${p.values()}", p.reaches(30.0))
        p.send(p.view, MotionEvent.ACTION_MOVE, 700f to 700f)
        p.send(p.view, MotionEvent.ACTION_UP, 700f to 700f)
        p.settle()
        assertEquals("the rest of the press does nothing", ChartZoom.WHOLE, p.zoomer.zoom)
        assertEquals(null, p.bar)
    }

    @Test fun aFingerOnTheSliderWhenTheRangeChangesHoldsNothingBack() {
        for (lifted in listOf(true, false)) {
            val p = Panel("2026.12.0")
            p.pinch()
            p.lift()
            p.settle()
            val s = p.slider
            p.send(s, MotionEvent.ACTION_DOWN, s.width / 2f to 12f, after = 1000)
            all(p.view).first { it.contentDescription == HaText.ui("ui.common.next") }.performClick()
            p.settle()
            assertTrue("it loads", p.charts.isEmpty())
            if (lifted) p.send(p.view, MotionEvent.ACTION_UP, 500f to 700f)
            p.answer(20.0)
            assertEquals("lifted $lifted: the new range is there", 3, p.charts.size)
            p.answer(60.0)
            assertTrue("${p.values()}", p.reaches(60.0))
            assertEquals("a finger left on it moves nothing", ChartZoom.WHOLE, p.zoomer.zoom)
        }
    }

    /** A sensor that reports every second makes new charts between the taps. */
    @Test fun twoTapsAreTwoTapsWithNewDataBetweenThem() {
        val p = Panel("2026.12.0")
        fun tap(i: Int, after: Long) {
            p.send(p.charts[i], MotionEvent.ACTION_DOWN, 500f to 100f, after = after)
            p.send(p.charts[i], MotionEvent.ACTION_UP, 500f to 100f, after = 40)
        }
        val old = p.charts[0]
        tap(0, after = 1000)
        p.answer(30.0)
        assertNotSame(old, p.charts[0])
        tap(0, after = 100)
        p.settle()
        assertTrue("${p.zoomer.zoom}", p.zoomer.zoom.isZoomed)
        tap(0, after = 1000)
        p.answer(31.0)
        tap(0, after = 100)
        p.settle()
        assertEquals("and all of it again", ChartZoom.WHOLE, p.zoomer.zoom)
        // One tap on each of two charts isn't two on one, nor are two far apart.
        tap(0, after = 1000)
        p.answer(32.0)
        tap(1, after = 100)
        tap(1, after = 400)
        p.settle()
        assertEquals(ChartZoom.WHOLE, p.zoomer.zoom)
        // Another range starts anew.
        tap(0, after = 1000)
        all(p.view).first { it.contentDescription == HaText.ui("ui.common.next") }.performClick()
        p.settle()
        p.answer(20.0)
        tap(0, after = 100)
        p.settle()
        assertEquals(ChartZoom.WHOLE, p.zoomer.zoom)
    }

    @Test fun aSliderTakenOffTheScreenIsLetGo() {
        val p = Panel("2026.11.0")
        val s = p.slider
        p.send(s, MotionEvent.ACTION_DOWN, s.width / 2f to 12f, after = 1000)
        assertTrue(s.pressed)
        (p.view.parent as ViewGroup).removeView(p.view)
        assertFalse(s.pressed)
    }

    @Test fun aSecondChartsFingerDoesntEndTheFirstOnes() {
        val p = Panel("2026.11.0")
        val (a, b) = p.charts[0] to p.charts[1]
        fun on(v: View, x: Float, y: Float) = IntArray(2).also(v::getLocationInWindow).let { at -> IntArray(2).also(p.view::getLocationInWindow).let { root -> at[0] - root[0] + x to at[1] - root[1] + y } }
        val one = on(a, 400f, 200f)
        val two = on(b, 400f, 100f)
        assertTrue("both in the window: $two", two.second < 800)
        p.send(p.view, MotionEvent.ACTION_DOWN, one, after = 1000)
        p.send(p.view, SECOND_DOWN, one, two)
        p.answer(30.0)
        p.send(p.view, SECOND_UP, one, two)
        p.settle()
        assertSame("the first finger still has its chart", a, p.charts[0])
        p.send(p.view, MotionEvent.ACTION_UP, one)
        p.settle()
        assertTrue("${p.values()}", p.reaches(30.0))
    }

    @Test fun theSliderFollowsTheFingerItHas() {
        val p = Panel("2026.11.0")
        val s = p.slider
        val end = s.width - 12f
        p.send(s, MotionEvent.ACTION_DOWN, 12f to 12f, after = 1000)
        p.send(s, SECOND_DOWN, 12f to 12f, end to 12f)
        p.send(s, MotionEvent.ACTION_MOVE, 112f to 12f, end to 12f)
        val moved = p.zoomer.zoom
        assertTrue("$moved", moved.start in 20.0..25.0 && moved.end == 100.0)
        p.send(s, FIRST_UP, 112f to 12f, end to 12f)
        p.send(s, MotionEvent.ACTION_MOVE, end - 60 to 12f, ids = listOf(1))
        assertEquals("the other finger has nothing", moved, p.zoomer.zoom)
        p.send(s, MotionEvent.ACTION_UP, end - 60 to 12f, ids = listOf(1))
        assertEquals(moved, p.zoomer.zoom)
    }

    @Test fun keysAndTalkBackMoveByATenthOfWhatShowsHoweverLittle() {
        val p = Panel("2026.11.0")
        val (range, start, end) = (0..2).map { p.slider.getChildAt(it) }
        fun forward(v: View) { v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null); p.settle() }
        fun key(v: View, code: Int) { v.onKeyDown(code, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code)); v.onKeyUp(code, android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code)); p.settle() }
        p.zoomer.show(0.4, 99.6)
        key(end, android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(100.0, p.zoomer.zoom.end, 0.0)
        key(start, android.view.KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(0.0, p.zoomer.zoom.start, 0.0)
        p.zoomer.show(50.0, 50.5)
        forward(range)
        assertEquals(50.05, p.zoomer.zoom.start, 1e-6)
        assertEquals(50.55, p.zoomer.zoom.end, 1e-6)
        // An end moved in by a tenth and out by a ninth of what's left is back where it was.
        p.zoomer.show(20.0, 60.0)
        key(start, android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(24.0, p.zoomer.zoom.start, 1e-9)
        key(start, android.view.KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(20.0, p.zoomer.zoom.start, 1e-9)
        p.zoomer.show(12.34, 60.0)
        assertEquals("12.3%", start.createAccessibilityNodeInfo().stateDescription.toString())
        assertEquals("12.3% – 60%", range.createAccessibilityNodeInfo().stateDescription.toString())
    }

    @Test fun theSlidersPercentIsTheNumberFormatsOwn() {
        fun said(language: String, format: String = "language"): String {
            HaLocale.set(FrontendLocale(language = language, numberFormat = format), notify = false)
            val p = Panel("2026.11.0")
            p.zoomer.show(12.34, 60.0)
            return p.slider.getChildAt(1).createAccessibilityNodeInfo().stateDescription.toString()
        }
        try {
            assertEquals("%12,3", said("tr"))
            assertEquals("12,3\u00A0%", said("de"))
            assertEquals("Home Assistant's own percent rule has no space there", "12,3\u00A0%", said("es"))
            assertEquals("the numbers' format, not the words' language", "12.3%", said("tr", "comma_decimal"))
            assertEquals("12,3\u00A0%", said("tr", "decimal_comma"))
            assertEquals("12.3%", said("tr", "none"))
        } finally {
            HaLocale.set(FrontendLocale(), notify = false)
        }
    }

    /** `_chartsZoomChanged` lets go of the bar. */
    @Test fun aChartZoomedOutHidesTheBarWhateverHasTheFocus() {
        val p = Panel("2026.12.0")
        p.pinch()
        p.lift()
        p.settle()
        shadowOf(p.view.context.getSystemService(AccessibilityManager::class.java)).apply { setEnabled(true); setTouchExplorationEnabled(true) }
        p.slider.getChildAt(1).performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        val c = p.charts[0]
        p.send(c, MotionEvent.ACTION_DOWN, 100f to 100f, after = 1000)
        p.send(c, SECOND_DOWN, 100f to 100f, 900f to 100f)
        for (i in 1..5) p.send(c, MotionEvent.ACTION_MOVE, (100f + 70 * i) to 100f, (900f - 70 * i) to 100f)
        p.send(c, SECOND_UP, 450f to 100f, 550f to 100f)
        p.send(c, MotionEvent.ACTION_UP, 450f to 100f)
        p.settle()
        assertEquals(ChartZoom.WHOLE, p.zoomer.zoom)
        assertEquals(null, p.bar)
    }

    @Test fun theValueAxesAreMeasuredOnceForAWindow() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val ctx = testContext(activity, EntityStore(), session = testSession(haConfig = { JSONObject().put("version", "2026.12.0") }), viewIndex = -1)
        val column = android.widget.LinearLayout(activity)
        val zoom = HistoryZoom(ctx, ScrollView(activity).apply { addView(column) }, wide = false)
        activity.setContentView(zoom)
        var measured = 0
        zoom.begin { measured++; 25f }
        val charts = List(4) { ChartView(activity, 1f).also(column::addView) }
        for ((i, c) in charts.withIndex()) zoom.add(c, "$i", { error("not tapped") }) { _, _ -> }
        zoom.update()
        assertEquals(1, measured)
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) charts[0].dispatchTouchEvent(MotionEvent.obtain(0, 10, action, 5f, 5f, 0))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("a tap that changed nothing", 1, measured)
        zoom.show(40.0, 60.0)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, measured)
    }

    /** The app doesn't turn its layouts by itself ([dev.glassworks.engine.vitro.ui.pageRtl]). */
    @Test fun onARightToLeftPageTheButtonIsOnTheRightAndTheTimeStillRunsRight() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try {
            val p = Panel("2026.11.0")
            val reset = all(p.bar!!).single { it.contentDescription == HaText.ui("ui.components.history_charts.zoom_reset") }
            assertTrue("${reset.left} after ${p.slider.right}", reset.left >= p.slider.right + 8)
            p.zoomer.show(10.0, 30.0)
            p.settle()
            val (start, end) = p.slider.getChildAt(1) to p.slider.getChildAt(2)
            assertTrue(start.left < end.left && end.right < p.slider.width / 2)
        } finally {
            HaLocale.set(FrontendLocale(), notify = false)
        }
    }

    @Test fun anotherRangeShowsAllOfIt() {
        val p = Panel("2026.12.0")
        p.pinch()
        p.lift()
        p.settle()
        all(p.view).first { it.contentDescription == HaText.ui("ui.common.next") }.performClick()
        p.settle()
        assertEquals(ChartZoom.WHOLE, p.zoomer.zoom)
        assertEquals("nothing to zoom while it loads", null, p.bar)
        p.answer(20.0)
        assertEquals(null, p.bar)
        assertEquals(3, p.charts.size)
    }

    @Test fun theSliderMovesAnEndThePartOrCentersIt() {
        val p = Panel("2026.11.0")
        val s = p.slider
        val track = s.width - ChartZoomSlider.RANGE_MIN
        fun drag(from: Float, by: Float) {
            p.send(s, MotionEvent.ACTION_DOWN, from to 12f, after = 1000)
            for (i in 1..4) p.send(s, MotionEvent.ACTION_MOVE, (from + by * i / 4) to 12f)
            p.send(s, MotionEvent.ACTION_UP, (from + by) to 12f)
            p.settle()
        }
        drag(12f, track * .4f)
        assertEquals(40.0, p.zoomer.zoom.start, .5)
        assertEquals(100.0, p.zoomer.zoom.end, .5)
        drag(s.width - 12f, -track * .4f)
        assertEquals(60.0, p.zoomer.zoom.end, .5)
        // The middle of the pill: the whole part, as wide as it was.
        drag(s.width / 2f, track * .1f)
        assertEquals(50.0, p.zoomer.zoom.start, .5)
        assertEquals(70.0, p.zoomer.zoom.end, .5)
        // A press beside it centers the part there, no further than the end.
        p.send(s, MotionEvent.ACTION_DOWN, 1f to 12f, after = 1000)
        assertEquals(0.0, p.zoomer.zoom.start, .5)
        assertEquals(20.0, p.zoomer.zoom.end, .5)
        p.send(s, MotionEvent.ACTION_UP, 1f to 12f)
        // Two quick presses show all of it.
        p.send(s, MotionEvent.ACTION_DOWN, s.width / 2f to 12f, after = 1000)
        p.send(s, MotionEvent.ACTION_UP, s.width / 2f to 12f)
        p.send(s, MotionEvent.ACTION_DOWN, s.width / 2f to 12f, after = 100)
        p.send(s, MotionEvent.ACTION_UP, s.width / 2f to 12f)
        assertEquals(ChartZoom.WHOLE, p.zoomer.zoom)
        assertEquals("the page never moved", 0, p.scroll.scrollY)
    }

    @Test fun theBarStaysUnderAFingerThatShowsAllOfIt() {
        val p = Panel("2026.12.0")
        p.pinch()
        p.lift()
        p.settle()
        val s = p.slider
        val start = s.getChildAt(1)
        val x = (start.left + start.right) / 2f
        val end = s.getChildAt(2).let { (it.left + it.right) / 2f }
        p.send(s, MotionEvent.ACTION_DOWN, end to 12f, after = 1000)
        p.send(s, MotionEvent.ACTION_MOVE, s.width.toFloat() * 2 to 12f)
        p.send(s, MotionEvent.ACTION_UP, s.width.toFloat() * 2 to 12f)
        p.send(s, MotionEvent.ACTION_DOWN, x to 12f, after = 1000)
        p.send(s, MotionEvent.ACTION_MOVE, -s.width.toFloat() to 12f)
        p.settle()
        assertFalse(p.zoomer.zoom.isZoomed)
        assertTrue("held", p.bar != null)
        p.send(s, MotionEvent.ACTION_UP, -s.width.toFloat() to 12f)
        p.settle()
        assertEquals(null, p.bar)
    }

    /** Android's Back swipe starts at the screen's sides, where a narrow page's handles get to. */
    @Test fun theHandlesAreTheFingersNotTheBackSwipes() {
        val p = Panel("2026.12.0", width = 400)
        assertEquals("hidden, it keeps nothing", emptyList<android.graphics.Rect>(), p.slider.systemGestureExclusionRects)
        p.pinch()
        p.lift()
        p.settle()
        val s = p.slider
        val handles = listOf(1, 2).map(s::getChildAt)
        val kept = s.systemGestureExclusionRects.toList() // a copy: Android changes its own list
        assertEquals(2, kept.size)
        for ((h, r) in handles.zip(kept)) assertTrue("$r holds $h", r.left <= h.left - 16 && r.right >= h.right + 16 && r.height() == s.height)
        // Android works them out again at each change, so a drag tells it once, at its end.
        val x = (handles[1].left + handles[1].right) / 2f
        p.send(s, MotionEvent.ACTION_DOWN, x to 12f, after = 1000)
        p.send(s, MotionEvent.ACTION_MOVE, x + 40 to 12f)
        p.settle()
        assertEquals("not yet", kept, s.systemGestureExclusionRects)
        p.send(s, MotionEvent.ACTION_UP, x + 40 to 12f)
        p.settle()
        val then = s.systemGestureExclusionRects
        assertTrue("$then", then[1].left > kept[1].left + 30 && then[1].left <= handles[1].left - 16 && then[1].right >= handles[1].right + 16)
        all(p.bar!!).single { it.contentDescription == HaText.ui("ui.components.history_charts.zoom_reset") }.performClick()
        p.settle()
        assertEquals("hidden again", emptyList<android.graphics.Rect>(), s.systemGestureExclusionRects)
    }

    @Test fun talkBackMovesEachPart() {
        val p = Panel("2026.11.0")
        val names = listOf("range", "start", "end").map { HaText.ui("ui.components.history_charts.zoom_$it") }
        val parts = (0..2).map { p.slider.getChildAt(it) }
        assertEquals(names, parts.map { it.contentDescription })
        parts[1].performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
        p.settle()
        assertEquals("a tenth of what shows", 10.0, p.zoomer.zoom.start, .01)
        parts[2].performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null)
        p.settle()
        assertEquals("in by a tenth", 91.0, p.zoomer.zoom.end, .01)
        assertTrue(p.bar != null)
    }

    /** `.zoom-bar.keyboard-only`: unseen, but where TalkBack and the keyboard start zooming. */
    @Test fun theHiddenBarIsThereForTalkBackAndTheKeyboard() {
        val p = Panel("2026.12.0")
        val start = p.slider.getChildAt(1)
        assertTrue("to be reached", start.isShown && start.isImportantForAccessibility)
        assertEquals(null, p.bar)
        // Where it would be, a finger is the charts'.
        val spot = (p.zoomer.width / 2f) to (p.zoomer.height - 36f)
        p.send(p.zoomer, MotionEvent.ACTION_DOWN, spot, after = 1000)
        for (i in 1..5) p.send(p.zoomer, MotionEvent.ACTION_MOVE, spot.first to spot.second - 40 * i)
        p.send(p.zoomer, MotionEvent.ACTION_UP, spot.first to spot.second - 200)
        assertTrue("the page scrolls: ${p.scroll.scrollY}", p.scroll.scrollY > 100)
        shadowOf(p.view.context.getSystemService(AccessibilityManager::class.java)).apply { setEnabled(true); setTouchExplorationEnabled(true) }
        fun talkBackOn(v: View) = assertTrue(v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
        for ((focus, clear) in listOf<Pair<() -> Unit, () -> Unit>>(
            { talkBackOn(start) } to { start.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS, null); Unit },
            { talkBackOn(start) } to { talkBackOn(p.charts[0]) },
            { start.isFocusableInTouchMode = true; start.requestFocus(); Unit } to { start.clearFocus() },
        )) {
            focus()
            p.settle()
            assertTrue("shown while it has the focus", p.bar != null)
            // New data doesn't wait for a focus to go, as it does for a finger.
            val old = p.charts[0]
            p.answer(30.0)
            assertNotSame(old, p.charts[0])
            clear()
            p.settle()
            assertEquals(null, p.bar)
        }
    }

    private companion object {
        const val SECOND_DOWN = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        const val FIRST_UP = MotionEvent.ACTION_POINTER_UP
        const val SECOND_UP = MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
    }
}
