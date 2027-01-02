/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import android.content.Context
import com.sun.net.httpserver.HttpServer
import dev.glassworks.KioskPrefs
import dev.glassworks.dashboard.DashboardCompatibility
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.pocket.HomeNetwork
import dev.glassworks.testing.AuthThread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Verifies that `/auth/token` tolerates answers arriving just past a 10 s link drop without throwing them away, and
 * that concurrent token requests for the same sign-in share one in-flight refresh instead of running two at once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TokenRefreshSingleFlightTest {
    private lateinit var context: Context
    private lateinit var prefs: KioskPrefs
    private lateinit var realHttp: HttpPoster
    private lateinit var realNetwork: (Context) -> HomeNetwork

    private val httpField = HaAuth::class.java.getDeclaredField("http").apply { isAccessible = true }

    @Before
    fun setUp() {
        AuthThread.renew()
        context = RuntimeEnvironment.getApplication()
        realHttp = httpField.get(HaAuth) as HttpPoster
        realNetwork = HomeNetwork.read
        HomeNetwork.read = { HomeNetwork(any = true, local = true, look = "test-net", which = 1L) }
        prefs = KioskPrefs(context)
        HaAuth.init(context)
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, prefs)
        DashboardCompatibility.clear()
        Dashboards.clear()
    }

    @After
    fun tearDown() {
        val drained = CountDownLatch(1)
        HaAuth.accessToken(force = false) { drained.countDown() }
        drained.await(5, TimeUnit.SECONDS)
        httpField.set(HaAuth, realHttp)
        HomeNetwork.read = realNetwork
        DashboardCompatibility.clear()
        Dashboards.clear()
        context.getSharedPreferences("kiosk", 0).edit().clear().commit()
    }

    @Test
    fun defaultAuthPosterAllowsReadPastTenSecondsAndAcceptsSlowResponse() {
        assertTrue("HaAuth read timeout exceeds 10 s blackout", HaAuth.TOKEN_READ_TIMEOUT_MS > 10_000)
        val poster = realHttp as UrlConnectionPoster
        val readField = UrlConnectionPoster::class.java.getDeclaredField("readTimeoutMs").apply { isAccessible = true }
        val connectField = UrlConnectionPoster::class.java.getDeclaredField("timeoutMs").apply { isAccessible = true }
        assertEquals(HaAuth.TOKEN_READ_TIMEOUT_MS, readField.get(poster))
        assertEquals(10_000, connectField.get(poster))

        // Real HTTP test with scaled timeouts: server replies slower than connectTimeoutMs, inside readTimeoutMs.
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/auth/token") { ex ->
            Thread.sleep(500)
            val body = """{"access_token":"slow-tok","expires_in":1800,"token_type":"Bearer"}""".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
            ex.close()
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val client = HaTokenClient(UrlConnectionPoster(timeoutMs = 250, readTimeoutMs = 2_000))
            val res = client.refresh(StoredAuth(base, "$base/", "rt-slow"))
            assertTrue("answer arriving past connect timeout succeeds within read timeout: $res", res is TokenResult.Ok)
            assertEquals("slow-tok", (res as TokenResult.Ok).accessToken)
        } finally {
            server.stop(0)
        }
    }

    /** Those who share a request don't share each other's failures, and none of those goes unheard. */
    @Test
    fun oneCallersFailureKeepsNobodyFromTheAnswer() {
        val base = "http://192.0.2.10:8123"
        prefs.setHaUrl(base, "manual")
        HaAuth.storeSignIn(StoredAuth(base, "$base/", "rt-1"), "test", notify = false)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                started.countDown()
                release.await(10, TimeUnit.SECONDS)
                return 200 to """{"access_token":"shared-tok","expires_in":1800,"token_type":"Bearer"}"""
            }

            override fun get(url: String, maxBytes: Int) = 404 to ""
        }
        val unheard = LinkedBlockingQueue<Throwable>()
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> unheard.put(e) }
        try {
            val replies = LinkedBlockingQueue<HaAuth.Access>()
            HaAuth.accessToken(force = false) { error("the first one's page is gone") }
            assertTrue("the refresh is under way", started.await(5, TimeUnit.SECONDS))
            HaAuth.accessToken(force = false) { replies.put(it) }
            HaAuth.accessToken(force = true) { error("the third one's too") }
            HaAuth.accessToken(force = false) { replies.put(it) }
            release.countDown()
            for (i in 1..2) assertEquals("shared-tok", (replies.poll(5, TimeUnit.SECONDS) as? HaAuth.Access.Ok)?.accessToken)
            val first = unheard.poll(5, TimeUnit.SECONDS)
            assertEquals("the first one's page is gone", first?.message)
            assertEquals(listOf("the third one's too"), first?.suppressed?.map { it.message })
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(handler)
        }
    }

    /** The request itself throws: everyone who shares it hears that there's no token, and the error comes up. */
    @Test
    fun aRequestThatThrowsAnswersEveryoneWhoWaits() {
        val base = "http://192.0.2.10:8123"
        prefs.setHaUrl(base, "manual")
        HaAuth.storeSignIn(StoredAuth(base, "$base/", "rt-1"), "test", notify = false)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                started.countDown()
                release.await(10, TimeUnit.SECONDS)
                throw IllegalStateException("nobody expects this")
            }

            override fun get(url: String, maxBytes: Int) = 404 to ""
        }
        val unheard = LinkedBlockingQueue<Throwable>()
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> unheard.put(e) }
        try {
            val replies = LinkedBlockingQueue<HaAuth.Access>()
            HaAuth.accessToken(force = false) { replies.put(it) }
            assertTrue("the refresh is under way", started.await(5, TimeUnit.SECONDS))
            HaAuth.accessToken(force = true) { replies.put(it) }
            release.countDown()
            for (i in 1..2) assertEquals(false, (replies.poll(5, TimeUnit.SECONDS) as? HaAuth.Access.Failed)?.signedOut)
            assertEquals("nobody expects this", unheard.poll(5, TimeUnit.SECONDS)?.message)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(handler)
        }
    }

    /** A forced request is under way and fails. Who only wanted a token has one that still works, and keeps it. */
    @Test
    fun aTokenThatStillWorksIsNotLostToAForcedRequestThatFails() {
        val base = "http://192.0.2.10:8123"
        prefs.setHaUrl(base, "manual")
        HaAuth.storeSignIn(StoredAuth(base, "$base/", "rt-1"), "test", notify = false)
        val forced = CountDownLatch(1)
        val release = CountDownLatch(1)
        val posts = AtomicInteger(0)
        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                if (posts.incrementAndGet() == 1) return 200 to """{"access_token":"good-tok","expires_in":1800,"token_type":"Bearer"}"""
                forced.countDown()
                release.await(10, TimeUnit.SECONDS)
                return 0 to ""
            }

            override fun get(url: String, maxBytes: Int) = 404 to ""
        }
        fun ask(force: Boolean) = LinkedBlockingQueue<HaAuth.Access>().also { q -> HaAuth.accessToken(force) { q.put(it) } }
        assertEquals("good-tok", (ask(false).poll(5, TimeUnit.SECONDS) as? HaAuth.Access.Ok)?.accessToken)
        val must = ask(true)
        assertTrue("the forced one is under way", forced.await(5, TimeUnit.SECONDS))
        val may = ask(false)
        release.countDown()
        assertTrue(must.poll(5, TimeUnit.SECONDS) is HaAuth.Access.Failed)
        assertEquals("good-tok", (may.poll(5, TimeUnit.SECONDS) as? HaAuth.Access.Ok)?.accessToken)
    }

    /** The panel gets another address while a request is under way: who asks from then on doesn't get the old address's token. */
    @Test
    fun nobodyJoinsARequestForAnAddressThePanelHasLeft() {
        val base = "http://192.0.2.10:8123"
        prefs.setHaUrl(base, "manual")
        HaAuth.storeSignIn(StoredAuth(base, "$base/", "rt-1"), "test", notify = false)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                started.countDown()
                release.await(10, TimeUnit.SECONDS)
                return 200 to """{"access_token":"old-tok","expires_in":1800,"token_type":"Bearer"}"""
            }

            override fun get(url: String, maxBytes: Int) = 404 to ""
        }
        val before = LinkedBlockingQueue<HaAuth.Access>()
        val after = LinkedBlockingQueue<HaAuth.Access>()
        HaAuth.accessToken(force = false) { before.put(it) }
        assertTrue("the refresh is under way", started.await(5, TimeUnit.SECONDS))
        prefs.setHaUrl("http://192.0.2.20:8123", "manual")
        HaAuth.accessToken(force = false) { after.put(it) }
        release.countDown()
        before.poll(5, TimeUnit.SECONDS)
        val answer = after.poll(5, TimeUnit.SECONDS)
        assertTrue("not the old address's token: $answer", answer is HaAuth.Access.Failed)
    }

    @Test
    fun concurrentCallersShareSingleInFlightRefresh() {
        val base = "http://192.0.2.10:8123"
        prefs.setHaUrl(base, "manual")
        HaAuth.storeSignIn(StoredAuth(base, "$base/", "rt-1"), "test", notify = false)

        val posts = AtomicInteger(0)
        val active = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)

        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                posts.incrementAndGet()
                val now = active.incrementAndGet()
                maxConcurrent.accumulateAndGet(now, Math::max)
                try {
                    started.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    return 200 to """{"access_token":"shared-tok","expires_in":1800,"token_type":"Bearer"}"""
                } finally {
                    active.decrementAndGet()
                }
            }

            override fun get(url: String, maxBytes: Int) = 404 to ""
        }

        val replies = LinkedBlockingQueue<HaAuth.Access>()
        HaAuth.accessToken(force = false) { replies.put(it) }
        assertTrue("first refresh entered HTTP POST", started.await(5, TimeUnit.SECONDS))

        // While the slow refresh is in flight, both a normal and a forced caller ask for a token.
        HaAuth.accessToken(force = false) { replies.put(it) }
        HaAuth.accessToken(force = true) { replies.put(it) }
        release.countDown()

        val got = List(3) { replies.poll(5, TimeUnit.SECONDS) }
        for ((i, ans) in got.withIndex()) {
            assertTrue("caller $i got Access.Ok, was $ans", ans is HaAuth.Access.Ok)
            assertEquals("shared-tok", (ans as HaAuth.Access.Ok).accessToken)
        }
        assertEquals("all 3 callers shared exactly 1 POST /auth/token", 1, posts.get())
        assertEquals("never two refreshes running at the same time", 1, maxConcurrent.get())
    }
}
