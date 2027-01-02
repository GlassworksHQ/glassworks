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

    /** As a version before Sleep mode wrote it, the switch for waking first. */
    private fun SettingsBackup.old() = SettingsBackup(name, "1.2.0", savedMs,
        entries.filter { it.key !in setOf("sleep_mode", "dim_brightness") }.sortedByDescending { it.key == CoreSettings.WAKE_KEY })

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

    private fun does() = core.sections().getValue(SettingsPlace.SCREEN).items.filterIsInstance<SettingsItem.Choice>().single { it.copyKey == "sleep_mode" }.value()

    /** What the screen did is what it does, whatever this panel did before. Copying between panels: panels-core.test.mjs. */
    @Test fun afterARestoreTheScreenDoesWhatTheFilesDid() {
        val sources = listOf(
            Triple("presence", 0, true), Triple("always", 300, true), Triple("presence", 300, true), Triple("presence", 300, false),
            Triple("dim", 300, true), Triple("dim", 0, true),
        )
        val targets = listOf("always" to 120, "presence" to 120, "dim" to 120, "always" to 0, "presence" to 0)
        val wrong = ArrayList<String>()
        for (before in listOf(true, false)) for ((mode, idle, wake) in sources) {
            if (before && mode == "dim") continue // 1.2.0 had none
            for ((onto, had) in targets) {
                panel(mode, idle, wake)
                val did = does()
                val file = backup().let { if (before) it.old() else it }
                panel(onto, had)
                restore(file)
                if (does() != did) wrong += "${if (before) "1.2.0" else "1.3"} $mode $idle $wake onto $onto $had: ${does()}, not $did"
            }
        }
        assertEquals(emptyList<String>(), wrong)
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
            assertEquals("on onto $target", "none", does())
        }
        assertTrue("nothing to change between the same", panel("presence", idle = 300).let { restore(off) }.isEmpty())
    }

    /** As 1.2.0's own Manage page sends them, in either order. Home Assistant's Screen mode is what's saved. A screen that stays on hears no Never, which it shows already. */
    @Test fun neverFromAnOlderPanelIsNoneForHomeAssistantToo() {
        val never = CoreSettings.IDLE_KEY to "0"
        for (wake in listOf(null, "on", "off")) for (target in listOf("presence", "dim")) {
            val sent = listOfNotNull(never, wake?.let { CoreSettings.WAKE_KEY to it })
            for (order in listOf(sent, sent.reversed())) {
                panel(target)
                for ((key, value) in order) assertEquals("$key onto $target", 200, requests.post("screen", key, value).status)
                assertEquals("$order onto $target", "always" to "none", prefs.screenMode to does())
            }
        }
        panel("always", idle = 0)
        for ((key, value) in listOf(CoreSettings.IDLE_KEY to "300", CoreSettings.WAKE_KEY to "on")) requests.post("screen", key, value)
        assertEquals("a time still takes it out of None", "presence" to "off", prefs.screenMode to does())
    }

    /** Restoring Sleep mode = Off onto a panel that can't wake itself or locks its screen asks first. */
    @Test fun restoringScreenOffAsksFirstWhenTheTargetCannotWakeItselfOrHasAScreenLock() {
        panel("presence", idle = 120)
        val offBackup = (SettingsBackup.read(backup().write()) as SettingsBackup.Read.Ok).backup
        panel("always", idle = 120)

        fun planOn(target: CoreSettings): SettingsBackup.Row {
            val req = SettingsRequests({ mapOf(CoreSettings.SCREEN to target.apiRows()) }) { listOf(target.sections().getValue(SettingsPlace.SCREEN)) }
            return offBackup.plan(req.host.status()).rows.single { it.entry.key == CoreSettings.SLEEP_KEY }
        }

        val normal = planOn(core)
        assertEquals("touch + presence panel needs no question", null, normal.ask)

        val wakeBlockedTarget = CoreSettings(
            prefs, "1.3", status = { "" }, deviceSettings = null, licences = SettingsItem.Link("", "") {},
            hardware = ScreenHardware(ScreenHardware.Presence.Sensor(ranged = true), light = true, touch = true),
            wakeBlocked = { true },
        )
        assertTrue("wake-blocked panel asks before turning screen off", planOn(wakeBlockedTarget).ask != null)

        val lockedTarget = CoreSettings(
            prefs, "1.3", status = { "" }, deviceSettings = null, licences = SettingsItem.Link("", "") {},
            hardware = ScreenHardware(ScreenHardware.Presence.Sensor(ranged = true), light = true, touch = true),
            screenLock = { true },
        )
        assertTrue("screen-locked panel asks before turning screen off", planOn(lockedTarget).ask != null)

        val touchlessTarget = CoreSettings(
            prefs, "1.3", status = { "" }, deviceSettings = null, licences = SettingsItem.Link("", "") {},
            hardware = ScreenHardware(ScreenHardware.Presence.None, light = false, touch = false),
        )
        assertTrue("touchless no-presence panel asks before turning screen off", planOn(touchlessTarget).ask != null)
    }
}
