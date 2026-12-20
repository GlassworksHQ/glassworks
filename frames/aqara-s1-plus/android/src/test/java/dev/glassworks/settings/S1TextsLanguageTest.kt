package dev.glassworks.settings

import android.app.Application
import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.copyKey
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.s1.frame.TimeZoneChoices
import dev.glassworks.s1.frame.TimeZoneDefinition
import dev.glassworks.s1.manage.S1AdbComputers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * The S1's own words (s1/en.json) on the panel, in German and back. What Home Assistant sees stays English: the
 * time zone switch's entity name, and the copy keys Manage moves a setting between panels by.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class S1TextsLanguageTest {
    private val panes = PaneFixtures(RuntimeEnvironment.getApplication())

    @Before fun setUp() {
        Language.android = { Locale.US }
        Language.reset()
    }

    @After fun tearDown() {
        panes.shutdown()
        Language.android = { Locale.getDefault() }
        Language.reset()
    }

    @Test
    fun theTimeZonePageInGermanKeepsItsEnglishKeys() {
        val tz = panes.timeZone(haRule = "GMT0BST,M3.5.0/1,M10.5.0")
        val model = panes.model(listOf(tz))
        Language.setProfile("de")
        val sec = model().sections.first { it.id == "time-zone" }
        assertEquals("Zeitzone", sec.title)
        val keyed = SettingsChange.keyed(sec)
        val use = keyed.map { it.item }.filterIsInstance<SettingsItem.Action>().single()
        assertEquals("Zeitzone von Home Assistant", use.title)
        assertEquals("Home Assistant's time zone", use.copyKey)
        assertTrue(keyed.map { it.key }.toString(), "Time zone" in keyed.map { it.key })
        assertTrue(use.detail(), use.detail().contains("wie Europe/"))
        assertEquals("Wird gestartet" to "Das Panel liest die Zone, die es behält.", TimeZoneChoices.kept(""))
        assertEquals("Aqara-Einstellungen", AqaraS1Plus.SETTINGS_TITLE)
        assertTrue(S1AdbComputers.AUTH_OFF, S1AdbComputers.AUTH_OFF.isNotBlank() && "USB" in S1AdbComputers.AUTH_OFF)

        Language.setProfile(null)
        val en = model().sections.first { it.id == "time-zone" }
        assertEquals(TimeZoneDefinition.ZONE, en.title)
        assertEquals("Home Assistant's time zone", TimeZoneDefinition.HOME_ASSISTANT)
        assertEquals("Aqara settings", AqaraS1Plus.SETTINGS_TITLE)
        assertEquals("Starting" to "The panel reads the zone it keeps.", TimeZoneChoices.kept(""))
    }
}
