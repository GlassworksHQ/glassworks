/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.Looper
import dev.glassworks.testing.RepoFiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The app's restart reopens it from an activity on screen in a process of its own (#1926): a generic app that isn't
 * the Home app had its alarm's start blocked by Android 10+, and closed when setup set Home Assistant's address.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RestartActivityTest {
    private val app = RuntimeEnvironment.getApplication()
    private var exits = 0

    private val defaultAlive = RestartActivity.alive
    private val defaultKill = RestartActivity.kill
    private val killed = mutableListOf<Int>()

    @Before fun fakes() {
        RestartActivity.exit = { exits++ }
        RestartActivity.kill = { killed += it }
    }

    @After fun restore() {
        RestartActivity.exit = { kotlin.system.exitProcess(0) }
        RestartActivity.alive = defaultAlive
        RestartActivity.kill = defaultKill
    }

    private val looper get() = shadowOf(Looper.getMainLooper())
    private fun waitFor(ms: Long) { looper.idleFor(java.time.Duration.ofMillis(ms)) }

    /** Started for the old process [pid], with [alive] saying whether it still runs. */
    private fun restartFor(pid: Int, alive: (Int) -> Boolean): Activity {
        RestartActivity.alive = alive
        return Robolectric.buildActivity(RestartActivity::class.java, RestartActivity.intent(app, Activity::class.java, pid, -1)).create().get()
    }

    /** The old process ends on its own: nothing starts until it has gone, and nothing is killed. */
    @Test fun itWaitsForTheOldProcessToGo() {
        var oldRuns = true
        val activity = restartFor(4242) { oldRuns }
        waitFor(1_000)
        assertNull(shadowOf(activity).nextStartedActivity)
        oldRuns = false
        waitFor(RestartActivity.POLL_MS)
        assertEquals(Activity::class.java.name, shadowOf(activity).nextStartedActivity?.component?.className)
        assertTrue(killed.isEmpty())
    }

    /** One that hangs is ended after WAIT_MS, and the app starts once it has gone, not before. */
    @Test fun aHangingOldProcessIsEndedThenWaitedFor() {
        var oldRuns = true
        val activity = restartFor(4242) { oldRuns }
        waitFor(RestartActivity.WAIT_MS + RestartActivity.POLL_MS)
        assertEquals(listOf(4242), killed)
        assertNull(shadowOf(activity).nextStartedActivity)
        oldRuns = false
        waitFor(RestartActivity.POLL_MS)
        assertEquals(Activity::class.java.name, shadowOf(activity).nextStartedActivity?.component?.className)
    }

    /** One that still shows after it was ended doesn't keep the app closed: it starts anyway, once. */
    @Test fun aProcessThatWontGoStillGetsTheAppBack() {
        val activity = restartFor(4242) { true }
        waitFor(RestartActivity.WAIT_MS + RestartActivity.KILL_WAIT_MS + 2 * RestartActivity.POLL_MS)
        assertEquals(listOf(4242), killed)
        assertEquals(Activity::class.java.name, shadowOf(activity).nextStartedActivity?.component?.className)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals(1, exits)
    }

    /** No process left to wait for (pid 0): it starts the app's activity at once, on a clean task, and ends. */
    @Test fun itReopensTheAppsActivityOnACleanTaskAndEnds() {
        val main = MainActivity::class.java
        RestartActivity.alive = { false }
        val controller = Robolectric.buildActivity(
            RestartActivity::class.java,
            RestartActivity.intent(app, main, pid = 0, orientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE),
        ).create()
        shadowOf(Looper.getMainLooper()).idle()
        val activity = controller.get()

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(main.name, started.component?.className)
        assertEquals(app.packageName, started.component?.packageName)
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        assertEquals(flags, started.flags and flags)
        assertTrue(activity.isFinishing)
        assertEquals(1, exits)
        // The way the app stood: no turn on a frame held to one orientation.
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activity.requestedOrientation)
    }

    /** Brought back by Android with no restart to finish (no activity named, or a saved state): it only ends. */
    @Test fun withoutARestartToFinishItStartsNothing() {
        val bare = Robolectric.buildActivity(RestartActivity::class.java, Intent(app, RestartActivity::class.java)).create().get()
        assertNull(shadowOf(bare).nextStartedActivity)
        assertTrue(bare.isFinishing)

        val again = Robolectric.buildActivity(RestartActivity::class.java, RestartActivity.intent(app, Activity::class.java, 0, -1))
            .create(Bundle()).get()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(shadowOf(again).nextStartedActivity)
        assertEquals(2, exits)
    }

    /** The app's side: the activity on screen starts it with this process's pid, and says so. */
    @Test fun startNamesTheActivityAndThisProcess() {
        val from = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertTrue(RestartActivity.start(from, Activity::class.java))
        val sent = shadowOf(from).nextStartedActivity
        assertEquals(RestartActivity::class.java.name, sent.component?.className)
        assertEquals(Activity::class.java.name, sent.getStringExtra(RestartActivity.EXTRA_ACTIVITY))
        assertEquals(android.os.Process.myPid(), sent.getIntExtra(RestartActivity.EXTRA_PID, 0))
    }

    /**
     * Another activity than the one it left: the mode changed, and Android ends the task that began at the old mode's launcher
     * entry within a second of that entry going off. The restart isn't in that task, or the app would close (#5530).
     */
    @Test fun aRestartIntoTheOtherModeHasATaskOfItsOwn() {
        class Other : Activity()
        val from = Robolectric.buildActivity(Activity::class.java).setup().get()
        val own = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        assertTrue(RestartActivity.start(from, Other::class.java))
        assertEquals(own, shadowOf(from).nextStartedActivity.flags and own)
        assertTrue(RestartActivity.start(from, Activity::class.java))
        assertEquals("any other restart stays in the app's task", 0, shadowOf(from).nextStartedActivity.flags and own)
    }

    @Test fun setupAloneGetsThePlainWindowAndStartsThePanelOnce() {
        val from = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertTrue(RestartActivity.start(from, MainActivity::class.java, opening = true))
        val sent = shadowOf(from).nextStartedActivity
        assertEquals(OpeningActivity::class.java.name, sent.component?.className)
        RestartActivity.alive = { false }
        val controller = Robolectric.buildActivity(OpeningActivity::class.java, sent).setup()
        waitFor(500)
        val activity = shadowOf(controller.get())
        assertEquals(MainActivity::class.java.name, activity.nextStartedActivity.component?.className)
        assertNull(activity.nextStartedActivity)
        assertEquals(0, exits)
        controller.pause().stop()
        assertEquals(1, exits)
    }

    /** Every app gets it from the core's manifest: in its own process (it outlives the app's), and only the app starts it. */
    @Test fun theCoresManifestDeclaresItInItsOwnProcessUnexported() {
        val manifest = RepoFiles.file("core/src/main/AndroidManifest.xml").readText()
        val entry = Regex("""<activity\b[^>]*dev\.glassworks\.RestartActivity[^>]*>""").find(manifest)?.value
            ?: error("RestartActivity isn't in the core's manifest")
        assertTrue(entry, entry.contains("""android:process=":restart""""))
        assertTrue(entry, entry.contains("""android:exported="false""""))
        // Or the panel would come back in the task this one has to itself when the mode changes, which recent apps don't show.
        assertTrue(entry, entry.contains("""android:taskAffinity="""""))
    }

    /** A restart asked while an app/frame update or backup restore runs waits for it, up to an upper limit. */
    @Test fun restartDeferralWaitsForUpdatesAndBackupRestoreWithAnUpperLimit() {
        val t0 = 10_000L
        assertEquals(MainActivity.RestartWait.UPDATE, MainActivity.restartDeferReason(t0, 0L, wifiBusy = false, backupBusy = false, updateBusy = true))
        assertEquals(MainActivity.RestartWait.UPDATE, MainActivity.restartDeferReason(t0 + MainActivity.RESTART_UPDATE_WAIT_MS - 1, t0, wifiBusy = false, backupBusy = false, updateBusy = true))
        assertNull(MainActivity.restartDeferReason(t0 + MainActivity.RESTART_UPDATE_WAIT_MS, t0, wifiBusy = false, backupBusy = false, updateBusy = true))
        assertNull(MainActivity.restartDeferReason(t0 + 5_000L, t0, wifiBusy = false, backupBusy = false, updateBusy = false))

        assertEquals(MainActivity.RestartWait.BACKUP, MainActivity.restartDeferReason(t0, 0L, wifiBusy = false, backupBusy = true, updateBusy = false))
        assertNull(MainActivity.restartDeferReason(t0 + MainActivity.RESTART_BACKUP_WAIT_MS, t0, wifiBusy = false, backupBusy = true, updateBusy = false))
    }
}
