package dev.glassworks.setup

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.s1.KioskApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/** The end of setup in the app itself: what it does once the last step is answered (#1878). */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = KioskApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class SetupEndsOnceTest {
    private val base = "http://192.0.2.10:8123"
    private val cm get() = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
    private val wifi by lazy { cm.activeNetworkInfo }

    private fun online(yes: Boolean) {
        val net = wifi // read once, while there is one
        shadowOf(cm).setActiveNetworkInfo(if (yes) net else null)
        if (yes) {
            val caps = ShadowNetworkCapabilities.newInstance()
            shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        }
    }

    private fun GeckoPinHarness.overlay() = rootChildren().filterIsInstance<SetupOverlay>().single()
    private fun GeckoPinHarness.log() = logs("Glassworks")
    private fun GeckoPinHarness.until(what: String, seconds: Int = 20, met: () -> Boolean) {
        repeat(seconds * 10) { if (met()) return; advance(100) }
        assertTrue("$what: ${log().takeLast(12)}", met())
    }
    private fun GeckoPinHarness.count(line: String) = log().count { line in it }

    /** A panel at setup's last step, with the restart that a change to Vitro asks for. */
    private fun atTheLastStep(test: (GeckoPinHarness) -> Unit) = GeckoPinHarness(prefs = { p ->
        online(true)
        p.urlSetting = "$base/lovelace/0"
        p.haSeen = true
        p.silentUpdatesAnswered = true
        SetupPrefs(RuntimeEnvironment.getApplication()).apply { thisDeviceAnswered = true; thisDeviceMigrated = true; dashboardAnswered = false }
    }).use { h ->
        try {
            h.signIn(base)
            h.until("the last step") { h.overlay().isShowing && h.overlay().model?.step == "dashboard" }
            h.app.glassworks.restartAfterSetup = true
            SetupPrefs(h.app).dashboardAnswered = true
            h.until("the end") { h.count("Setup complete") == 1 }
            test(h)
        } finally { h.app.glassworks.restartAfterSetup = false; online(true) }
    }

    @Test fun theRestartComesOnceTheLastPlateIsThere() = atTheLastStep { h ->
        assertEquals("not yet", 0, h.count("restart deferred"))
        h.until("the restart", 5) { h.count("restart deferred") == 1 }
        assertFalse("asked for once", h.app.glassworks.restartAfterSetup)
    }

    /** Wi-Fi goes in the second before the restart, setup comes back for it, and ends again: Vitro still gets its restart. */
    @Test fun theRestartSurvivesAnInterruption() = atTheLastStep { h ->
        online(false)
        h.until("setup is back for the Wi-Fi", 5) { h.overlay().isShowing && h.overlay().model?.step == SetupFlow.WIFI }
        assertEquals("called off", 0, h.count("restart deferred"))
        online(true)
        h.until("the end again") { h.count("Setup complete") == 2 }
        h.until("the restart", 5) { h.count("restart deferred") == 1 }
    }
}
