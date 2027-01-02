/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.settings.PanelBlueprints
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.ExecutorService

/**
 * Overlapping Activity recreation (Findings 11 and 12):
 * - An old MainActivity's onDestroy() must not null out ScreenPolicy callbacks or holds claimed by a newer MainActivity.
 * - A MainActivity that initialized PanelBlueprints shuts down its gw-blueprints executor in onDestroy().
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = MainActivitySignInApp::class, qualifiers = "w800dp-h480dp-mdpi")
class MainActivityRecreateTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private lateinit var app: MainActivitySignInApp

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication() as MainActivitySignInApp
        KioskPrefs(app).apply {
            setHaUrl(FakeHaServer.BASE, "mdns")
            haSeen = true
        }
        MainActivitySignInApp.engineProvider = { RecordingEngine() }
    }

    @After fun tearDown() {
        app.glassworks.screen.onKeepScreenOn = null
        app.glassworks.screen.onBrightness = null
        app.glassworks.screen.onStateChanged = null
        app.glassworks.screen.onTestDashboard = null
        app.glassworks.screen.onIdleTimeout = null
        app.glassworks.screen.onBlackout = null
    }

    @Test
    fun destroyingOlderActivityPreservesNewerActivityScreenCallbacksAndClosesBlueprints() {
        val first = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val firstActivity = first.get()

        // Force initialization of MainActivity.blueprintsLazy to verify onDestroy shuts down gw-blueprints.
        val bpField = MainActivity::class.java.getDeclaredField("blueprintsLazy").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val bp = (bpField.get(firstActivity) as Lazy<PanelBlueprints>).value
        val execField = PanelBlueprints::class.java.getDeclaredField("exec").apply { isAccessible = true }
        val exec = execField.get(bp) as ExecutorService
        assertFalse("blueprints executor is alive before destroy", exec.isShutdown)

        // Newer activity is created and registers its own ScreenPolicy callbacks BEFORE older activity destroys.
        val second = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val screen = app.glassworks.screen
        val keepOn = screen.onKeepScreenOn
        val brightness = screen.onBrightness
        val stateChanged = screen.onStateChanged
        val testDash = screen.onTestDashboard
        val idleTimeout = screen.onIdleTimeout
        val blackout = screen.onBlackout
        assertNotNull(keepOn)
        assertNotNull(brightness)
        assertNotNull(stateChanged)
        assertNotNull(testDash)
        assertNotNull(idleTimeout)
        assertNotNull(blackout)

        // Older activity destroys: newer activity's callbacks stay intact, and older blueprints executor stops.
        first.pause().stop().destroy()
        assertSame("onKeepScreenOn preserved", keepOn, screen.onKeepScreenOn)
        assertSame("onBrightness preserved", brightness, screen.onBrightness)
        assertSame("onStateChanged preserved", stateChanged, screen.onStateChanged)
        assertSame("onTestDashboard preserved", testDash, screen.onTestDashboard)
        assertSame("onIdleTimeout preserved", idleTimeout, screen.onIdleTimeout)
        assertSame("onBlackout preserved", blackout, screen.onBlackout)
        assertTrue("blueprints executor shut down on destroy", exec.isShutdown)

        // Destroying the newer (active) activity clears its own callbacks cleanly.
        second.pause().stop().destroy()
        assertNull(screen.onKeepScreenOn)
        assertNull(screen.onBrightness)
        assertNull(screen.onStateChanged)
        assertNull(screen.onTestDashboard)
        assertNull(screen.onIdleTimeout)
        assertNull(screen.onBlackout)
    }
}
