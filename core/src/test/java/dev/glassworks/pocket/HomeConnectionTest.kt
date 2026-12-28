/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Application
import dev.glassworks.auth.HaThreadClient
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.OAuth
import dev.glassworks.auth.PanelSignIn
import dev.glassworks.auth.StoredAuth
import dev.glassworks.auth.TokenResult
import dev.glassworks.auth.UrlConnectionPoster
import dev.glassworks.auth.WsHaSocket
import dev.glassworks.testing.LoopbackNetwork
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNetwork

/** Real loopback requests. Only Android's network-specific DNS and socket binding are simulated. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [LoopbackNetwork::class])
class HomeConnectionTest {
    private val app = RuntimeEnvironment.getApplication()
    private val read = HomeNetwork.read
    private val vpn = ShadowNetwork.newInstance(7)
    private val lookup = Shadow.extract<LoopbackNetwork>(vpn)
    private val on = HomeNetwork(any = true, local = true, vpn = true, which = 1, active = vpn)
    @Volatile private var now = on
    private val paths = CopyOnWriteArrayList<String>()
    private val server = HttpServer(0, { req ->
        paths += req.path
        HttpResponse.text(200, """{"access_token":"example","refresh_token":"made-up","expires_in":1800}""")
    }, InetAddress.getLoopbackAddress())
    private val base get() = "http://homeassistant.local:${server.localPort}"
    private val signIn get() = StoredAuth(base, "$base/glassworks/", "made-up")
    private val scoped get() = HomeConnection(app, base, on)

    @Before fun setUp() {
        HomeNetwork.read = { now }
        server.start()
    }

    @After fun tearDown() {
        server.stop()
        HomeNetwork.read = read
    }

    @Test fun loginRefreshRevokeAndShortSocketsAllUseTheApprovedNetwork() {
        val tokens = HaTokenClient(UrlConnectionPoster())
        val login = PanelSignIn(tokens)
        val state = OAuth.parseQuery(URI(login.start(base)).rawQuery).getValue("state")
        val callback = "$base/glassworks/callback?state=${OAuth.enc(state)}&code=example"
        assertTrue(login.finish(callback, scoped) is PanelSignIn.Outcome.SignedIn)
        assertTrue(tokens.on(scoped).refresh(signIn) is TokenResult.Ok)
        assertTrue(tokens.on(scoped).revoke(signIn))
        // This HTTP server declines the upgrade. The socket and its lookup must still have used the VPN.
        assertThrows(IOException::class.java) { WsHaSocket.connect(HaThreadClient.websocketUrl(base)!!, scoped) }
        assertEquals(listOf("/auth/token", "/auth/token", "/auth/revoke", "/api/websocket"), paths.toList())
        assertEquals(List(4) { "homeassistant.local" }, lookup.names.toList())
        assertEquals(4, lookup.boundSocketCount())
    }

    @Test fun noDefaultNetworkWhenDnsOrBindingOrTheHandleIsLost() {
        val client = HaTokenClient(UrlConnectionPoster()).on(scoped)
        lookup.lost = true
        assertFalse(client.revoke(signIn))
        lookup.lost = false
        lookup.lookup = { throw UnknownHostException() }
        assertTrue(client.refresh(signIn) is TokenResult.Error)
        now = on.copy(active = null)
        assertFalse(HaTokenClient(UrlConnectionPoster()).on(HomeConnection(app, base, now)).revoke(signIn))
        assertEquals(2, lookup.names.size)
        assertEquals(0, lookup.boundSocketCount())
        assertTrue(paths.isEmpty())
    }

    @Test fun deniedNetworkAccessDoesNotAuthorizeAnotherRoute() {
        lookup.lookup = { throw SecurityException("network access denied") }
        val h = Home("test", address = HomeAddress(base, "manual"), sure = on.which,
            alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress("https://harbour.example", "manual", checked = true))))
        val request = HomeTokens(app, UrlConnectionPoster(), null, h, on) { h }
        assertTrue(request.refresh(signIn)?.result is TokenResult.Error)
        assertEquals(listOf("harbour.example"), lookup.names.toList())
        assertFalse(HaTokenClient(UrlConnectionPoster()).on(scoped).revoke(signIn))
        assertEquals(listOf("harbour.example", "homeassistant.local"), lookup.names.toList())
        assertEquals(0, lookup.boundSocketCount())
        assertTrue(paths.isEmpty())
    }

    @Test fun aChangeDuringDnsEndsTheRequestEvenIfTheVpnHandleSurvives() {
        lookup.lookup = {
            now = on.copy(routes = listOf(HomeNetwork.Route("192.0.2.0", 24, through = false)))
            arrayOf(InetAddress.getLoopbackAddress())
        }
        assertFalse(HaTokenClient(UrlConnectionPoster()).on(scoped).revoke(signIn))
        assertEquals(1, lookup.names.size)
        assertTrue(paths.isEmpty())
    }

    @Test fun aPreferredAddressOnlyAllowsFallbackBeforeTlsOrAnyRequest() {
        val connection = HomeConnection(app, "https://harbour.example", on, preferred = true)
        lookup.lookup = { throw UnknownHostException() }
        assertThrows(HomeConnection.Unreachable::class.java) { connection.connect("harbour.example", 443, 100) }
        lookup.lookup = { arrayOf(InetAddress.getLoopbackAddress()) }
        lookup.lost = true
        val lost = assertThrows(IOException::class.java) { connection.connect("harbour.example", 443, 1000) }
        assertFalse(lost is HomeConnection.Unreachable)
        assertTrue(paths.isEmpty())
    }

    @Test fun aStalledHttpsLookupCannotHoldUpAConfirmedOfflineHome() {
        val blocked = CountDownLatch(1)
        val h = Home("test", address = HomeAddress(base, "manual"), sure = on.which,
            alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress("https://harbour.example", "manual", checked = true))))
        lookup.lookup = { name ->
            if (name == "harbour.example") {
                check(blocked.await(6, TimeUnit.SECONDS)) { "refresh waited for the resolver" }
                throw UnknownHostException()
            }
            arrayOf(InetAddress.getLoopbackAddress())
        }
        try {
            val request = HomeTokens(app, UrlConnectionPoster(), null, h, on) { h }
            val refresh = requireNotNull(request.refresh(signIn))
            assertTrue(refresh.result is TokenResult.Ok)
            assertEquals(base, refresh.at.haBase)
            assertEquals(listOf("harbour.example", "homeassistant.local"), lookup.names.toList())
            assertEquals(listOf("/auth/token"), paths.toList())
            assertEquals(1, lookup.boundSocketCount())
        } finally {
            blocked.countDown()
        }
    }

    @Test fun aShortManifestBudgetAlsoBoundsTheNetworkLookup() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val connection = HomeConnection(app, base, on, preferred = true)
        lookup.lookup = {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            arrayOf(InetAddress.getLoopbackAddress())
        }
        val worker = FutureTask {
            assertThrows(HomeConnection.Unreachable::class.java) { connection.connect("homeassistant.local", server.localPort, 150) }
        }
        try {
            Thread(worker, "test-lookup").apply { isDaemon = true; start() }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            worker.get(1, TimeUnit.SECONDS)
            assertEquals(0, lookup.boundSocketCount())
        } finally {
            release.countDown()
        }
    }

    @Test fun fourSilentTlsPeersLeaveAWorkerForTheNextAddress() {
        val tls = SSLContext.getDefault().serverSocketFactory
        tls.createServerSocket(0, 8, InetAddress.getLoopbackAddress()).use { silent ->
            // Leave the first four TLS handshakes waiting. Only the fifth address answers.
            val stalled = (1..4).map { HomeReach.Way.At("https://home$it.example:${silent.localPort}", home = false) }
            val last = HomeReach.Way.At(base, home = true)
            val answered = CountDownLatch(1)
            val checks = HomeChecks(stalled + last, ordered = true, check = { at, ms ->
                val connection = HomeConnection(app, at.url, on, preferred = true)
                val ok = UrlConnectionPoster().on(connection).getWithin(at.url + "/manifest.json", 1024, ms).first == 200
                if (ok && at == last) answered.countDown()
                ok
            }) {}
            try {
                checks.start()
                assertTrue("the last address answered before the common deadline", answered.await(2_500, TimeUnit.MILLISECONDS))
                assertEquals(5, lookup.names.size)
                assertEquals(listOf("/manifest.json"), paths.toList())
            } finally {
                checks.cancel()
            }
        }
    }

    @Test fun aFailedTlsHandshakeNeverGetsAnHttpRetry() {
        // No server certificate. TCP succeeds and the TLS handshake must fail.
        val tls = SSLContext.getInstance("TLSv1.2").apply { init(emptyArray(), null, null) }
        tls.serverSocketFactory.createServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 5_000
            val peer = FutureTask {
                listener.accept().use { socket ->
                    socket.soTimeout = 5_000
                    assertThrows(SSLHandshakeException::class.java) { (socket as SSLSocket).startHandshake() }
                }
            }
            Thread(peer, "test-https").apply { isDaemon = true; start() }
            val remote = "https://harbour.example:${listener.localPort}"
            val h = Home("test", address = HomeAddress(base, "manual"), sure = on.which,
                alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(remote, "manual", checked = true))))
            val request = HomeTokens(app, UrlConnectionPoster(3_000), null, h, on) { h }
            assertTrue(request.refresh(signIn)?.result is TokenResult.Error)
            peer.get(6, TimeUnit.SECONDS)
            assertEquals(listOf("harbour.example"), lookup.names.toList())
            assertTrue(paths.isEmpty())
        }
    }

    @Test fun aLateSocketCannotTakeTheTokenToAnotherOriginOrNetwork() {
        val connection = scoped
        assertThrows(IOException::class.java) { connection.checkSocket("ws://elsewhere.example/api/websocket") }
        now = on.copy(active = ShadowNetwork.newInstance(8))
        assertThrows(IOException::class.java) { connection.checkSocket(HaThreadClient.websocketUrl(base)!!) }
        assertTrue(lookup.names.isEmpty())
    }
}
