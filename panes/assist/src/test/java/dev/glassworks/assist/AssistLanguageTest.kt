/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Application
import dev.glassworks.device.UrlPlayer
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.i18n.Language
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.platform.AppBuild
import dev.glassworks.voice.VoiceReadiness
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistLanguageTest {
    private val app = RuntimeEnvironment.getApplication()
    private val file = app.getSharedPreferences("assist-language", 0)

    @After fun resetLanguage() = Language.reset()

    @Test fun copyFromEnglishToGerman() {
        Language.setProfile("en")
        val ctx = PaneContext(
            app, { file }, DeviceIdentity("panel", "Panel", "", "", "", "", "", 0),
            AppBuild("1.0.0", 10000, debug = false),
            publishStates = {}, emit = {}, entitiesChanged = {}, sendEvent = { _, _ -> },
        )
        val def = AssistDefinition(file)
        val pane = AssistPane(
            ctx,
            player = object : UrlPlayer {
                override fun play(urls: List<String>, onDone: (Boolean) -> Unit) {}
                override fun stop() {}
            },
            speaker = object : SpeakerMedia {
                override val playing = false
                override val announcing = false
                override fun pause() {}
                override fun resume() {}
            },
            resolveUrl = { it }, wakeChime = {}, onVoiceEvent = {},
            createInput = { _, _, _ -> error("not started") },
        )
        val prefs = VoicePrefs(file)
        prefs.micMuted = true
        fun section() = def.settings(pane).single()

        val english = SettingsChange.keyed(section())
        val source = english.single { it.key == "Microphone/Mute microphone" }
        val value = if ((source.item as SettingsItem.Switch).value()) "on" else "off"
        assertEquals("on", value)
        prefs.micMuted = false

        Language.setProfile("de")
        val german = section()
        val rows = SettingsChange.keyed(german)
        assertEquals(english.map { it.key }, rows.map { it.key })
        assertNotEquals(source.path, rows.single { it.key == source.key }.path)
        val target = requireNotNull(SettingsChange.find(german, source.key))
        var result: String? = "not applied"
        SettingsChange.change(target, value) { result = it }
        assertNull(result)
        assertTrue(prefs.micMuted)
        assertEquals("Voice", def.switch.entityName)
        assertEquals("Ready", VoiceStatus.entity(VoiceReadiness.Ready))
        assertEquals("Bereit", VoiceStatus.display(VoiceReadiness.Ready))
    }
}
