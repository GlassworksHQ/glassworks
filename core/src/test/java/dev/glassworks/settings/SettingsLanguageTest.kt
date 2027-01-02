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
import dev.glassworks.ui.Uplight
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsLanguageTest {
    private val bakeOn = Uplight.bakeOn
    @Before fun lightInPlace() { Uplight.bakeOn = { it.run() } }
    @After fun reset() { Language.reset(); Uplight.bakeOn = bakeOn }

    @Test fun openMenuKeepsTheSelectedPageAndUpdatesRetainedControls() {
        Language.setProfile("en")
        val menu = KioskSettingsOverlay(RuntimeEnvironment.getApplication())
        val master = SettingsItem.Switch("", "", { true }) { _, done -> done(null) }
        fun model() = KioskSettingsOverlay.Model(listOf(
            SettingsSection("screen", settingsText("settings.screen.title"), emptyList()),
            SettingsSection("sound", CoreSettings.SOUND_TITLE, listOf(SettingsItem.Note { CoreSettings.MUTE_DETAIL }), master = master),
        ), "1.2")
        fun has(text: String) = ArrayList<View>().also {
            menu.findViewsWithText(it, text, View.FIND_VIEWS_WITH_TEXT)
        }.isNotEmpty()

        menu.reload = ::model
        menu.show(model())
        menu.previewSection("sound")
        assertTrue(has("Done"))
        val toggle = requireNotNull(menu.findViewWithTag<View>(master))
        assertEquals("Sound", toggle.contentDescription)
        val redraw = menu::languageChanged
        Language.addListener(redraw)
        try {
            Language.setProfile("de")
            assertTrue(has("Fertig"))
            assertTrue(has("Einstellungen"))
            assertTrue(has("Kritische Benachrichtigungen"))
            assertEquals("Ton", toggle.contentDescription)
            assertFalse(has("Done"))
            Language.setProfile("en")
            assertTrue(has("Done"))
            assertEquals("Sound", toggle.contentDescription)
            assertFalse(has("Fertig"))
        } finally {
            Language.removeListener(redraw)
        }
    }

    @Test fun rebuildingSectionsChangesLabelsButKeepsCopyKeysAndValues() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        prefs.screenMode = "dim"
        val core = settings(prefs)
        fun keys() = core.sections().mapValues { (_, section) -> ManageApi.copyItems(section).filterNot { it.item is SettingsItem.Action }.map { it.key } }

        Language.setProfile("en")
        val english = keys()
        assertEquals("After 1 minute", CoreSettings.afterIdle(60))
        Language.setProfile("de-CH")
        assertEquals(english, keys())
        val screen = core.sections().getValue(SettingsPlace.SCREEN)
        assertEquals("Bildschirm", screen.title)
        val row = ManageApi.copyItems(screen).single { it.key == "Turn off when idle" }
        assertEquals("Inaktivitätszeit", row.path)
        val idle = row.item as SettingsItem.Duration
        assertEquals("Nie", idle.shown(0))
        assertEquals("Nach 1 Minute", idle.shown(60))
        assertEquals("Nach 2 Minuten", idle.shown(120))
        assertEquals("2 Browseransichten", VitroDrawingRows.browserViews(2))
        Language.setProfile("en")
        assertEquals("Screen", core.sections().getValue(SettingsPlace.SCREEN).title)
        assertEquals("After 2 minutes", idle.shown(120))
    }

    @Test fun screensaverIsOptInAndManageUsesTheSameIdAndDurationAsThePanel() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        val core = settings(prefs) { listOf("photos" to "Photos") }
        fun screen() = core.sections().getValue(SettingsPlace.SCREEN)
        val requests = SettingsRequests { listOf(screen()) }
        fun selected() = (screen().items.filterIsInstance<SettingsItem.Choice>().first { it.options().any { pair -> pair.first == "photos" } }).value()
        assertEquals("", selected())
        assertFalse("screensaver_after" in requests.items("screen"))
        assertEquals(404, requests.post("screen", "screensaver_after", "30").status)
        Language.setProfile("de")
        assertEquals("Bildschirmschoner", requests.items("screen").getValue("screensaver").getString("path"))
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

    @Test fun whatWalkingUpDoesIsAskedOnlyWhereItDoesSomething() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        var senses: ScreenHardware.Presence = ScreenHardware.Presence.Sensor(ranged = false)
        fun shown() = "screensaver_approach" in requests(prefs) { senses }.items("screen")
        prefs.screenMode = "presence"
        assertFalse("no screensaver", shown())
        prefs.screensaver = "photos"
        assertTrue(shown())
        assertFalse("the dashboard, as ever", prefs.approachKeepsSaver)
        assertEquals(200, requests(prefs) { senses }.post("screen", "screensaver_approach", "saver").status)
        assertTrue(prefs.approachKeepsSaver)
        assertEquals(422, requests(prefs) { senses }.post("screen", "screensaver_approach", "both").status)
        senses = ScreenHardware.Presence.None
        assertFalse("nothing senses anyone", shown())
        senses = ScreenHardware.Presence.Sensor(ranged = false)
        prefs.screenMode = "always"
        assertFalse("the screen doesn't follow presence", shown())
        prefs.screensaver = ""
        assertFalse(prefs.approachKeepsSaver)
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
        assertTrue("amber", notes().single { it.title() == "Screensaver won't show" }.fixable())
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

    /** Manage's requests to a panel that has a screensaver, and senses people as [presence] says. */
    private fun requests(prefs: KioskPrefs, presence: () -> ScreenHardware.Presence) = SettingsRequests {
        listOf(settings(prefs, presence()) { listOf("photos" to "Photos") }.sections().getValue(SettingsPlace.SCREEN))
    }

    private fun settings(
        prefs: KioskPrefs,
        presence: ScreenHardware.Presence = ScreenHardware.Presence.Sensor(ranged = true),
        dashboards: List<Dashboard> = listOf(Dashboard("house-panel", "House")),
        drawing: () -> dev.glassworks.engine.Drawing? = { null },
        providers: () -> List<Pair<String, String>> = { emptyList() },
    ) = CoreSettings(
        prefs, "1.2", status = { "" }, deviceSettings = null,
        screensavers = providers,
        licences = SettingsItem.Link("", "") {},
        hardware = ScreenHardware(presence, light = true, touch = true),
        dashboards = { dashboards },
        drawing = drawing,
    )

    private fun SettingsRequests.items(section: String): Map<String, JSONObject> {
        val response = get()
        assertEquals(200, response.status)
        fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
        val sections = JSONObject(response.body.decodeToString()).getJSONArray("sections")
        val rows = sections.objects().single { it.getString("id") == section }.getJSONArray("items")
        return rows.objects().associateBy { it.getString("key") }
    }

    @Test fun postUsesTheKeyReadBeforeTheLanguageChanged() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        prefs.screenMode = "always"
        val core = settings(prefs)
        val requests = SettingsRequests({ mapOf(CoreSettings.SCREEN to core.apiRows()) }) { listOf(core.sections().getValue(SettingsPlace.SCREEN)) }
        Language.setProfile("en")
        val key = requests.items("screen").getValue("Turn off when idle").getString("key")
        Language.setProfile("de")
        assertEquals("Inaktivitätszeit", requests.items("screen").getValue(key).getString("path"))
        val result = requests.post("screen", key, "120")
        assertEquals(200, result.status)
        assertTrue(JSONObject(result.body.decodeToString()).getBoolean("ok"))
        assertEquals(120, prefs.idleOffSec)
        assertEquals("presence", prefs.screenMode)
        val german = requests.items("screen").getValue(key)
        assertEquals("Nach 2 Minuten", german.getString("shown"))
        Language.setProfile("en")
        assertEquals(200, requests.post("screen", german.getString("key"), "60").status)
        assertEquals(60, prefs.idleOffSec)
    }

    /** The keys from before Sleep mode (#5399), which the API, a backup and an older panel use: they read and set what they did. */
    @Test fun theOldSleepKeysStillReadAndSetWhatTheyDid() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        val core = settings(prefs)
        val requests = SettingsRequests({ mapOf(CoreSettings.SCREEN to core.apiRows()) }) { listOf(core.sections().getValue(SettingsPlace.SCREEN)) }
        fun set(key: String, value: String) = assertEquals("$key $value", 200, requests.post("screen", key, value).status)
        fun read() = requests.items("screen").let { rows -> listOf(IDLE, WAKE, "sleep_mode").map { rows.getValue(it).getString("value") } }
        Language.setProfile("en")

        assertEquals("a fresh panel", listOf("0", "off", "none"), read())
        set(IDLE, "60")
        assertEquals("presence" to 60, prefs.screenMode to prefs.idleOffSec)
        assertEquals(listOf("60", "on", "off"), read())
        set(WAKE, "off")
        assertEquals("always", prefs.screenMode)
        set(WAKE, "on")
        assertEquals("presence", prefs.screenMode)
        set(IDLE, "0")
        assertEquals("none", read().last())
        set("sleep_mode", "dim")
        set(IDLE, "300")
        set(WAKE, "on")
        assertEquals("neither takes it out of Dim", "dim" to 300, prefs.screenMode to prefs.idleOffSec)
        for (mode in listOf("none", "off", "dim")) {
            set("sleep_mode", mode)
            set(RETURN, "off")
            assertFalse("the page hides it with None, the API doesn't: $mode", prefs.returnToDashboardOnIdle)
            set(RETURN, "on")
            assertTrue(prefs.returnToDashboardOnIdle)
        }
        val keys = ManageApi.copyItems(ManageApi.copySections(requests.host.status()).single()).map { it.key }
        assertEquals("each key once", keys.distinct(), keys)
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
        Language.setProfile("de")
        assertTrue(CoreSettings.VITRO_OFF_NOTICE.contains("Einstellungen → Home Assistant & Dashboard"))
        assertEquals(200, requests.post("labs", row.getString("key"), "on").status)
        assertTrue(prefs.vitroEnabled)
        assertEquals("on", requests.items("labs").getValue("Vitro renderer").getString("value"))
        assertEquals(404, requests.post("labs", "Full screen", "off").status)
    }

    @Test fun javaScriptInCardsIsOfferedWhereTheAppCanRunItAndStaysOffUntilSomeoneTurnsItOn() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        var drawing: dev.glassworks.engine.Drawing? = null
        val core = settings(prefs, drawing = { drawing })
        val requests = SettingsRequests { core.sections().values.toList() }
        fun row() = requests.items("labs")["card_scripts"]
        assertFalse(prefs.cardScripts)
        prefs.vitroEnabled = true
        assertNull("nothing says this app has the engine", row())
        drawing = dev.glassworks.engine.Drawing(null)
        assertNull("an app without it", row())
        drawing = dev.glassworks.engine.Drawing(null, cardScripts = true)
        val row = row()!!
        assertEquals("JavaScript in button-card (Labs)", row.getString("path"))
        assertEquals("off", row.getString("value"))
        assertTrue(row.getBoolean("restarts"))
        assertEquals(200, requests.post("labs", row.getString("key"), "on").status)
        assertTrue(prefs.cardScripts)
        drawing = null
        assertEquals("one that's on can always be turned off", "on", row()!!.getString("value"))
        prefs.vitroEnabled = false
        assertNull("the browser runs them anyway", row())
    }

    @Test fun translatedDashboardChoicesStayDistinctWithoutChangingTheirIds() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication()).apply {
            urlSetting = "http://homeassistant.local:8123/custom-view"
        }
        val core = settings(prefs, dashboards = listOf(
            Dashboard("dashboard-wall", "Standard"), Dashboard("office", "Benutzerdefiniert"),
        ))
        val requests = SettingsRequests { core.sections().values.toList() }
        Language.setProfile("de")
        val options = requests.items("dashboard").getValue("Dashboard").getJSONArray("options")
        fun column(i: Int) = (0 until options.length()).map { options.getJSONArray(it).getString(i) }
        assertEquals(listOf("Default", "Standard", "Benutzerdefiniert", "Custom"), column(0))
        assertEquals(listOf("Standard", "Standard (dashboard-wall)", "Benutzerdefiniert (office)", "Benutzerdefiniert"), column(1))
    }

    @Test fun dashboardOptionsAndMachineValuesStayStableWhileLabelsChange() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication()).apply {
            urlSetting = "http://homeassistant.local:8123/house-panel"
            screenRotation = ScreenRotation.LANDSCAPE
            presenceRangeM = 1.5f
        }
        val core = settings(prefs)
        val requests = SettingsRequests { core.sections().values.toList() }
        fun ids(row: JSONObject): List<String> {
            val options = row.getJSONArray("options")
            return (0 until options.length()).map { options.getJSONArray(it).getString(0) }
        }
        Language.setProfile("en")
        val english = requests.items("screen")
        val dashboard = requests.items("dashboard").getValue("Dashboard")
        assertEquals(listOf("Default", "House"), ids(dashboard))
        assertEquals("House", dashboard.getString("value"))
        assertEquals("landscape", english.getValue("Rotation").getString("value"))
        assertEquals("1.5", english.getValue("Presence range").getString("value"))
        Language.setProfile("de")
        val german = requests.items("screen")
        val translated = requests.items("dashboard").getValue("Dashboard")
        assertEquals(ids(dashboard), ids(translated))
        assertEquals("House", translated.getString("value"))
        assertEquals("the row names it in German; Home Assistant's select keeps its English", "Standard",
            translated.getJSONArray("options").getJSONArray(0).getString(1))
        assertEquals(english.mapValues { it.value.getString("value") }, german.mapValues { it.value.getString("value") })
        assertEquals(ids(english.getValue("Rotation")), ids(german.getValue("Rotation")))
        assertEquals("Querformat", german.getValue("Rotation").getString("shown"))
        assertEquals("Bis zu 1,5 m", german.getValue("Presence range").getString("shown"))
    }

    private companion object {
        const val IDLE = "Turn off when idle"
        const val WAKE = "Wake when someone's near"
        const val RETURN = "Return to dashboard when idle"
    }
}
