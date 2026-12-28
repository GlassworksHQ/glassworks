/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.s1

import android.app.AlarmManager
import android.content.Intent
import dev.glassworks.KioskPrefs
import dev.glassworks.RestartActivity
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.provisioning.ImprovController
import org.junit.After
import org.junit.Assert.assertEquals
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

    @After fun restore() = exit.set(null, before)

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
}
