/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.pane.SettingsItem
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.ui.Mockup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/** On an S1 Plus the keyboard takes 400 of the screen's 720 px, and used to hide the password field and Join (2026-12-25). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "w960dp-h480dp-land-hdpi")
class SheetAboveKeyboardTest {
    @get:Rule val light = LightInPlace()
    private val app = RuntimeEnvironment.getApplication()

    private fun menu(w: Int = Mockup.W, h: Int = Mockup.H): KioskSettingsOverlay {
        val wifi = SettingsItem.Wifi(
            title = WifiSettings.TITLE, detail = { "Brightside Home" }, hint = WifiSettings.HINT, label = "Change", problem = { false },
            nearby = { listOf("Garden Shed", "Brightside Guest", "Studio 5G") }, open = { true },
        ) { _, _, done -> done(null) }
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        o.show(MenuFixture.model(app, radioDefinition(app, FixedReadout(null, running = false)), wifi = listOf(wifi)))
        o.previewSection(CoreSettings.NETWORK)
        o.previewEdit(WifiSettings.TITLE)
        lay(o, w, h)
        return o
    }

    private fun lay(o: View, w: Int = Mockup.W, h: Int = Mockup.H) { Mockup.idle(); Mockup.layout(o, w, h) }
    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }
    private fun fields(o: KioskSettingsOverlay) = views(o.previewSheet()!!).filterIsInstance<EditText>().filter { it.isShown }.toList()
    private fun words(o: KioskSettingsOverlay) = views(o.previewSheet()!!).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    private fun place(o: KioskSettingsOverlay, v: View) = Rect(0, 0, v.width, v.height).also { o.offsetDescendantRectToMyCoords(v, it) }

    @Test fun bothFieldsAndJoinStayAboveTheKeyboard() {
        val o = menu()
        assertEquals("1440 x 720", "1440 x 720", "${o.width} x ${o.height}")
        val before = words(o)
        val (name, password) = fields(o)
        name.requestFocus()
        o.previewKeyboard(400); lay(o)
        val join = views(o.previewSheet()!!).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == dev.glassworks.pane.SettingsChange.WIFI_JOIN }
        for ((what, v) in listOf("the name" to name, "the password" to password, "Join" to join)) {
            val at = place(o, v)
            assertTrue("$what at $at", at.top >= 0 && at.bottom <= 320 && at.height() > 0 && at.width() > 0)
        }
        assertTrue("still the field being typed in", name.isFocused)
        assertTrue("the networks nearby stay to tap", "Garden Shed" in words(o))
        o.previewKeyboard(0); lay(o)
        assertEquals("all of it is back", before, words(o))
        assertTrue("one under the other again", place(o, password).top > place(o, name).bottom)
    }

    /** A tall screen has the room: nothing moves. */
    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi")
    fun withRoomLeftNothingStepsAside() {
        val o = menu(800, 1280)
        val before = words(o)
        o.previewKeyboard(500); lay(o, 800, 1280)
        assertEquals(before, words(o))
    }
}
