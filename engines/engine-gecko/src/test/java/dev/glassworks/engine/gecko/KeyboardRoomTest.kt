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

    /** A page's view in the window: all of it, or [height] px at its top. */
    private fun page(height: Int = FrameLayout.LayoutParams.MATCH_PARENT) = FrameLayout(activity).apply {
        makeRoomForKeyboard()
        activity.addContentView(this, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, height))
        ShadowLooper.idleMainLooper()
        // The window behind the bars: Robolectric's content starts under a title.
        layout(0, 0, root.width, if (height < 0) root.height else height)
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

    /** A web card in a Vitro dashboard: the dashboard keeps its size for the keyboard, and so does what's in it. */
    @Test fun aViewThatIsntTheWholeWindowKeepsItsRoom() {
        val card = page(height = 100)
        card.hears(keyboard = 200)
        assertEquals(0, card.paddingBottom)
    }
}
