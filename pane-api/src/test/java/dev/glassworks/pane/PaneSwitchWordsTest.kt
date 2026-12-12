/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pane

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A pane switch's words read when shown (#1350): a pane hands in lookups that follow the panel's language, and the
 * fixed-text constructor works as it did. Home Assistant's names stay as given.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PaneSwitchWordsTest {
    private val file = RuntimeEnvironment.getApplication().getSharedPreferences("pane-switch-words", Context.MODE_PRIVATE)

    @Test
    fun itsWordsFollowWhatTheLookupSaysNow() {
        var language = "en"
        val s = PaneSwitch(
            file, "lamp_enabled", default = true,
            title = { if (language == "de") "Lampe" else "Lamp" },
            detail = { if (language == "de") "Eine Lampe" else "A lamp" },
            objectId = "lamp", entityName = "Lamp",
        )
        assertEquals("Lamp", s.title)
        assertEquals("Lamp is off. Its entities are unavailable in Home Assistant until you turn it on.", s.offNote)
        language = "de"
        assertEquals("Lampe", s.title)
        assertEquals("Eine Lampe", s.choice().detail)
        // The default off note names the pane in the words of the moment.
        assertEquals("Lampe is off. Its entities are unavailable in Home Assistant until you turn it on.", s.offNote)
        // Home Assistant's entity keeps its English name.
        assertEquals("Lamp", s.entity().name)
    }

    @Test
    fun theFixedTextConstructorWorksAsBefore() {
        val s = PaneSwitch(file, "radio_enabled", true, "Radio", "Zigbee and Thread", "radio")
        assertEquals("Radio", s.title)
        assertEquals("Zigbee and Thread", s.detail)
        assertEquals("Radio", s.entityName)
        assertEquals("Radio is off. Its entities are unavailable in Home Assistant until you turn it on.", s.offNote)
        val own = PaneSwitch(file, "lamp_enabled", default = true, title = "Lamp", detail = "A lamp", objectId = "lamp", offNote = "The lamp is off.")
        assertEquals("The lamp is off.", own.offNote)
    }

    @Test
    fun theDefaultOffNoteIsOneMessageInThePanelsLanguage() {
        dev.glassworks.i18n.Language.android = { java.util.Locale.US }
        dev.glassworks.i18n.Language.reset()
        try {
            val s = PaneSwitch(file, "lamp_enabled", default = true, title = { "Lampe" }, detail = { "" }, objectId = "lamp", entityName = "Lamp")
            dev.glassworks.i18n.Language.setProfile("de")
            assertEquals("Lampe ist aus. Die Entitäten sind in Home Assistant nicht verfügbar, bis du Lampe wieder einschaltest.", s.offNote)
            dev.glassworks.i18n.Language.setProfile(null)
            assertEquals("Lampe is off. Its entities are unavailable in Home Assistant until you turn it on.", s.offNote)
        } finally {
            dev.glassworks.i18n.Language.android = { java.util.Locale.getDefault() }
            dev.glassworks.i18n.Language.reset()
        }
    }

    @Test
    fun aKeyBelongsToItsItemAndNothingElse() {
        val keyed = SettingsItem.Note { "" }.keyed("note")
        assertEquals("note", keyed.copyKey)
        assertNull(SettingsItem.Note { "" }.copyKey)
    }
}
