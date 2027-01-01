/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import dev.glassworks.KioskPrefs
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.engine.Drawing
import dev.glassworks.i18n.Language
import dev.glassworks.manage.SettingsBackup
import dev.glassworks.manage.SettingsRequests
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.screen.SaverView
import dev.glassworks.screen.ScreenHardware
import dev.glassworks.theme.Themes
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What a backup of the app's own settings holds, and what its review says about them. The whole restore: ManageRestoreTest. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BackupTruthTest {
    private val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
    private var drawing: Drawing? = Drawing(null)
    private val core = CoreSettings(
        prefs, "1.3", status = { "" }, deviceSettings = null, licences = SettingsItem.Link("", "") {},
        hardware = ScreenHardware(ScreenHardware.Presence.Sensor(ranged = true), light = true, touch = true),
        dashboards = { listOf(Dashboard("wall-idle", "Idle")) }, drawing = { drawing }, screensavers = { listOf("photos" to "Photos") },
    )
    private val requests = SettingsRequests({ mapOf(CoreSettings.SCREEN to core.apiRows()) }) {
        core.sections().let { s -> listOf(SettingsPlace.DASHBOARD, SettingsPlace.SCREEN, SettingsPlace.APPEARANCE).map(s::getValue) }
    }

    @Before fun english() = Language.setProfile("en")
    @After fun reset() = Language.reset()

    private fun backup() = SettingsBackup.of(requests.host.status(), 0L)
    private fun SettingsBackup.plan() = (SettingsBackup.read(write()) as SettingsBackup.Read.Ok).backup.plan(requests.host.status())
    private fun SettingsBackup.says() = plan().rows.associate { it.label.substringAfter(" › ") to "${it.state} ${it.now} → ${it.then}" }

    /** Sets [rows] one after the other, as they stand in the file: also what 1.3.0-beta.1 and beta.2 do. */
    private fun set(rows: List<SettingsBackup.Row>) = rows.filter { it.item != null }.forEach { r ->
        SettingsChange.change(r.item!!, r.entry.value) { assertEquals(r.label, null, it) }
    }

    @Test fun anIdleTimeSetInHomeAssistantComesBack() {
        for (sec in listOf(5, 20, 45, 900, 3600)) {
            prefs.screenMode = "presence"
            prefs.idleOffSec = sec
            val file = backup()
            prefs.idleOffSec = 120
            set(file.plan().rows)
            assertEquals(sec, prefs.idleOffSec)
        }
        val much = SettingsBackup("", "", 0L, listOf(SettingsBackup.Entry("screen", CoreSettings.IDLE_KEY, "duration", "3601", "Idle timeout")))
        assertEquals(SettingsBackup.State.CANT, much.plan().rows.single { it.entry.key == CoreSettings.IDLE_KEY }.state)
    }

    /** They show only while a screensaver is picked, and were called settings the panel doesn't have. */
    @Test fun theScreensaversOwnSettingsAreListedWithTheirValues() {
        prefs.screenMode = "presence"
        prefs.screensaver = "photos"; prefs.screensaverSec = 300; prefs.approachKeepsSaver = true
        prefs.saverDashboard = "wall-idle"; prefs.saverView = "evening"; prefs.saverViewWidth = SaverView.Width.LARGE; prefs.saverViewClear = false
        val file = backup()
        assertTrue(prefs.resetSettings())
        drawing = null // not Vitro's yet: the file turns it on, and it starts with these
        val says = file.says()
        assertEquals("CHANGE None → Photos", says["Screensaver"])
        assertEquals("CHANGE After 1 minute → After 5 minutes", says["Start screensaver"])
        assertEquals("CHANGE Show the dashboard → Keep the screensaver", says["When someone walks up"])
        assertEquals("CHANGE None → Idle", says["Dashboard over the screensaver › Dashboard"])
        assertEquals("nothing set is said as that, not with the field's hint", "CHANGE Nothing set → evening", says["Dashboard over the screensaver › View"])
        set(file.plan().rows)
        assertEquals(emptyMap<String, String>(), file.says())
        assertEquals(listOf("photos", "300", "true", "wall-idle", "evening", "LARGE", "false"),
            listOf(prefs.screensaver, prefs.screensaverSec, prefs.approachKeepsSaver, prefs.saverDashboard, prefs.saverView, prefs.saverViewWidth, prefs.saverViewClear).map { it.toString() })
    }

    @Test fun brightnessByHandIsSaidToComeWithTheOthers() {
        prefs.autoBrightness = false
        prefs.manualBrightness = 0.4f
        val file = backup()
        prefs.autoBrightness = true
        assertEquals("WITH  → 40 %", file.says()["Brightness"])
        assertFalse("a panel that follows the room has none", backup().entries.any { it.key == "Brightness" })
        prefs.autoBrightness = false
        prefs.manualBrightness = 1f
        assertEquals("CHANGE 100 % → 40 %", file.says()["Brightness"])
    }

    @Test fun maxAutoBrightnessIsInTheFileAlsoWhileItsRowIsHidden() {
        prefs.maxBrightness = 0.2f
        prefs.autoBrightness = false
        val file = backup()
        prefs.maxBrightness = 1f
        assertEquals("CHANGE 100 % → 20 %", file.says()["Max auto brightness"])
        set(file.plan().rows)
        assertEquals(0.2f, prefs.maxBrightness, 0f)
    }

    /** Each custom color picks the Custom theme. The betas set what's in the file in its order, and older files have the theme first. */
    @Test fun theThemeIsSetAfterTheColorsWhateverTheFilesOrder() {
        for (theme in listOf("glassworks/dark", "aurora/light", "ha/auto", "custom/dark", "custom/light")) {
            prefs.customTheme = Themes.custom(Themes.Palette(0xfff97316.toInt(), 0xffdb2777.toInt(), 0xff101418.toInt()), Themes.Palette(0xff0f766e.toInt(), 0xffca8a04.toInt(), 0xfff6f4ef.toInt()))
            prefs.overlayTheme = theme
            val now = backup()
            assertEquals(CoreSettings.THEME_KEY, now.entries.last { it.section == CoreSettings.APPEARANCE }.key)
            val old = SettingsBackup(now.name, "1.3.0-beta.1", 0L, now.entries.sortedByDescending { it.key == CoreSettings.THEME_KEY })
            val read = (SettingsBackup.read(SettingsBackup("", "", 0L, old.entries.filter { it.section == "appearance" } + old.entries.filter { it.section != "appearance" }).write()) as SettingsBackup.Read.Ok).backup
            assertEquals("last of its own section, not of the file", 1, read.entries.indexOfLast { it.section != "appearance" }.compareTo(read.entries.indexOfFirst { it.key == CoreSettings.THEME_KEY }))
            for (file in listOf(now, old)) {
                prefs.customTheme = null
                prefs.overlayTheme = "aurora/dark"
                set(file.plan().rows)
                assertEquals(theme, prefs.overlayPick.id)
            }
        }
    }

    /** All panels' page of an older version copies in the order the panel lists. */
    @Test fun theApiListsTheThemeLastAndWhatTheIdleTimeTakes() {
        fun items(id: String) = JSONObject(requests.get().body.decodeToString()).getJSONArray("sections")
            .let { a -> (0 until a.length()).map(a::getJSONObject).single { it.getString("id") == id }.getJSONArray("items") }.let { a -> (0 until a.length()).map(a::getJSONObject) }
        assertEquals(CoreSettings.THEME_KEY, items("appearance").last().getString("key"))
        val idle = items("screen").single { it.getString("key") == CoreSettings.IDLE_KEY }
        assertEquals("0" to "3600", idle.getString("min") to idle.getString("max"))
        assertEquals("Nothing set", items("screen").single { it.getString("key") == "screensaver_view/view" }.getString("shown"))
        assertEquals("a blank that means something keeps its word", "Auto", items("dashboard").single { it.getString("key") == "Zoom" }.getString("shown"))
    }
}
