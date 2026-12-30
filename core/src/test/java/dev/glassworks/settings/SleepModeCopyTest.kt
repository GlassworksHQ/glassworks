/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.KioskPrefs
import dev.glassworks.i18n.Language
import dev.glassworks.manage.SettingsBackup
import dev.glassworks.manage.SettingsRequests
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.pane.copyKey
import dev.glassworks.screen.ScreenHardware
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Sleep mode (#5399) from one panel to another, in a backup and as All panels copies it (its plan: panels-core.test.mjs). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SleepModeCopyTest {
    private val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
    private val core = CoreSettings(
        prefs, "1.3", status = { "" }, deviceSettings = null, licences = SettingsItem.Link("", "") {},
        hardware = ScreenHardware(ScreenHardware.Presence.Sensor(ranged = true), light = true, touch = true),
    )
    private val requests = SettingsRequests({ mapOf(CoreSettings.SCREEN to core.apiRows()) }) { listOf(core.sections().getValue(SettingsPlace.SCREEN)) }

    @Before fun english() = Language.setProfile("en")
    @After fun reset() = Language.reset()

    /** A panel at [mode], with a time, the old switch and how dark Dim gets. */
    private fun panel(mode: String, idle: Int = 120, wake: Boolean = true, dim: Float = 0.05f) {
        prefs.screenMode = mode
        prefs.idleOffSec = idle
        prefs.wakeOnApproach = wake
        prefs.dimBrightness = dim
    }

    private fun backup() = SettingsBackup.of(requests.host.status(), 0L)

    /** Restores what the page ticks by itself, planned once and in the file's order, as ManageBackup does. */
    private fun restore(file: SettingsBackup): List<String> {
        val read = (SettingsBackup.read(file.write()) as SettingsBackup.Read.Ok).backup
        val rows = read.plan(requests.host.status()).rows
        assertEquals("one row each", rows.map { it.id }.distinct(), rows.map { it.id })
        assertEquals(emptyList<String>(), rows.filter { it.state != SettingsBackup.State.CHANGE }.map { it.label })
        for (r in rows) {
            var why: String? = "never answered"
            SettingsChange.change(r.item!!, r.entry.value) { why = it }
            assertEquals(r.label, null, why)
        }
        return rows.map { "${it.label}: ${it.now} → ${it.then}" }
    }

    /** As a version before Sleep mode wrote it. */
    private fun SettingsBackup.old() = SettingsBackup(name, "1.2.0", savedMs, entries.filter { it.key !in setOf("sleep_mode", "dim_brightness") })

    @Test fun aDimmingPanelsBackupBringsHowDarkItGetsToOneThatDoesNotDim() {
        for (level in listOf(0f, 0.2f)) for (target in listOf("presence", "always")) {
            panel("dim", idle = 300, dim = level)
            val file = backup()
            panel(target)
            restore(file)
            assertEquals("$level onto $target", listOf("dim", 300, level), listOf(prefs.screenMode, prefs.idleOffSec, prefs.dimBrightness))
        }
    }

    @Test fun copyingSetsHowDarkItGetsInAnyMode() {
        for (target in listOf("presence", "always")) for (first in listOf("sleep_mode" to "dim", "dim_brightness" to "0")) {
            panel(target)
            val both = listOf("sleep_mode" to "dim", "dim_brightness" to "0")
            for ((key, value) in listOf(first) + (both - first)) assertEquals("$key onto $target", 200, requests.post("screen", key, value).status)
            assertEquals("dim" to 0f, prefs.screenMode to prefs.dimBrightness)
        }
    }

    /** From long ago, a screen could turn off without waking for people. Its file says sleep mode off and the old switch off. */
    @Test fun theFilesSleepModeWinsOverItsOldRows() {
        panel("presence", idle = 300, wake = false)
        val file = backup()
        assertEquals(listOf("off", "off"), listOf("sleep_mode", CoreSettings.WAKE_KEY).map { k -> file.entries.single { it.key == k }.value })
        for (target in listOf("always", "dim")) {
            panel(target)
            restore(file)
            assertEquals(target, "presence" to 300, prefs.screenMode to prefs.idleOffSec)
        }
        panel("always")
        val on = backup()
        panel("presence", idle = 300)
        restore(on)
        assertEquals("its time is left for when it sleeps again", "always" to 300, prefs.screenMode to prefs.idleOffSec)
    }

    @Test fun aFileFromBeforeSleepModeMeansWhatThatPanelDid() {
        panel("presence", idle = 300)
        val off = backup().old()
        for (target in listOf("dim", "always", "presence")) {
            panel(target)
            val changed = restore(off)
            assertEquals("off onto $target", "presence" to 300, prefs.screenMode to prefs.idleOffSec)
            assertEquals("the page says so", target != "presence", changed.any { it.startsWith("Screen › Sleep mode") })
        }
        panel("always")
        val on = backup().old()
        for (target in listOf("dim", "presence")) {
            panel(target)
            restore(on)
            assertEquals("on onto $target", "none", core.sections().getValue(SettingsPlace.SCREEN).items.filterIsInstance<SettingsItem.Choice>().single { it.copyKey == "sleep_mode" }.value())
        }
        assertTrue("nothing to change between the same", panel("presence", idle = 300).let { restore(off) }.isEmpty())
    }
}
