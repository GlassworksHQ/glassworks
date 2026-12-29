/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.s1

import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.KioskService
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.improv.ImprovBleServer
import dev.glassworks.improv.ImprovState
import dev.glassworks.provisioning.ImprovController
import dev.glassworks.provisioning.ImprovOverlay
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.setup.SetupOverlay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import org.robolectric.shadows.ShadowSettings
import java.time.Duration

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
        ShadowSettings.setCanDrawOverlays(false)
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private fun tapAllow(root: View) {
        val button = views(root).filterIsInstance<TextView>().firstOrNull { it.text == "Allow" && it.isClickable }
        assertNotNull("Allow button is shown", button)
        button!!.performClick()
    }

    /** A panel without a network, half a minute after its start: Bluetooth setup has opened by itself. Then [meanwhile], and the test's dashboard. */
    private fun openWhenATestStarts(
        haSeen: Boolean = true,
        prefs: (KioskPrefs) -> Unit = {},
        meanwhile: (GeckoPinHarness) -> Unit = {},
    ): Boolean {
        ShadowBuild.setHardware(AqaraS1Plus.HARDWARE)
        @Suppress("DEPRECATION") app.getSystemService(WifiManager::class.java).isWifiEnabled = true
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).run { clearAllNetworks(); setActiveNetworkInfo(null) }
        return GeckoPinHarness(prefs = {
            if (haSeen) {
                it.urlSetting = "http://192.0.2.10:8123/lovelace/0"
                it.haSeen = true
            }
            prefs(it)
        }).use { h ->
            service = Robolectric.buildService(KioskService::class.java).create()
            h.advance(35_000)
            assertTrue("opened by itself", ImprovController.active)
            meanwhile(h)
            app.glassworks.screen.testHold(app, 1_800)
            app.glassworks.screen.setTestDashboard(app, "http://127.0.0.1:8089/clarity-ref/start")
            assertEquals("http://127.0.0.1:8089/clarity-ref/start", app.glassworks.screen.testDashboard)
            h.idle()
            ImprovController.active
        }
    }

    @Test fun oneThatOpenedByItselfGoes() = assertFalse(openWhenATestStarts())

    @Test fun oneSomebodyAskedForStays() = assertTrue(openWhenATestStarts { ImprovController.startOnDemand("intent") })

    @Test fun oneAllowedFromTheOverlayStays() {
        ShadowSettings.setCanDrawOverlays(true)
        ShadowBuild.setHardware(AqaraS1Plus.HARDWARE)
        @Suppress("DEPRECATION") app.getSystemService(WifiManager::class.java).isWifiEnabled = true
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).run { clearAllNetworks(); setActiveNetworkInfo(null) }
        service = Robolectric.buildService(KioskService::class.java).create()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(35))
        assertTrue("opened by itself", ImprovController.active)
        val overlay = ImprovController::class.java.getDeclaredField("overlay").apply { isAccessible = true }.get(ImprovController) as ImprovOverlay
        val root = ImprovOverlay::class.java.getDeclaredField("root").apply { isAccessible = true }.get(overlay) as View?
        assertNotNull("Improv overlay is shown", root)
        tapAllow(root!!)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(ImprovState.AUTHORIZED, ImprovController.activeState)
        GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0"; it.haSeen = true }).use { h ->
            app.glassworks.screen.testHold(app, 1_800)
            app.glassworks.screen.setTestDashboard(app, "http://127.0.0.1:8089/clarity-ref/start")
            assertEquals("http://127.0.0.1:8089/clarity-ref/start", app.glassworks.screen.testDashboard)
            h.idle()
            assertTrue("overlay Allow keeps Bluetooth setup open", ImprovController.active)
        }
    }

    @Test fun oneAllowedFromTheSetupScreenStays() {
        assertTrue("setup Allow keeps Bluetooth setup open", openWhenATestStarts(haSeen = false) { h ->
            val bleListener = ImprovController::class.java.getDeclaredField("bleListener").apply { isAccessible = true }.get(ImprovController) as ImprovBleServer.Listener
            bleListener.onAdvertising(true, "test")
            bleListener.onClientConnected("02:00:00:00:00:01")
            h.idle()
            val setup = h.rootChildren().filterIsInstance<SetupOverlay>().single()
            assertTrue("setup screen is showing", setup.isShowing)
            tapAllow(setup)
            h.idle()
            assertEquals(ImprovState.AUTHORIZED, ImprovController.activeState)
        })
    }

    @Test fun oneAuthorizedByProximityStillGoes() {
        assertFalse(openWhenATestStarts(prefs = { it.improvProximityAuth = true }) { h ->
            ImprovController::class.java.getDeclaredMethod("onApproach").apply { isAccessible = true }.invoke(ImprovController)
            h.idle()
            assertEquals(ImprovState.AUTHORIZED, ImprovController.activeState)
        })
    }
}
