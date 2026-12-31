package dev.glassworks.shellyxl.relay

import dev.glassworks.i18n.Language
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** The relay page's words (relay/en.json) in German and back; Home Assistant's select options stay English. */
class RelayWordsTest {
    @Before fun setUp() {
        Language.android = { Locale.US }
        Language.reset()
    }

    @After fun tearDown() {
        Language.android = { Locale.getDefault() }
        Language.reset()
    }

    @Test fun theModesAreTranslatedOnThePanelOnly() {
        Language.setProfile("de")
        assertEquals(listOf("button" to "Taste", "switch" to "Schalter", "relay" to "Relais"), ButtonMode.OPTIONS)
        assertEquals("Kurzes Drücken schaltet die LED um", ButtonMode.SWITCH.shownSummary)
        assertEquals("Home Assistant's Button N mode options", listOf("Button", "Switch", "Relay"), ButtonMode.LABELS)
        assertEquals(ButtonMode.RELAY, ButtonMode.fromLabel("Relay"))
        assertEquals("Relais", RelayDefinition.TITLE)

        Language.setProfile(null)
        assertEquals(listOf("button" to "Button", "switch" to "Switch", "relay" to "Relay"), ButtonMode.OPTIONS)
        assertEquals("Relay", RelayDefinition.TITLE)
    }
}
