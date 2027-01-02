/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChoiceTileTest {
    /** The radio's roles are set on the lit tile at every draw: the one with the keys' or TalkBack's focus keeps it. */
    @Test
    fun aViewThatIsThereAlreadyStaysPut() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val tile = ChoiceTile(a, LineIcon.WIFI, wide = true, ChoiceTile.Role.ONE_OF)
        a.setContentView(tile, ViewGroup.LayoutParams(-1, -2))
        val role = TextView(a).apply { text = "Repeater"; isFocusable = true; isFocusableInTouchMode = true }
        tile.under(role)
        assertTrue(role.requestFocus())
        var gone = 0
        role.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) { gone++ }
        })
        tile.under(role)
        assertEquals(0, gone)
        assertTrue(role.isFocused)
        tile.under(null)
        assertEquals(1, gone)
    }

    /** Somebody who can't see what's picked under the line hears it with the tile. */
    @Test
    fun whatsPickedInItIsSaidWithIt() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val tile = ChoiceTile(a, LineIcon.WIFI, wide = true, ChoiceTile.Role.ONE_OF).apply { say("Join", "A line.") }
        assertEquals("Join, A line.", tile.createAccessibilityNodeInfo().text.toString())
        tile.also = "Thread"
        assertEquals("Join, A line., Thread", tile.createAccessibilityNodeInfo().text.toString())
    }
}
