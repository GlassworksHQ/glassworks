/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.HaRowSlider
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.VitroView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The number over a dragged row slider (#3881), where Home Assistant's own page has it: its slider was dragged by touch in
 * 2026.10, 2026.11 and 2026.12, on a page 270 px wide with a track from 146 to 246 px (24 to 124 px in Hebrew).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w270dp-h400dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThumbLabelTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val page = VitroView(activity, store, Color.BLACK)
    private val layer = FrameLayout(activity)
    private val sent = ArrayList<Double>()

    @After
    fun tearDown() = HaLocale.reset()

    private fun number(max: Int, state: String = "0") =
        EntityState("input_number.a", state, mapOf("min" to 0, "max" to max, "step" to 1, "friendly_name" to "Level"))

    /** A slider whose track starts [x] px in and is 100 px long, with the top of its 16 px thumb at [top]. */
    private fun slider(x: Int, top: Int, max: Int, scrolls: Boolean = false): HaRowSlider {
        val slider = HaRowSlider(testContext(activity, store), scrolls) { sent += it }
        slider.bind(number(max), "Level")
        layer.addView(slider, FrameLayout.LayoutParams(116, 32).apply { leftMargin = x - 8; topMargin = top - 8 })
        return slider
    }

    private fun show() {
        page.addView(layer, FrameLayout.LayoutParams(270, 400))
        activity.setContentView(page)
        lay()
    }

    private fun lay() {
        ShadowLooper.idleMainLooper()
        page.measure(View.MeasureSpec.makeMeasureSpec(270, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
        page.layout(0, 0, 270, 400)
        ShadowLooper.idleMainLooper()
    }

    /** A finger on [slider], [x] px into its track. */
    private fun HaRowSlider.finger(action: Int, x: Float) {
        val now = SystemClock.uptimeMillis()
        MotionEvent.obtain(now, now, action, x + 8f, height / 2f, 0).let { dispatchTouchEvent(it); it.recycle() }
        ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    @Test
    fun itStandsOverTheThumbAndInsideThePage() {
        val s = slider(x = 146, top = 132, max = 1_000_000)
        show()
        assertNull(s.tip.showing)
        s.finger(MotionEvent.ACTION_DOWN, 50f)
        assertEquals("500,000", s.tip.showing)
        val held = s.tip.box
        assertEquals("the middle of the thumb", 196f, held.centerX(), 1f)
        assertEquals(103.61f, held.top, 1f)
        assertEquals(20.39f, held.height(), 0.1f)
        s.finger(MotionEvent.ACTION_MOVE, 100f)
        assertEquals("1,000,000", s.tip.showing)
        assertEquals("moved in, up to the page's edge", 270f, s.tip.box.right, 1f)
        assertEquals("as wide as its text and 6 px at each side", held.width() + 9f, s.tip.box.width(), 4f)
        s.finger(MotionEvent.ACTION_UP, 100f)
        assertNull(s.tip.showing)
        assertFalse("faded out", s.tip.visible)
        assertEquals(listOf(1_000_000.0), sent)
    }

    @Test
    fun onARightToLeftPageItsTheSameMirrored() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        val s = slider(x = 24, top = 132, max = 1_000_000)
        show()
        s.finger(MotionEvent.ACTION_DOWN, 50f)
        assertEquals("500,000", s.tip.showing)
        assertEquals(74f, s.tip.box.centerX(), 1f)
        s.finger(MotionEvent.ACTION_MOVE, 0f)
        assertEquals("1,000,000", s.tip.showing)
        assertEquals(0f, s.tip.box.left, 0f)
    }

    @Test
    fun withNoRoomOverTheThumbItsUnderIt() {
        val fits = slider(x = 146, top = 29, max = 100)
        val over = slider(x = 20, top = 24, max = 100)
        show()
        fits.finger(MotionEvent.ACTION_DOWN, 50f)
        over.finger(MotionEvent.ACTION_DOWN, 50f)
        assertEquals(0.61f, fits.tip.box.top, 1f)
        assertEquals(48f, over.tip.box.top, 1f)
        // Two fingers on two sliders: a label each.
        assertEquals("50", fits.tip.showing)
        assertEquals("50", over.tip.showing)
        fits.finger(MotionEvent.ACTION_UP, 50f)
        assertNull(fits.tip.showing)
        assertEquals("50", over.tip.showing)
    }

    @Test
    fun theNumberIsWrittenAsThePagesLanguageDoes() {
        // `localize.number` knows the language only, not the user's number format.
        HaLocale.set(FrontendLocale(language = "de", numberFormat = "comma_decimal"), notify = false)
        val s = slider(x = 146, top = 132, max = 1_000_000)
        show()
        s.finger(MotionEvent.ACTION_DOWN, 50f)
        assertEquals("500.000", s.tip.showing)
    }

    @Test
    fun aMoveDrawsItAgainAndNothingElse() {
        val s = slider(x = 146, top = 132, max = 10)
        show()
        s.finger(MotionEvent.ACTION_DOWN, 50f)
        val first = s.tip.showing
        for (x in 46..54) {
            s.finger(MotionEvent.ACTION_MOVE, x.toFloat())
            assertSame("the same number isn't written or measured again", first, s.tip.showing)
            for (v in listOf(page, layer, s)) assertFalse("no layout", v.isLayoutRequested)
        }
        s.finger(MotionEvent.ACTION_MOVE, 80f)
        assertEquals("8", s.tip.showing)
        assertFalse(page.isLayoutRequested)
    }

    @Test
    fun itGoesWithWhateverEndsTheDrag() {
        fun ends(what: String, end: (HaRowSlider) -> Unit) {
            layer.removeAllViews()
            (layer.parent as? VitroView)?.removeView(layer)
            val s = slider(x = 146, top = 132, max = 100)
            show()
            s.finger(MotionEvent.ACTION_DOWN, 50f)
            assertTrue(what, s.tip.visible)
            end(s)
            ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertNull(what, s.tip.showing)
            assertFalse(what, s.tip.visible)
        }
        ends("a scroll takes the finger") { it.finger(MotionEvent.ACTION_CANCEL, 50f) }
        ends("the entity is gone") { it.bind(number(100, "unavailable"), "Level") }
        ends("a dialog has the window's focus") { it.dispatchWindowFocusChanged(false) }
        ends("the screen is off") { it.dispatchWindowVisibilityChanged(View.INVISIBLE) }
        ends("another view is shown") { layer.removeView(it) }
        assertEquals("none of them sent a value", emptyList<Double>(), sent)
    }

    /** Gives [s] a keyboard's focus, which shows the number without a finger. */
    private fun focus(s: HaRowSlider) {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        ShadowLooper.idleMainLooper()
        s.requestFocus()
        ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue("shown by focus", s.tip.visible)
    }

    @Test
    fun itFollowsTheSliderWhenThePageScrolls() {
        for (keyboard in listOf(false, true)) {
            layer.removeAllViews()
            (layer.parent as? VitroView)?.removeView(layer)
            layer.scrollTo(0, 0)
            val s = slider(x = 146, top = 232, max = 100)
            show()
            if (keyboard) focus(s) else s.finger(MotionEvent.ACTION_DOWN, 50f)
            val before = s.tip.box
            layer.scrollTo(0, 100)
            page.viewTreeObserver.dispatchOnPreDraw()
            assertEquals("keyboard $keyboard", before.top - 100f, s.tip.box.top, 0f)
            assertEquals(before.left, s.tip.box.left, 0f)
            // So far up that there's no room over the thumb any more.
            layer.scrollTo(0, 215)
            page.viewTreeObserver.dispatchOnPreDraw()
            assertTrue("under the thumb: ${s.tip.box}", s.tip.box.top > 17f + 16f)
            assertFalse("no layout for it", page.isLayoutRequested)
            s.stop()
        }
    }

    @Test
    fun itGoesWithAViewThatIsHiddenAndKept() {
        for (keyboard in listOf(false, true)) {
            layer.removeAllViews()
            (layer.parent as? VitroView)?.removeView(layer)
            layer.visibility = View.VISIBLE
            val s = slider(x = 146, top = 132, max = 100)
            show()
            if (keyboard) focus(s) else s.finger(MotionEvent.ACTION_DOWN, 50f)
            assertTrue(s.tip.visible)
            layer.visibility = View.GONE
            assertFalse("keyboard $keyboard", s.tip.visible)
            // The finger is still down: moving it brings nothing back.
            if (!keyboard) s.finger(MotionEvent.ACTION_MOVE, 80f)
            assertFalse(s.tip.visible)
        }
    }

    @Test
    fun aFingerStillDownUnderADialogBringsNothingBack() {
        val s = slider(x = 146, top = 132, max = 100)
        show()
        s.finger(MotionEvent.ACTION_DOWN, 50f)
        s.dispatchWindowFocusChanged(false)
        s.finger(MotionEvent.ACTION_MOVE, 80f)
        assertFalse(s.tip.visible)
        s.dispatchWindowFocusChanged(true)
        s.finger(MotionEvent.ACTION_MOVE, 60f)
        assertEquals("60", s.tip.showing)
    }

    @Test
    fun whereATouchMayBeAScrollItWaitsForTheSlide() {
        val s = slider(x = 146, top = 132, max = 100, scrolls = true)
        show()
        s.finger(MotionEvent.ACTION_DOWN, 50f)
        assertNull(s.tip.showing)
        s.finger(MotionEvent.ACTION_MOVE, 60f)
        assertEquals("60", s.tip.showing)
        s.finger(MotionEvent.ACTION_UP, 60f)
        assertNull(s.tip.showing)
    }

    @Test
    fun whatOpensOverThePageCoversIt() {
        val s = slider(x = 146, top = 132, max = 100)
        show()
        s.finger(MotionEvent.ACTION_DOWN, 50f)
        fun pixel(): Int {
            val b = Bitmap.createBitmap(270, 400, Bitmap.Config.ARGB_8888).also { page.draw(Canvas(it)) }
            return b.getPixel(s.tip.box.left.toInt() + 3, s.tip.box.centerY().toInt())
        }
        val label = pixel()
        assertNotEquals(Color.RED, label)
        page.addView(View(activity).apply { setBackgroundColor(Color.RED) }, FrameLayout.LayoutParams(270, 400))
        lay()
        assertEquals(Color.RED, pixel())
    }
}
