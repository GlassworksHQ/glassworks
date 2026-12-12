/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.KioskPrefs
import dev.glassworks.i18n.Language
import dev.glassworks.manage.ManageApi
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.screen.ScreenHardware
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsLanguageTest {
    @After fun reset() = Language.reset()

    @Test fun rebuildingSectionsChangesLabelsButKeepsCopyKeysAndValues() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        prefs.screenMode = "always"
        val core = CoreSettings(
            prefs, "1.2", status = { "" }, deviceSettings = null,
            licences = SettingsItem.Link("", "") {},
            hardware = ScreenHardware(ScreenHardware.Presence.Sensor(ranged = true), light = true, touch = true),
        )
        fun keys() = core.sections().mapValues { (_, section) -> ManageApi.copyItems(section).filterNot { it.item is SettingsItem.Action }.map { it.key } }

        Language.setProfile("en")
        val english = keys()
        assertEquals("After 1 minute", CoreSettings.afterIdle(60))
        Language.setProfile("de-CH")
        assertEquals(english, keys())
        val screen = core.sections().getValue(SettingsPlace.SCREEN)
        assertEquals("Bildschirm", screen.title)
        val row = ManageApi.copyItems(screen).single { it.key == "Turn off when idle" }
        assertEquals("Bei Inaktivität ausschalten", row.path)
        val idle = row.item as SettingsItem.Duration
        assertEquals("Nie", idle.shown(idle.value()))
        assertEquals("Nach 1 Minute", idle.shown(60))
        assertEquals("Nach 2 Minuten", idle.shown(120))
        assertEquals("2 Browseransichten", VitroDrawingRows.browserViews(2))
        Language.setProfile("en")
        assertEquals("Screen", core.sections().getValue(SettingsPlace.SCREEN).title)
        assertEquals("After 2 minutes", idle.shown(120))
    }
}
