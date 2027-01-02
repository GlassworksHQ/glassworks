/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

import android.app.Activity
import android.app.Application
import android.graphics.Insets
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** What a view hears of the on-screen keyboard (#4204). With a real one: the engine conformance's KeyboardRoomTest. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h320dp-mdpi")
class KeyboardCoverTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val root = activity.window.decorView
    private val told = mutableListOf<Int>()

    /** A view in the window: all of it, or all but [under] px at its bottom. [bar]: as high as Android's own bar there, hidden or not. */
    private fun view(under: Int = 0, bar: Int = 0) = object : FrameLayout(activity) {
        override fun getRootWindowInsets(): WindowInsets? =
            if (bar == 0) super.getRootWindowInsets() else @Suppress("DEPRECATION") WindowInsets.Builder().setStableInsets(Insets.of(0, 0, 0, bar)).build()
    }.apply {
        onKeyboardCovers { told += it }
        activity.addContentView(this, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        ShadowLooper.idleMainLooper()
        // From the window's top, behind the bars, wherever Robolectric's content starts.
        val at = IntArray(2).also { (parent as View).getLocationInWindow(it) }
        layout(0, -at[1], root.width, root.height - at[1] - under)
        ShadowLooper.idleMainLooper()
        told.clear()
    }

    private fun View.hears(keyboard: Int, bars: Int = 0) = dispatchApplyWindowInsets(
        WindowInsets.Builder().setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, keyboard)).setInsets(WindowInsets.Type.systemBars(), Insets.of(0, 0, 0, bars)).build(),
    )

    /** Before Android 11 a full-screen window's insets have no keyboard: only its visible part gets lower. */
    private fun View.shows(keyboard: Int) {
        shadowOf(display).setHeight(root.height - keyboard)
        viewTreeObserver.dispatchOnGlobalLayout()
    }

    @Test fun aViewHearsEachChangeOfTheKeyboardOnce() {
        val view = view()
        for (keyboard in listOf(200, 200, 140, 0)) view.hears(keyboard)
        view.hears(keyboard = 0, bars = 48)
        assertEquals("the bars alone are no keyboard", listOf(200, 140, 0), told)
    }

    /** Something of the panel's under the view, or a frame that ends above the keyboard already. */
    @Test fun onlyWhatTheKeyboardCoversOfTheViewCounts() {
        view(under = 60).hears(keyboard = 200)
        assertEquals(listOf(140), told)
        view(under = 200).hears(keyboard = 200)
        assertEquals(listOf<Int>(), told)
    }

    @Test @Config(sdk = [29])
    fun beforeAndroid11AViewHearsEachChangeOnce() {
        val view = view()
        for (keyboard in listOf(200, 200, 140, 0)) view.shows(keyboard)
        assertEquals(listOf(200, 140, 0), told)
    }

    @Test @Config(sdk = [29])
    fun beforeAndroid11OnlyWhatTheKeyboardCoversOfTheViewCounts() {
        view(under = 60).shows(keyboard = 200)
        assertEquals(listOf(140), told)
    }

    /** The window says whether it's the keyboard or Android's own bar, not the view: this one ends above the notifications' footer. */
    @Test @Config(sdk = [29])
    fun beforeAndroid11AViewThatEndsAboveTheWindowsBottomHearsOfASmallOverlap() {
        val page = view(under = 72, bar = 48)
        page.shows(keyboard = 48)
        assertEquals("the bar alone is no keyboard", listOf<Int>(), told)
        page.shows(keyboard = 112)
        assertEquals("less than the bar's height, and still the keyboard", listOf(40), told)
        page.shows(keyboard = 48)
        assertEquals(listOf(40, 0), told)
        view(bar = 48).shows(keyboard = 48)
        assertEquals("a view over the bar", listOf<Int>(), told)
    }

    /** A page under the dashboard asks the system nothing, and what opened before it was hidden still ends. */
    @Test @Config(sdk = [29])
    fun beforeAndroid11AHiddenViewHearsOnlyTheEnd() {
        val view = view()
        view.visibility = View.GONE
        view.shows(keyboard = 200)
        assertEquals(listOf<Int>(), told)
        view.visibility = View.VISIBLE
        view.shows(keyboard = 200)
        view.visibility = View.GONE
        view.shows(keyboard = 0)
        assertEquals(listOf(200, 0), told)
    }

    /** A dashboard lays itself out all day: it asks only while somebody could be typing in it, and until the keyboard has gone. */
    @Test @Config(sdk = [29])
    fun beforeAndroid11AViewThatIsNotWatchingAsksNothing() {
        var typing = false
        val view = view()
        val page = object : FrameLayout(activity) {
            var asked = 0
            override fun getWindowVisibleDisplayFrame(outRect: android.graphics.Rect?) { asked++; super.getWindowVisibleDisplayFrame(outRect) }
        }
        val heard = mutableListOf<Int>()
        page.onKeyboardCovers(watching = { typing }) { heard += it }
        (view.parent as android.view.ViewGroup).addView(page, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        ShadowLooper.idleMainLooper()
        page.shows(keyboard = 200)
        assertEquals(0 to listOf<Int>(), page.asked to heard)
        typing = true
        page.shows(keyboard = 200)
        typing = false
        page.shows(keyboard = 0)
        assertEquals("it still hears the end", 2, heard.size)
        assertEquals(0, heard.last())
    }
}
