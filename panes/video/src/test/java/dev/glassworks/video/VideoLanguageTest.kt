/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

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
class VideoLanguageTest {
    private val app = RuntimeEnvironment.getApplication()
    private val file = app.getSharedPreferences("video-language", 0)

    @After fun resetLanguage() = Language.reset()

    @Test fun copyFromEnglishToGerman() {
        Language.setProfile("en")
        val def = VideoDefinition(file, VideoHub()) { null }
        val prefs = VideoPrefs(file)
        prefs.fit = VideoPrefs.FILL
        fun section() = def.settings(null).single()

        val english = SettingsChange.keyed(section())
        val source = english.single { it.key == "Picture/Shape" }
        val choice = source.item as SettingsItem.Choice
        val options = choice.options().map { it.first }
        val value = choice.value()
        assertEquals(VideoPrefs.FILL, value)
        prefs.fit = VideoPrefs.FIT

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
        assertEquals(VideoPrefs.FILL, prefs.fit)
        val failed = VideoState(error = VideoProblem.REFUSED.english, problem = VideoProblem.REFUSED)
        assertEquals("The server refused the link.", failed.error)
        assertEquals("Der Server hat den Link abgelehnt.", failed.displayError)
    }
}
