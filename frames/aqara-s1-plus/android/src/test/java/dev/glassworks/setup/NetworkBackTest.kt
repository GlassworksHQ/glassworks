/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import dev.glassworks.KioskPrefs
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.improv.ImprovState
import dev.glassworks.provisioning.ImprovController
import dev.glassworks.provisioning.ImprovDone
import dev.glassworks.provisioning.ImprovOverlay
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
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers.getField

/** An outage ends, with Bluetooth setup open by itself: what the panel shows then, in the app's real activity. Made-up network names. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = KioskApp::class,
    qualifiers = "w960dp-h480dp-land-hdpi",
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
        GeckoShadows.ShadowPreferences::class,
    ],
)
class NetworkBackTest {
    private val app = RuntimeEnvironment.getApplication()
    private val cm = app.getSystemService(ConnectivityManager::class.java)

    @After fun tearDown() {
        ImprovController.stop("test over")
        ImprovController.shutdown()
    }

    @Suppress("DEPRECATION")
    private fun GeckoPinHarness.networkIsBack() {
        val info = org.robolectric.shadows.ShadowNetworkInfo.newInstance(
            android.net.NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, android.net.NetworkInfo.State.CONNECTED)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(cm).run { addNetwork(ShadowNetwork.newInstance(7), info); setActiveNetworkInfo(info); setNetworkCapabilities(cm.activeNetwork!!, caps) }
        shadowOf(cm).networkCallbacks.toList().forEach { it.onAvailable(cm.activeNetwork!!) }
        idle()
    }

    private val cardUp get() = getField<ImprovOverlay>(ImprovController, "overlay").isShown

    /** The panel is offline for 40 s, [meanwhile] happens, and the network is there. Whether the done card showed after that. */
    private fun cardAfterAnOutage(setUp: Boolean = true, meanwhile: () -> Unit = {}): Boolean {
        shadowOf(cm).run { clearAllNetworks(); setActiveNetworkInfo(null) }
        return GeckoPinHarness(prefs = { p: KioskPrefs ->
            if (setUp) { p.urlSetting = DASH; p.haSeen = true }
            app.glassworks.pinLock(app).clear()
            ImprovController.init(app)
        }).use { h ->
            // The dashboard from before the outage: setup's own screen leaves for it once the network is back.
            if (setUp) {
                h.progress.onPageStart(h.session, DASH)
                h.progress.onPageStop(h.session, true)
                h.send(h.connect(DASH), JSONObject().put("type", "ready").put("why", "frontend/loaded"), replies = 0)
            }
            h.advance(40_000)
            assertEquals("Bluetooth setup opened by itself", ImprovState.AUTHORIZATION_REQUIRED, ImprovController.activeState)
            meanwhile()
            val back = SystemClock.elapsedRealtime()
            h.networkIsBack()
            // Not set up, setup itself goes on over it: what its window would show is asked without that screen.
            if (!setUp) { ImprovController.inlineHost = null; h.idle() }
            assertTrue("it hears of the network", ImprovController.active)
            var seen = false
            // By the clock: whatever moves on the screen takes time of its own between two looks.
            while (ImprovController.active && SystemClock.elapsedRealtime() < back + 20_000) {
                assertEquals("phones nearby hear that it worked", ImprovState.PROVISIONED, ImprovController.activeState)
                seen = seen || cardUp
                h.advance(250)
            }
            assertFalse("not for good", ImprovController.active)
            val heard = SystemClock.elapsedRealtime() - back
            assertTrue("for 10 s: $heard ms", heard >= 10_000)
            assertFalse(cardUp)
            seen
        }
    }

    @Test fun aSavedNetworkThatComesBackShowsTheDashboardAndNoCard() = assertFalse(cardAfterAnOutage())

    @Test fun aNetworkSomebodyJustSentKeepsItsCard() = assertTrue(cardAfterAnOutage {
        getField<ImprovDone.JoinPath>(ImprovController, "joinPath").run { sent(ImprovDone.Via.PANEL, "Garden Shed"); joined() }
    })

    @Test fun aPanelThatIsNotSetUpKeepsItsCard() = assertTrue(cardAfterAnOutage(setUp = false))

    private companion object {
        const val DASH = "http://192.0.2.10:8123/lovelace/0"
    }
}
