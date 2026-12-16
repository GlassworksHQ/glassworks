/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * `ha-control-slider` in a right-to-left language (#1660, frontend 20261125.1): `_isVisuallyInverted()` is `inverted`
 * XOR `dir === "rtl"`, and `.slider:dir(rtl) .slider-track-bar` sits at the right with its handle on its left, so the
 * bar is the left-to-right one mirrored, and a drag maps the same way. ArrowRight lowers the value in RTL
 * (`_handleKeyDown`); TalkBack's steps are the value's own, either way. Mushroom's slider (shared/slider.ts) has no RTL
 * rule: it stays left to right.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h600dp-land-mdpi")
class HaSliderRtlTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private var flags = 0
    private val blue = 0xFF2196F3.toInt()

    // A view resolves right to left only in an app that says it supports it (the test app doesn't by itself).
    @Before fun rtlSupported() {
        flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL
    }

    @After fun restore() {
        activity.applicationInfo.flags = flags
    }

    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    private val sent = ArrayList<Float>()

    /** A 200 x 40 px slider at [value], laid out in a host of [direction]. */
    private fun slider(direction: Int, value: Float, haGeometry: Boolean = false, inverted: Boolean = false, mushroom: Boolean = false): HaHorizontalSliderView {
        val s = HaHorizontalSliderView(ctx, blue, haGeometry = haGeometry, inverted = inverted) { sent += it }.also { it.mushroom = mushroom }
        // Set before it's attached: snapped, not animated.
        s.setValue(value, active = true)
        val host = FrameLayout(activity).apply { layoutDirection = direction }
        host.addView(s, FrameLayout.LayoutParams(200, 40))
        activity.setContentView(host)
        ShadowLooper.idleMainLooper()
        host.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(40, View.MeasureSpec.EXACTLY))
        host.layout(0, 0, 200, 40)
        return s
    }

    private fun tap(s: HaHorizontalSliderView, x: Float) {
        s.onTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, x, 20f, 0))
        s.onTouchEvent(MotionEvent.obtain(0L, 10L, MotionEvent.ACTION_UP, x, 20f, 0))
    }

    /** Whether the bar's color is drawn at [x] (the track there is the color at 20 %). */
    private fun filledAt(s: HaHorizontalSliderView, x: Int): Boolean {
        val b = Bitmap.createBitmap(200, 40, Bitmap.Config.ARGB_8888)
        s.draw(Canvas(b))
        val px = b.getPixel(x, 20)
        b.recycle()
        return px == blue
    }

    private val ltr = View.LAYOUT_DIRECTION_LTR
    private val rtl = View.LAYOUT_DIRECTION_RTL

    @Test fun aRightToLeftSliderFillsFromTheRightAndAPressMapsMirrored() {
        for (ha in listOf(false, true)) {
            val l = slider(ltr, 0.25f, haGeometry = ha)
            assertEquals("LTR (haGeometry $ha): the bar at the left", true, filledAt(l, 10))
            assertEquals("LTR (haGeometry $ha): the track at the right", false, filledAt(l, 190))
            val r = slider(rtl, 0.25f, haGeometry = ha)
            assertEquals("RTL (haGeometry $ha): the bar at the right", true, filledAt(r, 190))
            assertEquals("RTL (haGeometry $ha): the track at the left", false, filledAt(r, 10))
            sent.clear()
            tap(l, 50f)
            tap(r, 50f)
            assertEquals("a press a quarter in from the left: LTR 0.25, RTL 0.75 (haGeometry $ha)", listOf(0.25f, 0.75f), sent)
        }
    }

    @Test fun anInvertedSliderMirrorsToo() {
        // Cover position: the bar is `1 - value`, from the left in LTR and from the right in RTL.
        val l = slider(ltr, 0.25f, inverted = true)
        val r = slider(rtl, 0.25f, inverted = true)
        assertEquals("LTR inverted: 0.75 of bar from the left", true, filledAt(l, 100))
        assertEquals(false, filledAt(l, 190))
        assertEquals("RTL inverted: 0.75 of bar from the right", true, filledAt(r, 100))
        assertEquals(false, filledAt(r, 10))
        sent.clear()
        tap(l, 50f)
        tap(r, 50f)
        assertEquals("LTR inverted 0.75, RTL inverted 0.25", listOf(0.75f, 0.25f), sent)
    }

    @Test fun mushroomsSliderStaysLeftToRight() {
        val r = slider(rtl, 0.25f, mushroom = true)
        assertEquals("Mushroom in RTL: the bar at the left still", true, filledAt(r, 10))
        sent.clear()
        tap(r, 50f)
        assertEquals(listOf(0.25f), sent)
    }

    @Test fun talkBackStepsBackAndReportsTheValueInRtl() {
        // TalkBack's step back lowers the value whatever the direction, and the range it reads is the value's own.
        sent.clear()
        val r = slider(rtl, 0.5f)
        r.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(0.4f), sent.map { Math.round(it * 100) / 100f })
        val info = AccessibilityNodeInfo.obtain()
        slider(rtl, 0.25f).onInitializeAccessibilityNodeInfo(info)
        assertEquals("RTL: the range reads the value, not its mirror", 25f, info.rangeInfo.current)
    }

    @Test fun aRightToLeftSliderWithAHandleFillsFromTheRight() {
        fun handled(direction: Int) = slider(direction, 0.25f, haGeometry = true).also { it.showHandle = true; it.invalidate() }
        assertEquals("LTR with a handle: the bar at the left", true, filledAt(handled(ltr), 10))
        val r = handled(rtl)
        assertEquals("RTL with a handle: the bar at the right", true, filledAt(r, 190))
        assertEquals(false, filledAt(r, 10))
    }

    @Test fun snappingTheHandleKeepsTheFillTrackAndTapInBothDirections() {
        for (direction in listOf(ltr, rtl)) {
            val s = slider(direction, 0.25f, haGeometry = true).also { it.showHandle = true }
            fun draw() = Bitmap.createBitmap(200, 40, Bitmap.Config.ARGB_8888).also { s.draw(Canvas(it)) }
            val before = draw()
            s.tileEdges(-0.5f, -0.5f)
            val after = draw()
            // The unsnapped handle starts at 51.5 from the leading edge, before its half-pixel offset.
            val white = (0 until 200).filter { after.getPixel(it, 20) == android.graphics.Color.WHITE }
            assertEquals((if (direction == rtl) 144..147 else 51..54).toList(), white)
            for (x in 0 until 200) assertEquals("above handle at $x", before.getPixel(x, 6), after.getPixel(x, 6))
            before.recycle()
            after.recycle()
            sent.clear()
            tap(s, 50f)
            assertEquals(listOf(if (direction == rtl) 0.75f else 0.25f), sent)
        }
    }

    @Test fun aSliderWhoseDirectionChangesAfterAttachRedrawsMirrored() {
        val s = slider(ltr, 0.25f)
        assertEquals(true, filledAt(s, 10))
        val host = s.parent as FrameLayout
        host.layoutDirection = rtl
        host.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(40, View.MeasureSpec.EXACTLY))
        host.layout(0, 0, 200, 40)
        assertEquals("the new direction asks for a redraw", true, s.isDirty)
        assertEquals("now right to left: the bar at the right", true, filledAt(s, 190))
    }

    @Test fun theColourTemperatureBarMirrorsItsGradientCursorAndDrag() {
        // hui-light-color-temp-card-feature: `ha-control-slider:dir(rtl)` draws its gradient `to left`; the cursor sits
        // at `(1 - v)·(W - cursor)`, and a press maps mirrored.
        val kelvins = ArrayList<Int>()
        fun bar(direction: Int): dev.glassworks.engine.vitro.cards.HaColorTempBarView {
            val b = dev.glassworks.engine.vitro.cards.HaColorTempBarView(ctx) { kelvins += it }
            b.bind(2700, 6500, 3650, active = true, disabled = false)
            val host = FrameLayout(activity).apply { layoutDirection = direction }
            host.addView(b, FrameLayout.LayoutParams(200, 40))
            activity.setContentView(host)
            ShadowLooper.idleMainLooper()
            host.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(40, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, 200, 40)
            return b
        }
        fun pixel(v: View, x: Int): Int {
            val bmp = Bitmap.createBitmap(200, 40, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            return bmp.getPixel(x, 6).also { bmp.recycle() }
        }
        val l = bar(ltr)
        val r = bar(rtl)
        assertEquals("RTL's left end is LTR's right end (the warm and cool ends swap)", pixel(l, 196), pixel(r, 3))
        assertEquals("RTL's right end is LTR's left end", pixel(l, 3), pixel(r, 196))
        // The cursor, a quarter along: near the left in LTR, near the right in RTL (its white body at the top row).
        val white = 0xFFFFFFFF.toInt()
        assertEquals("LTR: the cursor a quarter in from the left", white, pixel(l, 52))
        assertEquals("RTL: the cursor a quarter in from the right", white, pixel(r, 147))
        kelvins.clear()
        for (b in listOf(l, r)) {
            b.onTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 50f, 20f, 0))
            b.onTouchEvent(MotionEvent.obtain(0L, 10L, MotionEvent.ACTION_UP, 50f, 20f, 0))
        }
        assertEquals("a press a quarter in from the left: LTR 3650 K, RTL 5550 K", listOf(3650, 5550), kelvins)
    }

    @Test fun arrowRightLowersARightToLeftSliderAndTalkBackStepsTheValue() {
        fun key(s: HaHorizontalSliderView, code: Int) {
            s.onKeyDown(code, KeyEvent(KeyEvent.ACTION_DOWN, code))
            s.onKeyUp(code, KeyEvent(KeyEvent.ACTION_UP, code))
            ShadowLooper.idleMainLooper()
        }
        sent.clear()
        key(slider(ltr, 0.5f), KeyEvent.KEYCODE_DPAD_RIGHT)
        key(slider(rtl, 0.5f), KeyEvent.KEYCODE_DPAD_RIGHT)
        key(slider(rtl, 0.5f), KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("ArrowRight: up in LTR, down in RTL; ArrowLeft up in RTL", listOf(0.51f, 0.49f, 0.51f), sent.map { Math.round(it * 100) / 100f })
        sent.clear()
        slider(rtl, 0.5f).performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
        ShadowLooper.idleMainLooper()
        // TalkBack steps a tenth (AdjustableAccess), up for forward whatever the direction.
        assertEquals("TalkBack's step forward raises the value in RTL too", listOf(0.6f), sent.map { Math.round(it * 100) / 100f })
    }
}
