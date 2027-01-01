/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.net.ConnectivityManager
import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.provisioning.ImprovController
import dev.glassworks.relays.OfflineRelayScreen
import dev.glassworks.s1.KioskApp
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.getField
import org.robolectric.util.ReflectionHelpers.setField
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * Android reports no network, but the dashboard still talks to Home Assistant (Ethernet it doesn't know, a bridge,
 * `adb reverse`), in the app's real activity: nothing covers the dashboard until that connection is lost too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29], // before Android 12 Bluetooth needs no permission granted here
    application = KioskApp::class,
    qualifiers = "w960dp-h480dp-land-hdpi",
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
        GeckoShadows.ShadowPreferences::class,
    ],
)
class HomeStillAnswersTest {
    private val app = RuntimeEnvironment.getApplication()
    private val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")) // nosemgrep
    private val dash = "http://127.0.0.1:${server.localPort}/lovelace/0"

    init {
        thread(isDaemon = true) {
            runCatching {
                while (true) server.accept().use { c ->
                    val r = c.getInputStream().bufferedReader()
                    while (r.readLine()?.isNotEmpty() == true) Unit
                    c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
            }
        }
    }

    @After fun tearDown() {
        ImprovController.stop("test over")
        ImprovController.shutdown()
        server.close()
    }

    private val GeckoPinHarness.setupShowing get() = rootChildren().filterIsInstance<SetupOverlay>().any { it.isShowing }
    private val GeckoPinHarness.timeShowing get() = rootChildren().filterIsInstance<OfflineRelayScreen>().any { it.covers }

    /** A set-up panel with its dashboard on screen and no network that Android knows, from its start on. */
    private fun panel(f: (GeckoPinHarness, GeckoShadows.FakePort) -> Unit) {
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).run { clearAllNetworks(); setActiveNetworkInfo(null) }
        GeckoPinHarness(prefs = { p: KioskPrefs ->
            p.urlSetting = dash
            p.haSeen = true
            app.glassworks.pinLock(app).clear()
            ImprovController.init(app)
        }).use { h ->
            // Robolectric's clock starts in 1970, which is no time to show.
            setField(getField<Any>(getField<Lazy<Any>>(h.activity, "offlineRelays\$delegate").value, "trust"), "wall", { 1_798_191_660_000L })
            h.progress.onPageStart(h.session, dash)
            h.progress.onPageStop(h.session, true)
            val port = h.connect(dash)
            h.send(port, JSONObject().put("type", "ready").put("why", "frontend/loaded"), replies = 0)
            h.advance(1_000)
            f(h, port)
        }
    }

    private fun GeckoPinHarness.says(port: GeckoShadows.FakePort, connected: Boolean) =
        send(port, JSONObject().put("type", "dashboardConnection").put("connected", connected), replies = 0)

    /** [ms] of the activity's time, in steps that leave the check of Home Assistant on its own thread some real time. */
    private fun GeckoPinHarness.pass(ms: Long, eachStep: () -> Unit = {}) = repeat((ms / 1_000).toInt()) { advance(1_000); Thread.sleep(5); eachStep() }

    @Test fun thePageIsAskedToSayWhenItsConnectionComesAndGoes() = panel { _, port ->
        assertTrue(port.posted.first { it.optString("type") == "config" }.getJSONObject("config").getBoolean("watchConnection"))
    }

    @Test fun nothingCoversADashboardThatStillWorks() = panel { h, port ->
        h.says(port, true)
        h.pass(150_000) { // past setup's 30 s, Bluetooth setup's own start and the time's minute
            assertFalse("Wi-Fi setup", h.setupShowing)
            assertFalse("Bluetooth setup", ImprovController.active)
            assertFalse("the time", h.timeShowing)
        }
    }

    /** Its check half a minute after the start doesn't start it only to end it: that would light the screen. */
    @Test fun bluetoothSetupDoesntEvenStart() = panel { h, port ->
        h.says(port, true)
        h.pass(45_000)
        val log = h.logs("Glassworks.Improv")
        assertTrue("the check ran: $log", log.any { "Home Assistant answers on the dashboard: not starting Improv" in it })
        assertTrue("$log", log.none { it.startsWith("Improv started") })
    }

    @Test fun onceThatConnectionIsLostTooSetupComesAfterItsGraceAndGoesWhenItIsBack() = panel { h, port ->
        h.says(port, true)
        h.pass(60_000)
        h.says(port, false)
        h.pass(25_000)
        assertFalse("still in the grace", h.setupShowing)
        h.pass(10_000)
        assertTrue(h.setupShowing)
        assertEquals(SetupFlow.WIFI, h.rootChildren().filterIsInstance<SetupOverlay>().single().model?.step)
        assertTrue("it listens for a phone", ImprovController.active)
        h.says(port, true)
        h.pass(10_000)
        assertFalse("the dashboard works again", h.setupShowing)
        assertFalse("and nothing of Bluetooth setup stays over it", ImprovController.active)
    }

    /** The content process ends, or the page goes: its last word isn't the connection's. */
    @Test fun aPageThatIsGoneAnswersNoLonger() = panel { h, port ->
        h.says(port, true)
        h.pass(40_000)
        port.delegate!!.onDisconnect(port)
        h.pass(35_000)
        assertTrue(h.setupShowing)
    }

    @Test fun someoneWhoOpensWifiSetupStillGetsIt() = panel { h, port ->
        h.says(port, true)
        h.pass(5_000)
        MainActivity::class.java.getDeclaredMethod("openWifiSetup").apply { isAccessible = true }.invoke(h.activity)
        h.pass(5_000)
        assertTrue(h.setupShowing)
    }
}
