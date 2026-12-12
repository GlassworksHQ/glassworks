/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import android.app.Application
import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NotificationsLanguageTest {
    private val app = RuntimeEnvironment.getApplication()
    private val file = app.getSharedPreferences("notifications-language", 0)

    @After fun resetLanguage() = Language.reset()

    @Test fun copyFromEnglishToGerman() {
        Language.setProfile("en")
        val def = NotificationsDefinition(file, NotificationsHub(), { null }) { 0L }
        def.switch.on = true
        val prefs = NotificationsPrefs(file)
        prefs.doNotDisturb = true
        fun section() = def.settings().single()

        val english = SettingsChange.keyed(section())
        val source = english.single { it.key == "Interruptions/Do not disturb" }
        val value = if ((source.item as SettingsItem.Switch).value()) "on" else "off"
        assertEquals("on", value)
        prefs.doNotDisturb = false

        Language.setProfile("de")
        val german = section()
        val rows = SettingsChange.keyed(german)
        assertEquals(english.map { it.key }, rows.map { it.key })
        assertNotEquals(source.path, rows.single { it.key == source.key }.path)
        val target = requireNotNull(SettingsChange.find(german, source.key))
        var result: String? = "not applied"
        SettingsChange.change(target, value) { result = it }
        assertNull(result)
        assertTrue(prefs.doNotDisturb)
        assertEquals("Notifications", def.switch.entityName)
    }
}
