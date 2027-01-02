/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.os.SystemClock
import dev.glassworks.pocket.setup.SetupFlowApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = SetupFlowApp::class)
class PanelLaunchTest {
    private val app = RuntimeEnvironment.getApplication()
    private val runtime = app.glassworksRuntime
    private val panel = MainActivity::class.java

    private fun resolver(pkg: String, target: String = panel.name, scoped: Boolean = false) {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        if (scoped) home.setPackage(app.packageName)
        shadowOf(app.packageManager).setResolveInfosForIntent(home, listOf(ResolveInfo().apply {
            isDefault = true
            activityInfo = ActivityInfo().apply {
                packageName = pkg
                name = "$pkg.Launcher"
                targetActivity = target
            }
        }))
    }

    @Test fun unknownChooserAndAnotherLauncherKeepTheExplicitStart() {
        fun explicit() {
            assertEquals(panel.name, PanelLaunch.intent(app, panel).component?.className)
            PanelLaunch.send(app, runtime, Intent().putExtra("restart", true))
            val command = shadowOf(app).nextStartedActivity
            assertNull(shadowOf(app).nextStartedActivity)
            assertEquals(panel.name, command.component?.className)
            assertTrue(command.getBooleanExtra("restart", false))
        }
        explicit()
        resolver("android")
        explicit()
        resolver("other.launcher")
        explicit()
    }

    @Test fun bothTheDefaultAndThePackageScopedHomeMustTargetThePanel() {
        for (scoped in listOf(false, true)) {
            resolver(app.packageName, scoped = !scoped)
            resolver(app.packageName, "another.Activity", scoped = scoped)
            assertEquals(panel.name, PanelLaunch.intent(app, panel).component?.className)
            PanelLaunch.send(app, runtime, Intent().putExtra("restart", true))
            val command = shadowOf(app).nextStartedActivity
            assertNull(shadowOf(app).nextStartedActivity)
            assertEquals(panel.name, command.component?.className)
        }
    }

    @Test fun onlyThePanelStartsAsHomeAndOnlyTheProtectedComponentGetsSettings() {
        resolver(app.packageName)
        resolver(app.packageName, scoped = true)
        val pocket = PanelLaunch.intent(app, Activity::class.java)
        assertEquals(Activity::class.java.name, pocket.component?.className)
        assertEquals(0, pocket.flags)
        val home = PanelLaunch.intent(app, panel)
        assertEquals(Intent.ACTION_MAIN, home.action)
        assertTrue(home.hasCategory(Intent.CATEGORY_HOME))
        assertEquals(app.packageName, home.`package`)
        assertNull(home.component)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, home.flags)
        PanelLaunch.send(app, runtime, Intent().putExtra("kiosk_settings", true))
        val start = shadowOf(app).nextStartedActivity
        assertTrue(home.filterEquals(start))
        assertNull(start.extras)
        assertNull(shadowOf(app).nextStartedActivity)
        val received = mutableListOf<Intent>()
        runtime.commandSink = { received += it }
        assertTrue(received.isEmpty())
        runtime.takePanelCommands { received += it }
        assertTrue(received.single().getBooleanExtra("kiosk_settings", false))
    }

    @Test fun aRunningPanelGetsOnlyTheCommand() {
        val received = mutableListOf<Intent>()
        runtime.commandSink = { received += it }
        PanelLaunch.send(app, runtime, Intent().putExtra("reload", true))
        assertTrue(received.single().getBooleanExtra("reload", false))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    private fun selectHome() {
        resolver(app.packageName)
        resolver(app.packageName, scoped = true)
    }

    @Test fun onlyTheLastEightCommandsReachTheFirstActivityInOrder() {
        selectHome()
        for (i in 1..10) PanelLaunch.send(app, runtime, Intent().putExtra("number", i))
        val received = mutableListOf<Int>()
        repeat(2) {
            runtime.takePanelCommands { received += it.getIntExtra("number", -1) }
        }
        assertEquals((3..10).toList(), received)
    }

    /** Nothing is on screen and Android may open nothing of ours: the restart waits for the next activity of this process. */
    @Test fun aRestartWithoutAnActivityIsKeptForTheNextOne() {
        val missing = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { throw ActivityNotFoundException() }
        }
        assertThrows(ActivityNotFoundException::class.java) { PanelLaunch.restart(missing, runtime, soon = true) }
        var restarts = 0
        assertTrue(runtime.restarts.carriedOutBy { restarts++ })
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, restarts)
    }

    @Test fun aRunningPanelGetsTheRestartOnceAsACommand() {
        val received = mutableListOf<Intent>()
        runtime.commandSink = { received += it }
        PanelLaunch.restart(app, runtime, soon = false)
        PanelLaunch.restart(app, runtime, soon = true)
        assertEquals(listOf(false, true), received.map { it.getBooleanExtra(PanelLaunch.RESTART_SOON, false) })
        assertTrue(received.all { it.getBooleanExtra("restart", false) })
        assertNull(shadowOf(app).nextStartedActivity)
        assertTrue("the activity asks for it", !runtime.restarts.carriedOutBy { })
    }

    @Test fun aMinuteOldRestartAndAFailedStartCannotRunLater() {
        selectHome()
        PanelLaunch.send(app, runtime, Intent().putExtra("restart", true))
        SystemClock.sleep(1)
        PanelLaunch.send(app, runtime, Intent().putExtra("reload", true))
        SystemClock.sleep(59_999)
        val missing = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { throw ActivityNotFoundException() }
        }
        assertThrows(ActivityNotFoundException::class.java) {
            PanelLaunch.send(missing, runtime, Intent().putExtra("restart", true))
        }
        val received = mutableListOf<Intent>()
        runtime.takePanelCommands { received += it }
        assertTrue(received.single().getBooleanExtra("reload", false))
    }
}
