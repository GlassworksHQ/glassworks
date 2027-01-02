/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.s1

import android.app.AlarmManager
import android.content.Intent
import dev.glassworks.KioskPrefs
import dev.glassworks.OpenDecoders
import dev.glassworks.RestartActivity
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.provisioning.ImprovController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * How the app opens again after a restart (#4995): by [RestartActivity] from a screen in front, else by an alarm, which
 * Android 11 delivers seconds late. Android pauses an activity before it hands it an intent, so an intent's restart
 * finds the app in front paused.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [26, 30, 34],
    application = KioskApp::class,
    qualifiers = "w960dp-h480dp-land-hdpi",
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class RestartFromIntentTest {
    private val exit = RestartActivity::class.java.getDeclaredField("exit").apply { isAccessible = true }
    private val settleUntil = ImprovController::class.java.getDeclaredField("settleUntil").apply { isAccessible = true }
    private var before: Any? = null
    private var exits = 0

    @Before fun keepTheProcess() {
        before = exit.get(null)
        exit.set(null, { exits++; Unit })
    }

    @After fun restore() {
        OpenDecoders.forgetForTests()
        exit.set(null, before)
    }

    /** A video that plays and never says it's gone, or, [broken], one that throws when it's asked to go. */
    private fun playing(broken: Boolean) {
        exits = 0
        OpenDecoders.forgetForTests()
        OpenDecoders.opened("camera") { if (broken) throw IllegalStateException("broken player") }
    }

    private fun GeckoPinHarness.restart() {
        dev.glassworks.MainActivity::class.java.getDeclaredMethod("restartProcess").apply { isAccessible = true }.invoke(activity)
    }

    private fun harness(prefs: (KioskPrefs) -> Unit = {}) = GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0"; it.haSeen = true; prefs(it) }).apply {
        advance(60_000) // the engine has saved what it does after a start
        settleUntil.setLong(ImprovController, 0) // the harness holds restarts back
        while (shadowOf(app).nextStartedActivity != null) Unit
    }

    /** What opens the app again: the activity started, or "alarm". */
    private fun GeckoPinHarness.reopenedBy(): List<String> {
        assertEquals("the restart got as far as ending the process, once", 1, exits)
        val started = generateSequence { shadowOf(app).nextStartedActivity }.mapNotNull { it.component?.className?.substringAfterLast('.') }.toList()
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.count { it.operation != null && shadowOf(it.operation).isActivityIntent }
        return started.filter { it.endsWith("RestartActivity") } + List(alarms) { "alarm" }
    }

    /** As Android delivers an intent to the activity in front: onPause, onNewIntent (named as the one it's for), onResume. */
    private fun GeckoPinHarness.deliver(i: Intent) {
        controller.pause()
        controller.newIntent(i.setClass(app, activity.javaClass))
    }

    @Test fun anIntentsRestartReopensAtOnceInFront() = harness().use { h ->
        h.deliver(Intent().putExtra("restart", true))
        assertEquals(listOf("RestartActivity"), h.reopenedBy())
    }

    @Test fun soDoesASettingThatRestarts() = harness().use { h ->
        h.deliver(Intent().putExtra("zoom", 1.25f))
        assertEquals(listOf("RestartActivity"), h.reopenedBy())
    }

    /** An automation sends its zoom every evening. */
    @Test fun theZoomItHasAlreadyRestartsNothing() = harness { it.zoom = 0.5f }.use { h ->
        h.deliver(Intent().putExtra("zoom", 0.5f))
        h.advance(5_000)
        assertEquals(0, exits)
        h.deliver(Intent().putExtra("zoom", 0f))
        assertEquals("automatic is another one", listOf("RestartActivity"), h.reopenedBy())
    }

    /** Behind another app, or with the screen off, nothing of ours is there to start from. */
    @Test fun inTheBackgroundItStaysWithTheAlarm() = harness().use { h ->
        h.controller.pause().stop()
        h.controller.newIntent(Intent().putExtra("restart", true).setClass(h.app, h.activity.javaClass))
        assertEquals(listOf("alarm"), h.reopenedBy())
    }

    /** A dialog or another activity over ours, and a restart nobody sent us an intent for: Android may refuse a start from there. */
    @Test fun coveredWithoutAnIntentItStaysWithTheAlarm() = harness().use { h ->
        h.deliver(Intent()) // an earlier intent, long handled
        val restart = dev.glassworks.MainActivity::class.java.getDeclaredMethod("restartProcess").apply { isAccessible = true }
        restart.invoke(h.activity)
        assertEquals(listOf("alarm"), h.reopenedBy())
    }

    /** With a video that won't go, or that throws, the start is on its way first, and the process ends within the limit. */
    @Test fun aVideoThatWontGoDoesntLoseTheRestart() {
        for (broken in listOf(false, true)) harness().use { h ->
            playing(broken)
            h.deliver(Intent().putExtra("restart", true))
            // A broken player has nothing to wait for.
            if (!broken) {
                assertEquals("it lets the video go first", 0, exits)
                h.restart() // asked again meanwhile: nothing more
                h.advance(OpenDecoders.LIMIT_MS)
            }
            assertEquals(listOf("RestartActivity"), h.reopenedBy())
        }
    }

    /**
     * The screen is off, so an alarm opens the app, set only as this process ends. While it waits for the video another one
     * stands by, for a process that hangs or crashes there: RestartActivity, which ends a hanging one ([RestartActivity]'s
     * own test). There is never more than one of them.
     */
    @Test fun withTheScreenOffOneAlarmTakesTheOthersPlace() {
        for (broken in listOf(false, true)) harness().use { h ->
            playing(broken)
            shadowOf(h.app.getSystemService(android.os.PowerManager::class.java)).turnScreenOn(false)
            h.controller.pause().stop()
            val alarms = h.app.getSystemService(AlarmManager::class.java)
            fun set() = shadowOf(alarms).scheduledAlarms.filter { it.operation != null && shadowOf(it.operation).isActivityIntent }
            set().forEach { alarms.cancel(it.operation!!) } // the last round's
            val asked = android.os.SystemClock.elapsedRealtime()
            h.controller.newIntent(Intent().putExtra("restart", true).setClass(h.app, h.activity.javaClass))

            if (!broken) {
                val standby = set().single()
                val start = shadowOf(standby.operation).savedIntent
                assertEquals("dev.glassworks.RestartActivity", start.component?.className)
                assertEquals("it ends this process, if that still runs", android.os.Process.myPid(), start.getIntExtra("dev.glassworks.restart.PID", 0))
                assertEquals(h.activity.javaClass.name, start.getStringExtra("dev.glassworks.restart.ACTIVITY"))
                assertEquals("wakes sleeping CPU and ignores wall clock", AlarmManager.ELAPSED_REALTIME_WAKEUP, standby.type)
                assertTrue("well after the longest wait", standby.triggerAtMs >= asked + 5_000)
                assertEquals(0, exits)
                h.advance(OpenDecoders.LIMIT_MS)
            }
            assertEquals(1, exits)
            val last = set().single()
            assertEquals("the app itself, in place of the one that stood by", h.activity.javaClass.name, shadowOf(last.operation).savedIntent.component?.className)
            assertEquals("wakes sleeping CPU and ignores wall clock", AlarmManager.ELAPSED_REALTIME_WAKEUP, last.type)
            assertTrue(last.triggerAtMs < android.os.SystemClock.elapsedRealtime() + 1_000)
        }
    }

    /** Wi-Fi setup holds the restart back; then it comes, video or not. */
    @Test fun aRestartHeldBackByWifiSetupStillComes() {
        for (broken in listOf(false, true)) harness().use { h ->
            playing(broken)
            settleUntil.setLong(ImprovController, android.os.SystemClock.elapsedRealtime() + 3_000)
            h.restart()
            h.advance(2_000)
            assertEquals("Wi-Fi setup still runs", 0, exits)
            h.advance(2_000 + OpenDecoders.LIMIT_MS)
            assertEquals(listOf("RestartActivity"), h.reopenedBy())
        }
    }

    /** A new language or another display size makes the activity again meanwhile: the new one restarts the app, once. */
    @Test fun aRestartHeldBackOutlivesItsActivity() = harness().use { h ->
        settleUntil.setLong(ImprovController, Long.MAX_VALUE)
        h.restart()
        h.advance(1_000)
        h.controller.recreate()
        h.advance(1_000)
        assertEquals("Wi-Fi setup still runs", 0, exits)
        settleUntil.setLong(ImprovController, 0)
        h.advance(30_000)
        assertEquals(1, exits)
    }

    /**
     * The one at the end of setup waits until Android has covered it. The video goes meanwhile, under the last setup
     * screen, so both fit in the 3 s RestartActivity gives them.
     */
    @Test fun theOneAtTheEndOfSetupLetsTheVideoGoWhileItWaits() {
        for (broken in listOf(false, true)) harness().use { h ->
            playing(broken)
            dev.glassworks.MainActivity::class.java.getDeclaredField("restartingFromPlate").apply { isAccessible = true }.setBoolean(h.activity, true)
            h.restart()
            assertEquals("OpeningActivity", shadowOf(h.app).nextStartedActivity?.component?.className?.substringAfterLast('.'))
            h.advance(OpenDecoders.LIMIT_MS)
            assertEquals("not covered yet", 0, exits)
            h.restart() // asked again meanwhile
            assertEquals("no second one", null, shadowOf(h.app).nextStartedActivity)
            h.controller.pause().stop()
            assertEquals("covered, and nothing left to wait for", 1, exits)
        }
    }

    /** Covered before the video is gone: it ends once that is, or at the limit, which it waits for only once. */
    @Test fun coveredFirstItEndsOnceTheVideoIsGone() = harness().use { h ->
        playing(broken = false)
        dev.glassworks.MainActivity::class.java.getDeclaredField("restartingFromPlate").apply { isAccessible = true }.setBoolean(h.activity, true)
        h.restart()
        h.controller.pause().stop()
        assertEquals(0, exits)
        h.advance(OpenDecoders.LIMIT_MS)
        assertEquals(1, exits)
    }

    /** Its window never comes, or goes again: the app stays in front, and starts again without it after a while. */
    @Test fun aHandoffThatIsNeverCoveredStillRestartsTheApp() = harness().use { h ->
        playing(broken = false)
        dev.glassworks.MainActivity::class.java.getDeclaredField("restartingFromPlate").apply { isAccessible = true }.setBoolean(h.activity, true)
        h.restart()
        assertEquals("OpeningActivity", shadowOf(h.app).nextStartedActivity?.component?.className?.substringAfterLast('.'))
        h.controller.pause().resume() // as after an intent, or once the window has gone
        h.advance(7_900)
        assertEquals("RestartActivity ends the process before that, if it runs", 0, exits)
        h.advance(100)
        assertEquals(listOf("RestartActivity"), h.reopenedBy())
        h.advance(10_000)
        assertEquals("once", 1, exits)
    }

    /** Starts the app's activity with [command] waiting for it, as Home Assistant's button leaves it, or with [started] as its own intent. */
    private fun start(command: Intent? = null, started: Intent? = null, block: (GeckoPinHarness) -> Unit) {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as KioskApp
        command?.let(app.glassworks::queuePanelCommand)
        GeckoPinHarness(started, prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0"; it.haSeen = true }).use { h ->
            settleUntil.setLong(ImprovController, 0) // the harness holds restarts back
            h.advance(60_000)
            block(h)
        }
    }

    @Test fun aCommandThatWaitedForTheAppRestartsItOnce() {
        for (command in listOf(Intent().putExtra("restart", true), Intent().putExtra("zoom", 1.25f))) {
            exits = 0
            start(command) { h ->
                assertEquals("${command.extras}", listOf("RestartActivity"), h.reopenedBy())
                h.controller.recreate()
                h.advance(60_000)
                assertEquals("and not again in a new activity", 1, exits)
            }
        }
    }

    /** The activity that took the command is made again before the restart may come: the next one does it. */
    @Test fun aCommandsRestartOutlivesTheActivityThatTookIt() {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as KioskApp
        app.glassworks.queuePanelCommand(Intent().putExtra("zoom", 1.25f))
        harnessOf(app).use { h ->
            h.controller.recreate()
            h.advance(2_000)
            assertEquals("held back", 0, exits)
            settleUntil.setLong(ImprovController, 0)
            h.advance(60_000)
            assertEquals(1, exits)
        }
    }

    private fun harnessOf(app: KioskApp) = GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0"; it.haSeen = true })
        .also { assertEquals("the app the command waits in", app, it.app); settleUntil.setLong(ImprovController, Long.MAX_VALUE) }

    /** A cold start is a fresh start already: tools/perf/run.sh sends this to an app that may be stopped. */
    @Test fun theIntentTheAppStartsWithDoesntRestartIt() = start(started = Intent().putExtra("restart", true)) { h ->
        h.controller.recreate()
        h.advance(60_000)
        assertEquals(0, exits)
    }

    @Test fun openSettingsExtraIsConsumedSoRecreationDoesNotReopenIt() = harness().use { h ->
        val i = Intent().putExtra("open_settings", true)
        h.deliver(i)
        assertEquals("open_settings extra was removed", false, i.hasExtra("open_settings"))
    }
}
