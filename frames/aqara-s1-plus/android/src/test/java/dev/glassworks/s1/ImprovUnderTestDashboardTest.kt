/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.s1

import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import dev.glassworks.KioskService
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.provisioning.ImprovController
import dev.glassworks.s1.frame.AqaraS1Plus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

/** #5003: Bluetooth Wi-Fi setup already open when a test's dashboard starts: its window would be over the test. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29], // before Android 12 Bluetooth needs no permission granted here
    application = KioskApp::class,
    qualifiers = "w960dp-h480dp-land-hdpi",
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class ImprovUnderTestDashboardTest {
    private val app = RuntimeEnvironment.getApplication()
    private var service: ServiceController<KioskService>? = null

    @After fun tearDown() {
        service?.destroy()
        app.glassworks.screen.testHold(app, 0)
    }

    /** A panel without a network, half a minute after its start: Bluetooth setup has opened by itself. Then [meanwhile], and the test's dashboard. */
    private fun openWhenATestStarts(meanwhile: () -> Unit = {}): Boolean {
        ShadowBuild.setHardware(AqaraS1Plus.HARDWARE)
        @Suppress("DEPRECATION") app.getSystemService(WifiManager::class.java).isWifiEnabled = true
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).run { clearAllNetworks(); setActiveNetworkInfo(null) }
        return GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0"; it.haSeen = true }).use { h ->
            service = Robolectric.buildService(KioskService::class.java).create()
            h.advance(35_000)
            assertTrue("opened by itself", ImprovController.active)
            meanwhile()
            app.glassworks.screen.testHold(app, 1_800)
            app.glassworks.screen.setTestDashboard(app, "http://127.0.0.1:8089/clarity-ref/start")
            assertEquals("http://127.0.0.1:8089/clarity-ref/start", app.glassworks.screen.testDashboard)
            h.idle()
            ImprovController.active
        }
    }

    @Test fun oneThatOpenedByItselfGoes() = assertFalse(openWhenATestStarts())

    @Test fun oneSomebodyAskedForStays() = assertTrue(openWhenATestStarts { ImprovController.startOnDemand("intent") })
}
