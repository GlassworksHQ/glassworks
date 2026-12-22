package dev.glassworks.s1.base

import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** The wall base's page in words (#212). */
class WallBasePageTest {
    private val three = BaseLayout(BaseKind.SWITCH, listOf(1, 2, 3))

    @Before fun english() {
        Language.android = { Locale.US }
        Language.reset()
    }

    @After fun back() {
        Language.android = { Locale.getDefault() }
        Language.reset()
    }

    @Test fun theStatusLineSaysWhichBaseAndHow() {
        assertEquals("Connected · over the panel's serial port" to true, WallBasePage.status(three, BaseBackend.UART))
        assertEquals("Connected · through Aqara's service" to true, WallBasePage.status(BaseLayout(BaseKind.ETHERNET), BaseBackend.LOCALSERVICE))
        assertEquals("No base connected" to false, WallBasePage.status(BaseLayout.NONE, BaseBackend.UART))
        assertEquals("Looking for a base · over the panel's serial port" to false, WallBasePage.status(null, BaseBackend.UART))
    }

    @Test fun aSwitchBaseHasFourTilesAndNoEnergyYet() {
        val t = WallBasePage.strip(three, "0.0.0_0034", 0, 12.43f)
        assertEquals(listOf("Base", "Firmware", "Protection", "Power"), t.map { it.name })
        assertEquals(listOf("Switch", "0.0.0_0034", "Normal", "12.4"), t.map { it.value })
        assertEquals("energy waits for a real base to settle its unit (#216)", listOf("3 channels", "From the base", "No overload", ""), t.map { it.detail })
        assertEquals(listOf("Base", "Firmware"), WallBasePage.strip(BaseLayout(BaseKind.ETHERNET), null, null, null).map { it.name })
    }

    @Test fun aButtonsLastPress() {
        val now = 1_000_000_000L
        assertEquals("Not pressed yet", WallBasePage.press(null, now))
        assertEquals("Double · just now", WallBasePage.press("double" to now - 20_000, now))
        assertEquals("Long press · 2 min ago", WallBasePage.press("long" to now - 120_000, now))
        val older = WallBasePage.press("single" to now - 7_200_000, now)
        assertTrue("an older press has its time: $older", Regex("""Single · \d\d:\d\d""").matches(older))
        assertEquals("Overload" to "Power cut for safety", WallBasePage.protection(2))
    }

    @Test fun copyingAnotherPanelsSettingsNeverSwitchesARelay() {
        val rows = WallBasePage.relays(listOf(1, 2), { false }, { null }) { _, _ -> }
            .filterIsInstance<SettingsItem.Group>().flatMap { it.items }.filterIsInstance<SettingsItem.Switch>()
        assertEquals(2, rows.size)
        assertTrue(rows.all { it.perPanel })
    }

    /** On a German panel the page is in German; the relays keep their English keys, the same on every panel. */
    @Test fun inGermanTheRelaysKeepTheirEnglishKeys() {
        Language.setProfile("de")
        assertEquals("Verbunden · über die serielle Schnittstelle des Panels" to true, WallBasePage.status(three, BaseBackend.UART))
        assertEquals(listOf("Sockel", "Firmware", "Schutz", "Leistung"), WallBasePage.strip(three, null, 2, null).map { it.name })
        assertEquals("3 Kanäle", WallBasePage.strip(three, null, 0, null).first().detail)
        assertEquals("Doppelt · gerade eben", WallBasePage.press("double" to 1_000L, 1_000L))
        val sec = SettingsSection("wall-base", "Wandsockel", WallBasePage.relays(listOf(1, 2), { false }, { null }) { _, _ -> })
        val keyed = SettingsChange.keyed(sec)
        assertEquals(listOf("Relays and buttons/Relay 1", "Relays and buttons/Relay 2"), keyed.map { it.key })
        assertEquals(listOf("Relais und Tasten/Relais 1", "Relais und Tasten/Relais 2"), keyed.map { it.path })
        assertTrue(keyed.all { it.item is SettingsItem.Switch })

        Language.setProfile(null)
        assertEquals("1 channel", WallBasePage.strip(BaseLayout(BaseKind.SWITCH, listOf(1)), null, 0, null).first().detail)
    }
}
