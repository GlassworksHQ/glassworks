/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.camera

import android.app.Application
import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import java.util.Calendar
import java.util.Locale
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CameraLanguageTest {
    private val app = RuntimeEnvironment.getApplication()
    private val file = app.getSharedPreferences("camera-language", 0)

    @After fun resetLanguage() = Language.reset()

    @Test fun timeFollowsTheProfileOnAnEnglishDevice() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val time = Calendar.getInstance().apply { set(2026, Calendar.JUNE, 1, 14, 31) }.timeInMillis
            Language.setProfile("en")
            assertTrue(CameraDefinition.timeOfDay(time).contains("PM"))
            Language.setProfile("de")
            assertEquals("14:31", CameraDefinition.timeOfDay(time))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test fun copyFromEnglishToGerman() {
        Language.setProfile("en")
        val def = CameraDefinition(file)
        def.prefs.use = CameraUse.PRESENCE_AND_SNAPSHOTS
        fun section() = def.settings().single()

        val english = SettingsChange.keyed(section())
        val source = english.single { it.key == "Camera use" }
        val choice = source.item as SettingsItem.Choice
        val options = choice.options().map { it.first }
        val value = choice.value()
        assertEquals(CameraUse.PRESENCE_AND_SNAPSHOTS.name, value)
        def.prefs.use = CameraUse.PRESENCE

        Language.setProfile("de")
        val german = section()
        val rows = SettingsChange.keyed(german)
        assertEquals(english.map { it.key }, rows.map { it.key })
        assertNotEquals(source.path, rows.single { it.key == source.key }.path)
        val target = requireNotNull(SettingsChange.find(german, source.key))
        assertEquals(options, (target as SettingsItem.Choice).options().map { it.first })
        var result: String? = "not applied"
        SettingsChange.change(target, value) { result = it }
        assertNull(result)
        assertEquals(CameraUse.PRESENCE_AND_SNAPSHOTS, def.prefs.use)
        assertEquals("Camera pane", def.switch.entityName)
        def.prefs.privacy = true
        val blocked = section()
        val stream = SettingsChange.find(blocked, "ONVIF stream/Stream over ONVIF and RTSP") as SettingsItem.Switch
        assertEquals("Privacy/Camera privacy", stream.see)
        assertTrue(SettingsChange.find(blocked, requireNotNull(stream.see)) is SettingsItem.Switch)
    }
}
