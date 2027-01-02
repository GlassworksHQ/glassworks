/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.app.Notification
import android.content.Intent
import android.os.Looper
import dev.glassworks.KioskService
import dev.glassworks.RestartActivity
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.SignInServer
import dev.glassworks.manage.AppManage
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworksRuntime
import dev.glassworks.provisioning.ImprovController
import dev.glassworks.screen.ScreenReason

/**
 * CodeRabbit on #364: another app on the device must not change a setting through MainActivity's extras. The
 * real MainActivity runs under GenericApp (GeckoShadows stand in for GeckoView). A start through the launcher
 * alias, which any app may make, changes nothing, at first start and as a new intent; a start of MainActivity
 * itself, which takes WRITE_SECURE_SETTINGS (adb) unless it is the app's own, does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = GenericApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class ExtrasGuardTest {
    private val app = RuntimeEnvironment.getApplication()
    private val before = "http://192.0.2.10:8123/"
    private val sent = "http://192.0.2.66/"

    private fun start(component: String) =
        Intent(Intent.ACTION_MAIN).setClassName(app.packageName, component).putExtra("url", sent)

    private fun url() = KioskPrefs(app).urlSetting

    @Test fun aStartThroughTheLauncherAliasChangesNoSetting() {
        GeckoPinHarness(start(GenericParts.LAUNCHER).putExtra("screen", "on"), prefs = { it.urlSetting = before }).use { h ->
            assertEquals("the alias reaches MainActivity", GenericParts.LAUNCHER, h.activity.intent.component?.className)
            assertEquals(before, url())
            assertFalse("wake (intent)" in h.logs("Glassworks.Screen"))
            assertTrue(h.logs("Glassworks").any { it.startsWith("ignored the extras of a start through") })
        }
    }

    @Test fun aColdScreenOnWakesOnceAndLoadsTheDashboard() {
        GeckoPinHarness(start(MainActivity::class.java.name).putExtra("screen", "on")).use { h ->
            assertTrue("the requested dashboard loads", h.events.any { ".load $sent" in it })
            assertTrue(h.app.glassworksRuntime.screen.screenOn)
            assertEquals(1, h.logs("Glassworks.Screen").count { it == "wake (intent)" })
            h.newIntent(Intent().putExtra("screen", "off"))
            assertTrue(h.app.glassworksRuntime.screen.offByRequest)
            h.newIntent(Intent().putExtra("screen", "on"))
            assertFalse(h.app.glassworksRuntime.screen.offByRequest)
        }
    }

    @Test fun aColdScreenOffDoesNotReplayOverANewerWakeOnRecreation() {
        GeckoPinHarness(start(MainActivity::class.java.name).putExtra("screen", "off")).use { h ->
            val screen = h.app.glassworksRuntime.screen
            assertTrue(screen.offByRequest)
            screen.hold(ScreenReason.NOTIFICATION)
            h.controller.recreate()
            h.idle()
            assertFalse(screen.offByRequest)
            screen.release(ScreenReason.NOTIFICATION)
        }
    }

    @Test fun aNewIntentThroughTheLauncherAliasChangesNoSetting() {
        GeckoPinHarness(prefs = { it.urlSetting = before }).use { h ->
            h.newIntent(start(GenericParts.LAUNCHER))
            assertEquals(before, url())
        }
    }

    @Test fun adbsDirectStartChangesTheSetting() {
        GeckoPinHarness(start(MainActivity::class.java.name), prefs = { it.urlSetting = before }).use {
            assertEquals(sent, url())
        }
        GeckoPinHarness(prefs = { it.urlSetting = before }).use { h ->
            h.newIntent(start(MainActivity::class.java.name))
            assertEquals(sent, url())
        }
    }

    @Test fun waitingSettingsReachTheFirstEngineBeforeResumeWithoutARestart() {
        val runtime = app.glassworksRuntime
        KioskPrefs(app).urlSetting = before
        runtime.queuePanelCommand(Intent().putExtra("zoom", 1.25f))
        runtime.queuePanelCommand(Intent().putExtra("url", sent))
        // GeckoPinHarness holds restarts back. Let one run all the way to exit here.
        val exit = RestartActivity::class.java.getDeclaredField("exit").apply { isAccessible = true }
        val original = exit.get(null)
        var exits = 0
        exit.set(null, { exits++; Unit })
        try {
            GeckoShadows.reset()
            val controller = Robolectric.buildActivity(MainActivity::class.java).create()
            assertEquals(1.25f, runtime.engine.started?.zoom)
            assertEquals(sent, runtime.engine.started?.dashboard)
            assertEquals(0, exits)
            controller.start().resume().pause().stop().destroy()
        } finally {
            exit.set(null, original)
        }
    }

    @Test fun destroyingTheOldPanelLeavesTheNewPanelInCharge() {
        val runtime = app.glassworksRuntime
        GeckoShadows.reset()
        KioskPrefs(app).urlSetting = before
        val old = Robolectric.buildActivity(MainActivity::class.java).setup().pause().stop()
        val first = requireNotNull(runtime.commandSink)
        val replacement = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val second = requireNotNull(runtime.commandSink)
            assertFalse(first === second)
            old.destroy()
            assertSame(second, runtime.commandSink)
        } finally {
            replacement.pause().stop().destroy()
        }
        assertEquals(null, runtime.commandSink)
    }

    /** The panel's activity is gone and its process isn't: the restart brings the panel up and restarts it, once. */
    @Test fun aManageRestartStartsThePanelAndRestartsItOnce() {
        val tokens = HaTokenClient(object : HttpPoster {
            override fun postForm(url: String, body: String) = 0 to ""
            override fun get(url: String, maxBytes: Int) = 0 to ""
        })
        val manage = AppManage(app, app.glassworksRuntime, SignInServer(0, { null }, tokens, { _, _ -> }), tokens, KioskPrefs(app))
        val exit = RestartActivity::class.java.getDeclaredField("exit").apply { isAccessible = true }
        val original = exit.get(null)
        var exits = 0
        exit.set(null, { exits++; Unit })
        val held = ImprovController::class.java.getDeclaredField("settleUntil").apply { isAccessible = true }
        held.setLong(ImprovController, 0) // an earlier test's harness held restarts back for the whole process
        try {
            manage.actions.restartApp()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AppManage.ACTION_DELAY_MS))
            val home = shadowOf(app).nextStartedActivity
            assertTrue(home.hasCategory(Intent.CATEGORY_HOME))
            assertFalse(home.hasExtra("restart"))
            assertEquals(null, shadowOf(app).nextStartedActivity)
            GeckoPinHarness(home, prefs = { it.urlSetting = before }).use { h ->
                assertTrue(h.events.any { ".load $before" in it })
                fun restarts() = h.logs("Glassworks").count { it.startsWith("restart deferred") } // the harness holds it back
                assertEquals(1, restarts())
                h.controller.recreate()
                h.idle()
                assertEquals(1, restarts())
                assertEquals(0, exits)
                held.setLong(ImprovController, 0)
                h.advance(60_000)
                assertEquals("asked for and sent along as a command, it's one restart", 1, exits)
            }
        } finally {
            exit.set(null, original)
            manage.stop()
        }
    }

    @Test fun theNotificationOpensSettingsWithoutLeavingTheCurrentPage() {
        GeckoPinHarness(prefs = { it.urlSetting = before + "lovelace/0"; it.haSeen = true }).use { h ->
            h.navigation.onLocationChange(h.session, before + "lovelace/garden", emptyList(), false)
            val service = Robolectric.buildService(KioskService::class.java).get()
            val build = KioskService::class.java.getDeclaredMethod("buildNotification").apply { isAccessible = true }
            val menu = (build.invoke(service) as Notification).contentIntent
            val starts = shadowOf(menu).savedIntents
            for (intent in starts) h.newIntent(Intent(intent))
            assertFalse(h.logs("Glassworks").any { it.startsWith("Home: back to the dashboard") })
            assertTrue(starts.single().getBooleanExtra("kiosk_settings", false))
            assertEquals(MainActivity::class.java.name, starts.single().component?.className)
        }
    }

    @Test fun onlyAdbMayStartMainActivityDirectly() {
        val main = app.packageManager.getActivityInfo(android.content.ComponentName(app, MainActivity::class.java), 0)
        assertEquals(android.Manifest.permission.WRITE_SECURE_SETTINGS, main.permission)
        val alias = app.packageManager.getActivityInfo(android.content.ComponentName(app.packageName, GenericParts.LAUNCHER), 0)
        assertEquals("anyone may use the launcher's way in", null, alias.permission)
    }
}
