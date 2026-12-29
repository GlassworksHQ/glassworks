/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.os.SystemClock
import com.sun.net.httpserver.HttpServer
import dev.glassworks.auth.HaAuth
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.setup.LoadingOverlay
import dev.glassworks.setup.SetupOverlay
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo

/**
 * A panel that's set up and that Home Assistant has banned (#5130), in the real MainActivity: it comes back by itself soon
 * after the ban is lifted. Its setup screen was never built (#4655), and nothing on that way may count on one.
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
class DeniedPanelRetryTest {
    private lateinit var ha: HttpServer
    private lateinit var base: String
    @Volatile private var banned = true
    private val tokenRequests = AtomicInteger()
    private val refusedChecks = AtomicInteger()
    private val checks = AtomicInteger()

    @Before fun homeAssistant() {
        ha = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fun serve(path: String, count: AtomicInteger, body: String) = ha.createContext(path) { ex ->
            val refused = banned
            ex.requestBody.readBytes()
            val b = (if (refused) "Forbidden" else body).toByteArray()
            ex.responseHeaders.add("Content-Type", if (refused) "text/plain" else "application/json")
            ex.sendResponseHeaders(if (refused) 403 else 200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
            count.incrementAndGet()
            if (refused && path == "/manifest.json") refusedChecks.incrementAndGet()
        }
        serve("/auth/token", tokenRequests, """{"access_token":"back","token_type":"Bearer","expires_in":1800}""")
        serve("/manifest.json", checks, """{"name":"Home Assistant"}""")
        ha.start()
        base = "http://127.0.0.1:${ha.address.port}"
        online()
    }

    @After fun stop() = ha.stop(0)

    @Suppress("DEPRECATION")
    private fun online() {
        val cm = shadowOf(RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java))
        cm.clearAllNetworks()
        val n = ShadowNetwork.newInstance(1)
        val ni = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, NetworkInfo.State.CONNECTED)
        cm.addNetwork(n, ni)
        cm.setActiveNetworkInfo(ni)
        cm.setNetworkCapabilities(n, ShadowNetworkCapabilities.newInstance().also { c ->
            shadowOf(c).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            shadowOf(c).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        })
    }

    private fun GeckoPinHarness.noSetup() = assertTrue("no setup screen was built", rootChildren().none { it is SetupOverlay })

    private fun GeckoPinHarness.offersRetry() = loading.isShowing && (loading.state as? LoadingOverlay.State.Offline)?.action == HaAuth.deniedRetry()

    /** Lets the panel's own checks run, a second at a time, for [seconds] at most: they answer on threads of their own. */
    private fun GeckoPinHarness.within(seconds: Int, what: String, ok: () -> Boolean) {
        repeat(seconds) {
            if (ok()) return
            advance(1_000)
            Thread.sleep(20)
            idle()
            noSetup()
        }
        assertTrue("$what: ${tokenRequests.get()} token requests, ${refusedChecks.get()} of ${checks.get()} checks refused, " +
            "events ${events.takeLast(6)}, log ${logs("Glassworks").takeLast(4)}", ok())
    }

    @Test fun aPanelThatNeverBuiltItsSetupScreenComesBackOnceTheBanIsLifted() =
        GeckoPinHarness(prefs = { it.urlSetting = "$base/lovelace/0"; it.haSeen = true }).use { h ->
            h.signIn(base)
            h.noSetup()
            HaAuth.accessToken(force = true) {}
            h.within(20, "refused") { h.offersRetry() }
            val deniedAt = SystemClock.elapsedRealtime()
            assertNotNull(HaAuth.accessDenied)
            assertEquals(1, tokenRequests.get())
            // One from before the denial doesn't count for the retry.
            val early = refusedChecks.get()
            h.within(60, "the panel's own check sees the ban") { refusedChecks.get() > early }
            h.advance(100)

            banned = false
            val before = h.events.size
            h.within(90, "the lifted ban is seen and one token asked for") { tokenRequests.get() == 2 }
            h.within(10, "no longer denied") { HaAuth.accessDenied == null }
            h.within(10, "the dashboard loads") { h.events.drop(before).any { ".load $base" in it } }
            assertEquals("one try was enough", 2, tokenRequests.get())
            assertTrue("before the first scheduled one", SystemClock.elapsedRealtime() - deniedAt < 5 * 60_000L)
            // GeckoView says that the page starts, which the activity ignores for as long as it holds the panel for denied.
            h.progress.onPageStart(h.session, "$base/lovelace/0")
            h.within(5, "the way back isn't on screen any more") { !h.offersRetry() }
            h.noSetup()
        }
}
