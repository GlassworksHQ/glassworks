/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.TypingField
import dev.glassworks.ui.Glass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A list of hundreds of entities or albums can be searched, and two of one name told apart. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class)
class OptionListTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val g = Glass(activity)
    private fun OptionList.rows() = (getChildAt(0) as LinearLayout).let { l -> (0 until l.childCount).map { l.getChildAt(it) as TextView } }
    private fun OptionList.shown() = rows().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }

    private val players = listOf("media_player.bedroom_sonos" to "Bedroom", "media_player.bedroom_tv" to "Bedroom", "media_player.cafe" to "Café") +
        (1..30).map { "media_player.room_$it" to "Room $it" }

    @Test fun aLongListIsSearchedByNameAndId() {
        val list = OptionList(activity, g, players, "media_player.cafe", ids = true)
        assertTrue(list.long && list.isVerticalScrollBarEnabled)
        assertTrue("every entity says its id", "Room 7\nmedia_player.room_7" in list.shown())
        val field = TypingField(activity)
        val search = OptionSearch(activity, g, field, list)
        field.setText("cafe")
        assertEquals(listOf("Café\nmedia_player.cafe"), list.shown())
        field.setText(" SONOS ")
        assertEquals(listOf("Bedroom\nmedia_player.bedroom_sonos"), list.shown())
        val none = search.getChildAt(1)
        assertEquals(View.GONE, none.visibility)
        field.setText("garden")
        assertEquals(emptyList<String>(), list.shown())
        assertEquals(View.VISIBLE, none.visibility)
        field.setText("  tv bedróom ") // in any order
        assertEquals(listOf("Bedroom\nmedia_player.bedroom_tv"), list.shown()) // what's picked stays picked, shown or not
        assertEquals("media_player.cafe", list.picked)
        field.setText("")
        assertEquals(players.size, list.shown().size)
        list.rows()[0].performClick()
        assertEquals("media_player.bedroom_sonos", list.picked)
    }

    @Test fun idsThatDontShowArentSearched() {
        val list = OptionList(activity, g, (1..20).map { "secret_$it" to "Album $it" }, "")
        assertFalse(list.filter("secret"))
        assertTrue(list.filter("album 7"))
        assertEquals(listOf("Album 7"), list.shown().filter { it.endsWith(" 7") })
    }

    @Test fun aShortOneIsAsItWas() {
        val list = OptionList(activity, g, players.take(3), "", ids = true)
        assertFalse(list.long || list.isVerticalScrollBarEnabled)
        assertEquals(listOf("Bedroom\nmedia_player.bedroom_sonos", "Bedroom\nmedia_player.bedroom_tv", "Café"), list.shown())
    }
}
