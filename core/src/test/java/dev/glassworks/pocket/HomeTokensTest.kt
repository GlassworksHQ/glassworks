/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Application
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.StoredAuth
import dev.glassworks.auth.TokenResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Which requests (refresh and revoke alike) can carry the long-lived credential. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeTokensTest {
    private val app = RuntimeEnvironment.getApplication()
    private val local = "http://homeassistant.local:8123"
    private val away = "https://harbour.example"
    private val signIn = StoredAuth(local, "$local/glassworks/", "made-up")
    private val network = HomeNetwork(any = true, local = true, look = "home", which = 7)
    private val both = Home("house", address = HomeAddress(local, "manual"), sure = network.which,
        networks = listOf("home"), alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(away, "manual", checked = true))), used = true)
    private val read = HomeNetwork.read
    private var net = network
    private var current: Home? = both
    private val attempts = mutableListOf<String>()
    private var answer: (String) -> Pair<Int, String> = { 200 to """{"access_token":"example","expires_in":1800}""" }

    private val poster = object : HttpPoster {
        override fun get(url: String, maxBytes: Int): Pair<Int, String> = error("no probe")
        override fun postForm(url: String, body: String): Pair<Int, String> = error("no default network")
        override fun on(connection: HomeConnection) = object : HttpPoster {
            override fun get(url: String, maxBytes: Int): Pair<Int, String> = error("no probe")
            override fun postForm(url: String, body: String): Pair<Int, String> {
                connection.checkHttp(url)
                attempts += url
                return answer(url)
            }
        }
    }

    private fun request(h: Home = both): HomeTokens {
        HomeNetwork.read = { net }
        current = h
        attempts.clear()
        return HomeTokens(app, poster, null, h, net) { current }
    }

    @After fun restore() { HomeNetwork.read = read }

    @Test fun aConfirmedHomeCanWorkOfflineAfterHttpsCouldNotConnect() {
        answer = { if (it.startsWith(away)) throw HomeConnection.Unreachable() else 200 to """{"access_token":"example"}""" }
        val tokens = request()
        val reply = tokens.refresh(signIn)!!
        assertEquals(local, reply.at.haBase)
        assertFalse("the dashboard answered for itself", reply.fallback)
        assertEquals(listOf("$away/auth/token", "$local/auth/token"), attempts)
        assertTrue(tokens.revoke(signIn))
        assertEquals(listOf("$away/auth/revoke", "$local/auth/revoke"), attempts.takeLast(2))
    }

    @Test fun triesVerifiedSecureAddressesInOrderBeforeConfirmedHttp() {
        val backup = manualRoute(Where.AWAY, "https://backup.example", false)
        val pending = manualRoute(Where.AWAY, "https://pending.example", false).checked(false)
        val h = both.copy(alternatives = listOf(pending, backup) + both.alternatives)
        answer = { if (it.startsWith("https:")) throw HomeConnection.Unreachable() else 200 to """{"access_token":"example"}""" }
        val tokens = request(h)
        assertEquals(local, tokens.refresh(signIn)!!.at.haBase)
        assertEquals(listOf(backup.url + "/auth/token", "$away/auth/token", "$local/auth/token"), attempts)
        assertTrue(tokens.revoke(signIn))
        assertEquals(listOf(backup.url + "/auth/revoke", "$away/auth/revoke", "$local/auth/revoke"), attempts.takeLast(3))
        val moved = request(h.shift(away, -3))
        assertTrue(moved.revoke(signIn))
        assertEquals(listOf("$away/auth/revoke", backup.url + "/auth/revoke", "$local/auth/revoke"), attempts)
    }

    @Test fun aSecureDashboardCanUseItsSecureBackupButNeverDowngrades() {
        val backup = manualRoute(Where.AWAY, "https://backup.example", false)
        val h = both.copy(alternatives = both.alternatives + backup)
        val auth = signIn.copy(haBase = away)
        answer = { if (it.startsWith(away)) throw HomeConnection.Unreachable() else 200 to """{"access_token":"example"}""" }
        val reply = request(h).refresh(auth)!!
        assertEquals(backup.url, reply.at.haBase)
        assertTrue(reply.fallback)
        assertEquals(listOf("$away/auth/token", backup.url + "/auth/token"), attempts)
        answer = { throw HomeConnection.Unreachable() }
        assertFalse(request(h).revoke(auth))
        assertEquals(listOf("$away/auth/revoke", backup.url + "/auth/revoke"), attempts)
        answer = { 403 to "" }
        assertFalse(request(h).revoke(auth))
        assertEquals(listOf("$away/auth/revoke"), attempts)
    }

    @Test fun onlyTheLaterHttpsChoiceSpeaksAsAFallbackForAnHttpDashboard() {
        val backup = manualRoute(Where.AWAY, "https://backup.example", false)
        val h = both.copy(alternatives = both.alternatives + backup)
        val first = request(h).refresh(signIn)!!
        assertEquals(away, first.at.haBase)
        assertFalse(first.fallback)
        answer = { if (it.startsWith(away)) throw HomeConnection.Unreachable() else 400 to """{"error":"invalid_grant"}""" }
        val later = request(h).refresh(signIn)!!
        assertEquals(backup.url, later.at.haBase)
        assertTrue(later.fallback)
        assertEquals(listOf("$away/auth/token", backup.url + "/auth/token"), attempts)
    }

    @Test fun aNewOrderOrRevokedPermissionStopsAnInFlightAttempt() {
        val backup = manualRoute(Where.AWAY, "https://backup.example", false)
        val h = both.copy(alternatives = both.alternatives + backup)
        for (changed in listOf(h.shift(away, 1), h.replaceRoute(backup, backup.checked(false)), h.copy(localOnly = true))) {
            answer = { current = changed; throw HomeConnection.Unreachable() }
            assertNull(request(h).refresh(signIn))
            assertEquals(listOf("$away/auth/token"), attempts)
        }
    }

    @Test fun noHttpRetryForAReplyOrAnIndeterminateFailure() {
        for (status in listOf(-1, 301, 400, 401, 403, 429, 503)) {
            answer = { status to "" }
            val tokens = request()
            assertTrue(tokens.refresh(signIn)!!.result is TokenResult.Error)
            assertFalse(tokens.revoke(signIn))
            assertEquals(listOf("$away/auth/token", "$away/auth/revoke"), attempts)
        }
    }

    @Test fun noFallbackOnAnotherNetworkOrAfterTheHomeOrItsPermissionWentAway() {
        for (change in listOf<() -> Unit>(
            { net = network.copy(which = 8) },
            { current = null },
            { current = HomeReach.anotherHere(both, network) },
            { current = both.copy(alternatives = emptyList()) },
        )) {
            net = network
            answer = { change(); throw HomeConnection.Unreachable() }
            assertNull(request().refresh(signIn))
            assertEquals(listOf("$away/auth/token"), attempts)
            net = network
            assertFalse(request().revoke(signIn))
            assertEquals(listOf("$away/auth/revoke"), attempts)
        }
    }

    @Test fun aRelayedLinkAloneCannotEnableTheHttpFallback() {
        val automatic = HomeReach.learnt(both.copy(sure = null), network, byLink = true)
        answer = { throw HomeConnection.Unreachable() }
        val tokens = request(automatic)
        assertNull(tokens.refresh(signIn))
        assertFalse(tokens.revoke(signIn))
        assertEquals(listOf("$away/auth/token", "$away/auth/revoke"), attempts)
        assertTrue(HomeReach.canConfirm(automatic, network))
        val confirmed = HomeReach.learnt(automatic, network)
        assertFalse(confirmed.byLink)
        assertFalse(HomeReach.canConfirm(confirmed, network))
    }

    @Test fun aLocalAccountOrAnUncheckedAddressStaysLocal() {
        for (h in listOf(both.copy(localOnly = true), both.copy(alternatives = both.alternatives.map { route -> route.copy(address = route.address.copy(checked = false)) }), both.copy(alternatives = emptyList()))) {
            val tokens = request(h)
            assertEquals(local, tokens.refresh(signIn)!!.at.haBase)
            assertTrue(tokens.revoke(signIn))
            assertEquals(listOf("$local/auth/token", "$local/auth/revoke"), attempts)
        }
    }

    @Test fun aClientBoundToAnIpNeverGoesAnywhereElse() {
        val ip = "http://192.0.2.10:8123"
        val auth = StoredAuth(ip, "$ip/glassworks/", "made-up")
        val tokens = request(both.copy(address = HomeAddress(ip, "manual"), baseAt = Where.AT_HOME))
        assertEquals(ip, tokens.refresh(auth)!!.at.haBase)
        assertTrue(tokens.revoke(auth))
        assertEquals(listOf("$ip/auth/token", "$ip/auth/revoke"), attempts)
        assertNull(tokens.refresh(auth.copy(haBase = away)))
        assertFalse(tokens.revoke(auth.copy(haBase = away)))
        assertEquals(2, attempts.size)
    }
}
