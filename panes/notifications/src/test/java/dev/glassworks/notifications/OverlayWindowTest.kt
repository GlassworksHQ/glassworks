/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import android.app.Activity
import android.app.Application
import android.graphics.RectF
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the layer does as it comes into the window and leaves it, with nothing to show yet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OverlayWindowTest {
    private val root = FrameLayout(Robolectric.buildActivity(Activity::class.java).setup().get()).also { (it.context as Activity).setContentView(it) }
    private val layer = NotificationOverlay(root.context, NotificationsHub(), null)

    /** The shards outlive the activity: they'd keep clear of a card that went with the last one. */
    @Test fun aNewLayerSaysAtOnceThatNothingIsInTheWay() {
        val heard = ArrayList<List<RectF?>>()
        layer.onOccupied = { column, dock, live -> heard += listOf(column, dock, live) }
        root.addView(layer)
        assertEquals(listOf(null, null, null), heard.lastOrNull())
        assertEquals("and makes nothing for it", 0, layer.childCount)
    }

    @Test fun outOfTheWindowItIsNotOnScreen() {
        root.addView(layer)
        layer.dispatchWindowVisibilityChanged(View.VISIBLE)
        assertTrue(layer.windowShown)
        root.removeView(layer)
        assertFalse(layer.windowShown)
    }
}
