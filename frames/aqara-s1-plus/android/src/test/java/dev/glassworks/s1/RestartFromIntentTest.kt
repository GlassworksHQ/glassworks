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
        decoders.forEach { it.close() }
        // A wait still open belongs to the process, so to the next test too.
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(OpenDecoders.LIMIT_MS))
        exit.set(null, before)
    }

    private val decoders = mutableListOf<AutoCloseable>()

    /** A video that plays and never says it's gone, or, [broken], one that throws when it's asked to go. */
    private fun playing(broken: Boolean) {
        exits = 0
        decoders.forEach { it.close() }
        decoders += OpenDecoders.opened("camera") { if (broken) throw IllegalStateException("broken player") }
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
            assertEquals("it lets the video go first", 0, exits)
            h.restart() // asked again meanwhile: nothing more
            h.advance(if (broken) 1 else OpenDecoders.LIMIT_MS)
            assertEquals(listOf("RestartActivity"), h.reopenedBy())
        }
    }

    /** The screen is off, so the alarm opens the app: after this process has gone, however long the video takes. */
    @Test fun withTheScreenOffTheAlarmComesAfterTheVideoIsGone() {
        for (broken in listOf(false, true)) harness().use { h ->
            playing(broken)
            shadowOf(h.app.getSystemService(android.os.PowerManager::class.java)).turnScreenOn(false)
            h.controller.pause().stop()
            val asked = System.currentTimeMillis()
            h.controller.newIntent(Intent().putExtra("restart", true).setClass(h.app, h.activity.javaClass))
            val at = shadowOf(h.app.getSystemService(AlarmManager::class.java)).scheduledAlarms.last { it.operation != null && shadowOf(it.operation).isActivityIntent }.triggerAtMs
            assertTrue("after the longest wait for the video", at >= asked + OpenDecoders.LIMIT_MS + 600)
            h.advance(OpenDecoders.LIMIT_MS)
            assertEquals(1, exits)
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

    /** The one at the end of setup waits until Android has covered it, and then for the video. */
    @Test fun soDoesTheOneAtTheEndOfSetup() {
        for (broken in listOf(false, true)) harness().use { h ->
            playing(broken)
            dev.glassworks.MainActivity::class.java.getDeclaredField("restartingFromPlate").apply { isAccessible = true }.setBoolean(h.activity, true)
            h.restart()
            h.advance(1)
            assertEquals("not covered yet", 0, exits)
            assertEquals("OpeningActivity", shadowOf(h.app).nextStartedActivity?.component?.className?.substringAfterLast('.'))
            h.controller.pause().stop()
            h.advance(OpenDecoders.LIMIT_MS)
            assertEquals(1, exits)
        }
    }
}
