/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.view.View
import dev.glassworks.KioskPrefs
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.i18n.Language
import dev.glassworks.manage.ManageApi
import dev.glassworks.manage.SettingsRequests
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.pane.SettingsSection
import dev.glassworks.screen.ScreenHardware
import dev.glassworks.screen.ScreenRotation
import org.json.JSONArray
import org.json.JSONObject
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

    @Test fun screensaverIsOptInAndManageUsesTheSameIdAndDurationAsThePanel() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        val core = settings(prefs) { listOf("photos" to "Photos") }
        fun screen() = core.sections().getValue(SettingsPlace.SCREEN)
        val requests = SettingsRequests { listOf(screen()) }
        fun selected() = (screen().items.filterIsInstance<SettingsItem.Choice>().first { it.options().any { pair -> pair.first == "photos" } }).value()
        assertEquals("", selected())
        assertFalse("screensaver_after" in requests.items("screen"))
        assertEquals(404, requests.post("screen", "screensaver_after", "30").status)
        assertEquals(200, requests.post("screen", "screensaver", "photos").status)
        assertEquals("photos", selected())
        assertEquals("shorter than the idle timeout's default (#2929)", 60, prefs.screensaverSec)
        assertTrue(prefs.screensaverSec < prefs.idleOffSec)
        assertTrue("screensaver_after" in requests.items("screen"))
        assertEquals(422, requests.post("screen", "screensaver", "missing").status)
        assertEquals("photos", selected())
        assertEquals(200, requests.post("screen", "screensaver_after", "30").status)
        assertEquals(30, prefs.screensaverSec)
        assertEquals("always", prefs.screenMode)
        assertEquals(200, requests.post("screen", "screensaver", "").status)
        assertEquals("", selected())
        assertFalse("screensaver_after" in requests.items("screen"))
    }

    /** #2929: the Screen page (the panel's and Manage's) says when the screen turns off before the screensaver starts, and only then. */
    @Test fun aScreensaverTheScreenOffBeatsIsFlagged() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        val core = settings(prefs) { listOf("photos" to "Photos") }
        Language.setProfile("en")
        fun notes() = core.sections().getValue(SettingsPlace.SCREEN).items.filterIsInstance<SettingsItem.Info>()
        fun flagged() = notes().any { it.title() == "Screensaver won't show" }
        prefs.screensaver = "photos"
        prefs.screenMode = "presence"
        prefs.idleOffSec = 120
        prefs.screensaverSec = 60
        assertFalse("off after the screensaver starts", flagged())
        prefs.screensaverSec = 120
        assertTrue("both at once: off first", flagged())
        assertTrue("amber", notes().single().fixable())
        prefs.idleOffSec = 30 // the Panel night mode blueprint's night
        assertTrue(flagged())
        prefs.idleOffSec = 0
        assertFalse("never off", flagged())
        prefs.idleOffSec = 30
        prefs.screenMode = "always"
        assertFalse("never off in always", flagged())
        prefs.screenMode = "presence"
        prefs.screensaver = ""
        assertFalse("no screensaver", flagged())
    }

    private fun settings(prefs: KioskPrefs, providers: () -> List<Pair<String, String>> = { emptyList() }) = CoreSettings(
        prefs, "1.2", status = { "" }, deviceSettings = null,
        screensavers = providers,
        licences = SettingsItem.Link("", "") {},
        hardware = ScreenHardware(ScreenHardware.Presence.Sensor(ranged = true), light = true, touch = true),
        dashboards = { listOf(Dashboard("house-panel", "House")) },
    )

    private fun SettingsRequests.items(section: String): Map<String, JSONObject> {
        val response = get()
        assertEquals(200, response.status)
        fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
        val sections = JSONObject(response.body.decodeToString()).getJSONArray("sections")
        val rows = sections.objects().single { it.getString("id") == section }.getJSONArray("items")
        return rows.objects().associateBy { it.getString("key") }
    }

    @Test fun vitroKeepsItsV1CopyAddressAcrossLanguagesAndMovesItsNoticeToDashboard() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        val core = settings(prefs)
        val requests = SettingsRequests { core.sections().values.toList() }
        Language.setProfile("en")
        val row = requests.items("labs").getValue("Vitro renderer")
        assertEquals("Vitro (Beta)", row.getString("path"))
        assertEquals("off", row.getString("value"))
        assertTrue(row.getBoolean("restarts"))
        assertFalse("listed once", "Vitro renderer" in requests.items("dashboard"))
        assertEquals(200, requests.post("labs", row.getString("key"), "on").status)
        assertTrue(prefs.vitroEnabled)
        assertEquals("on", requests.items("labs").getValue("Vitro renderer").getString("value"))
        assertEquals(404, requests.post("labs", "Full screen", "off").status)
    }

}
