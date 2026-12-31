/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import dev.glassworks.KioskPrefs
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.dashboard.DashboardCheck
import dev.glassworks.dashboard.DashboardHome
import dev.glassworks.dashboard.DashboardOutline
import dev.glassworks.dashboard.HomeLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SetupDashboardTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = KioskPrefs(app)
    private val base = "http://homeassistant.local:8123"
    private lateinit var picker: SetupDashboard

    private var signedIn = true

    @Before fun prepare() {
        prefs.urlSetting = "$base/lovelace/kitchen"
        Dashboards.report(listOf(Dashboard("kitchen-panel", "Kitchen")))
        picker = SetupDashboard(app, signedIn = { signedIn })
    }

    @After fun close() { Dashboards.clear() }

    @Test fun restartWaitsForBothTheInstallerAndTheLastReply() {
        var restarts = 0
        val channel = SetupRestart { restarts++ }
        channel.request()
        channel.installing()
        channel.close()
        assertEquals(0, restarts)
        channel.installed(true)
        assertEquals(1, restarts)
        val another = SetupRestart { restarts++ }
        another.installing()
        another.installed(true)
        assertEquals(1, restarts)
        another.close()
        assertEquals(2, restarts)
    }

    @Test fun modeChangeOnSameDashboardPreservesSubviewAndOnlyRestartsOnce() {
        Dashboards.setLatest(Dashboards.latest.orEmpty() + Dashboard("lovelace", "Overview"))
        assertEquals("Overview", picker.choices(false)?.dashboard)
        assertEquals("browser", picker.choices(false)?.engine)
        assertTrue(picker.save("Overview", DisplayEngine.VITRO).restart)
        assertEquals("$base/lovelace/kitchen", prefs.urlSetting)
        assertEquals("vitro", picker.choices(false)?.engine)
        assertTrue(SetupPrefs(app).dashboardAnswered)
        assertFalse(picker.save("Overview", DisplayEngine.VITRO).restart)
    }

    /** Default is Home Assistant's root, not the Overview the panel was on (#5594). */
    @Test fun defaultLeavesOverviewForTheRoot() {
        assertEquals("Custom", picker.choices(false)?.dashboard)
        assertNull(picker.save("Default", DisplayEngine.BROWSER).error)
        assertEquals("Default", picker.choices(false)?.dashboard)
        assertTrue(prefs.urlSetting, prefs.urlSetting == "auto" || prefs.urlSetting == "$base/")
    }

    @Test fun staleOrSignedOutSelectionDoesNotSwitchTheEngine() {
        assertNotNull(picker.save("Missing", DisplayEngine.VITRO).error)
        signedIn = false
        assertNull(picker.choices(false))
        assertNotNull(picker.save("Kitchen", DisplayEngine.VITRO).error)
        assertFalse(prefs.vitroEnabled)
        assertFalse(SetupPrefs(app).dashboardAnswered)
    }

    @Test fun oldClientCanStillChooseADashboardWithoutChangingMode() {
        prefs.vitroEnabled = true
        val change = picker.save("Kitchen", null)
        assertNull(change.error)
        assertFalse(change.restart)
        assertEquals("$base/kitchen-panel", prefs.urlSetting)
        assertTrue(prefs.vitroEnabled)
    }

    @Test fun choicesReturnsCompatibilityWhenCheckingIsEnabled() {
        var calls = 0
        val outline = DashboardOutline.STAND_IN
        val home = DashboardHome(HomeLook.of(null, null, true), "Kitchen")
        val checked = SetupDashboard(app, signedIn = { true }) { _, _ ->
            calls++
            mapOf("Default" to DashboardCheck(null, outline, home), "Kitchen" to DashboardCheck(0, outline))
        }
        SetupPrefs(app).dashboardAnswered = true
        assertEquals(mapOf("Kitchen" to 0), checked.choices(check = true)?.compatibility)
        checked.choices(true)!!.let { assertEquals(setOf("Default", "Kitchen") to home, it.outlines.keys to it.home) }
        assertTrue(checked.choices(false)!!.outlines.isEmpty())
        assertEquals(emptyMap<String, Int>(), checked.choices(check = false)?.compatibility)
        assertEquals(2, calls)
    }
}
