/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.ChartZoom
import dev.glassworks.engine.vitro.cards.ChartZoomTouch
import dev.glassworks.engine.vitro.cards.SankeyTouch
import dev.glassworks.engine.vitro.cards.SankeyZoom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** A zoomed chart's touches in a real scroller: the page keeps what's its (#3783). Each release as it pans and taps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h600dp-mdpi")
class ChartZoomTouchTest {
    /** A chart 1000 wide and 400 tall, its plot from 100 to 900, at the top of a page of 3000 in a window of 600. */
    private inner class Page(pans: Boolean, var zoom: ChartZoom = ChartZoom.WHOLE) {
        private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        private val chart = View(activity)
        private val scroll = ScrollView(activity)
        var ends = 0
        var taps = 0
        private var now = SystemClock.uptimeMillis()
        private var down = 0L

        init {
            val touch = ChartZoomTouch(chart, { pans }, { 100f to 800f }, { zoom }, { zoom = it }, { ends++ }, onTap = { _, _ -> taps++ })
            chart.setOnTouchListener { _, ev -> touch.onTouch(ev) }
            val page = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            page.addView(chart, LinearLayout.LayoutParams(1000, 400))
            page.addView(View(activity), LinearLayout.LayoutParams(1000, 2600))
            scroll.addView(page)
            activity.setContentView(FrameLayout(activity).apply { addView(scroll, FrameLayout.LayoutParams(1000, 600)) })
            scroll.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
            scroll.layout(0, 0, 1000, 600)
        }

        fun sankey(): SankeyZoom {
            val flow = SankeyZoom()
            val touch = SankeyTouch(chart, 1f, flow, { true }, { error("unexpected double tap") }, { ends++ }) { _, _ -> taps++ }
            chart.setOnTouchListener(touch)
            chart.setOnGenericMotionListener(touch)
            return flow
        }

        fun wheel(meta: Int, delta: Float): Boolean {
            val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
            val coords = MotionEvent.PointerCoords().apply { x = 240f; y = 160f; setAxisValue(MotionEvent.AXIS_VSCROLL, delta) }
            val e = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(props), arrayOf(coords), meta, 0,
                1f, 1f, 0, 0, android.view.InputDevice.SOURCE_MOUSE, 0)
            return chart.dispatchGenericMotionEvent(e).also { e.recycle() }
        }

        val scrolled get() = scroll.scrollY

        fun send(action: Int, vararg at: Pair<Float, Float>, after: Long = 16) {
            now += after
            if (action == MotionEvent.ACTION_DOWN) down = now
            val props = Array(at.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(at.size) { i -> MotionEvent.PointerCoords().apply { x = at[i].first; y = at[i].second; pressure = 1f; size = 1f } }
            val ev = MotionEvent.obtain(down, now, action, at.size, props, coords, 0, 0, 1f, 1f, 0, 0, 0x1002, 0)
            scroll.dispatchTouchEvent(ev)
            ev.recycle()
        }

        fun tap(x: Float, y: Float = 200f, after: Long = 100) {
            send(MotionEvent.ACTION_DOWN, x to y, after = after)
            send(MotionEvent.ACTION_UP, x to y, after = 40)
        }

        /** One finger from [a] to [b] in ten moves, let go unless [up] is false. */
        fun drag(a: Pair<Float, Float>, b: Pair<Float, Float>, up: Boolean = true) {
            send(MotionEvent.ACTION_DOWN, a, after = 1000)
            for (i in 1..10) send(MotionEvent.ACTION_MOVE, (a.first + (b.first - a.first) * i / 10) to (a.second + (b.second - a.second) * i / 10))
            if (up) send(MotionEvent.ACTION_UP, b)
        }

        fun secondFinger(first: Pair<Float, Float>, second: Pair<Float, Float>) = send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), first, second)
        fun secondFingerUp(first: Pair<Float, Float>, second: Pair<Float, Float>) = send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), first, second)
    }

    @Test fun aFlowLeavesOneFingerToThePageUntilZoomedAndKeepsAPinchUntilTheLastLift() {
        val page = Page(false)
        val flow = page.sankey()
        page.send(MotionEvent.ACTION_DOWN, 450f to 200f)
        page.secondFinger(450f to 200f, 550f to 200f)
        page.send(MotionEvent.ACTION_MOVE, 400f to 100f, 600f to 100f)
        assertEquals(1.1f, flow.scale, 0.0001f)
        assertEquals(-50f, flow.x, 0.001f)
        assertEquals(-10f, flow.y, 0.001f)
        page.secondFingerUp(400f to 100f, 600f to 100f)
        page.send(MotionEvent.ACTION_MOVE, 500f to 20f)
        page.send(MotionEvent.ACTION_UP, 500f to 20f)
        assertEquals(1, page.ends)
        page.drag(500f to 350f, 600f to 50f)
        assertEquals(50f, flow.x, 0.001f)
        assertEquals(-310f, flow.y, 0.001f)
        assertEquals(0, page.scrolled)
        assertEquals(0, page.taps)
        flow.reset()
        page.drag(500f to 350f, 500f to 200f, up = false)
        val before = page.scrolled
        assertTrue(before > 0)
        page.secondFinger(500f to 200f, 700f to 200f)
        page.send(MotionEvent.ACTION_MOVE, 500f to 100f, 850f to 100f)
        assertTrue(page.scrolled >= before)
        assertFalse(flow.zoomed)
    }

    @Test fun aFlowLeavesTheWheelToThePageAndClampsModifiedWheelZoomAroundThePointer() {
        val page = Page(false)
        val flow = page.sankey()
        assertFalse(page.wheel(0, 1f))
        assertEquals(0, page.ends)
        val ctrl = android.view.KeyEvent.META_CTRL_ON
        assertTrue(page.wheel(ctrl, 1f))
        assertEquals(1.1f, flow.scale, 0.001f)
        assertTrue(page.wheel(android.view.KeyEvent.META_META_ON, 2f))
        assertEquals(1.32f, flow.scale, 0.001f)
        repeat(8) { page.wheel(ctrl, 4f) }
        assertEquals(4f, flow.scale, 0f)
        assertEquals(-720f, flow.x, 0.01f)
        assertEquals(-480f, flow.y, 0.01f)
        val changes = page.ends
        page.wheel(ctrl, 1f)
        assertFalse(page.wheel(0, -1f))
        assertEquals(changes, page.ends)
        flow.pan(15f, 20f)
        repeat(8) { page.wheel(ctrl, -4f) }
        assertEquals(1f, flow.scale, 0f)
        assertEquals(0f, flow.x, 0f)
        assertEquals(0f, flow.y, 0f)
    }

    private val part = ChartZoom(40.0, 60.0)

    /** Before 2026.11 a finger pans; from then on it doesn't. */
    private val releases = listOf(true, false)

    /** Android's long press as the emulator and newer versions have it; Robolectric's is 500 ms. */
    @Implements(ViewConfiguration::class)
    class ShortPress {
        companion object {
            var time = 400
            @JvmStatic @Implementation fun getLongPressTimeout(): Int = time
        }
    }

    /** GeckoView clicks for a finger down less than half a second. By Android's own long press a slow tap said nothing. */
    @Config(shadows = [ShortPress::class])
    @Test fun aSlowTapIsATapUntilHalfASecond() {
        assertEquals(400, ViewConfiguration.getLongPressTimeout())
        val p = Page(pans = false)
        for ((held, taps) in listOf(40L to 1, 450L to 2, 499L to 3, 500L to 3, 550L to 3, 2000L to 3)) {
            p.send(MotionEvent.ACTION_DOWN, 500f to 200f, after = 1000)
            p.send(MotionEvent.ACTION_UP, 500f to 200f, after = held)
            assertEquals("held for $held ms", taps, p.taps)
        }
        // Set to a second in Android's accessibility settings.
        ShortPress.time = 1000
        try {
            for ((held, taps) in listOf(700L to 4, 1100L to 4)) {
                p.send(MotionEvent.ACTION_DOWN, 500f to 200f, after = 1000)
                p.send(MotionEvent.ACTION_UP, 500f to 200f, after = held)
                assertEquals("held for $held ms of 1000", taps, p.taps)
            }
        } finally {
            ShortPress.time = 400
        }
    }

    /** A finger that has gone somewhere is no tap, however it lifts: along the chart, up the page, or slowly in less than half a second. */
    @Test fun aDragOrAScrollIsNoTap() {
        for (pans in releases) for (zoom in listOf(ChartZoom.WHOLE, part)) for ((x, y) in listOf(700f to 210f, 500f to 60f)) {
            val p = Page(pans, zoom)
            p.drag(500f to 200f, x to y)
            p.send(MotionEvent.ACTION_DOWN, 500f to 200f, after = 1000)
            p.send(MotionEvent.ACTION_MOVE, x to y, after = 400)
            p.send(MotionEvent.ACTION_UP, x to y, after = 50)
            assertEquals("pans $pans, $zoom, to $x, $y", 0, p.taps)
        }
    }

    @Test fun aFingerUpOrDownOnAChartScrollsThePageZoomedOrNot() {
        for (pans in releases) for (zoom in listOf(ChartZoom.WHOLE, part)) {
            val p = Page(pans, zoom)
            p.drag(500f to 350f, 500f to 50f)
            assertTrue("pans $pans, $zoom: ${p.scrolled}", p.scrolled > 200)
            assertEquals(zoom, p.zoom)
            // Back down again, a little slanted, as a finger goes.
            p.drag(500f to 60f, 560f to 260f)
            assertTrue(p.scrolled < 150)
            assertEquals(zoom, p.zoom)
        }
    }

    @Test fun sidewaysItPansOnlyBefore202611AndOnlyWhenZoomed() {
        val old = Page(pans = true, part)
        old.drag(300f to 200f, 700f to 220f)
        assertEquals("the page stays", 0, old.scrolled)
        assertTrue("${old.zoom}", old.zoom.start in 30.0..32.0 && old.zoom.end in 50.0..52.0)
        assertEquals(1, old.ends)
        val whole = Page(pans = true)
        whole.drag(300f to 200f, 700f to 220f)
        assertEquals(ChartZoom.WHOLE, whole.zoom)
        val new = Page(pans = false, part)
        new.drag(300f to 200f, 700f to 220f)
        assertEquals(part, new.zoom)
    }

    @Test fun aPinchZoomsAroundTheFingersAndThePageStays() {
        for (pans in releases) {
            val p = Page(pans)
            p.send(MotionEvent.ACTION_DOWN, 450f to 200f)
            p.secondFinger(450f to 200f, 550f to 200f)
            // Twice as far apart around the plot's middle, and drifting up as they go.
            for (i in 1..10) p.send(MotionEvent.ACTION_MOVE, (450f - 5 * i) to (200f - 10 * i), (550f + 5 * i) to (200f - 10 * i))
            assertEquals(25.0, p.zoom.start, 0.5)
            assertEquals(75.0, p.zoom.end, 0.5)
            assertEquals(0, p.scrolled)
        }
    }

    @Test fun theFingerAPinchLeavesMovesNothing() {
        for (pans in releases) {
            val p = Page(pans)
            p.send(MotionEvent.ACTION_DOWN, 450f to 200f)
            p.secondFinger(450f to 200f, 550f to 200f)
            p.send(MotionEvent.ACTION_MOVE, 400f to 200f, 600f to 200f)
            p.secondFingerUp(400f to 200f, 600f to 200f)
            val zoomed = p.zoom
            assertTrue(zoomed.isZoomed)
            for (i in 1..10) p.send(MotionEvent.ACTION_MOVE, (400f + 20 * i) to (200f - 15 * i))
            assertEquals("pans $pans", zoomed, p.zoom)
            assertEquals("no jump", 0, p.scrolled)
            p.send(MotionEvent.ACTION_UP, 600f to 50f)
            assertEquals(1, p.ends)
            // The next finger is the page's again.
            p.drag(500f to 350f, 500f to 50f)
            assertTrue(p.scrolled > 200)
            assertEquals(zoomed, p.zoom)
        }
    }

    @Test fun aSecondFingerWhileThePageScrollsOnlyLetsItScrollOn() {
        for (pans in releases) for (zoom in listOf(ChartZoom.WHOLE, part)) {
            val p = Page(pans, zoom)
            p.drag(500f to 350f, 500f to 200f, up = false)
            val before = p.scrolled
            assertTrue(before > 0)
            p.secondFinger(500f to 200f, 700f to 200f)
            for (i in 1..5) p.send(MotionEvent.ACTION_MOVE, 500f to (200f - 20 * i), (700f + 30 * i) to 200f)
            assertEquals(zoom, p.zoom)
            assertTrue("it goes on", p.scrolled >= before)
            p.secondFingerUp(500f to 100f, 850f to 200f)
            p.send(MotionEvent.ACTION_UP, 500f to 100f)
            assertEquals(zoom, p.zoom)
        }
    }

    @Test fun twoTapsZoomOneOrThreeDontAndTheyHaveToBeQuick() {
        for (pans in releases) {
            val p = Page(pans)
            p.tap(500f)
            assertFalse(p.zoom.isZoomed)
            p.tap(500f)
            assertEquals(ChartZoom(35.0, 65.0), p.zoom)
            // A third is a first again.
            p.tap(500f)
            assertEquals(ChartZoom(35.0, 65.0), p.zoom)
            p.tap(500f)
            assertEquals("all of it again", ChartZoom.WHOLE, p.zoom)
            p.tap(500f, after = 1000)
            p.tap(500f, after = 400)
            assertEquals("too slow", ChartZoom.WHOLE, p.zoom)
        }
        // At an end: cut there before 2026.11, moved in since.
        for ((pans, shown) in listOf(true to ChartZoom(0.0, 20.0), false to ChartZoom(0.0, 30.0))) {
            val p = Page(pans)
            p.tap(50f)
            p.tap(50f)
            assertEquals(shown.end, p.zoom.end, 1e-6)
            assertEquals(shown.start, p.zoom.start, 1e-6)
        }
    }

    @Test fun aTapThenAScrollIsNoDoubleTap() {
        for (pans in releases) {
            val p = Page(pans)
            p.tap(500f, y = 350f)
            p.send(MotionEvent.ACTION_DOWN, 500f to 350f, after = 80)
            for (i in 1..10) p.send(MotionEvent.ACTION_MOVE, 500f to (350f - 30 * i))
            p.send(MotionEvent.ACTION_UP, 500f to 50f)
            assertEquals(ChartZoom.WHOLE, p.zoom)
            assertTrue(p.scrolled > 200)
        }
    }
}
