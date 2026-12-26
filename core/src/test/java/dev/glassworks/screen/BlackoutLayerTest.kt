/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** A panel that sleeps by drawing black (the Mirror): the touch that wakes it does nothing else (#3981). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h800dp-port-mdpi")
class BlackoutLayerTest {
    private val events = ArrayList<String>()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().visible().get() }
    private val root by lazy { FrameLayout(activity) }
    private var dialog: Dialog? = null

    /** The page: a confirmation of its own over it, which it closes as the panel goes dark, and its own button in the same place. */
    private lateinit var layer: BlackoutLayer

    private fun button(name: String) = Button(activity).apply { setOnClickListener { events += name } }

    private fun page() {
        root.addView(button("the page"), FrameLayout.LayoutParams(480, 800))
        activity.setContentView(root)
        dialog = Dialog(activity).apply { setContentView(button("OK")); show() }
        layer = BlackoutLayer(activity, wake = { events += "wake"; layer.show(false, root) }, onBlack = { covers += it to seen() }) { dark ->
            events += if (dark) "dark, black drawn: ${black() != null}" else "light"
            if (dark) dialog?.dismiss()
        }
        ShadowLooper.idleMainLooper()
    }

    private fun black(): View? = (0 until root.childCount).map(root::getChildAt).firstOrNull { it !is Button && it.visibility == View.VISIBLE }

    /** What the page heard of being covered, and whether the black hid it at that moment. */
    private val covers = ArrayList<Pair<Boolean, Boolean>>()
    private fun seen() = (black()?.background as? android.graphics.drawable.ColorDrawable)?.color == android.graphics.Color.BLACK

    private fun touch(action: Int) = MotionEvent.obtain(0, 0, action, 240f, 400f, 0).let { ev ->
        // On the window on top at that spot, as Android sends it, and then what MainActivity.dispatchTouchEvent does.
        val top = dialog?.takeIf { it.isShowing }?.window?.decorView ?: root
        top.dispatchTouchEvent(ev)
        if (top === root) layer.after(ev)
        ev.recycle()
        ShadowLooper.idleMainLooper()
    }

    @Test fun theTouchThatWakesItLandsOnNeitherTheConfirmationNorThePage() {
        page()
        layer.show(true, root); ShadowLooper.idleMainLooper()
        assertEquals("the page hears of it first", listOf("dark, black drawn: false"), events)
        assertTrue(black() != null)
        events.clear()
        touch(MotionEvent.ACTION_DOWN)
        assertEquals("awake, and no light yet for the page: the finger is still down", listOf("wake"), events)
        assertTrue("the page shows again", (black()?.background as? android.graphics.drawable.ColorDrawable)?.color.let { it == null || it == 0 })
        touch(MotionEvent.ACTION_MOVE)
        assertEquals(listOf("wake"), events)
        touch(MotionEvent.ACTION_UP)
        assertEquals("nothing was pressed", listOf("wake", "light"), events)
        // The next touch is the page's own.
        touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP)
        assertEquals(listOf("wake", "light", "the page"), events)
    }

    /** It lands before the finger that woke the panel is up: it's no press on the page either. */
    @Test fun aSecondFingerMeanwhilePressesNothing() {
        page()
        layer.show(true, root); ShadowLooper.idleMainLooper()
        events.clear()
        val ids = Array(2) { i -> MotionEvent.PointerProperties().apply { id = i } }
        val at = Array(2) { i -> MotionEvent.PointerCoords().apply { x = 200f + 80f * i; y = 400f; pressure = 1f; size = 1f } }
        fun send(action: Int, fingers: Int) = MotionEvent.obtain(0, 0, action, fingers, ids, at, 0, 0, 1f, 1f, 0, 0, 0, 0).let { root.dispatchTouchEvent(it); layer.after(it); it.recycle(); ShadowLooper.idleMainLooper() }
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        root.isMotionEventSplittingEnabled = true
        send(MotionEvent.ACTION_DOWN, 1)
        send(MotionEvent.ACTION_POINTER_DOWN or second, 2)
        send(MotionEvent.ACTION_POINTER_UP or second, 2)
        assertEquals("the first is still down", listOf("wake"), events)
        send(MotionEvent.ACTION_UP, 1)
        assertEquals(listOf("wake", "light"), events)
        touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP)
        assertEquals("and the page has its touches again", listOf("wake", "light", "the page"), events)
    }

    @Test fun wokenWithoutATouchThePageHearsAtOnce() {
        page()
        layer.show(true, root); ShadowLooper.idleMainLooper()
        events.clear()
        layer.show(false, root)
        assertEquals(listOf("light"), events)
        layer.show(false, root)
        assertEquals("said once", listOf("light"), events)
    }

    /** #3986: it's told while the black still hides it, so what it catches up with is there before anyone sees it. */
    @Test fun thePageIsCoveredFromAfterTheBlackComesToBeforeItClears() {
        page()
        layer.show(true, root); layer.show(true, root)
        assertEquals("once, with the black there", listOf(true to true), covers)
        layer.show(false, root); layer.show(false, root)
        assertEquals("woken by Home Assistant, a sensor or an alert", listOf(true to true, false to true), covers)
        assertFalse(seen())
        covers.clear()
        layer.show(true, root); ShadowLooper.idleMainLooper()
        touch(MotionEvent.ACTION_DOWN)
        assertEquals("the finger is still down", listOf(true to true, false to true), covers)
        assertFalse("and the page shows", seen())
        layer.show(true, root)
        touch(MotionEvent.ACTION_UP)
        assertEquals("asleep again under it", listOf(true to true, false to true, true to true), covers)
        layer.show(false, root)
        assertEquals(listOf(true to true, false to true, true to true, false to true), covers)
    }

    @Test fun asleepAgainBeforeTheFingerIsUpThePageStaysInTheDark() {
        page()
        layer.show(true, root); ShadowLooper.idleMainLooper()
        touch(MotionEvent.ACTION_DOWN)
        layer.show(true, root); ShadowLooper.idleMainLooper()
        events.clear()
        touch(MotionEvent.ACTION_UP)
        assertFalse("light" in events)
        layer.show(false, root)
        assertEquals(listOf("light"), events)
    }

    @Test fun aPanelThatNeverSleepsThisWayKeepsItsLayers() {
        page()
        layer.show(false, root)
        assertEquals(1, root.childCount)
        assertEquals(emptyList<String>(), events)
        assertEquals(emptyList<Pair<Boolean, Boolean>>(), covers)
    }
}
