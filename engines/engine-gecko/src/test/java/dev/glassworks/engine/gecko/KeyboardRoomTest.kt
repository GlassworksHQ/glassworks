/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The room a page gives the on-screen keyboard (#4204). On a real keyboard: the engine conformance's test of the same name. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h320dp-mdpi")
class KeyboardRoomTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val root = activity.window.decorView

    /** A page's view in the window: all of it, or all but [under] px at its bottom. */
    private fun page(under: Int = 0) = FrameLayout(activity).apply {
        makeRoomForKeyboard()
        activity.addContentView(this, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        ShadowLooper.idleMainLooper()
        // From the window's top, behind the bars, wherever Robolectric's content starts.
        val at = IntArray(2).also { (parent as View).getLocationInWindow(it) }
        layout(0, -at[1], root.width, root.height - at[1] - under)
        ShadowLooper.idleMainLooper()
    }

    private fun View.hears(keyboard: Int, bars: Int = 0) = dispatchApplyWindowInsets(
        WindowInsets.Builder().setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, keyboard)).setInsets(WindowInsets.Type.systemBars(), Insets.of(0, 0, 0, bars)).build(),
    )

    @Test fun aPageEndsAboveTheKeyboardAndHasAllItsRoomAfter() {
        val page = page()
        val height = page.height
        page.hears(keyboard = 200)
        assertEquals(200, page.paddingBottom)
        page.hears(keyboard = 140)
        assertEquals("a lower one", 140, page.paddingBottom)
        page.hears(keyboard = 0, bars = 48)
        assertEquals("the bars alone are no keyboard", 0, page.paddingBottom)
        assertEquals("its own size never changes", height, page.height)
    }

    /** Something of the panel's under the page, or a frame that ends above the keyboard already. */
    @Test fun onlyWhatTheKeyboardCoversOfThePageIsRoom() {
        val page = page(under = 60)
        page.hears(keyboard = 200)
        assertEquals(140, page.paddingBottom)
        val clear = page(under = 200)
        clear.hears(keyboard = 200)
        assertEquals(0, clear.paddingBottom)
    }
}
