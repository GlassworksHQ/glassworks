/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.SidebarPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** How wide Pocket's settings open: over the dashboard's sidebar, unless its zoom leaves that too narrow for them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w412dp-h915dp-xhdpi")
class PocketMenuTest {
    private var closed = 0

    /** How wide and how far left the settings are in dp, over a full sidebar of 256 CSS px at [cssPx] device px each. */
    private fun opened(cssPx: Float): Pair<Float, Int> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity)
        val sidebar = View(activity)
        val menu = PocketMenu(activity, { cssPx }) {}
        root.addView(sidebar, FrameLayout.LayoutParams((256 * cssPx).toInt(), ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(menu, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        activity.setContentView(root)
        ShadowLooper.idleMainLooper()
        val page = View(activity)
        menu.open(page, SidebarPlace(sidebar) { closed++; true })
        assertTrue(menu.isOpen)
        val frame = page.parent as View
        return (frame.layoutParams.width / activity.resources.displayMetrics.density to (frame.layoutParams as FrameLayout.LayoutParams).leftMargin).also {
            menu.dismiss()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test fun aSidebarDrawnSmallGetsTheSettingsInADrawerOfTheirOwn() {
        assertEquals("128 dp is too narrow for a button's word", 320f to 0, opened(cssPx = 1f))
        assertEquals("and both go away together", 1, closed)
    }

    @Test fun largeTextNeedsAWiderSidebar() {
        org.robolectric.RuntimeEnvironment.setFontScale(2f)
        assertEquals(320f to 0, opened(cssPx = 1.7f))
        assertEquals("the usual one will do", 256f to 0, opened(cssPx = 2f))
    }

    @Test fun theUsualSidebarIsWhereTheyOpen() {
        assertEquals(256f to 0, opened(cssPx = 2f))
        assertEquals("zoomed out a little", 217.5f to 0, opened(cssPx = 1.7f))
    }
}
