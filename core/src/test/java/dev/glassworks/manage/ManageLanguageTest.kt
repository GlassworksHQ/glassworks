/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.i18n.Language
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class ManageLanguageTest {
    private val android = Language.android
    private val pages = ManagePages()
    private val viewer = ManagePages.Viewer("Alex", "")
    private val status = PanelStatus("Glassworks Panel", "Android", "1.2", 0L, null, emptyList(), emptyList(), emptyList(), emptyList())

    @After fun restore() {
        Language.android = android
        Language.reset()
    }

    @Test fun germanOverviewUsesSingularAndPluralDays() {
        Language.setProfile("de-CH")
        val actions = object : PanelActions {
            override val canReboot = false
            override fun reloadDashboard() = null
            override fun restartApp() = null
            override fun reboot() = null
            override fun checkForUpdates() = null
        }
        fun overview(hours: Int) = pages.overview(status.copy(uptimeMs = hours * 3_600_000L), viewer, actions, null)
        assertTrue(overview(26).contains("seit 1 Tag, 2 Std. in Betrieb"))
        assertTrue(overview(48).contains("seit 2 Tagen, 0 Std. in Betrieb"))
    }

    @Test fun germanPagesKeepOnlyRawLogFieldsInEnglish() {
        Language.setProfile("de")
        val entry = LogEntry(0L, LogEntry.Level.INFO, "Screen", "Display turned off")
        val log = pages.log(status, viewer, listOf(entry), LogEntry.Level.INFO, "")
        assertTrue(log.contains("""<html lang="de">"""))
        assertTrue(log.contains("""<h1 class="ph">Protokoll</h1>"""))
        // A known source in the panel's language; the line itself stays the log's English.
        assertTrue(log, log.contains("""<time>${pages.time(0L)}</time><b>Bildschirm</b><span lang="en">Display turned off</span>"""))
        // A source the page has no word for shows as the log has it, marked English.
        val other = pages.log(status, viewer, listOf(LogEntry(0L, LogEntry.Level.INFO, "Gecko", "x")), LogEntry.Level.INFO, "")
        assertTrue(other, other.contains("""<b lang="en">Gecko</b>"""))
        assertTrue(pages.log(status, viewer, emptyList(), LogEntry.Level.INFO, "").contains("Noch keine Einträge."))
        assertTrue(pages.security(status, viewer, emptyList(), "", null).contains("Wer dieses Panel verwalten darf und welche Sicherheitsaktionen es gibt."))
        assertTrue(pages.about(status, viewer).contains("Dieses Panel und seine Software."))
    }

    /** The Log's search finds a source by the word the page shows for it, and by its stored English name. */
    @Test fun logSearchFindsASourceByItsShownWordAndItsEnglishName() {
        val dir = java.nio.file.Files.createTempDirectory("log").toFile()
        val now = 1_800_000_000_000L
        val log = ManageLog(dir, clock = { now })
        log.append(LogEntry(now - 2_000, LogEntry.Level.INFO, LogSource.SCREEN, "dimmed"))
        log.append(LogEntry(now - 1_000, LogEntry.Level.INFO, LogSource.WIFI, "connected"))
        Language.android = { Locale.US }
        Language.setProfile("de")
        assertEquals(listOf("dimmed"), log.read(search = "bildschirm").map { it.text })
        assertEquals("the stored English name still finds it", listOf("dimmed"), log.read(search = "Screen").map { it.text })
        assertEquals(listOf("connected"), log.read(search = "WLAN").map { it.text })
        Language.setProfile(null)
        assertEquals("an English panel doesn't match the German word", emptyList<String>(), log.read(search = "Bildschirm").map { it.text })
        dir.deleteRecursively()
    }

    @Test fun signedInOverviewShowsTheHostWithoutItsPort() {
        fun detail(base: String) = AppManage.haTile(base, connected = true, seen = true, signInMissing = false).detail
        assertEquals("[2001:db8::1]", detail("https://[2001:db8::1]"))
        assertEquals("[2001:db8::1]", detail("http://[2001:db8::1]:8123"))
        assertEquals("homeassistant.local", detail("http://homeassistant.local:8123"))
    }

    @Test fun overviewTilesFollowThePanelLanguageAndNumberFormat() {
        fun memory() = AppManage.memoryTile(4_000_000_000L, 1_500_000_000L)
        Language.setProfile("en")
        assertEquals(Tile("Memory", "2.5 of 4 GB", "Free 1.5 GB", null), memory())
        assertEquals(Tile("Network", "Wired", "192.0.2.20", Tile.Tone.OK, inFile = "Connected"), AppManage.wiredTile("192.0.2.20"))
        Language.setProfile("de")
        assertEquals(Tile("Arbeitsspeicher", "2,5 von 4 GB", "1,5 GB frei", null), memory())
        assertEquals("Verbunden", AppManage.wiredTile("192.0.2.20").inFile)
        assertEquals("Unbekannt", AppManage.engineTile("").value)
        assertEquals(
            Tile("Engine", "GeckoView 159", "Vitro wurde nach Abstürzen deaktiviert", Tile.Tone.PROBLEM, "/dashboard"),
            AppManage.engineTile("GeckoView 159.0", vitroTurnedOff = true),
        )
    }

    @Test fun missingSettingKeepsItsStatusAndJsonFields() {
        val requests = SettingsRequests { emptyList() }
        fun check(language: String, expected: String) {
            Language.setProfile(language)
            val response = requests.post("screen", "Unknown setting", "on")
            assertEquals(404, response.status)
            val body = JSONObject(response.body.decodeToString())
            assertEquals(setOf("missing", "problem", "code"), body.keys().asSequence().toSet())
            assertEquals(true, body.get("missing"))
            assertEquals("setting_missing", body.getString("code"))
            assertEquals(expected, body.getString("problem"))
        }
        check("en", "This panel doesn't have that setting.")
        check("de", "Dieses Panel hat diese Einstellung nicht.")
    }

    @Test fun usbResultReadsTheLanguageWhenTheNoticeIsShown() {
        Language.setProfile("en")
        val result = ManageUsbDebugging.Result.REMOVED
        assertEquals("Removed. That computer can't get in the next time it connects.", result.text)
        Language.setProfile("de")
        assertEquals("removed", result.key)
        assertEquals("Entfernt. Bei der nächsten Verbindung erhält dieser Computer keinen Zugriff mehr.", result.text)
    }

    @Test fun nextRequestUsesThePanelLanguageIncludingTheScript() {
        Language.android = { Locale.US }
        Language.reset()
        fun page() = pages.panels(status, viewer, "http://homeassistant.local", "")

        assertTrue(page().contains("All panels"))
        assertEquals("Restart app", OverviewAction.RESTART.label)
        Language.setProfile("de-CH")
        val html = page()
        assertTrue(html.contains("""<html lang="de">"""))
        assertTrue(html.contains("Alle Panels"))
        assertTrue(html.contains("Einstellungen kopieren"))
        assertEquals("App neu starten", OverviewAction.RESTART.label)
        val same = panelWords().getJSONObject("same")
        assertEquals("{count} Einstellung ist bereits gleich.", same.getString("one"))
        assertEquals("{count} Einstellungen sind bereits gleich.", same.getString("other"))
        Language.setProfile("qaa") // Reserved for private use, so adding a translation cannot change this test.
        assertTrue(page().contains("Copy settings"))
        assertEquals("Restart app", OverviewAction.RESTART.label)
    }
}
