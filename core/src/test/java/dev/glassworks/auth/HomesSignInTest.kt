/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import android.app.Application
import android.content.SharedPreferences
import android.os.Looper
import dev.glassworks.KioskPrefs
import dev.glassworks.SignInNotStored
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.discovery.HaChoice
import dev.glassworks.discovery.HaService
import dev.glassworks.engine.PagePort
import dev.glassworks.page.PageAuth
import dev.glassworks.page.PageMessages
import dev.glassworks.pocket.HomeAddress
import dev.glassworks.pocket.HomeRoute
import dev.glassworks.pocket.HomeFacts
import dev.glassworks.pocket.HomeNear
import dev.glassworks.pocket.HomeProof
import dev.glassworks.pocket.HomeNetwork
import dev.glassworks.pocket.HomeReach
import dev.glassworks.pocket.HomesMove
import dev.glassworks.pocket.Where
import dev.glassworks.testing.AuthThread
import dev.glassworks.testing.LoopbackNetwork
import dev.glassworks.web.WebContexts
import dev.glassworks.web.HaPageData
import dev.glassworks.web.HaPageStorage
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import dev.glassworks.web.finishPageWrites
import dev.glassworks.web.pageWriter
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowNetwork

/**
 * Glassworks Pocket's homes and their tokens: each goes to the Home Assistant that issued it, and what one home still had
 * on its way when another opened reaches nobody. The Home Assistants here are web servers on this computer that write down
 * every token they're sent.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomesSignInTest {
    private val app = RuntimeEnvironment.getApplication()

    /** One Home Assistant. An access token it gives out has its [name] and the refresh token it's for in it. */
    private inner class Ha(val name: String) {
        /** Every request's path and form, as they came in. */
        val asked = CopyOnWriteArrayList<String>()
        /** Requests for this refresh token wait for [go]; [waiting] counts down as one does. */
        @Volatile var slow: String? = null
        @Volatile var waiting = CountDownLatch(1)
        @Volatile var go = CountDownLatch(1)
        /** Refresh tokens it no longer takes. */
        val ended = CopyOnWriteArrayList<String>()

        /** What it says of itself, and whether it takes anyone's link for its own. */
        var words = """{"latitude":${name[0].code},"longitude":4.5,"location_name":"$name","time_zone":"Europe/Berlin","version":"2026.12.0"}"""
        @Volatile var takesAll = false
        /** The one it asks for every link, and whose words it hands back: someone in between. */
        @Volatile var relays: Ha? = null
        /** What it answers to a sign-in instead of taking it. */
        @Volatile var refusal: Pair<Int, String>? = null
        /** Answers every link with a way to this address instead. */
        @Volatile var sendsTo: String? = null
        val proof get() = HomeProof(HomeProof.mark(words)!!, "/api/config?authSig=$name-link", localOnly = false)

        private val server: HttpServer = HttpServer(0, { req ->
            val form = OAuth.parseQuery(req.body.toString(Charsets.UTF_8))
            asked += "${req.path} $form"
            val token = form["refresh_token"] ?: form["code"].orEmpty()
            if (req.path == slow || token == slow) { waiting.countDown(); go.await(20, TimeUnit.SECONDS) }
            when {
                req.path == "/auth/revoke" -> HttpResponse.text(200, "")
                req.path == "/api/config" && relays != null -> relays!!.let { real -> val (status, words) = UrlConnectionPoster().get("${real.base}/api/config?authSig=${req.query["authSig"]}", 32 * 1024); HttpResponse.text(status, words) }
                req.path == "/api/config" -> sendsTo?.let { HttpResponse(302, mapOf("Location" to "$it/api/config?authSig=y-link"), ByteArray(0)) }
                    ?: if (takesAll || req.query["authSig"] == "$name-link") HttpResponse.text(200, words) else HttpResponse.text(401, "")
                req.path == "/manifest.json" -> HttpResponse.text(200, """{"name":"Home Assistant"}""")
                refusal != null && token.isNotEmpty() -> refusal!!.let { (status, code) -> HttpResponse.text(status, """{"error":"$code"}""") }
                token in ended -> HttpResponse.text(400, """{"error":"invalid_grant"}""")
                form["grant_type"] == "authorization_code" -> HttpResponse.text(200, """{"access_token":"$name for new","refresh_token":"$name-new","expires_in":1800,"token_type":"Bearer"}""")
                else -> HttpResponse.text(200, """{"access_token":"$name for $token","expires_in":1800,"token_type":"Bearer"}""")
            }
        }, InetAddress.getLoopbackAddress()).also { it.start() }
        val base: String get() = "http://127.0.0.1:${server.localPort}"
        fun signIn(who: String) = StoredAuth(base, "$base/glassworks/", "$name-$who")
        fun stop() { go.countDown(); server.stop() }
        fun await(what: (String) -> Boolean) = until("$name was asked: $asked") { asked.any(what) }
    }

    private lateinit var x: Ha
    private lateinit var y: Ha
    private lateinit var prefs: KioskPrefs
    private val homes get() = prefs.homes!!
    private val dashboards = HaAuth.dashboardClient
    private val http = HaAuth.http
    private val posts = CopyOnWriteArrayList<String>()

    /** [x] behind a certificate: what goes to it over https reaches the same server. */
    private val secure = "https://x.example"
    private fun secured(who: String) = StoredAuth(secure, "$secure/glassworks/", "x-$who")
    private val facts = HaAuth.homeFactsClient
    private val proofs = HaAuth.homeProofClient

    /** [y] behind a certificate of its own. */
    private val stranger = "https://y.example"

    /** The phone's network: at home. */
    private val home = HomeNetwork(any = true, local = true, look = "home", which = 1)
    @Volatile private var net = home
    private val away = HomeNetwork(any = true, local = true, look = "away", which = 2)
    private val network = HomeNetwork.read

    private fun until(what: String, holds: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!holds()) { assertTrue(what, System.nanoTime() < end); Thread.sleep(5) }
    }

    @Before fun setUp() {
        AuthThread.renew()
        dev.glassworks.testing.FakeAndroidKeyStore.install()
        x = Ha("x"); y = Ha("y")
        app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        prefs = KioskPrefs(app)
        HaAuth.init(app)
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, prefs)
        HaAuth.init(app)
        HaAuth.dashboardClient = { _, _ -> null }
        HaAuth.homeFactsClient = { _, _ -> null }
        HaAuth.homeProofClient = { _, token -> (if (token.startsWith("x ")) x else y).proof }
        val plain = UrlConnectionPoster()
        HaAuth.http = object : HttpPoster {
            private fun at(url: String) = url.replace(secure, x.base).replace(stranger, y.base)
            override fun postForm(url: String, body: String): Pair<Int, String> {
                posts += url
                return plain.postForm(at(url), body)
            }
            override fun get(url: String, maxBytes: Int) = plain.get(at(url), maxBytes)
        }
        Dashboards.clear()
        HomeNetwork.read = { net }
    }

    /** Every thread HaAuth or a page started by [name] has ended: what came late has been dealt with. */
    private fun finished(name: String) = Thread.getAllStackTraces().keys.filter { it.name == name }.forEach {
        it.join(10_000)
        assertFalse("$name still runs", it.isAlive)
    }

    @After fun tearDown() {
        x.stop(); y.stop()
        HaAuth.dashboardClient = dashboards
        HaAuth.homeFactsClient = facts
        HaAuth.homeProofClient = proofs
        HaAuth.http = http
        HomeNetwork.read = network
        for (h in homes.all) HaAuth.removeHome(h.id)
        finishPageWrites()
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        HaAuth.init(app)
        Dashboards.clear()
        dev.glassworks.testing.FakeAndroidKeyStore.uninstall()
    }

    /** Two homes, the first one open. By default both at [x]'s address, as two houses' `homeassistant.local` are. */
    private fun two(first: StoredAuth = x.signIn("one"), second: StoredAuth = x.signIn("two")): Pair<String, String> {
        val a = homes.add(first.haBase, "manual", signIn = first)!!.id
        val b = homes.add(second.haBase, "manual", signIn = second)!!.id
        assertTrue(HaAuth.openHome(a))
        return a to b
    }

    private class Answer { val got = LinkedBlockingQueue<HaAuth.Access>(); fun get() = requireNotNull(got.poll(10, TimeUnit.SECONDS)) { "no answer" } }
    private fun ask(force: Boolean = false) = Answer().also { a -> HaAuth.accessToken(force) { a.got += it } }
    private fun token(force: Boolean = false) = (ask(force).get() as HaAuth.Access.Ok).accessToken
    private val nothing = HaAuth.Access.Failed("another_home", signedOut = false)

    @Test fun eachHomeGetsItsOwnTokenAlsoAtOneAddress() {
        val (a, b) = two()
        assertEquals("x for x-one", token())
        assertTrue(HaAuth.openHome(b))
        assertEquals("not the one that's cached for the last home", "x for x-two", token())
        assertTrue(HaAuth.openHome(a))
        assertEquals("x for x-one", token())
        assertTrue(HaAuth.signedIn)
    }

    /** The phone changes its network while a request is under way. Who asks after that has nothing to do with what's wrong on the old one. */
    @Test fun nobodyJoinsARequestFromANetworkThePhoneHasLeft() {
        HaAuth.openHome(homes.add(secure, "manual", signIn = secured("one"))!!.id)
        x.slow = "x-one"
        val before = ask()
        assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
        net = away
        val after = ask()
        x.go.countDown()
        assertEquals("not_at_home", (before.get() as HaAuth.Access.Failed).reason)
        assertEquals("x for x-one", (after.get() as HaAuth.Access.Ok).accessToken)
    }

    @Test fun aRefreshStillOnItsWayIsDroppedAndTheNextHomeDoesNotWaitForIt() {
        val (_, b) = two()
        x.slow = "x-one"
        val late = ask()
        assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
        val queued = ask() // behind it, on the same thread
        assertTrue(HaAuth.openHome(b))
        assertEquals("while the last home still hasn't answered", "x for x-two", token())
        x.go.countDown()
        assertEquals("the answer came for a home that's closed", nothing, late.get())
        assertEquals(nothing, queued.get())
        x.asked.clear()
        assertEquals("nor is it kept", "x for x-two", token())
        assertEquals("from the cache", emptyList<String>(), x.asked.toList())
    }

    @Test fun aLateRefusalEndsOnlyItsOwnHomesSignIn() {
        val (a, b) = two(first = secured("one"), second = y.signIn("two"))
        x.slow = "x-one"
        x.ended += "x-one"
        val late = ask()
        assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
        HaAuth.openHome(b)
        x.go.countDown()
        assertTrue(late.get() is HaAuth.Access.Failed)
        assertNull("Home Assistant ended it", homes.signIn(a))
        assertEquals(y.signIn("two"), prefs.auth)
        assertTrue(HaAuth.signedIn)
        assertEquals("y for y-two", token())
    }

    // ---- a sign-in that's refused

    /** Another house's Home Assistant answers at the open home's address, and never knew this sign-in: [there] says how. */
    private fun keptAt(there: String, home: String, sent: StoredAuth) {
        x.ended += sent.refreshToken
        assertEquals(there, HaAuth.Access.Failed("invalid_grant", signedOut = false), ask(force = true).get())
        assertEquals("$there: kept for its own", sent, homes.signIn(home))
        assertTrue("$there: and asked about", HaAuth.homeRefused)
        x.asked.clear()
        repeat(3) { assertTrue(ask(force = true).get() is HaAuth.Access.Failed) }
        assertEquals("$there: not sent over and over", emptyList<String>(), x.asked.toList())
        x.ended.clear()
        HaAuth.lookAgain()
        assertEquals("$there: back at its own", "x for ${sent.refreshToken}", token())
        assertFalse(there, HaAuth.homeRefused)
    }

    @Test fun anotherHousesHomeAssistantDoesNotEndASignInItNeverKnew() {
        val (a, _) = two()
        keptAt("two homes, one address", a, x.signIn("one"))
    }

    @Test fun norWhereTheOtherHomeIsKnownByAnotherAddress() {
        val byName = x.base.replace("127.0.0.1", "localhost")
        val (a, _) = two(second = StoredAuth(byName, "$byName/glassworks/", "x-two"))
        keptAt("two addresses, one Home Assistant", a, x.signIn("one"))
    }

    @Test fun norAStrangersForSomeoneWithOneHome() {
        val a = homes.add(x.base, "manual", signIn = x.signIn("one"))!!.id
        keptAt("one home, at a friend's", a, x.signIn("one"))
    }

    /** Out and home again within the half hour an access token lasts. */
    @Test fun backHomeTheQuestionGoesAlsoWithATokenLeftFromBefore() {
        val (a, _) = two()
        assertEquals("x for x-one", token())
        x.ended += "x-one"
        assertTrue(ask(force = true).get() is HaAuth.Access.Failed)
        assertTrue(HaAuth.homeRefused)
        assertTrue("nor does the stranger get the one from before", ask().get() is HaAuth.Access.Failed)
        x.ended.clear()
        HaAuth.lookAgain()
        x.asked.clear()
        val again = ask().get() as HaAuth.Access.Ok
        assertEquals("x for x-one", again.accessToken)
        assertEquals("the same sign-in goes on", HaAuth.signInGeneration, again.signIn)
        assertEquals("asked, not remembered", 1, x.asked.size)
        assertFalse("it works, and nobody has to say so", HaAuth.homeRefused)
        assertEquals(x.signIn("one"), homes.signIn(a))
    }

    /** A page that opened while the key store was out asks for no home: the sign-in moved to its home since. */
    @Test fun aPageFromBeforeTheHomeWasReadCostsNoSignInEither() {
        val (a, _) = two()
        x.ended += "x-one"
        val answer = Answer()
        HaAuth.accessToken(true, null) { answer.got += it }
        assertEquals(HaAuth.Access.Failed("invalid_grant", signedOut = false), answer.get())
        assertEquals("kept for its own", x.signIn("one"), homes.signIn(a))
        assertTrue(HaAuth.homeRefused)
    }

    @Test fun overHttpsARefusalEndsTheSignIn() {
        val a = homes.add(secure, "manual", signIn = secured("one"))!!.id
        val b = homes.add(x.base, "manual", signIn = x.signIn("two"))!!.id
        HaAuth.openHome(a)
        HaPageStorage.of(app).put(secure, """{"theme":"mine"}""")
        x.ended += "x-one"
        assertTrue((ask(force = true).get() as HaAuth.Access.Failed).signedOut)
        assertEquals("mine", HaPageStorage.of(app).items(secure)?.optString("theme"))
        assertNull("the certificate says who that was", homes.signIn(a))
        assertFalse("nothing to ask", HaAuth.homeRefused)
        assertEquals("its login page, not the other home", a, prefs.homeId)
        assertFalse(HaAuth.takeLeftHome())
        assertEquals(x.signIn("two"), homes.signIn(b))
        val signedOut = LinkedBlockingQueue<Boolean>()
        HaAuth.signOut("after expiry") { signedOut += it }
        assertEquals(true, signedOut.poll(10, TimeUnit.SECONDS))
        assertCopyRemoved(prefs.homeSpace)
    }

    @Test fun onAWallPanelARefusalEndsTheSignInOverHttpToo() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        prefs.setHaUrl(x.base, "mdns")
        prefs.auth = x.signIn("one")
        x.ended += "x-one"
        assertTrue((ask(force = true).get() as HaAuth.Access.Failed).signedOut)
        assertNull(prefs.auth)
        assertFalse(HaAuth.homeRefused)
        app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
    }

    @Test fun keystoreOutageIsTransientNotSignedOut() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        var outage = false
        val aes = javax.crypto.spec.SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        val flaky = dev.glassworks.secrets.SecretStore { if (outage) null else aes }
        val panelPrefs = KioskPrefs(app, secrets = flaky)
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, panelPrefs)
        panelPrefs.setHaUrl(x.base, "mdns")
        panelPrefs.auth = x.signIn("one")
        // Simulate a temporary Keystore failure on a fresh KioskPrefs instance (cold read of sealed prefs).
        outage = true
        val outagePrefs = KioskPrefs(app, secrets = flaky)
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, outagePrefs)
        val res = ask(force = false).get() as HaAuth.Access.Failed
        assertFalse("Keystore outage must be Transient, not SignedOut: $res", res.signedOut)
        assertEquals("keystore_unavailable", res.reason)
        // Once Keystore recovers, the stored sign-in still works.
        outage = false
        val recovered = KioskPrefs(app, secrets = flaky)
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, recovered)
        assertTrue("sign-in survives Keystore outage", ask(force = false).get() is HaAuth.Access.Ok)
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, prefs)
        app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
    }

    @Test fun delayedRefreshRefusalOfReplacedSignInDoesNotDeleteNewUsersSignIn() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        try {
            prefs.setHaUrl(x.base, "mdns")
            val authA = x.signIn("one")
            val authB = x.signIn("two")
            prefs.auth = authA
            assertEquals("x for x-one", token())
            val epochA = HaAuth.signInGeneration
            x.slow = "x-one"
            x.ended += "x-one"
            val late = ask(force = true)
            assertTrue("user A refresh reached HA", x.waiting.await(10, TimeUnit.SECONDS))
            // Replace A with B via Manage's onSignedIn while A's refresh is still outstanding.
            val onSignedIn = HaAuth::class.java.getDeclaredMethod("onSignedIn", StoredAuth::class.java, TokenResult.Ok::class.java).apply { isAccessible = true }
            onSignedIn.invoke(HaAuth, authB, TokenResult.Ok("tok-B", 1800, authB.refreshToken))
            assertTrue("sign-in number advanced", HaAuth.signInGeneration > epochA)
            x.go.countDown()
            val res = late.get() as HaAuth.Access.Failed
            assertFalse("delayed refusal for A must not report signedOut", res.signedOut)
            assertEquals("sign_in_changed", res.reason)
            assertEquals(epochA, res.signIn)
            assertEquals("B's credentials must stay intact", authB, prefs.auth)
            assertTrue("panel remains signed in as B", HaAuth.signedIn)
        } finally {
            x.ended.clear()
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun delayedRefreshSuccessOfReplacedSignInDoesNotDeliverOldTokenOnPanel() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        try {
            prefs.setHaUrl(x.base, "mdns")
            val authA = x.signIn("one")
            val authB = x.signIn("two")
            prefs.auth = authA
            assertEquals("x for x-one", token())
            val epochA = HaAuth.signInGeneration
            x.slow = "x-one"
            val late = ask(force = true)
            assertTrue("user A refresh reached HA", x.waiting.await(10, TimeUnit.SECONDS))
            val onSignedIn = HaAuth::class.java.getDeclaredMethod("onSignedIn", StoredAuth::class.java, TokenResult.Ok::class.java).apply { isAccessible = true }
            onSignedIn.invoke(HaAuth, authB, TokenResult.Ok("tok-B", 1800, authB.refreshToken))
            x.go.countDown()
            val res = late.get()
            assertTrue("stale refresh success must not deliver A's token: $res", res is HaAuth.Access.Failed)
            val failed = res as HaAuth.Access.Failed
            assertFalse(failed.signedOut)
            assertEquals("sign_in_changed", failed.reason)
            assertEquals(epochA, failed.signIn)
        } finally {
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun signOutAndReplacementClearSavedDashboardsWhileRestoreKeepsThem() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        try {
            prefs.setHaUrl(x.base, "mdns")
            val authA = x.signIn("one")
            val authB = x.signIn("two")
            prefs.auth = authA
            assertEquals("x for x-one", token())
            val savedList = """[{"url_path":"a-only","title":"A Only"}]"""
            HaPageStorage.of(app).put(x.base, """{"theme":"first"}""")
            prefs.dashboardsJson = savedList
            // Installer restore of the exact same refresh token keeps both sign-in number and saved dashboard list.
            val genBeforeRestore = HaAuth.signInGeneration
            HaAuth.signInStored("Sign-in carried over by the installer", restored = true)
            assertEquals("restore of same sign-in keeps sign-in number", genBeforeRestore, HaAuth.signInGeneration)
            assertEquals("restore keeps saved dashboard list", savedList, prefs.dashboardsJson)
            assertEquals("first", HaPageStorage.of(app).items(x.base)?.optString("theme"))
            // Replacing with B clears A's saved dashboard list.
            val onSignedIn = HaAuth::class.java.getDeclaredMethod("onSignedIn", StoredAuth::class.java, TokenResult.Ok::class.java).apply { isAccessible = true }
            onSignedIn.invoke(HaAuth, authB, TokenResult.Ok("tok-B", 1800, authB.refreshToken))
            assertEquals("replacement clears old user's dashboard list", "", prefs.dashboardsJson)
            assertNull("Manage replaced the account", HaPageStorage.of(app).items(x.base))
            assertCopyRemoved(prefs.homeSpace)
            // Signing out clears B's saved dashboard list too.
            prefs.dashboardsJson = """[{"url_path":"b-only","title":"B Only"}]"""
            val done = CountDownLatch(1)
            HaAuth.signOut("test") { done.countDown() }
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertEquals("sign-out clears saved dashboard list", "", prefs.dashboardsJson)
        } finally {
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun pocketHomeSwitchingAdvancesSignInNumberWhileOrdinaryRefreshKeepsIt() {
        val (a, b) = two()
        val g1 = HaAuth.signInGeneration
        assertEquals("x for x-one", token(force = true))
        assertEquals("ordinary refresh keeps the same sign-in number", g1, HaAuth.signInGeneration)
        assertTrue(HaAuth.openHome(b))
        val g2 = HaAuth.signInGeneration
        assertTrue("switching to another home advances sign-in number", g2 > g1)
        assertTrue(HaAuth.openHome(a))
        val g3 = HaAuth.signInGeneration
        assertTrue("returning to home A advances sign-in number monotonically", g3 > g2)
    }

    @Test fun homeLockIsNotHeldWhenListenersOrWorkerPostsRun() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        prefs.setHaUrl(x.base, "mdns")
        prefs.auth = x.signIn("one")
        val homeLock = HaAuth::class.java.getDeclaredField("homeLock").apply { isAccessible = true }.get(HaAuth)!!
        val heldOnWorker = java.util.concurrent.atomic.AtomicBoolean(false)
        val posted = CountDownLatch(1)
        val realPost = HaAuth.postMain
        HaAuth.postMain = { block ->
            if (Thread.holdsLock(homeLock)) heldOnWorker.set(true)
            posted.countDown()
            realPost(block)
        }
        try {
            val done = CountDownLatch(1)
            HaAuth.signOut("test") { done.countDown() }
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertTrue(posted.await(5, TimeUnit.SECONDS))
            assertFalse("worker must not hold homeLock when posting auth listener", heldOnWorker.get())
        } finally {
            HaAuth.postMain = realPost
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun aLateSignOutNeverDeletesAReplacementSignIn() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        val realHttp = HaAuth.http
        try {
            prefs.setHaUrl(x.base, "mdns")
            val authA = x.signIn("one")
            val authB = x.signIn("two")
            HaAuth.storeSignIn(authA, "initial-A")
            val revokeEntered = CountDownLatch(1)
            val releaseRevoke = CountDownLatch(1)
            HaAuth.http = object : HttpPoster {
                override fun postForm(url: String, body: String): Pair<Int, String> {
                    if (url.endsWith("/auth/revoke") && body.contains("token=x-one")) {
                        revokeEntered.countDown()
                        releaseRevoke.await(10, TimeUnit.SECONDS)
                        return 200 to ""
                    }
                    return realHttp.postForm(url, body)
                }
                override fun get(url: String, maxBytes: Int) = realHttp.get(url, maxBytes)
            }
            val signOutResult = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
            val signOutDone = CountDownLatch(1)
            HaAuth.signOut("late-A") { ok -> signOutResult.set(ok); signOutDone.countDown() }
            assertTrue("A's revoke reached HA", revokeEntered.await(5, TimeUnit.SECONDS))

            // Manage signs in user B while A's signOut is still blocked revoking A.
            val onSignedIn = HaAuth::class.java.getDeclaredMethod("onSignedIn", StoredAuth::class.java, TokenResult.Ok::class.java).apply { isAccessible = true }
            onSignedIn.invoke(HaAuth, authB, TokenResult.Ok("tok-B", 1800, authB.refreshToken))

            // Release A's late signOut: A's late signOut must NOT delete B's credentials.
            releaseRevoke.countDown()
            assertTrue(signOutDone.await(5, TimeUnit.SECONDS))
            assertEquals("stale sign-out does not clear B", false, signOutResult.get())
            assertEquals("B's credentials stay intact", authB, prefs.auth)
            assertTrue("panel remains signed in as B", HaAuth.signedIn)
        } finally {
            HaAuth.http = realHttp
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun aQueuedSignOutWithBlockedAuthThreadNeverRevokesOrDeletesReplacementAndDoubleSignOutSucceeds() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        val realHttp = HaAuth.http
        val revokes = java.util.concurrent.CopyOnWriteArrayList<String>()
        try {
            prefs.setHaUrl(x.base, "mdns")
            val authA = x.signIn("one")
            val authB = x.signIn("two")
            HaAuth.storeSignIn(authA, "initial-A", notify = false)

            // Block HaAuth's auth thread on an in-flight refresh for A first.
            x.slow = "x-one"
            val blocker = ask(force = true)
            assertTrue("auth thread blocked on A's refresh", x.waiting.await(5, TimeUnit.SECONDS))

            HaAuth.http = object : HttpPoster {
                override fun postForm(url: String, body: String): Pair<Int, String> {
                    if (url.endsWith("/auth/revoke")) {
                        revokes += body
                        return 200 to ""
                    }
                    return realHttp.postForm(url, body)
                }
                override fun get(url: String, maxBytes: Int) = realHttp.get(url, maxBytes)
            }

            // Queue A's signOut while the auth thread is blocked, then replace A with B before the queued job runs.
            val queuedResult = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
            val queuedDone = CountDownLatch(1)
            HaAuth.signOut("queued-A") { ok -> queuedResult.set(ok); queuedDone.countDown() }

            val onSignedIn = HaAuth::class.java.getDeclaredMethod("onSignedIn", StoredAuth::class.java, TokenResult.Ok::class.java).apply { isAccessible = true }
            onSignedIn.invoke(HaAuth, authB, TokenResult.Ok("tok-B", 1800, authB.refreshToken))

            // Unblock the auth thread: the queued signOut must skip BOTH revoke and deletion for B.
            x.go.countDown()
            blocker.get()
            assertTrue(queuedDone.await(5, TimeUnit.SECONDS))
            assertEquals("queued signOut reports false while B is signed in", false, queuedResult.get())
            assertEquals("B's credentials must stay intact", authB, prefs.auth)
            assertTrue("queued signOut must not revoke B's token: $revokes", revokes.none { "x-two" in it })

            // Two queued signOuts on B with auth thread blocked: both report true (second sees !prefs.hasAuth).
            val bWait = CountDownLatch(1)
            val bGo = CountDownLatch(1)
            HaAuth.http = object : HttpPoster {
                override fun postForm(url: String, body: String): Pair<Int, String> {
                    if (url.endsWith("/auth/token") && body.contains("refresh_token=x-two")) {
                        bWait.countDown()
                        bGo.await(10, TimeUnit.SECONDS)
                        return 200 to """{"access_token":"tok-B2","expires_in":1800}"""
                    }
                    if (url.endsWith("/auth/revoke")) return 200 to ""
                    return realHttp.postForm(url, body)
                }
                override fun get(url: String, maxBytes: Int) = realHttp.get(url, maxBytes)
            }
            val blockerB = ask(force = true)
            assertTrue(bWait.await(5, TimeUnit.SECONDS))
            val r1 = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
            val r2 = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
            val d1 = CountDownLatch(1)
            val d2 = CountDownLatch(1)
            HaAuth.signOut("first-B") { r1.set(it); d1.countDown() }
            HaAuth.signOut("second-B") { r2.set(it); d2.countDown() }
            bGo.countDown()
            blockerB.get()
            assertTrue(d1.await(5, TimeUnit.SECONDS))
            assertTrue(d2.await(5, TimeUnit.SECONDS))
            assertEquals("first signOut succeeds", true, r1.get())
            assertEquals("second queued signOut also succeeds when already signed out", true, r2.get())
            assertNull(prefs.auth)
        } finally {
            x.go.countDown()
            HaAuth.http = realHttp
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun staleFrontendDashboardListIsIgnoredAfterSignInChange() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        try {
            prefs.setHaUrl(x.base, "mdns")
            val authA = x.signIn("one")
            val authB = x.signIn("two")
            HaAuth.storeSignIn(authA, "initial-A", notify = false)
            val pageAuth = PageAuth(prefs, Around()).apply { pageOpened() }
            val messages = PageMessages(app, prefs, pageAuth, Around())
            val port = Port("${x.base}/lovelace/0")

            // Replace A with B while A's page still has a dashboard list message queued.
            HaAuth.storeSignIn(authB, "replace-B", notify = false)
            assertNull(Dashboards.latest)
            messages.onMessage(JSONObject().put("type", "dashboards").put("json", """[{"url_path":"a-old","title":"A Old"}]"""), port)
            assertNull("old page's dashboard list must be ignored after sign-in change", Dashboards.latest)

            // Once the new page loads under B, its dashboard list is accepted.
            pageAuth.pageLoaded()
            messages.onMessage(JSONObject().put("type", "dashboards").put("json", """[{"url_path":"b-new","title":"B New"}]"""), port)
            assertEquals("b-new", Dashboards.latest?.singleOrNull()?.urlPath)
        } finally {
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun panelLoginWritesCredentialsAtomicallyWithSignInNumber() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        try {
            prefs.setHaUrl(x.base, "mdns")
            val authA = x.signIn("one")
            val authB = x.signIn("two")
            HaAuth.storeSignIn(authA, "initial-A")
            assertEquals("x for x-one", token())
            val epochA = HaAuth.signInGeneration
            x.slow = "x-one"
            x.ended += "x-one"
            val late = ask(force = true)
            assertTrue("A's refresh reached HA", x.waiting.await(10, TimeUnit.SECONDS))

            // Panel login (PageAuth path) commits B through HaAuth.storeSignIn atomically with the generation bump.
            HaAuth.storeSignIn(authB, "Signed in on this panel")
            assertTrue("panel login bumps sign-in number", HaAuth.signInGeneration > epochA)
            x.go.countDown()
            val res = late.get() as HaAuth.Access.Failed
            assertFalse("A's late refusal must not report signedOut", res.signedOut)
            assertEquals("sign_in_changed", res.reason)
            assertEquals("B's credentials survive A's late refusal", authB, prefs.auth)
        } finally {
            x.ended.clear()
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun pocketLateRefusalNeverStampsSignedOutOnReplacementOrReopenedHome() {
        val secure = "https://192.0.2.99:8123"
        val authA = StoredAuth(secure, "$secure/glassworks/", "sec-one")
        val authB = StoredAuth(secure, "$secure/glassworks/", "sec-two")
        val authC = StoredAuth(secure, "$secure/glassworks/", "sec-three")
        val realHttp = HaAuth.http
        val hit1 = CountDownLatch(1)
        val go1 = CountDownLatch(1)
        val hit2 = CountDownLatch(1)
        val go2 = CountDownLatch(1)
        try {
            val homes = prefs.homes!!
            val a = homes.add(secure, "manual", signIn = authA)!!.id
            val b = homes.add("https://192.0.2.98:8123", "manual", signIn = StoredAuth("https://192.0.2.98:8123", "$secure/glassworks/", "sec-other"))!!.id
            HaAuth.openHome(a)
            HaAuth.http = object : HttpPoster {
                override fun postForm(url: String, body: String): Pair<Int, String> {
                    return when {
                        body.contains("refresh_token=sec-one") -> {
                            hit1.countDown(); go1.await(10, TimeUnit.SECONDS)
                            400 to """{"error":"invalid_grant"}"""
                        }
                        body.contains("refresh_token=sec-three") -> {
                            hit2.countDown(); go2.await(10, TimeUnit.SECONDS)
                            400 to """{"error":"invalid_grant"}"""
                        }
                        else -> 200 to """{"access_token":"tok-new","expires_in":1800}"""
                    }
                }
                override fun get(url: String, maxBytes: Int) = -1 to ""
            }

            // 1. Replacement while A's HTTPS refusal is in flight: must NOT return signedOut=true stamped with B's generation.
            val epoch1 = HaAuth.signInGeneration
            val late1 = ask(force = true)
            assertTrue(hit1.await(5, TimeUnit.SECONDS))
            HaAuth.storeSignIn(authB, "Signed in on this panel", home = a, notify = false)
            val epochB = HaAuth.signInGeneration
            assertTrue(epochB > epoch1)
            go1.countDown()
            val res1 = late1.get() as HaAuth.Access.Failed
            assertFalse("replacement must not receive signedOut=true", res1.signedOut)
            assertEquals("sign_in_changed", res1.reason)
            assertEquals("outcome carries the old generation, not B's", epoch1, res1.signIn)
            assertEquals("B's sign-in stays intact", authB, homes.signIn(a))

            // 2. A -> B -> A switch while A's HTTPS refusal is in flight: reopened home's sign-in must NOT be deleted.
            HaAuth.storeSignIn(authC, "restore-C", home = a, notify = false)
            val epoch2 = HaAuth.signInGeneration
            val late2 = ask(force = true)
            assertTrue(hit2.await(5, TimeUnit.SECONDS))
            assertTrue(HaAuth.openHome(b))
            assertTrue(HaAuth.openHome(a))
            assertTrue(HaAuth.signInGeneration > epoch2)
            go2.countDown()
            val res2 = late2.get() as HaAuth.Access.Failed
            assertFalse("A -> B -> A late refusal must not report signedOut", res2.signedOut)
            assertEquals("reopened home's sign-in stays intact", authC, homes.signIn(a))
        } finally {
            go1.countDown(); go2.countDown()
            HaAuth.http = realHttp
        }
    }

    @Test fun replacementClearsInMemoryDashboardsAndDropsLateFetch() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        val realDash = HaAuth.dashboardClient
        val realClock = HaAuth.clock
        var nowMs = 1_000L
        HaAuth.clock = { nowMs }
        val aFetchEntered = CountDownLatch(1)
        val releaseAFetch = CountDownLatch(1)
        try {
            prefs.setHaUrl(x.base, "mdns")
            val authA = x.signIn("one")
            val authB = x.signIn("two")
            HaAuth.storeSignIn(authA, "initial-A", notify = false)
            Dashboards.report(listOf(Dashboard("a-only", "A Only")))
            prefs.dashboardsJson = """[{"url_path":"a-only","title":"A Only"}]"""

            // Start a panel fetch for A that blocks until after B replaces A.
            Dashboards.clear()
            HaAuth.dashboardClient = { _, tok ->
                if (tok == "x for x-one") {
                    aFetchEntered.countDown()
                    releaseAFetch.await(10, TimeUnit.SECONDS)
                    listOf(Dashboard("a-stale", "A Stale"))
                } else {
                    null // B's initial lookup fails
                }
            }
            HaAuth.ensureDashboards()
            assertTrue("A's dashboard fetch started", aFetchEntered.await(5, TimeUnit.SECONDS))
            Dashboards.report(listOf(Dashboard("a-only", "A Only")))

            // Replace A with B via Manage while B's lookup fails: BOTH Dashboards.latest and persisted JSON clear.
            val onSignedIn = HaAuth::class.java.getDeclaredMethod("onSignedIn", StoredAuth::class.java, TokenResult.Ok::class.java).apply { isAccessible = true }
            onSignedIn.invoke(HaAuth, authB, TokenResult.Ok("tok-B", 1800, authB.refreshToken))
            assertNull("A's Dashboards.latest must be cleared on replacement even when B's fetch fails", Dashboards.latest)
            assertEquals("A's persisted dashboardsJson must be cleared", "", prefs.dashboardsJson)

            // Release A's late fetch: it must NOT write A's dashboards over B's session.
            releaseAFetch.countDown()
            finished("ha-dashboards")
            assertNull("A's late fetch must not repopulate Dashboards.latest", Dashboards.latest)
            assertEquals("A's late fetch must not write dashboardsJson", "", prefs.dashboardsJson)

            // After a failed lookup, ensureDashboards waits DASHBOARDS_RETRY_MS (30 s) before trying again.
            val bCalls = java.util.concurrent.atomic.AtomicInteger(0)
            HaAuth.dashboardClient = { _, _ -> bCalls.incrementAndGet(); listOf(Dashboard("b-only", "B Only")) }
            HaAuth.ensureDashboards()
            assertEquals("within 30 s cooldown ensureDashboards does not retry", 0, bCalls.get())

            nowMs += HaAuth.DASHBOARDS_RETRY_MS
            HaAuth.ensureDashboards()
            until("B's dashboards fetched after cooldown") { Dashboards.latest?.singleOrNull()?.urlPath == "b-only" }
            assertEquals("b-only", Dashboards.latest!!.single().urlPath)
        } finally {
            releaseAFetch.countDown()
            HaAuth.dashboardClient = realDash
            HaAuth.clock = realClock
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun noOtherProductionWriterOfPrefsAuthOrKeepSignIn() {
        val root = generateSequence(java.io.File(System.getProperty("user.dir") ?: ".").canonicalFile) { it.parentFile }
            .first { java.io.File(it, "settings.gradle.kts").isFile }
        val prefsAuthWriters = mutableListOf<String>()
        val keepSignInCallers = mutableListOf<String>()
        val allowedKeepSignIn = setOf(
            "core/src/main/java/dev/glassworks/auth/HaAuth.kt",
            "core/src/main/java/dev/glassworks/KioskPrefs.kt",
            "core/src/main/java/dev/glassworks/pocket/Homes.kt",
            "core/src/main/java/dev/glassworks/pocket/HomesMove.kt",
        )
        val blockComment = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)
        val lineComment = Regex("""//[^\n]*""")
        val authAssign = Regex("""\bprefs\.auth\s*=(?!=)""")
        val keepCall = Regex("""\bkeepSignIn\s*\(""")
        for (dir in listOf("core", "engines", "frames")) {
            val base = java.io.File(root, dir)
            if (!base.isDirectory) continue
            base.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
                val rel = f.relativeTo(root).path.replace('\\', '/')
                if ("/src/main/" !in rel) return@forEach
                val stripped = lineComment.replace(blockComment.replace(f.readText(), ""), "")
                if (authAssign.containsMatchIn(stripped) && rel != "core/src/main/java/dev/glassworks/auth/HaAuth.kt") {
                    prefsAuthWriters += rel
                }
                if (keepCall.containsMatchIn(stripped) && rel !in allowedKeepSignIn) {
                    keepSignInCallers += rel
                }
            }
        }
        assertEquals("only HaAuth.kt may write prefs.auth", emptyList<String>(), prefsAuthWriters)
        assertEquals("only HaAuth/KioskPrefs/Homes/HomesMove may call keepSignIn", emptyList<String>(), keepSignInCallers)
    }

    // ---- as a wall panel and back

    /** Runs [step] as the wall panel Pocket turns into, signed in to the open home, and gives that home's sign-in back in Pocket. */
    private fun asPanel(step: () -> Unit): StoredAuth? {
        val a = homes.add(x.base, "manual", signIn = x.signIn("one"))!!.id
        assertTrue(HomesMove.toPanel(prefs))
        assertEquals(x.signIn("one"), prefs.auth)
        step()
        assertNull("no longer signed in as a panel", prefs.auth)
        assertTrue(HomesMove.toPocket(prefs))
        assertEquals(a, prefs.homeId)
        return homes.signIn(a)
    }

    /** What Home Assistant calls the panel (#5463) goes with whatever tied the panel to that Home Assistant. */
    @Test fun signingOutForgetsThePanelsName() {
        asPanel {
            prefs.heardNameInHome("Kitchen", x.base)
            assertEquals("Kitchen", prefs.nameInHome)
            val done = CountDownLatch(1)
            HaAuth.signOut("test") { done.countDown() }
            assertTrue(done.await(20, TimeUnit.SECONDS))
            assertNull(prefs.nameInHome)
            prefs.heardNameInHome("Kitchen", x.base)
            assertNull("the old page's last list, after the sign-out", prefs.nameInHome)
            HaAuth.storeSignIn(x.signIn("other"), "test")
            assertNull("signed in at the same address", prefs.nameInHome)
            prefs.heardNameInHome("Hall", x.base)
            HaAuth.storeSignIn(x.signIn("another"), "test")
            assertNull("and with another account", prefs.nameInHome)
            prefs.auth = null
        }
    }

    @Test fun removingTheHomeForgetsThePanelsNameThere() {
        val a = homes.add(x.base, "manual", signIn = x.signIn("one"))!!.id
        assertTrue(HomesMove.toPanel(prefs))
        prefs.heardNameInHome("Kitchen", x.base)
        assertEquals("Kitchen", prefs.nameInHome)
        assertTrue(HomesMove.toPocket(prefs))
        assertTrue(HaAuth.removeHome(a))
        assertFalse(app.getSharedPreferences("kiosk", 0).contains("name_in_home"))
    }

    @Test fun aPanelAgainStartsWithoutTheNameItHadBefore() {
        homes.add(x.base, "manual", signIn = x.signIn("one"))
        assertTrue(HomesMove.toPanel(prefs))
        prefs.heardNameInHome("Kitchen", x.base)
        assertTrue(HomesMove.toPocket(prefs))
        assertTrue(HomesMove.toPanel(prefs))
        assertNull(prefs.nameInHome)
        assertTrue(HomesMove.toPocket(prefs))
    }

    @Test fun aRefusalOnThePanelInAnotherHouseDoesNotCostTheHomeItsSignIn() {
        assertEquals(x.signIn("one"), asPanel { x.ended += "x-one"; assertTrue(ask(force = true).get() is HaAuth.Access.Failed) })
    }

    @Test fun signingOutOnThePanelSignsTheHomeOutAlsoWhenNobodyCouldBeTold() {
        assertNull(asPanel {
            x.stop()
            val done = CountDownLatch(1)
            HaAuth.signOut("test") { assertTrue(it); done.countDown() }
            assertTrue(done.await(20, TimeUnit.SECONDS))
        })
    }

    private fun assertCopyRemoved(space: String) {
        finishPageWrites()
        val key = if (space.isEmpty()) "copy" else "copy:$space"
        assertFalse(app.getSharedPreferences("ha_page_storage", 0).contains(key))
    }

    @Test fun usingAnotherAccountFromThePageClearsBothOpenAndBackgroundHomesOnReplacement() {
        val (first, second) = two()
        HaPageStorage.of(app).put(x.base, """{"theme":"first"}""")
        assertTrue(HaAuth.openHome(second))
        HaPageStorage.of(app).put(x.base, """{"theme":"second"}""")
        HaAuth.storeSignIn(x.signIn("one"), "test", first, notify = false)
        assertEquals("first", HaPageStorage(app.getSharedPreferences("ha_page_storage", 0)).items(x.base)?.optString("theme"))
        HaAuth.storeSignIn(x.signIn("other"), "test", first, notify = false)
        assertCopyRemoved("")
        assertEquals("second", HaPageStorage.of(app).items(x.base)?.optString("theme"))
        HaAuth.storeSignIn(x.signIn("last"), "test", second, notify = false)
        assertCopyRemoved(prefs.homeSpace)
    }

    @Test fun panelSignOutRetiresTheBorrowedSpaceAndKeepsTheOtherHomeAtThatHost() {
        val (_, second) = two()
        val firstStorage = HaPageStorage.of(app)
        firstStorage.put(x.base, """{"tab":"first"}""")
        assertTrue(HaAuth.openHome(second))
        val secondStorage = HaPageStorage.of(app)
        secondStorage.put(x.base, """{"tab":"second"}""")
        assertTrue(HomesMove.toPanel(prefs))
        HaAuth.init(app)
        assertTrue(prefs.homeSpace.isNotEmpty())
        assertEquals("second", HaPageStorage.of(app).items(x.base)?.optString("tab"))
        val done = LinkedBlockingQueue<Boolean>()
        HaAuth.signOut("test") { done += it }
        assertEquals(true, done.poll(10, TimeUnit.SECONDS))
        assertCopyRemoved(prefs.homeSpace)
        assertNull(secondStorage.items(x.base))
        assertEquals("first", firstStorage.items(x.base)?.optString("tab"))
        val id = app.getSharedPreferences("auth", 0).getString("web_context:" + prefs.homeSpace, null)
        assertNotNull(id)
        assertTrue(HomesMove.toPocket(prefs))
        assertNull(homes.signIn(second))
        assertEquals(id!!.substringAfter(':'), dev.glassworks.web.WebContexts.current(app, prefs.homeSpace))
        assertEquals("first", firstStorage.items(x.base)?.optString("tab"))
    }

    @Test fun aPanelIsSignedOutOnlyTogetherWithTheHomeItsSignInIsFrom() {
        val (a, b) = two()
        assertTrue(HomesMove.toPanel(prefs))
        fun signOut(): Boolean {
            val done = LinkedBlockingQueue<Boolean>()
            HaAuth.signOut("test") { done += it }
            return done.poll(10, TimeUnit.SECONDS)!!
        }
        dev.glassworks.testing.FakeAndroidKeyStore.down = true // the homes' sign-ins can't be written now
        assertFalse(signOut())
        assertEquals("", dev.glassworks.web.WebContexts.current(app, ""))
        dev.glassworks.testing.FakeAndroidKeyStore.down = false
        assertEquals("still there, to sign out of again", x.signIn("one"), prefs.auth)

        // The app may end between the two: the panel's goes first, and the next start goes on with the other (SignOutAcrossARestartTest).
        val gone = CopyOnWriteArrayList<String>()
        val listeners = listOf("auth", "homes").map { file ->
            android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> gone += file }.also { app.getSharedPreferences(file, 0).registerOnSharedPreferenceChangeListener(it) }
        }
        assertTrue(signOut())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the panel's goes first", listOf("auth", "homes"), gone.distinct())
        assertEquals(2, listeners.size)
        assertNull(prefs.auth)
        assertTrue(HomesMove.toPocket(prefs))
        assertNull("and not back in Pocket", homes.signIn(a))
        assertEquals(x.signIn("two"), homes.signIn(b))
    }

    // ---- the only home

    /** The first home added after the last one went is current at once. */
    @Test fun aHomeAddedAfterTheLastOneWentHasAPlaceOfItsOwnAtOnce() {
        val first = homes.add(x.base, "manual", signIn = x.signIn("one"))!!
        HaAuth.openHome(first.id)
        assertEquals("", HaPageData.space)
        assertTrue(HaAuth.removeHome(first.id))
        val next = homes.add(x.base, "manual", signIn = x.signIn("two"))!!
        assertEquals(next.id, prefs.homeId)
        assertTrue(HaAuth.openHome(next.id))
        assertEquals("not the removed one's", next.space, HaPageData.space)
        assertTrue(next.space.isNotEmpty())
    }

    /** The same answer in the right house, where the sign-in really is over: whoever is there says so, and signs in again. */
    @Test fun aSignInThatIsOverGoesWhenSomeoneSaysSo() {
        val (a, b) = two()
        val heard = LinkedBlockingQueue<Boolean>()
        val listener: (Boolean) -> Unit = { heard += it }
        HaAuth.addRefusedListener(listener)
        try {
            HaAuth.signInAgain()
            assertEquals("nothing was refused: nothing ends", "x for x-one", token())
            x.ended += "x-one"
            ask(force = true).get()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(true, heard.poll())
            x.asked.clear()
            HaAuth.signInAgain()
            until("signed out") { !HaAuth.signedIn }
            assertNull(homes.signIn(a))
            assertEquals("the same home, to sign in to", a, prefs.homeId)
            assertFalse("not someone leaving it", HaAuth.takeLeftHome())
            assertFalse(HaAuth.homeRefused)
            assertEquals("the other home's stays", x.signIn("two"), homes.signIn(b))
            assertEquals("a token nobody knows isn't sent again to be revoked", emptyList<String>(), x.asked.toList())
        } finally {
            HaAuth.removeRefusedListener(listener)
        }
    }

    @Test fun aSignInThatCantBeDeletedNowIsSaidAndStays() {
        val (a, _) = two()
        x.ended += "x-one"
        ask(force = true).get()
        dev.glassworks.testing.FakeAndroidKeyStore.down = true
        var failed = 0
        HaAuth.signInAgain { failed++ }
        until("someone hears of it") { shadowOf(Looper.getMainLooper()).idle(); failed == 1 }
        dev.glassworks.testing.FakeAndroidKeyStore.down = false
        assertEquals(x.signIn("one"), homes.signIn(a))
    }

    @Test fun aLateRefusalSaysNothingOfTheSignInThatReplacedIt() {
        val (a, _) = two()
        x.slow = "x-one"
        x.ended += "x-one"
        val late = ask()
        assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
        homes.keepSignIn(a, x.signIn("one-again"))
        HaAuth.signInStored("Signed in again")
        x.go.countDown()
        assertTrue(late.get() is HaAuth.Access.Failed)
        assertFalse(HaAuth.homeRefused)
        assertEquals("x for x-one-again", token())
    }

    /** Whoever heard that it's refused hears that it isn't any more, however that came. */
    @Test fun theEndOfARefusalIsHeardWhicheverWayItEnds() {
        val (a, b) = two()
        val heard = LinkedBlockingQueue<Boolean>()
        val listener: (Boolean) -> Unit = { heard += it }
        HaAuth.addRefusedListener(listener)
        try {
            for ((way, ends) in listOf("another home" to { assertTrue(HaAuth.openHome(b)) }, "a new sign-in" to { HaAuth.signInStored("Signed in again") }, "none" to { HaAuth.signInAgain() })) {
                HaAuth.openHome(a)
                x.ended += "x-one"
                ask(force = true).get()
                shadowOf(Looper.getMainLooper()).idle()
                heard.clear()
                assertTrue(way, HaAuth.homeRefused)
                x.ended.clear()
                ends()
                until(way) { shadowOf(Looper.getMainLooper()).idle(); heard.peek() == false }
                assertFalse(way, HaAuth.homeRefused)
                ask().get() // a new sign-in asks for the home's name and its dashboards on the same thread: a late answer to that belongs to this round
            }
        } finally {
            HaAuth.removeRefusedListener(listener)
        }
    }

    @Test fun aLateListOfDashboardsIsDropped() {
        val (a, b) = two()
        val go = CountDownLatch(1)
        val asked = LinkedBlockingQueue<String>()
        HaAuth.dashboardClient = { _, token -> asked += token; if ("one" in token) go.await(10, TimeUnit.SECONDS); listOf(Dashboard(token.substringAfter("x-"), "")) }
        HaAuth.ensureDashboards()
        assertEquals("x for x-one", asked.poll(10, TimeUnit.SECONDS))
        HaAuth.openHome(b)
        assertNull("the last home's list went", Dashboards.latest)
        HaAuth.ensureDashboards()
        until("the open home's list") { Dashboards.latest?.single()?.urlPath == "two" }
        go.countDown()
        finished("ha-dashboards")
        assertEquals("two", Dashboards.latest?.single()?.urlPath)
        assertEquals("", homes.get(a)!!.dashboards)
        assertEquals("two", DashboardOptions.parse(homes.get(b)!!.dashboards)?.single()?.urlPath)
    }

    @Test fun aHomesNameIsKeptAsItsOwnEvenWhenItComesLate() {
        val (a, b) = two()
        val go = CountDownLatch(1)
        val asking = CountDownLatch(1)
        HaAuth.homeFactsClient = { _, token -> if ("one" in token) { asking.countDown(); go.await(10, TimeUnit.SECONDS) }; HomeFacts(if ("one" in token) "Harbour House" else "Cabin", null, null, null) }
        HaAuth.ensureHomeName()
        assertTrue(asking.await(10, TimeUnit.SECONDS))
        HaAuth.openHome(b)
        HaAuth.ensureHomeName()
        until("the cabin's name") { homes.get(b)!!.title == "Cabin" }
        go.countDown()
        until("the first home's name") { homes.get(a)!!.title == "Harbour House" }
        assertEquals("Cabin", homes.get(b)!!.title)
    }

    // ---- another address of the same one

    private fun check(home: String, vararg urls: String, where: Where = Where.AT_HOME): HaAuth.Checked {
        val got = LinkedBlockingQueue<HaAuth.Checked>()
        HaAuth.checkAddress(home, where, urls.toList()) { got += it }
        until("an answer") { shadowOf(Looper.getMainLooper()).idle(); got.isNotEmpty() }
        return got.poll()!!
    }

    /** What [ha] was sent has no sign-in in it, nor a token. */
    private fun Ha.gotNoSignIn() = assertFalse("$asked", asked.any { "x-" in it || "client_id" in it })
    private val byName get() = x.base.replace("127.0.0.1", "localhost")

    @Test fun anAddressSomeoneTypedIsAskedForTheHomesOwnHomeAssistant() {
        val (a, _) = two()
        assertEquals("the first that answers", HaAuth.Checked.Same(byName), check(a, "http://127.0.0.1:9", byName))
        assertEquals(HaAuth.Checked.Another, check(a, y.base))
        assertEquals("the right one after another", HaAuth.Checked.Same(byName), check(a, y.base, byName))
        assertEquals(HaAuth.Checked.NoAnswer, check(a, "http://127.0.0.1:9"))
        assertEquals("the sign-in stays", x.signIn("one"), homes.signIn(a))
        assertFalse("and nobody is asked where this is", HaAuth.homeRefused)
        assertEquals("x for x-one", token())
        y.gotNoSignIn()
    }

    /** The check was on one network, and the phone is on the next one that looks the same as the address is saved. Nobody was asked there. */
    @Test fun anAddressCheckedOnTheLastNetworkMakesTheNextOneNobodysHome() {
        val (a, _) = two()
        token()
        for ((which, sure) in listOf(home.which to true, 77L to false)) {
            homes.change(a) { it.copy(sure = null) }
            net = home
            assertEquals(HaAuth.Checked.Same(x.base), check(a, x.base))
            net = home.copy(which = which)
            HaAuth.addressKept(a, x.base)
            assertEquals("on $which", which.takeIf { sure }, homes.get(a)!!.sure)
        }
    }

    @Test fun savingALocalAddressDoesNotConfirmTheWifiThatRelayedItsLink() {
        val (a, _) = two(secured("one"))
        homes.change(a) { it.copy(networks = listOf("home")) }
        y.relays = x
        assertEquals(secure, (look() as HomeReach.Way.At).url)
        assertEquals(HaAuth.Checked.Same(y.base), check(a, y.base))
        homes.change(a) { it.copy(alternatives = listOf(HomeRoute(Where.AT_HOME, HomeAddress(y.base, "manual", checked = true)))) }
        HaAuth.addressKept(a, y.base)
        assertTrue(homes.get(a)!!.byLink)
        assertEquals(y.base, (look() as HomeReach.Way.At).url)
        // Editing the same local address from the page that's now open cannot clear that restriction.
        assertEquals(HaAuth.Checked.Same(y.base), check(a, y.base))
        HaAuth.addressKept(a, y.base)
        val h = homes.get(a)!!
        assertTrue(h.byLink)
        assertFalse(HomeReach.mayBeHome(app, homes, h))
        assertTrue(HomeReach.silent(app, homes, h))
        assertEquals(secure, (look() as HomeReach.Way.At).url)
        assertTrue("can confirm if the outside address also fails", HomeReach.mayBeHome(app, homes, h))
        assertTrue(HaAuth.imHome(net))
        assertFalse(homes.get(a)!!.byLink)
        assertFalse(HomeReach.mayBeHome(app, homes, homes.get(a)!!))
        y.gotNoSignIn()
    }

    @Test fun savingAnAddressChecksTheWholeNetworkIncludingTheVpnRoutes() {
        val (a, _) = two()
        token()
        homes.change(a) { it.copy(sure = null) }
        net = home.copy(vpn = true, routes = listOf(HomeNetwork.Route("192.0.2.0", 24)))
        assertEquals(HaAuth.Checked.Same(x.base), check(a, x.base))
        net = net.copy(routes = emptyList())
        HaAuth.addressKept(a, x.base)
        assertNull(homes.get(a)!!.sure)
    }

    /** Anyone can answer "200, welcome" to every request, and send someone on to where the link is taken. */
    @Test fun aStrangerThatTakesEverythingIsNotTheHomes() {
        val (a, _) = two()
        y.takesAll = true
        assertEquals(HaAuth.Checked.Another, check(a, y.base))
        y.words = "welcome"
        assertEquals(HaAuth.Checked.Another, check(a, y.base))
        y.sendsTo = x.base
        x.asked.clear()
        assertEquals(HaAuth.Checked.Another, check(a, y.base))
        assertFalse("nobody follows it: ${x.asked}", x.asked.any { it.startsWith("/api/config") })
        y.gotNoSignIn()
    }

    @Test fun goingBackEndsTheCheck() {
        val (a, _) = two()
        token()
        y.slow = "/manifest.json"
        val got = LinkedBlockingQueue<HaAuth.Checked>()
        val stop = HaAuth.checkAddress(a, Where.AT_HOME, listOf(y.base)) { got += it }
        assertTrue(y.waiting.await(10, TimeUnit.SECONDS))
        stop()
        y.go.countDown()
        finished("ha-home")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("nothing more goes out", 1, y.asked.size)
        assertTrue("nor is anything said", got.isEmpty())
    }

    @Test fun aHomeThatWentOrIsSignedInAnewEndsTheCheckToo() {
        for (end in listOf<(String) -> Unit>({ HaAuth.removeHome(it) }, { homes.keepSignIn(it, x.signIn("another")) })) {
            val (a, _) = two()
            token()
            val late = Ha("y")
            try {
                late.slow = "/manifest.json"
                HaAuth.checkAddress(a, Where.AT_HOME, listOf(late.base)) {}
                assertTrue(late.waiting.await(10, TimeUnit.SECONDS))
                end(a)
                late.go.countDown()
                finished("ha-home")
                assertEquals("${late.asked}", 1, late.asked.size)
            } finally {
                late.stop()
            }
        }
    }

    @Test fun aCheckThatTakesTooLongIsOver() {
        val (a, _) = two()
        y.slow = "/manifest.json"
        val got = LinkedBlockingQueue<HaAuth.Checked>()
        HaAuth.checkAddress(a, Where.AT_HOME, listOf(y.base)) { got += it }
        assertTrue(y.waiting.await(10, TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(21))
        assertEquals(HaAuth.Checked.NoAnswer, got.poll())
        y.go.countDown()
        finished("ha-home")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("said once", got.isEmpty())
        assertEquals("and nothing more goes out", 1, y.asked.size)
    }

    @Test fun whatElseCanBeInTheWayHasItsOwnAnswer() {
        val (a, _) = two()
        val proof = HaAuth.homeProofClient
        HaAuth.homeProofClient = { _, _ -> x.proof.copy(localOnly = true) }
        y.asked.clear()
        assertEquals("an account that only works at home", HaAuth.Checked.HomeOnly, check(a, y.base, where = Where.AWAY))
        assertFalse(y.asked.any { it.startsWith("/api/config") })
        assertEquals(HaAuth.Checked.Same(byName), check(a, byName))
        HaAuth.homeProofClient = { _, _ -> null }
        assertEquals("nobody there to ask", HaAuth.Checked.CantAsk(y.base), check(a, y.base))
        HaAuth.homeProofClient = proof
        homes.keepSignIn(a, x.signIn("one").copy(clientId = "http://100.101.102.103:8123/glassworks/"))
        assertEquals("a sign-in that Home Assistant takes in one place only", HaAuth.Checked.Bound(byName, "100.101.102.103"), check(a, byName))
        y.gotNoSignIn()
        homes.keepSignIn(a, null)
        assertEquals("nobody signed in: nothing to tell it by", HaAuth.Checked.NoAnswer, check(a, byName))
    }

    @Test fun automaticChecksKeepSignedLinksOffHttpAwayUntilItIsAllowed() {
        val (id, _) = two(first = secured("one"))
        val pending = HomeRoute(Where.AWAY, HomeAddress(y.base, "manual"))
        homes.change(id) { it.copy(alternatives = listOf(pending)) }
        net = away
        y.relays = x
        HaAuth.homeFactsClient = { _, _ -> HomeFacts("Harbour", null, null, null) }
        HaAuth.ensureHomeName()
        until("received the name") { homes.get(id)!!.name == "Harbour" }
        finished("ha-home-name")
        assertTrue("no automatic probe at an unapproved address", y.asked.isEmpty())
        assertEquals(pending, homes.get(id)!!.alternatives.single())

        homes.change(id) { it.copy(alternatives = listOf(pending.copy(address = pending.address.copy(plain = true)))) }
        HaAuth.askAgain(id)
        until("an approved address can still prove itself") { homes.get(id)!!.alternatives.single().address.checked }
        assertTrue(y.asked.any { it.startsWith("/api/config") })
    }

    @Test fun anAccountBecomingLocalWhileSigningStopsTheProofBeforeItLeaves() {
        val (id, _) = two(first = secured("one"))
        val pending = HomeRoute(Where.AWAY, HomeAddress(stranger, "manual"))
        homes.change(id) { it.copy(alternatives = listOf(pending)) }
        HaAuth.homeFactsClient = { _, _ -> HomeFacts(null, null, null, null) }
        HaAuth.homeProofClient = { _, _ ->
            homes.change(id) { it.copy(localOnly = true) }
            x.proof
        }
        HaAuth.ensureHomeName()
        until("account restricted while signing") { homes.get(id)!!.localOnly }
        finished("ha-home-name")
        assertTrue(y.asked.none { it.startsWith("/api/config") })
        assertEquals(pending, homes.get(id)!!.alternatives.single())
    }

    @Test fun aLateVerificationCannotReenableAnAwayRouteForALocalAccount() {
        val (id, _) = two(first = secured("one"))
        val pending = HomeRoute(Where.AWAY, HomeAddress(stranger, "manual"))
        homes.change(id) { it.copy(alternatives = listOf(pending)) }
        HaAuth.homeFactsClient = { _, _ -> HomeFacts(null, null, null, null) }
        y.slow = "/api/config"
        y.relays = x
        HaAuth.ensureHomeName()
        try {
            assertTrue(y.waiting.await(10, TimeUnit.SECONDS))
            homes.change(id) { it.copy(localOnly = true) }
        } finally {
            y.go.countDown()
        }
        finished("ha-home-name")
        assertEquals(pending, homes.get(id)!!.alternatives.single())
    }

    /** Home Assistant may still have an address that's somebody else's by now. */
    @Test fun anAddressHomeAssistantReportsIsCheckedToo() {
        val (a, _) = two()
        HaAuth.homeFactsClient = { _, _ -> HomeFacts(null, "$secure/", null, null) }
        HaAuth.ensureHomeName()
        until("its own") { homes.get(a)!!.alternatives.singleOrNull()?.address == HomeAddress(secure, HomeFacts.SOURCE, checked = true) }
        HaAuth.homeFactsClient = { _, _ -> HomeFacts(null, "$stranger/", null, null) }
        HaAuth.askAgain(a)
        until("asked") { y.asked.any { it.startsWith("/api/config") } }
        until("not kept") { homes.get(a)!!.alternatives.isEmpty() }
        y.gotNoSignIn()
        homes.change(a) { it.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(stranger, "manual", checked = true)))) }
        HaAuth.askAgain(a)
        until("what someone typed stays, and isn't used") { homes.get(a)!!.alternatives.singleOrNull()?.address == HomeAddress(stranger, "manual", checked = false) }
    }

    /** At a friend's, say, whose Home Assistant has the same address: the second address is the first one's. */
    @Test fun aNewSignInHasToProveTheSecondAddressAgain() {
        val (a, _) = two()
        token() // which makes it sure of this network: else it would go to the other address
        HaAuth.homeFactsClient = { _, token -> HomeFacts(token, null, null, null) }
        homes.change(a) { it.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(stranger, "manual", checked = true)))) }
        HaAuth.ensureHomeName()
        until("asked") { homes.get(a)!!.name == "x for x-one" }
        finished("ha-home-name")
        homes.change(a) { it.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(stranger, "manual", checked = true)))) }
        prefs.auth = x.signIn("one")
        assertTrue("the same sign-in: nothing changed", homes.get(a)!!.alternatives.single().address.checked)
        prefs.auth = x.signIn("anew")
        assertFalse(homes.get(a)!!.alternatives.single().address.checked)
        HaAuth.signInStored("test")
        until("and it says anew who it is") { homes.get(a)!!.name == "x for x-anew" }
        assertTrue(HaAuth.heardFrom(a))
    }

    /** Android publishes a preference edit in memory before the disk write can fail. */
    private fun failCommit(file: SharedPreferences, action: () -> Unit) = onCommit(file, answer = false, seen = {}, action)

    /** [seen] runs as soon as an edit can be read, before the code that made it goes on. */
    private fun onCommit(file: SharedPreferences, answer: Boolean, seen: () -> Unit, action: () -> Unit) {
        val raw = file.javaClass.getDeclaredField("raw").apply { isAccessible = true }
        val original = raw.get(file) as SharedPreferences
        val failing = object : SharedPreferences by original {
            override fun edit(): SharedPreferences.Editor {
                val staged = original.edit()
                return object : SharedPreferences.Editor by staged {
                    override fun commit(): Boolean {
                        staged.commit()
                        seen()
                        return answer
                    }
                }
            }
        }
        raw.set(file, failing)
        try { action() } finally { raw.set(file, original) }
    }

    @Test fun failedPanelReplacementRestoresAllThreeStoredValuesEvenWithoutRotation() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        try {
            prefs.auth = x.signIn("one")
            for (retire in listOf(true, false)) {
                failCommit(prefs.signInFile) {
                    val error = runCatching { prefs.storeAuth(y.signIn("two"), retire) }.exceptionOrNull()
                    assertTrue(error is SignInNotStored)
                }
                assertEquals(x.signIn("one"), KioskPrefs(app).auth)
                assertEquals("", WebContexts.current(app, ""))
            }
        } finally {
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun failedPanelSignOutLeavesTheSignInAndTheScreenAlone() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        val events = mutableListOf<Boolean>()
        val listener: (Boolean) -> Unit = { events += it }
        try {
            prefs.setHaUrl(x.base, "manual")
            HaAuth.storeSignIn(x.signIn("one"), "initial", notify = false)
            assertTrue(HaAuth.signedIn)
            val generation = HaAuth.signInGeneration
            HaAuth.addListener(listener)
            failCommit(prefs.signInFile) {
                val done = LinkedBlockingQueue<Boolean>()
                HaAuth.signOut("test") { done += it }
                assertEquals(false, done.poll(10, TimeUnit.SECONDS))
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(x.signIn("one"), KioskPrefs(app).auth)
            assertEquals("", WebContexts.current(app, ""))
            assertTrue(HaAuth.signedIn)
            assertTrue(events.isEmpty())
            assertEquals(generation, HaAuth.signInGeneration)
        } finally {
            HaAuth.removeListener(listener)
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    private fun homesFile() =
        homes.javaClass.getDeclaredField("sp").apply { isAccessible = true }.get(homes) as SharedPreferences

    private fun denied(reason: String?) =
        HaAuth::class.java.getDeclaredField("accessDenied").apply { isAccessible = true }.set(HaAuth, reason)

    /** Pocket looks from the main thread, at any moment: signed out must never be there with what it says about a sign-in. */
    @Test fun whoeverSeesTheSignInGoneSeesWhatItLeftBehind() {
        val (a, _) = two()
        denied("test")
        x.ended += "x-one"
        ask(force = true).get()
        assertTrue(HaAuth.homeRefused)
        val seen = LinkedBlockingQueue<List<Any?>>()
        onCommit(homesFile(), answer = true, seen = {
            if (homes.signIn(a) == null) seen += listOf(HaAuth.homeRefused, HaAuth.accessDenied, HaAuth.takeLeftHome())
        }) {
            val done = LinkedBlockingQueue<Boolean>()
            HaAuth.signOut("test") { done += it }
            assertEquals(true, done.poll(10, TimeUnit.SECONDS))
        }
        assertEquals("refused, denied, left by someone", listOf(false, null, true), seen.poll())
    }

    @Test fun aSignOutThatWasNotSavedKeepsTheRefusalAndLeavesNobodySignedOut() {
        val (a, _) = two()
        x.ended += "x-one"
        ask(force = true).get()
        denied("test")
        failCommit(homesFile()) {
            val done = LinkedBlockingQueue<Boolean>()
            HaAuth.signOut("test") { done += it }
            assertEquals(false, done.poll(10, TimeUnit.SECONDS))
        }
        assertEquals(x.signIn("one"), homes.signIn(a))
        assertTrue(HaAuth.homeRefused)
        assertEquals("test", HaAuth.accessDenied)
        assertFalse(HaAuth.takeLeftHome())
        denied(null)
    }

    /** A refusal that's on its way when someone signs out comes too late to say anything. [then] runs as it's told. */
    private fun panelSignOutBehindAnExpiry(then: () -> Unit) {
        x.slow = "x-one"
        x.ended += "x-one"
        val refused = LinkedBlockingQueue<HaAuth.Access>()
        HaAuth.accessToken(force = true) { then(); refused += it }
        assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
        val done = LinkedBlockingQueue<Boolean>()
        HaAuth.signOut("queued") { done += it }
        x.go.countDown()
        assertTrue(refused.poll(10, TimeUnit.SECONDS) is HaAuth.Access.Failed)
        assertEquals(prefs.auth == null, done.poll(10, TimeUnit.SECONDS))
    }

    @Test fun aPanelSignOutBehindAnExpiryStillRetiresThePageUnlessSomeoneSignedInAgain() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        try {
            prefs.setHaUrl(x.base, "manual")
            for (again in listOf(true, false)) {
                x.ended.clear(); x.waiting = CountDownLatch(1); x.go = CountDownLatch(1)
                HaAuth.storeSignIn(x.signIn("one"), "test", notify = false)
                val before = WebContexts.current(app, "")
                HaPageStorage.of(app).put(x.base, """{"tab":"mine"}""")
                var next = ""
                panelSignOutBehindAnExpiry { if (again) { next = WebContexts.current(app, ""); HaAuth.storeSignIn(x.signIn("two"), "again", notify = false) } }
                finishPageWrites()
                assertNotEquals("the page went with the tap", before, WebContexts.current(app, ""))
                assertNull(HaPageStorage.of(app).items(x.base))
                if (again) {
                    assertEquals(x.signIn("two"), prefs.auth)
                    assertEquals("the newer sign-in's page", next, WebContexts.current(app, ""))
                    prefs.auth = null
                } else assertNull(prefs.auth)
            }
        } finally {
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun aPocketSignOutBehindAnExpiryStillRetiresThePageUnlessSomeoneSignedInAgain() {
        val (a, b) = two()
        val lock = HaAuth::class.java.getDeclaredField("homeLock").apply { isAccessible = true }.get(HaAuth)
        val expire = HaAuth::class.java.declaredMethods.single { it.name == "clearHomeRefused" }.apply { isAccessible = true }
        HaPageStorage.of(app).put(x.base, """{"tab":"mine"}""")
        for (again in listOf(true, false)) {
            val before = WebContexts.current(app, "")
            val done = LinkedBlockingQueue<Boolean>()
            // The sign-out's own thread waits for the lock while the sign-in ends.
            synchronized(lock) {
                HaAuth.signOut("queued") { done += it }
                expire.invoke(HaAuth, a, homes.signIn(a), HaAuth.signInGeneration, "invalid_grant", false)
                assertNull(homes.signIn(a))
                if (again) HaAuth.storeSignIn(x.signIn("again"), "test", a, notify = false)
            }
            assertEquals(!again, done.poll(10, TimeUnit.SECONDS))
            finishPageWrites()
            assertEquals(x.signIn("two"), homes.signIn(b))
            assertEquals("the other home's", b, WebContexts.current(app, b))
            if (again) {
                assertEquals(x.signIn("again"), homes.signIn(a))
                assertEquals("the newer sign-in's page", before, WebContexts.current(app, ""))
                assertEquals("mine", HaPageStorage.of(app).items(x.base)?.optString("tab"))
            } else {
                assertNull(homes.signIn(a))
                assertNotEquals(before, WebContexts.current(app, ""))
                assertCopyRemoved("")
            }
        }
    }

    private val homeLock = HaAuth::class.java.getDeclaredField("homeLock").apply { isAccessible = true }.get(HaAuth)!!

    /**
     * [act] runs once, as another thread would that gets [homeLock] just then: at the first look at which mode the app is in
     * for which [at] holds, given the names of the functions looking. These looks come first in each step of a sign-out.
     */
    private fun atALook(at: (List<String>) -> Boolean, act: () -> Unit, during: () -> Unit) {
        val file = prefs.settingsFile
        val raw = file.javaClass.getDeclaredField("raw").apply { isAccessible = true }
        val original = raw.get(file) as SharedPreferences
        val due = java.util.concurrent.atomic.AtomicBoolean(true)
        raw.set(file, object : SharedPreferences by original {
            override fun getBoolean(key: String, defValue: Boolean): Boolean {
                if (key == "pocket" && due.get() && at(Thread.currentThread().stackTrace.map { it.methodName }) && due.getAndSet(false)) act()
                return original.getBoolean(key, defValue)
            }
        })
        try { during() } finally { raw.set(file, original) }
        assertFalse("nobody looked there", due.get())
    }

    /** The open home's sign-in, or the panel's, runs out: Home Assistant refused it. */
    private fun runOut(home: String? = null) = synchronized(homeLock) {
        fun of(name: String) = HaAuth::class.java.declaredMethods.single { it.name == name }.apply { isAccessible = true }
        if (home == null) of("changeAuthLocked").invoke(HaAuth, null, null, null, false, true, prefs, false, false)
        else of("clearHomeRefused").invoke(HaAuth, home, homes.signIn(home), HaAuth.signInGeneration, "invalid_grant", false)
    }

    private fun signedInPanel(test: () -> Unit) {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        try {
            prefs.setHaUrl(x.base, "manual")
            HaAuth.storeSignIn(x.signIn("one"), "test", notify = false)
            test()
        } finally {
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    /** [behind] happens while the auth thread is busy, after someone signed out of the panel. */
    private fun queuedPanelSignOut(tap: ((Boolean) -> Unit) -> Unit = { HaAuth.signOut("queued", done = it) }, behind: () -> Unit): Boolean? {
        x.slow = "x-one"
        val busy = ask(force = true)
        assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
        val done = LinkedBlockingQueue<Boolean>()
        try { tap { done += it }; behind() } finally { x.go.countDown() }
        busy.get()
        return done.poll(10, TimeUnit.SECONDS)
    }

    /** The tap ends the sign-in that is there then. One that comes before Home Assistant was told of it is left alone. */
    @Test fun aSignInAfterThePanelSignOutIsLeftAlone() = signedInPanel {
        val before = WebContexts.current(app, "")
        var next = ""
        assertEquals("someone is signed in", false, queuedPanelSignOut {
            assertNull("gone with the tap", prefs.auth)
            next = WebContexts.current(app, "")
            HaAuth.storeSignIn(x.signIn("two"), "again", notify = false)
        })
        assertEquals(x.signIn("two"), prefs.auth)
        assertNotEquals(before, next)
        assertEquals(next, WebContexts.current(app, ""))
    }

    /** Whoever signs in while someone taps Sign out has a page of their own, which that sign-out isn't about. */
    @Test fun aPanelSignOutIsAboutThePageThatWasThereWithItsSignIn() = signedInPanel {
        val replaced = java.util.concurrent.atomic.AtomicBoolean()
        fun replace() {
            if (!replaced.getAndSet(true)) HaAuth.storeSignIn(x.signIn("two"), "again", notify = false)
        }
        lateinit var next: String
        // Between the sign-in's number and its page, when the lock is free there.
        val done = queuedPanelSignOut(tap = { answer ->
            val look = runCatching {
                atALook({ "getHomeSpace" in it && !Thread.holdsLock(homeLock) }, ::replace) { HaAuth.signOut("queued", done = answer) }
            }
            if (!replaced.get()) assertTrue(look.exceptionOrNull().toString(), look.exceptionOrNull() is AssertionError)
        }) {
            replace()
            next = WebContexts.current(app, "")
            HaPageStorage.of(app).put(x.base, """{"tab":"next"}""")
            runOut()
        }
        assertEquals("nobody is signed in", true, done)
        finishPageWrites()
        assertEquals("the next one's page", next, WebContexts.current(app, ""))
        assertEquals("next", HaPageStorage.of(app).items(x.base)?.optString("tab"))
    }

    @Test fun aPocketSignOutIsAboutThePageThatWasThereWithItsSignIn() {
        val (a, _) = two()
        val replaced = java.util.concurrent.atomic.AtomicBoolean()
        fun replace() {
            if (!replaced.getAndSet(true)) HaAuth.storeSignIn(x.signIn("next"), "again", a, notify = false)
        }
        val done = LinkedBlockingQueue<Boolean>()
        val go = CountDownLatch(1)
        lateinit var next: String
        // The sign-out's own thread waits at its first look.
        atALook({ look -> Thread.currentThread().name == "ha-home" && look.any { it.startsWith("signOutOf") } }, { go.await(10, TimeUnit.SECONDS) }) {
            val look = runCatching {
                atALook({ "signOutOf" in it && !Thread.holdsLock(homeLock) && Thread.currentThread().name != "ha-home" }, ::replace) {
                    HaAuth.signOut("queued") { done += it }
                }
            }
            if (!replaced.get()) assertTrue(look.exceptionOrNull().toString(), look.exceptionOrNull() is AssertionError)
            replace()
            next = WebContexts.current(app, "")
            HaPageStorage.of(app).put(x.base, """{"tab":"next"}""")
            runOut(a)
            go.countDown()
            assertEquals("nobody is signed in", true, done.poll(10, TimeUnit.SECONDS))
        }
        finishPageWrites()
        assertEquals("the next one's page", next, WebContexts.current(app, ""))
        assertEquals("next", HaPageStorage.of(app).items(x.base)?.optString("tab"))
    }

    /** Between the look at the sign-in and its removal. */
    @Test fun aPocketSignOutWhoseSignInRunsOutAtTheLastMomentStillRetiresThePage() {
        val (a, b) = two()
        for (again in listOf(true, false)) {
            val before = WebContexts.current(app, "")
            HaPageStorage.of(app).put(x.base, """{"tab":"mine"}""")
            val done = LinkedBlockingQueue<Boolean>()
            atALook({ "clearHome" in it }, act = {
                runOut(a)
                if (again) HaAuth.storeSignIn(x.signIn("again"), "test", a, notify = false)
            }) {
                HaAuth.signOut("test") { done += it }
                assertEquals(true, done.poll(10, TimeUnit.SECONDS))
            }
            finishPageWrites()
            assertEquals(x.signIn("two"), homes.signIn(b))
            assertEquals("the other home's", b, WebContexts.current(app, b))
            if (again) {
                assertEquals(x.signIn("again"), homes.signIn(a))
                assertEquals("the newer sign-in's page", before, WebContexts.current(app, ""))
                assertEquals("mine", HaPageStorage.of(app).items(x.base)?.optString("tab"))
            } else {
                assertNull(homes.signIn(a))
                assertNotEquals(before, WebContexts.current(app, ""))
                assertCopyRemoved("")
            }
        }
    }

    @Test fun aSignOutAfterExpiryThatWasNotSavedSaysSo() {
        fun signOut() = LinkedBlockingQueue<Boolean>().also { done -> HaAuth.signOut("test") { done += it } }.poll(10, TimeUnit.SECONDS)
        val (a, _) = two()
        homes.keepSignIn(a, null)
        failCommit(homesFile()) { assertEquals("Pocket", false, signOut()) }
        assertEquals("", WebContexts.current(app, ""))
        assertEquals(true, signOut())
        assertNotEquals("", WebContexts.current(app, ""))
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        try {
            prefs.setHaUrl(x.base, "manual")
            assertNull(prefs.auth)
            val before = WebContexts.current(app, prefs.homeSpace)
            failCommit(prefs.signInFile) { assertEquals("a panel", false, signOut()) }
            assertEquals(before, WebContexts.current(app, prefs.homeSpace))
            assertEquals(true, signOut())
        } finally {
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun afterAResetTheNextFirstHomeSeesNothingOfTheHomesBefore() {
        val (a, b) = two()
        HaPageStorage.of(app).put(x.base, """{"tab":"first"}""")
        assertTrue(HaAuth.openHome(b))
        HaAuth.storeSignIn(x.signIn("other"), "test", b, notify = false)
        HaPageStorage.of(app).put(x.base, """{"tab":"second"}""")
        val rotated = WebContexts.current(app, b)
        assertNotEquals(b, rotated)
        finishPageWrites()
        val copies = app.getSharedPreferences("ha_page_storage", 0)
        val file = app.getSharedPreferences("homes", 0)
        val (kept, before) = copies.all.toMap() to file.all.toMap()

        failCommit(homesFile()) { assertFalse(homes.clear()) }
        finishPageWrites()
        assertEquals("nothing changed", before, file.all)
        assertEquals(kept, copies.all)
        assertEquals(listOf(a, b), homes.all.map { it.id })

        assertTrue(homes.clear())
        assertCopyRemoved("")
        assertCopyRemoved(rotated)
        assertTrue("for the browser to clear", file.contains("retired_web_context:") && file.contains("retired_web_context:$rotated"))
        val next = homes.add(x.base, "manual", signIn = x.signIn("three"))!!
        assertTrue(HaAuth.openHome(next.id))
        assertEquals("the app's own place again", "", prefs.homeSpace)
        assertTrue(WebContexts.current(app, "").isNotEmpty())
        assertNull(HaPageStorage.of(app).items(x.base))
    }

    @Test fun startingOverWithNoHomeYetChangesNoContext() {
        assertTrue(homes.all.isEmpty())
        assertTrue(homes.clear())
        val keys = app.getSharedPreferences("homes", 0).all.keys
        assertTrue(keys.toString(), keys.none { "web_context" in it || it == "spaces_gone" })
        assertEquals("", WebContexts.current(app, ""))
    }

    @Test fun failedHomeMoveKeepsTheAccountAddressAndPage() {
        val (id, _) = two()
        val old = homes.get(id)
        failCommit(homesFile()) { assertFalse(HaAuth.moveHome(id, y.base, y.signIn("new"))) }
        assertEquals(old, homes.get(id))
        assertEquals(x.signIn("one"), homes.signIn(id))
        assertEquals("", WebContexts.current(app, ""))
        assertFalse(app.getSharedPreferences("homes", 0).contains("retired_web_context:"))
    }

    @Test fun movingWithAnotherSignInRetiresOnlyTheOldPageAndItsCopy() {
        val (id, other) = two()
        HaPageStorage.of(app).put(x.base, """{"tab":"first"}""")
        assertTrue(HaAuth.moveHome(id, y.base, y.signIn("new")))
        assertNotEquals("", WebContexts.current(app, ""))
        assertCopyRemoved("")
        assertEquals(other, WebContexts.current(app, other))
    }

    @Test fun movingWithoutAReplacementKeepsThePage() {
        val (id, _) = two()
        assertTrue(HaAuth.moveHome(id, y.base))
        assertEquals("", WebContexts.current(app, ""))
        homes.change(id) { it.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(secure, "manual", checked = true)))) }
        assertTrue(HaAuth.moveHome(id, secure, where = Where.AWAY, promote = true))
        assertEquals("", WebContexts.current(app, ""))
        homes.keepSignIn(id, null)
        assertTrue(HaAuth.moveHome(id, x.base, x.signIn("new")))
        assertEquals("", WebContexts.current(app, ""))
    }

    /** Only the old sign-in may use the previously verified address, even after the move unchecks it. */
    @Test fun aHomeMovesWithTheSignInMadeThere() {
        val (a, _) = two()
        token()
        homes.change(a) { it.copy(dashboard = "${x.base}/lovelace/hall", alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(secure, "manual", checked = true)))) }
        x.asked.clear()
        posts.clear()
        assertTrue(HaAuth.moveHome(a, y.base, y.signIn("new")))
        finished("ha-home")
        assertTrue("only the old home's HTTPS address", posts.singleOrNull() == "$secure/auth/revoke")
        assertTrue("only the replaced sign-in", x.asked.singleOrNull() == "/auth/revoke {token=x-one}")
        assertEquals(y.signIn("new"), prefs.auth)
        assertEquals("${y.base}/lovelace/hall", prefs.urlSetting)
        assertFalse("which may be another Home Assistant", homes.get(a)!!.alternatives.single().address.checked)
        x.asked.clear()
        assertEquals("y for y-new", token())
        assertEquals(emptyList<String>(), x.asked.toList())
    }

    @Test fun movingAnotherHomeSavesFirstAndDoesNotWaitForAnUnreachableOldAddress() {
        val (a, b) = two()
        val next = secured("new")
        val moved = CountDownLatch(1)
        val attempts = CopyOnWriteArrayList<Boolean>()
        HaAuth.http = object : HttpPoster {
            override fun get(url: String, maxBytes: Int) = error("unexpected request")
            override fun postForm(url: String, body: String): Pair<Int, String> {
                attempts += url == "${x.base}/auth/revoke" && body == OAuth.form("token" to "x-two") &&
                    KioskPrefs(app).homes!!.signIn(b) == next && moved.await(5, TimeUnit.SECONDS)
                throw java.io.IOException("offline")
            }
        }
        val log = moveLog {
            assertTrue(HaAuth.moveHome(b, next.haBase, next))
            moved.countDown()
        }
        assertEquals(listOf(true), attempts.toList())
        assertTrue("the failed revoke is reported", "revoke not confirmed" in log)
        assertFalse("no credentials or exception text", "x-two" in log || "x-new" in log || "offline" in log)
        assertEquals(next, homes.signIn(b))
        assertEquals(a, prefs.homeId)
    }

    @Test fun movingToAnotherNameForTheSameServerNeverRevokesTheKeptToken() {
        val (a, _) = two()
        assertTrue(HaAuth.moveHome(a, secure, secured("one")))
        finished("ha-home")
        assertTrue(posts.isEmpty())
        assertEquals(secured("one"), homes.signIn(a))
        assertEquals("", WebContexts.current(app, ""))
    }

    @Test fun aMoveThatCouldNotBeSavedNeverRevokesTheOldSignIn() {
        val (a, _) = two()
        // The address being promoted is no longer on the list.
        assertFalse(HaAuth.moveHome(a, y.base, y.signIn("new"), promote = true))
        finished("ha-home")
        assertTrue(posts.isEmpty())
        assertEquals(x.signIn("one"), homes.signIn(a))
    }

    private fun moveLog(move: () -> Unit): String {
        val out = System.out
        val printed = java.io.ByteArrayOutputStream()
        ShadowLog.clear()
        System.setOut(java.io.PrintStream(printed, true))
        try {
            move()
            finished("ha-home")
        } finally {
            System.setOut(out)
        }
        return printed.toString() + ShadowLog.getLogs().joinToString { it.msg }
    }

    @Test fun approvingTheNewAddressOnAnotherNetworkDoesNotAllowTheOldSignInThere() {
        val a = homes.add(x.base, "manual", signIn = x.signIn("one"), on = home)!!.id
        net = away
        val log = moveLog { assertTrue(HaAuth.moveHome(a, y.base, y.signIn("new"), on = away)) }
        assertTrue("the skipped revoke is reported", "no revoke sent" in log)
        assertFalse("no credentials in the log", "x-one" in log || "y-new" in log)
        assertTrue(posts.isEmpty())
        assertEquals(y.signIn("new"), homes.signIn(a))
    }

    @Test fun aMoveChecksForAnotherHouseAgainBeforeSendingTheRevoke() {
        val (a, _) = two()
        HomeNetwork.read = {
            if (Thread.currentThread().name == "ha-home") homes.change(a) { HomeReach.anotherHere(it, home) }
            home
        }
        assertTrue(HaAuth.moveHome(a, y.base, y.signIn("new"), on = home))
        finished("ha-home")
        assertTrue(posts.isEmpty())
        assertEquals(y.signIn("new"), homes.signIn(a))
    }

    @Test fun anAddressStaysWhichOfTheTwoItIs() {
        val a = homes.add(secure, "manual", signIn = secured("one"))!!.id
        homes.change(a) { it.copy(alternatives = listOf(HomeRoute(Where.AT_HOME, HomeAddress("http://192.168.1.10:8123", HomeFacts.SOURCE)))) }
        assertTrue("reached from anywhere with Tailscale on", HaAuth.moveHome(a, "http://100.101.102.103:8123"))
        assertEquals("http://100.101.102.103:8123", homes.get(a)!!.away)
        assertEquals("http://192.168.1.10:8123", homes.get(a)!!.atHome)
        assertTrue(homes.change(a) { it.copy(dashboard = "http://homeassistant.local:8123/") })
        assertEquals("set to another Home Assistant, it's anew", "http://homeassistant.local:8123", homes.get(a)!!.atHome)
    }

    @Test fun aHomeThatMovedKeepsItsSignInAndItsDashboard() {
        val (a, b) = two()
        homes.change(a) { it.copy(dashboard = "${x.base}/lovelace/hall?kiosk") }
        val moved = x.base.replace("127.0.0.1", "localhost")
        assertTrue(HaAuth.moveHome(a, moved))
        finished("ha-home")
        assertTrue(posts.none { it.endsWith("/auth/revoke") })
        assertEquals("$moved/lovelace/hall?kiosk", prefs.urlSetting)
        assertEquals(moved, prefs.haBase)
        assertTrue(HaAuth.signedIn)
        x.asked.clear()
        assertEquals("x for x-one", token())
        assertTrue("the client it was made for: ${x.asked}", "client_id=${x.base}/glassworks/" in x.asked.single())
        assertEquals("the other home is where it was", x.signIn("two"), homes.signIn(b))
        assertTrue("one that isn't open too", HaAuth.moveHome(b, moved))
        assertEquals(moved, homes.get(b)!!.base)
        assertEquals("with no page of its own", KioskPrefs.AUTO, homes.get(b)!!.dashboard)
    }

    @Test fun whereElseAHomeAnswersIsLearntFromIt() {
        val (a, _) = two()
        var name = "Harbour House"
        HaAuth.homeFactsClient = { _, _ -> HomeFacts(name, "https://harbour.example/", null, null) }
        HaAuth.ensureHomeName()
        until("its outside address") { homes.get(a)!!.away == "https://harbour.example" }
        assertEquals(x.base, homes.get(a)!!.atHome)
        homes.change(a) { it.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress("https://typed.example", "manual")))) }
        name = "Harbour House again"
        HaAuth.askAgain(a)
        until("asked again") { homes.get(a)!!.title == name }
        finished("ha-home-name")
        assertEquals("what someone typed stays", "https://typed.example", homes.get(a)!!.away)
        homes.change(a) { it.copy(alternatives = emptyList()) }
        HaAuth.askAgain(a)
        until("back to what it says") { homes.get(a)!!.away == "https://harbour.example" }
    }

    // ---- what goes out

    /** Every refresh token a Home Assistant was sent is one of its own, whatever happened in between. */
    // ---- its two addresses ([HomeReach])

    /** One home, signed in to at [x]'s http address, which is also behind [secure]. */
    private fun twoWays(source: String = HomeFacts.SOURCE): String {
        val a = homes.add(x.base, "manual", signIn = x.signIn("one"))!!.id
        homes.change(a) { it.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(secure, source, checked = true)))) }
        assertTrue(HaAuth.openHome(a))
        homes.change(a) { it.copy(sure = home.which, networks = listOf("home")) }
        return a
    }

    @Test fun localDashboardRefreshAndSignOutUseTheVerifiedHttpsAddress() {
        val a = twoWays()
        homes.change(a) { it.copy(networks = emptyList()) }
        assertEquals(x.base, (look() as HomeReach.Way.At).url)
        val fresh = ask().get() as HaAuth.Access.Ok
        assertEquals(x.base, fresh.base)
        assertEquals("x for x-one", fresh.accessToken)
        assertTrue(fresh.connection != null)
        assertTrue(HaAuth.stillFor(fresh, x.base))
        assertFalse(HaAuth.stillFor(fresh, secure))
        val cached = ask().get() as HaAuth.Access.Ok
        assertEquals(fresh.base, cached.base)
        assertTrue(cached.connection != null)
        assertEquals("no local knowledge from a remote refresh", emptyList<String>(), homes.get(a)!!.networks)
        assertEquals(x.signIn("one"), homes.signIn(a))
        assertEquals(listOf("$secure/auth/token"), posts.toList())
        val done = CountDownLatch(1)
        HaAuth.signOut("test") { done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        x.await { it.startsWith("/auth/revoke") }
        assertEquals(listOf("$secure/auth/token", "$secure/auth/revoke"), posts.toList())
    }

    @Test fun anAnnouncedHomeKeepsItsLongLivedSignInOffTheLookalikeWifi() {
        val (first, second) = two(secured("one"), secured("two"))
        homes.change(second) { it.copy(networks = listOf("home"), alternatives = listOf(HomeRoute(Where.AT_HOME, HomeAddress(y.base, "manual", checked = true)))) }
        y.relays = x
        val next = requireNotNull(HomeNear.here(homes.signedIn, homes.get(first), net, setOf(second)))
        assertTrue(next.open)
        assertEquals(second, next.home.id)
        assertTrue(HaAuth.openHome(second))
        assertEquals(secure, (look() as HomeReach.Way.At).url)
        HaAuth.lookAround()
        until("the signed link answered") { homes.get(second)!!.byLink }
        assertEquals(y.base, (look() as HomeReach.Way.At).url)
        val access = ask(force = true).get() as HaAuth.Access.Ok
        assertEquals("x for x-two", access.accessToken)
        assertEquals(y.base, access.base)
        assertTrue(HaAuth.openHome(first))
        assertTrue(HaAuth.removeHome(second))
        x.await { it.startsWith("/auth/revoke") && "x-two" in it }
        assertEquals(listOf("$secure/auth/token", "$secure/auth/token", "$secure/auth/revoke"), posts.toList())
        y.gotNoSignIn()
    }

    @Test fun aRefusalFromThePreferredAddressNeverTriesHttpOrEndsTheLocalSignIn() {
        val a = twoWays()
        look()
        x.ended += "x-one"
        assertEquals(HaAuth.Access.Failed("invalid_grant", signedOut = false), ask().get())
        assertEquals(listOf("$secure/auth/token"), posts.toList())
        assertEquals(x.signIn("one"), homes.signIn(a))
        assertTrue("the recovery question stays available", HaAuth.homeRefused)
        assertTrue(homes.get(a)!!.alternatives.single().address.checked)
        HaAuth.onNetworkChanged()
        assertTrue(ask(force = true).get() is HaAuth.Access.Failed)
        assertEquals("no immediate retry", listOf("$secure/auth/token"), posts.toList())
    }

    /** The dashboard is on a second HTTPS address. A connection failure there sends the refresh to a backup. */
    private fun dashboardWithFallback(backup: String = secure): Pair<String, String> {
        val pair = two(first = secured("one"), second = y.signIn("two"))
        val alternatives = listOf(stranger, backup).filterNot { it == secure }.map {
            HomeRoute(Where.AWAY, HomeAddress(it, "manual", checked = true))
        }
        assertTrue(homes.change(pair.first) { it.copy(alternatives = alternatives, baseIndex = alternatives.size, customOrder = true) })
        assertEquals(stranger, (look() as HomeReach.Way.At).url)
        return pair
    }

    private fun dashboardUnreachable(): HttpPoster {
        val original = HaAuth.http
        HaAuth.http = object : HttpPoster {
            override fun get(url: String, maxBytes: Int) = original.get(url, maxBytes)
            override fun postForm(url: String, body: String): Pair<Int, String> {
                if (url.startsWith(stranger)) {
                    posts += url
                    throw dev.glassworks.pocket.HomeConnection.Unreachable()
                }
                if (url.startsWith(secure)) return original.postForm(url, body)
                posts += url
                return 400 to """{"error":"invalid_grant"}"""
            }
        }
        return original
    }

    @Test fun theSignInAddressCannotSignOutAnotherDashboardAsItsFallback() {
        val (id, _) = dashboardWithFallback()
        val original = dashboardUnreachable()
        x.ended += "x-one"
        val failed = ask().get() as HaAuth.Access.Failed
        assertEquals("invalid_grant", failed.reason)
        assertFalse(failed.signedOut)
        assertEquals(secured("one"), homes.signIn(id))
        assertFalse(HaAuth.homeRefused)
        assertNull(HaAuth.accessDenied)
        assertTrue(ask(force = true).get() is HaAuth.Access.Failed)
        assertEquals("the retry limit still applies", listOf("$stranger/auth/token", "$secure/auth/token"), posts.toList())
        HaAuth.http = original
        HaAuth.onNetworkChanged()
        assertEquals(stranger, (ask(force = true).get() as HaAuth.Access.Ok).base)

        // Once the saved sign-in address is the dashboard again, it can report a genuine revocation.
        assertTrue(homes.change(id) { it.copy(alternatives = emptyList(), baseIndex = 0) })
        assertEquals(secure, (look() as HomeReach.Way.At).url)
        assertTrue((ask(force = true).get() as HaAuth.Access.Failed).signedOut)
        assertNull(homes.signIn(id))
    }

    @Test fun aLateFallbackRefusalDoesNotEraseTheHomeWeLeft() {
        val (id, other) = dashboardWithFallback()
        dashboardUnreachable()
        x.ended += "x-one"
        x.slow = "x-one"
        val late = ask()
        try {
            assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
            assertTrue(HaAuth.openHome(other))
        } finally {
            x.go.countDown()
        }
        assertEquals(nothing, late.get())
        assertEquals(secured("one"), homes.signIn(id))
        assertEquals(y.signIn("two"), prefs.auth)
        assertFalse(HaAuth.homeRefused)
    }

    @Test fun aThirdAddressCannotRefuseTheActiveHomeOrDiscardItsWorkingToken() {
        val backup = "https://backup.example"
        val (id, _) = dashboardWithFallback(backup)
        val access = token()
        posts.clear()
        dashboardUnreachable()
        val failed = ask(force = true).get() as HaAuth.Access.Failed
        assertEquals("invalid_grant", failed.reason)
        assertFalse(failed.signedOut)
        assertEquals(listOf("$stranger/auth/token", "$backup/auth/token"), posts.toList())
        assertFalse(HaAuth.homeRefused)
        assertNull(HaAuth.accessDenied)
        assertEquals(secured("one"), homes.signIn(id))
        assertEquals(access, token())
        assertEquals("only a forced refresh hit the network", 2, posts.size)
    }

    @Test fun aBackupRefusalDoesNotDenyAccessToTheActiveDashboard() {
        val (id, _) = two(first = secured("one"))
        val backup = HomeRoute(Where.AWAY, HomeAddress(stranger, "manual", checked = true))
        homes.change(id) { it.copy(alternatives = listOf(backup)) }
        assertEquals(secure, (look() as HomeReach.Way.At).url)
        val original = HaAuth.http
        HaAuth.http = object : HttpPoster {
            override fun get(url: String, maxBytes: Int) = original.get(url, maxBytes)
            override fun postForm(url: String, body: String): Pair<Int, String> {
                posts += url
                if (url.startsWith(secure)) throw dev.glassworks.pocket.HomeConnection.Unreachable()
                return 403 to """{"error":"access_denied","error_description":"Backup refused"}"""
            }
        }
        val refused = ask().get() as HaAuth.Access.Failed
        assertFalse(refused.signedOut)
        assertNull(refused.deniedReason)
        assertNull(HaAuth.accessDenied)
        assertNull((ask(force = true).get() as HaAuth.Access.Failed).deniedReason)
        assertEquals("keep the retry limit", listOf("$secure/auth/token", "$stranger/auth/token"), posts.toList())
        assertEquals(secured("one"), homes.signIn(id))
        HaAuth.http = original
        assertTrue(HaAuth.retryNow())
        assertEquals(secure, (ask(force = true).get() as HaAuth.Access.Ok).base)
    }

    @Test fun aDeniedHttpsRefreshKeepsRetriesAndSignOutOnHttps() {
        val a = twoWays()
        assertEquals(x.base, (look() as HomeReach.Way.At).url)
        for (denial in listOf(403 to "access_denied", 400 to "invalid_request", 401 to "unauthorized")) {
            posts.clear()
            x.refusal = denial
            assertTrue(ask(force = true).get() is HaAuth.Access.Failed)
            x.refusal = null
            val retry = ask(force = true).get()
            assertEquals("wait before trying again", listOf("$secure/auth/token"), posts.toList())
            assertTrue(retry is HaAuth.Access.Failed)
            assertTrue(homes.get(a)!!.alternatives.single().address.checked)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(HaAuth.MANUAL_RETRY_GAP_MS))
            assertTrue(HaAuth.retryNow())
            assertEquals(x.base, (ask(force = true).get() as HaAuth.Access.Ok).base)
            assertEquals(listOf("$secure/auth/token", "$secure/auth/token"), posts.toList())
        }
        x.refusal = 403 to "access_denied"
        assertTrue(ask(force = true).get() is HaAuth.Access.Failed)
        val done = CountDownLatch(1)
        HaAuth.signOut("test") { done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        x.await { it.startsWith("/auth/revoke") }
        assertEquals("$secure/auth/revoke", posts.last())
    }

    /** As the app does when it comes to the front. */
    private fun look() = homes.current!!.let { HomeReach.settle(app, homes, it) }

    /** The other house's router and Home Assistant are at the same addresses as the home's, and nothing there announces itself. */
    @Test fun anotherHouseThatLooksTheSameGetsNoToken() {
        val a = homes.add(secure, "manual", signIn = secured("one"))!!.id
        homes.change(a) { it.copy(networks = listOf("home"), alternatives = listOf(HomeRoute(Where.AT_HOME, HomeAddress(y.base, "manual", checked = true)))) }
        assertEquals(HomeReach.Way.At(secure, home = false), look())
        assertEquals("x for x-one", token())
        HaAuth.lookAround()
        until("asked who that is") { y.asked.any { it.startsWith("/api/config") } }
        finished("ha-home-here")
        y.gotNoSignIn()
        assertNull(homes.get(a)!!.sure)
        assertEquals("nor is it used", HomeReach.Way.At(secure, home = false), look())
        assertTrue("it's still the home's, at home", homes.get(a)!!.alternatives.single().address.checked)
        assertFalse(HomeReach.mayCarry(homes.get(a)!!, y.base, net))
        assertEquals("the sign-in stays", secured("one"), homes.signIn(a))
        assertFalse(HaAuth.homeRefused)
    }

    /**
     * A hostile Wi-Fi with something at the address at home that asks the real one: it passes for it. So that counts only
     * where the network looks like the home's, and anywhere else only a person's word does.
     */
    @Test fun someoneInBetweenDoesNotMakeAWifiTheHomes() {
        y.relays = x
        val a = homes.add(secure, "manual", signIn = secured("one"))!!.id
        homes.change(a) { it.copy(networks = listOf("home"), alternatives = listOf(HomeRoute(Where.AT_HOME, HomeAddress(y.base, "manual", checked = true)))) }
        val asked = LinkedBlockingQueue<String>()
        HaAuth.mayBeHere = { home, on -> assertEquals(net.which, on.which); asked += home; true }
        try {
            net = away
            look()
            HaAuth.homeFactsClient = { _, _ -> HomeFacts(null, null, null, null) }
            HaAuth.ensureHomeName()
            finished("ha-home"); finished("ha-home-name")
            HaAuth.lookAround()
            until("someone is asked") { shadowOf(Looper.getMainLooper()).idle(); asked.isNotEmpty() }
            assertEquals("its manifest, and no link", setOf("/manifest.json {}"), y.asked.toSet())
            assertEquals(listOf("home"), homes.get(a)!!.networks)
            assertNull(homes.get(a)!!.sure)
            token(force = true)
            look()
            assertEquals(secure, prefs.haBase)
            y.gotNoSignIn()
            asked.clear()
            net = away.copy(which = 12)
            HaAuth.lookAround()
            finished("ha-home-here")
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("once for each network", asked.isEmpty())
            assertEquals(listOf("away"), homes.get(a)!!.askedOn)
            assertFalse("their word on the last one is none on this", HaAuth.imHome(away))
            assertNull(homes.get(a)!!.sure)
            assertTrue("their word", HaAuth.imHome(net))
            assertEquals(12L, homes.get(a)!!.sure)
        } finally {
            HaAuth.mayBeHere = null
        }
    }

    /** The phone leaves while Home Assistant still answers, and the app goes on at the address outside: what was asked for the old one goes nowhere. */
    @Test fun aTokenGivenOutForOneAddressGoesToNoOther() {
        val a = twoWays()
        val sent = CopyOnWriteArrayList<String>()
        HaAuth.dashboardClient = { base, _ -> sent += "dashboards $base"; null }
        HaAuth.homeFactsClient = { base, _ -> sent += "facts $base"; null }
        val proof = HaAuth.homeProofClient
        HaAuth.homeProofClient = { base, token -> sent += "proof $base"; requireNotNull(proof)(base, token) }
        fun gone() { net = away; look(); assertEquals(secure, prefs.haBase) }
        look()
        x.slow = "x-one"
        HaAuth.ensureDashboards()
        HaAuth.ensureHomeName()
        assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
        gone()
        x.go.countDown()
        ask().get()
        finished("ha-home-name"); finished("ha-dashboards")
        assertEquals("nothing for the old one", emptyList<String>(), sent.filter { x.base in it })

        x.slow = null
        net = home
        look()
        assertEquals(x.base, prefs.haBase)
        token()
        y.slow = "/manifest.json"
        HaAuth.checkAddress(a, Where.AWAY, listOf(y.base)) {}
        assertTrue(y.waiting.await(10, TimeUnit.SECONDS))
        gone()
        y.go.countDown()
        finished("ha-home")
        assertEquals("nor while an address was being checked", emptyList<String>(), sent.filter { x.base in it })
        val ok = ask().get() as HaAuth.Access.Ok
        assertEquals(secure, ok.base)
        assertTrue(HaAuth.stillFor(ok, "$secure/lovelace"))
        assertFalse("a page at the old one gets none either", HaAuth.stillFor(ok, "${x.base}/lovelace"))
        assertFalse(HaAuth.stillFor(ok.copy(base = x.base), x.base))
    }

    /** Who someone is, and whether the home has a Thread network: asked at home, and the phone is elsewhere once the token is there and before the question goes out. */
    @Config(shadows = [LoopbackNetwork::class])
    @Test fun whatSetupAsksGoesOutOnlyWhereItsTokenMay() {
        net = home.copy(active = ShadowNetwork.newInstance(7))
        two()
        token()
        val threads = setOf("ha-greeting", "ha-thread-known")
        fun askBoth(): Int {
            x.asked.clear()
            val answered = CountDownLatch(2)
            HaAuth.askGreeting { answered.countDown() }
            HaAuth.askThreadNetwork { answered.countDown() }
            assertTrue("both are answered", answered.await(10, TimeUnit.SECONDS))
            return x.asked.count { it.startsWith("/api/websocket") }
        }
        assertEquals("at home both go out: ${x.asked}", 2, askBoth())
        assertEquals(2, shadowOf(net.active!!).boundSocketCount())
        HomeNetwork.read = { if (Thread.currentThread().name in threads) away else net }
        assertEquals("and here neither does: ${x.asked}", 0, askBoth())
    }

    @Test fun aLoginThatStartedOnAnotherNetworkCannotTradeItsCodeEvenOverHttps() {
        val a = homes.add(secure, "manual")!!.id
        assertTrue(HaAuth.openHome(a))
        val host = Around()
        val page = PageAuth(prefs, host).apply { pageOpened() }
        val login = page.loginPage()!!
        val state = OAuth.parseQuery(java.net.URI(login).rawQuery).getValue("state")
        net = away
        assertEquals("about:blank", page.redirect("$secure/glassworks/callback?code=made-up&state=${OAuth.enc(state)}"))
        until("the new login page") { "failed" in host.said }
        assertTrue(posts.isEmpty())
        assertNull(homes.signIn(a))
    }

    @Test fun retryingAHttpsLoginAtANewAddressUsesTheNewPagesNetwork() {
        val (a, _) = two()
        val host = Around()
        val page = PageAuth(prefs, host).apply { pageOpened() }
        fun back(login: String) {
            val state = OAuth.parseQuery(java.net.URI(login).rawQuery).getValue("state")
            assertEquals("about:blank", page.redirect("$secure/glassworks/callback?code=code&state=${OAuth.enc(state)}"))
        }
        val first = page.loginPageAt(secure, Where.AWAY, plain = false)
        net = away
        back(first)
        until("a fresh page on the new network") { host.retry != null }
        assertTrue(posts.isEmpty())
        assertEquals(x.signIn("one"), homes.signIn(a))
        back(requireNotNull(host.retry))
        until("the retry signed in") { homes.signIn(a)?.haBase == secure }
        finished("panel-signin")
        assertEquals("x-new", homes.signIn(a)!!.refreshToken)
    }

    /** The login page sent someone back at home, and the phone was on another network before the code went out. */
    @Config(shadows = [LoopbackNetwork::class])
    @Test fun aCodeIsTradedOnlyOnTheNetworkItCameBackOn() {
        val approved = home.copy(active = ShadowNetwork.newInstance(7))
        net = approved
        HaAuth.http = UrlConnectionPoster()
        val a = homes.add(x.base, "manual")!!.id
        assertTrue(HaAuth.openHome(a))
        val posted = LinkedBlockingQueue<() -> Unit>()
        val failed = CountDownLatch(1)
        val page = PageAuth(prefs, object : PageAuth.Host {
            override fun post(block: () -> Unit) { posted += block }
            override val alive = true
            override fun stopWaiting(reason: String) {}
            override fun signInFinishing(url: String) {}
            override fun signInFailed(loginPage: String?) {
                assertNull("no automatic reload of the old http login page on the new Wi-Fi", loginPage)
                failed.countDown()
            }
        })
        page.pageOpened()
        fun back() = page.redirect("${x.base}/glassworks/callback?code=made-up&state=${OAuth.enc(OAuth.parseQuery(java.net.URI(page.loginPage()!!).rawQuery).getValue("state"))}")
        back()
        net = away
        posted.poll(10, TimeUnit.SECONDS)!!()
        posted.poll(10, TimeUnit.SECONDS)!!() // it says that it failed
        assertTrue(failed.await(10, TimeUnit.SECONDS))
        assertFalse("${x.asked}", x.asked.any { "code=" in it })
        assertNull(homes.signIn(a))
        val bindings = shadowOf(approved.active!!)
        assertEquals(0, bindings.boundSocketCount())
        net = approved
        // Once the code exchange succeeds, loading the dashboard can bind a second socket.
        x.slow = "/auth/token"
        back()
        posted.poll(10, TimeUnit.SECONDS)!!()
        try {
            assertTrue("code reached the server", x.waiting.await(10, TimeUnit.SECONDS))
            assertEquals(1, bindings.boundSocketCount())
        } finally {
            x.go.countDown()
        }
        until("signed in") { homes.signIn(a) != null }
        finished("panel-signin")
        assertEquals(1, x.asked.count { "code=" in it })
        assertEquals("and that's the home's network", listOf("home"), homes.get(a)!!.networks)
        assertEquals(home.which, homes.get(a)!!.sure)
    }

    /** Over the address outside, Home Assistant says itself that it's the one at the address at home. */
    @Test fun onAWifiThatLooksLikeHomeItsOwnHomeAssistantMakesItSure() {
        val a = twoWays()
        token()
        net = home.copy(which = 8)
        look()
        token()
        x.asked.clear()
        HaAuth.lookAround()
        until("sure") { homes.get(a)!!.sure == 8L }
        assertFalse("no sign-in went out for that: ${x.asked}", x.asked.any { "refresh_token" in it })
        look()
        assertEquals(x.base, prefs.haBase)
        net = home.copy(which = 9)
        look()
        assertEquals("until the phone comes there again", secure, prefs.haBase)
        homes.change(a) { it.copy(networks = emptyList()) }
        x.asked.clear()
        HaAuth.lookAround()
        finished("ha-home-here")
        assertTrue("elsewhere nobody gets a link: ${x.asked}", x.asked.all { it.startsWith("/manifest.json") })
        assertNotEquals(9L, homes.get(a)!!.sure)
    }

    /** Asked for at home, and the phone is in a café by the time it's there: whoever has that address here doesn't get it. */
    @Test fun aTokenThatComesOnAnotherNetworkGoesNowhere() {
        val (a, _) = two()
        x.slow = "x-one"
        val late = ask()
        assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
        net = away
        x.go.countDown()
        assertEquals(HaAuth.Access.Failed("not_at_home", signedOut = false), late.get())
        for (n in listOf(home, away)) assertFalse("nobody knows which of the two it came over: $n", HomeReach.looks(homes.get(a)!!, n))
        x.asked.clear()
        assertEquals("nor does the next one", HaAuth.Access.Failed("not_at_home", signedOut = false), ask(force = true).get())
        assertEquals(emptyList<String>(), x.asked.toList())
        assertFalse("nobody refused it", HaAuth.homeRefused)
        assertEquals("still signed in", x.signIn("one"), homes.signIn(a))
        net = home
        assertEquals("at home the app asks", HomeReach.Way.Nowhere, look())
    }

    /** The phone comes to a network that looks the same right after the app was sure of the last one. */
    @Test fun aTokenThatWasAllowedOnTheLastNetworkDoesntGoOutOnTheNextOne() {
        val a = twoWays()
        net = home
        look()
        token()
        x.asked.clear()
        val next = home.copy(which = 77)
        val looks = java.util.concurrent.atomic.AtomicInteger()
        HomeNetwork.read = { if (Thread.currentThread().name == "ha-auth" && looks.getAndIncrement() == 0) home else next }
        assertEquals(HaAuth.Access.Failed("not_at_home", signedOut = false), ask(force = true).get())
        assertTrue("it looked again", looks.get() > 1)
        assertEquals(emptyList<String>(), x.asked.toList())
        assertNotEquals("nor is it sure of that one", next.which, homes.get(a)!!.sure)
    }

    /** Someone removes the home in that moment. Its sign-in is on its way out then, and has nothing more to ask for. */
    @Test fun aHomeThatIsRemovedBeforeItsTokenGoesOutAsksForNone() {
        val (a, _) = two()
        token()
        x.asked.clear()
        val looks = java.util.concurrent.atomic.AtomicInteger()
        HomeNetwork.read = { home.also { if (Thread.currentThread().name == "ha-auth" && looks.getAndIncrement() == 0) homes.remove(a) } }
        assertEquals(nothing, ask(force = true).get())
        assertEquals(emptyList<String>(), x.asked.toList())
    }

    @Test fun onANetworkThatIsntTheHomesNoTokenGoesOutOverHttp() {
        val (a, _) = two()
        assertEquals("x for x-one", token())
        assertEquals("known from here on", listOf("home"), homes.get(a)!!.networks)
        assertEquals(home.which, homes.get(a)!!.sure)
        net = away
        x.asked.clear()
        assertEquals("nor the one it has already", HaAuth.Access.Failed("not_at_home", signedOut = false), ask().get())
        assertEquals(HaAuth.Access.Failed("not_at_home", signedOut = false), ask(force = true).get())
        assertEquals(emptyList<String>(), x.asked.toList())
        assertFalse("nobody refused it", HaAuth.homeRefused)
        assertEquals("still signed in", x.signIn("one"), homes.signIn(a))
        net = home
        assertEquals("x for x-one", token())
    }

    @Test fun outsideTheSameSignInGoesToTheOtherAddress() {
        val a = twoWays()
        homes.change(a) { it.copy(dashboard = "${x.base}/lovelace/0?kiosk=1#top") }
        token()
        assertEquals(x.base, prefs.haBase)
        net = away
        assertEquals("until the app looks again", x.base, prefs.haBase)
        look()
        assertEquals(secure, prefs.haBase)
        assertEquals("$secure/lovelace/0?kiosk=1#top", prefs.url)
        assertEquals("as Home Assistant knows it", StoredAuth(secure, x.signIn("one").clientId, "x-one"), prefs.auth)
        assertTrue(HaAuth.signedIn)
        assertEquals("x for x-one", token(force = true))
        assertEquals("what's kept stays", x.signIn("one"), homes.signIn(a))
        assertEquals("this network isn't the home's", listOf("home"), homes.get(a)!!.networks)
    }

    /** Where it was made, over https, the same words end it ([overHttpsARefusalEndsTheSignIn]). */
    @Test fun aRefusalAtTheSecondAddressCostsNoSignIn() {
        for (source in listOf(HomeFacts.SOURCE, "manual")) {
            net = home
            val a = twoWays(source)
            token()
            net = away
            look()
            x.ended += "x-one"
            assertEquals(HaAuth.Access.Failed("invalid_grant", signedOut = false), ask(force = true).get())
            assertTrue("asked about", HaAuth.homeRefused)
            assertEquals(x.signIn("one"), homes.signIn(a))
            x.ended.clear()
        }
    }

    /** An account that only works at home, and a sign-in that only counts where it was made. */
    @Test fun aSecondAddressThatDoesntTakeTheSignInIsOutOfUse() {
        for (refusal in listOf(403 to "access_denied", 400 to "invalid_request")) {
            net = home
            val a = twoWays()
            token()
            net = away
            look()
            x.refusal = refusal
            assertEquals(HaAuth.Access.Failed(refusal.second, signedOut = false), ask(force = true).get())
            x.refusal = null
            assertFalse("nobody is asked where this is", HaAuth.homeRefused)
            assertEquals(x.signIn("one"), homes.signIn(a))
            assertFalse(homes.get(a)!!.alternatives.single().address.checked)
            assertEquals(HomeReach.Way.Nowhere, look())
            x.asked.clear()
            assertEquals("not_at_home", (ask(force = true).get() as HaAuth.Access.Failed).reason)
            assertEquals(emptyList<String>(), x.asked.toList())
        }
    }

    /** Someone takes the second address out while its answer is on its way: it's not the home's to say that the sign-in is over. */
    @Test fun aLateRefusalFromAnAddressThatWasTakenOutEndsNothing() {
        val a = twoWays()
        net = away
        look()
        x.slow = "x-one"
        x.ended += "x-one"
        val late = ask(force = true)
        assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
        homes.change(a) { it.copy(alternatives = emptyList()) }
        x.go.countDown()
        assertEquals(HaAuth.Access.Failed("invalid_grant", signedOut = false), late.get())
        assertEquals(x.signIn("one"), homes.signIn(a))
        assertFalse("nor is anyone asked about it", HaAuth.homeRefused)
        net = home
        look()
        x.ended.clear()
        assertEquals("and the next one goes out at once", "x for x-one", token())
    }

    /** Another Home Assistant says that it's at the home's address, and a token was on its way from there already. */
    @Test fun aLateTokenDoesntUndoThatSomeoneElseIsThere() {
        val (a, _) = two()
        token()
        x.slow = "x-one"
        val late = ask(force = true)
        assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
        homes.change(a) { HomeReach.anotherHere(it, net) }
        x.go.countDown()
        assertEquals(HaAuth.Access.Failed("not_at_home", signedOut = false), late.get())
        assertNull(homes.get(a)!!.sure)
    }

    /** Nor does another home that opens in between, or a new start of the app. Another connection does, and someone's word. */
    @Test fun aLookAtAnotherHomeDoesntUndoItEither() {
        val (a, b) = two()
        token()
        homes.change(a) { HomeReach.anotherHere(it, net) }
        assertTrue(HaAuth.openHome(b))
        assertTrue(HaAuth.openHome(a))
        assertEquals("it's on disk", net.which, KioskPrefs(app).homes!!.get(a)!!.stranger)
        x.asked.clear()
        assertEquals(HaAuth.Access.Failed("not_at_home", signedOut = false), ask(force = true).get())
        assertEquals(emptyList<String>(), x.asked.toList())
        assertTrue(HaAuth.imHome(net))
        assertEquals("x for x-one", token(force = true))
        homes.change(a) { HomeReach.anotherHere(it, net) }
        net = home.copy(which = 9)
        look()
        assertEquals("the next time there", "x for x-one", token(force = true))
    }

    /** Home Assistant refuses the old sign-in at the second address, and by then someone has made a new one that it takes. */
    @Test fun aLateRefusalOfAReplacedSignInLeavesTheSecondAddressAlone() {
        val a = twoWays()
        net = away
        look()
        x.slow = "x-one"
        x.refusal = 403 to "access_denied"
        val late = ask(force = true)
        assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
        homes.keepSignIn(a, secured("anew"))
        homes.change(a) { it.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(secure, "manual", checked = true)))) }
        x.go.countDown()
        assertTrue(late.get() is HaAuth.Access.Failed)
        assertTrue(homes.get(a)!!.alternatives.single().address.checked)
        assertEquals(secured("anew"), homes.signIn(a))
    }

    /** Out, with nothing at home to ask: someone signs in at the address for outside, and the one at home has to prove itself later. */
    @Test fun signingInAtTheSecondAddressMakesItTheOneTheHomeGoesBy() {
        val (a, _) = two()
        val hall = "/lovelace/hall"
        homes.change(a) { it.copy(dashboard = x.base + hall) }
        token()
        net = away
        assertTrue(HaAuth.moveHome(a, secure, secured("out"), Where.AWAY))
        val h = homes.get(a)!!
        assertEquals(listOf(secure, x.base), listOf(h.away, h.atHome))
        assertFalse(h.alternatives.single().address.checked)
        assertEquals(secure + hall, prefs.url)
        assertEquals("x for x-out", token())
        net = home.copy(which = 3)
        look()
        assertEquals("known by its look, and not used yet", secure, prefs.haBase)
        HaAuth.homeFactsClient = { _, _ -> HomeFacts(null, null, null, null) }
        HaAuth.askAgain(a)
        until("the same one answers at home") { homes.get(a)!!.sure == 3L }
        assertTrue(homes.get(a)!!.alternatives.single().address.checked)
        look()
        assertEquals(x.base, prefs.haBase)
        assertEquals(x.base + hall, prefs.url)
    }

    @Test fun signingOutElsewhereTellsNobodyOverHttp() {
        val (a, _) = two()
        token()
        net = away
        x.asked.clear()
        assertTrue(HaAuth.removeHome(a))
        finished("ha-home")
        assertEquals(emptyList<String>(), x.asked.toList())
    }

    /** Asked at home, and the phone is somewhere else as the token is about to go. The home isn't there any more to ask about. */
    @Test fun aSignOutThatIsOvertakenByAnotherNetworkTellsNobody() {
        val (a, b) = two(second = x.signIn("two"))
        token()
        HaAuth.openHome(b)
        HaAuth.openHome(a)
        HomeNetwork.read = { if (Thread.currentThread().name == "ha-home") away else home }
        x.asked.clear()
        assertTrue(HaAuth.removeHome(a))
        finished("ha-home")
        assertEquals(emptyList<String>(), x.asked.toList())
        HomeNetwork.read = { home }
        homes.change(b) { it.copy(networks = listOf("home"), sure = home.which) }
        assertTrue(HaAuth.removeHome(b))
        x.await { it.startsWith("/auth/revoke") }
    }

    /** And between the two someone else announces themselves at the home's address, which is still there to be read again. */
    @Test fun aSignOutThatIsOvertakenByAStrangerTellsNobody() {
        val (a, _) = two()
        token()
        x.asked.clear()
        val done = CountDownLatch(1)
        HaAuth.signOut("test") { homes.change(a) { HomeReach.anotherHere(it, net) }; done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        repeat(2) { finished("ha-home") } // the sign-out, and what it leaves to a thread of its own
        assertEquals(emptyList<String>(), x.asked.toList())
        assertFalse(HaAuth.signedIn)
    }

    @Test fun signingOutElsewhereGoesOverHttps() {
        twoWays()
        token()
        net = away
        look()
        x.asked.clear()
        val done = CountDownLatch(1)
        HaAuth.signOut("test") { done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        x.await { it.startsWith("/auth/revoke") }
        assertFalse(HaAuth.signedIn)
    }

    @Test fun sayingThatSomeoneIsHomeMakesTheNetworkTheHomes() {
        val (a, b) = two()
        token()
        net = away
        assertTrue(HaAuth.imHome(net))
        assertEquals(listOf("away", "home"), homes.get(a)!!.networks)
        assertEquals("x for x-one", token())
        assertEquals("this home's alone", emptyList<String>(), homes.get(b)!!.networks)
        net = HomeNetwork(any = true)
        assertFalse("mobile data is nobody's home", HaAuth.imHome(net))
        net = HomeNetwork(any = true, vpn = true)
        assertFalse("nor does being home say anything of a VPN", HaAuth.imHome(net))
        assertFalse(homes.get(a)!!.vpnHome)
        assertTrue(HaAuth.vpnLeadsHome())
        assertTrue(homes.get(a)!!.vpnHome)
    }

    @Test fun aHomeAndItsNetworksComeBackFromDisk() {
        val (a, _) = two()
        homes.change(a) { it.copy(networks = listOf("one", "two"), vpnHome = true) }
        assertEquals(homes.get(a), KioskPrefs(app).homes!!.get(a))
        app.getSharedPreferences("homes", 0).getString("homes", "")!!.let { assertTrue(it, """"networks":["one","two"]""" in it) }
    }

    @Test fun queuedPanelRequestsCannotUseTheNextSignIn() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        try {
            prefs.setHaUrl(x.base, "manual")
            HaAuth.storeSignIn(x.signIn("one"), "first", notify = false)
            val dashboards = CopyOnWriteArrayList<String>()
            HaAuth.dashboardClient = { at, _ -> dashboards += at; emptyList() }
            x.slow = "x-one"
            val busy = ask(force = true)
            assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
            val account = CountDownLatch(1)
            HaAuth.askAccount(x.base) { account.countDown() }
            HaAuth.ensureDashboards()
            val page = Port("${x.base}/lovelace/0")
            val host = Around()
            PageMessages(app, prefs, PageAuth(prefs, host), host).onMessage(JSONObject().put("type", "getExternalAuth").put("id", 1), page)
            val queued = ask()

            prefs.setHaUrl(y.base, "manual")
            HaAuth.storeSignIn(y.signIn("two"), "next", notify = false)
            x.go.countDown()
            assertTrue(busy.get() is HaAuth.Access.Failed)
            val reply = requireNotNull(page.posted.poll(10, TimeUnit.SECONDS))
            val answer = queued.get()
            assertTrue(account.await(10, TimeUnit.SECONDS))
            finished("ha-dashboards")
            assertFalse("account lookup at the old server", x.asked.any { it.startsWith("/api/websocket") })
            assertTrue("no dashboard request for the old sign-in", dashboards.isEmpty())
            assertFalse(reply.getBoolean("success"))
            assertFalse(reply.has("access_token"))
            assertTrue(answer is HaAuth.Access.Failed && !answer.signedOut)
            assertEquals("y for y-two", token())
            HaAuth.ensureDashboards()
            ask().get()
            finished("ha-dashboards")
            assertEquals("the new sign-in can fetch its own list", listOf(y.base), dashboards.toList())
        } finally {
            x.go.countDown()
            HaAuth.clearSignIn("test over")
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun aPanelAccountLookupMustMatchTheReturnedTokensOrigin() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        try {
            prefs.setHaUrl(y.base, "manual")
            HaAuth.storeSignIn(y.signIn("two"), "next", notify = false)
            val account = CountDownLatch(1)
            HaAuth.askAccount(x.base) { account.countDown() }
            assertTrue(account.await(10, TimeUnit.SECONDS))
            assertFalse(x.asked.any { it.startsWith("/api/websocket") })
            val access = ask().get() as HaAuth.Access.Ok
            assertTrue(HaAuth.stillFor(access, "${y.base}/lovelace/0"))
            assertFalse(HaAuth.stillFor(access, x.base))
        } finally {
            HaAuth.clearSignIn("test over")
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun aTokenOnlyEverGoesToTheHomeAssistantItIsFrom() {
        val (a, b) = two(x.signIn("one"), y.signIn("two"))
        HaAuth.dashboardClient = { base, token -> (if (base == x.base) x else y).asked += "/api/websocket $token"; null }
        repeat(40) { i ->
            HaAuth.ensureDashboards()
            HaAuth.accessToken(force = i % 3 == 0) {}
            HaAuth.openHome(if (i % 2 == 0) b else a)
            HaAuth.accessToken(force = i % 5 == 0) {}
        }
        ask().get()
        HaAuth.signOut("test")
        until("signed out") { !HaAuth.signedIn }
        for (id in listOf(a, b)) assertTrue(HaAuth.removeHome(id))
        x.await { it.startsWith("/auth/revoke") && "x-one" in it }
        y.await { it.startsWith("/auth/revoke") && "y-two" in it }
        for ((ha, other) in listOf(x to "y-two", y to "x-one")) assertTrue("${ha.name}: ${ha.asked}", ha.asked.none { other in it })
    }

    @Test fun aHomeWhoseAddressChangedSendsNothingThere() {
        val (a, _) = two()
        prefs.urlSetting = "${y.base}/"
        assertFalse(HaAuth.signedIn)
        assertTrue(HaAuth.movedAway)
        assertEquals(HaAuth.Access.Failed("Home Assistant moved", signedOut = false), ask().get())
        assertTrue(HaAuth.removeHome(a))
        finished("ha-home")
        assertEquals("no refresh, no revoke", emptyList<String>(), x.asked + y.asked)
    }

    @Test fun signingOutEndsTheOpenHomesSignInAlone() {
        val (a, b) = two()
        HaPageStorage.of(app).put(x.base, """{"theme":"first"}""")
        assertTrue(HaAuth.openHome(b))
        HaPageStorage.of(app).put(x.base, """{"theme":"second"}""")
        assertTrue(HaAuth.openHome(a))
        assertEquals("first", HaPageStorage.of(app).items(x.base)?.optString("theme"))
        val done = CountDownLatch(1)
        HaAuth.signOut("test") { assertTrue(it); done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        x.await { it.startsWith("/auth/revoke") && "x-one" in it }
        assertFalse(HaAuth.signedIn)
        assertEquals("still there, to sign in to again", a, prefs.homeId)
        assertTrue("someone signed out", HaAuth.takeLeftHome())
        assertFalse("once", HaAuth.takeLeftHome())
        assertEquals(x.signIn("two"), homes.signIn(b))
        assertEquals(b, homes.signedInBeside(a)?.id)
        assertTrue(x.asked.none { "/auth/revoke" in it && "x-two" in it })
        assertNull("signed out", HaPageStorage.of(app).items(x.base))
        val file = app.getSharedPreferences("homes", 0)
        assertNotNull("first sign-out gives the default home its own context", file.getString("web_context:", null))
        assertCopyRemoved(prefs.homeSpace)
        assertTrue(HaAuth.openHome(b))
        assertEquals("second", HaPageStorage.of(app).items(x.base)?.optString("theme"))
    }

    @Test fun removingAHomeRetiresItsCopyButKeepsAnotherHomeAtTheSameHost() {
        val (a, b) = two()
        val old = HaPageStorage.of(app)
        old.put(x.base, """{"tab":"old"}""")
        assertTrue(HaAuth.openHome(b))
        val kept = HaPageStorage.of(app)
        kept.put(x.base, """{"tab":"mine"}""")
        assertTrue(HaAuth.removeHome(a))
        assertCopyRemoved("")
        assertNull(old.items(x.base))
        assertEquals("mine", kept.items(x.base)?.optString("tab"))
        assertEquals(b, prefs.homeId)
        assertNotNull(app.getSharedPreferences("homes", 0).getString("web_context:", null))
    }

    @Test fun aRetiredPortCannotWriteIntoANewSignInAtTheSameAddress() {
        val (first, _) = two()
        val port = Port(x.base, prefs.homeSpace)
        HaAuth.storeSignIn(x.signIn("new"), "test", first, notify = false)
        val around = Around()
        val auth = PageAuth(prefs, around).apply { pageOpened() }
        val messages = PageMessages(app, prefs, auth, around)
        messages.onMessage(JSONObject().put("type", "pageStorage").put("json", """{"tab":"late"}"""), port)
        assertCopyRemoved("") // where the port's own report would go
        assertNull(HaPageStorage.of(app).items(x.base))
    }

    @Test fun aLateStorageReportCannotOverwriteTheNextHome() {
        val (_, b) = two()
        val around = Around()
        val auth = PageAuth(prefs, around).apply { pageOpened() }
        val messages = PageMessages(app, prefs, auth, around)
        assertTrue(HaAuth.openHome(b))
        HaPageStorage.of(app).put(x.base, """{"tab":"mine"}""")
        messages.onMessage(JSONObject().put("type", "pageStorage").put("json", """{"tab":"late"}"""), Port(x.base))
        finishPageWrites()
        assertEquals("mine", HaPageStorage.of(app).items(x.base)?.optString("tab"))
    }

    @Test fun signingOutDoesNotWaitForAHomeThatIsOutOfReach() {
        val (a, _) = two()
        x.slow = "x-one"
        val late = ask()
        assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
        val done = CountDownLatch(1)
        HaAuth.signOut("test") { done.countDown() }
        assertTrue("while its token request still hangs", done.await(5, TimeUnit.SECONDS))
        assertNull(homes.signIn(a))
        x.go.countDown()
        assertEquals("a token of the sign-in that's over reaches nobody", HaAuth.Access.Failed("sign_in_changed", signedOut = false), late.get())
        assertTrue("what came back late signs nobody in", ask().get() is HaAuth.Access.Failed)
        assertNull(homes.signIn(a))
    }

    @Test fun onAWallPanelARefreshUnderWayIsDroppedWhenSignInChanges() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        try {
            prefs.setHaUrl(x.base, "mdns")
            prefs.auth = x.signIn("one")
            x.slow = "x-one"
            val late = ask()
            assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
            HaAuth.signInStored("Signed in")
            x.go.countDown()
            assertEquals("stale refresh of a replaced sign-in reaches nobody", HaAuth.Access.Failed("sign_in_changed", signedOut = false), late.get())
        } finally {
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun aSignInHomeAssistantEndedIsNotSomeoneLeaving() {
        two(first = secured("one"))
        x.ended += "x-one"
        assertTrue((ask().get() as HaAuth.Access.Failed).signedOut)
        assertFalse(HaAuth.signedIn)
        assertFalse(HaAuth.takeLeftHome())
    }

    @Test fun aRemovedHomesSignInIsRevokedAndTheOtherOneOpens() {
        val (a, b) = two()
        token()
        assertTrue(HaAuth.removeHome(a))
        x.await { it.startsWith("/auth/revoke") && "x-one" in it }
        assertEquals(b, prefs.homeId)
        assertEquals("x for x-two", token())
    }

    // ---- pages

    private class Port(override val url: String?, override val storageContext: String? = null) : PagePort {
        override val topLevel = true
        val posted = LinkedBlockingQueue<JSONObject>()
        override fun post(message: JSONObject) { posted += message }
    }

    private class Around : PageAuth.Host, PageMessages.Host {
        val later = ArrayDeque<() -> Unit>()
        var wait = false
        override fun post(block: () -> Unit) { if (wait) later += block else block() }
        override val alive = true
        val said = CopyOnWriteArrayList<String>()
        override fun stopWaiting(reason: String) { said += reason }
        override fun signInFinishing(url: String) { said += "finishing" }
        @Volatile var retry: String? = null
        override fun signInFailed(loginPage: String?) { retry = loginPage; said += "failed" }
        override fun state() = JSONObject()
        override fun config() = JSONObject()
        override val keepsPageStorage = true
        override fun launching() {}
        override fun ready(why: String, settleMs: Long, signInPage: Boolean) {}
    }

    @Test fun aPageOfTheLastHomeGetsNoTokenOfTheNextOneAtItsAddress() {
        val (_, b) = two()
        val auth = PageAuth(prefs, Around()).apply { pageOpened() }
        HaAuth.openHome(b)
        x.asked.clear()
        val replies = LinkedBlockingQueue<JSONObject>()
        auth.accessToken("${x.base}/lovelace/0", topLevel = true, force = true) { replies += it }
        val reply = replies.poll(10, TimeUnit.SECONDS)!!
        assertFalse(reply.getBoolean("success"))
        assertFalse(reply.has("access_token"))
        assertEquals(emptyList<String>(), x.asked.toList())
        auth.pageOpened()
        auth.accessToken("${x.base}/lovelace/0", topLevel = true, force = true) { replies += it }
        assertEquals("x for x-two", replies.poll(10, TimeUnit.SECONDS)!!.getString("access_token"))
    }

    @Test fun aSignInThatFinishesAfterAnotherHomeOpenedIsItsOwnHomes() {
        val (_, b) = two()
        val added = homes.add(x.base, "manual")!!
        HaAuth.openHome(added.id)
        val auth = PageAuth(prefs, Around()).apply { pageOpened() }
        val login = auth.loginPage()!!
        val state = OAuth.parseQuery(login.substringAfter('?'))["state"]
        x.slow = "code"
        assertEquals("about:blank", auth.redirect("${x.base}${PanelSignIn.CALLBACK}?code=code&state=$state"))
        assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
        HaAuth.openHome(b)
        x.go.countDown()
        until("signed in") { homes.signIn(added.id) != null }
        assertEquals("x-new", homes.signIn(added.id)!!.refreshToken)
        assertEquals(x.signIn("two"), homes.signIn(b))
        assertEquals(x.signIn("two"), prefs.auth)
        assertTrue(homes.get(added.id)!!.used)
    }

    /** Back, a moment after Home Assistant's login page is through: the app hears of that one first. */
    @Test fun aSignInThatFinishesAsSomeoneGoesBackTakesNoOtherHomesPlace() {
        val (_, b) = two()
        val added = homes.add(x.base, "manual")!!
        HaAuth.openHome(added.id)
        val around = Around().apply { wait = true }
        val auth = PageAuth(prefs, around).apply { pageOpened() }
        val state = OAuth.parseQuery(auth.loginPage()!!.substringAfter('?'))["state"]
        assertEquals("about:blank", auth.redirect("${x.base}${PanelSignIn.CALLBACK}?code=code&state=$state"))
        HaAuth.openHome(b)
        auth.pageOpened()
        around.later.forEach { it() }
        finished("panel-signin")
        assertEquals("the next home's stays", x.signIn("two"), homes.signIn(b))
        assertEquals("and its page isn't covered", emptyList<String>(), around.said.toList())
    }

    /** Someone who wants help sends their phone's log. */
    @Test fun aPhonesLogHasNoAddresses() {
        fun log(): List<String> {
            ShadowLog.clear()
            Dashboards.clear()
            val out = System.out
            val printed = java.io.ByteArrayOutputStream() // AuthLog's, off Android
            System.setOut(java.io.PrintStream(printed, true))
            try {
                HaAuth.dashboardClient = { base, _ -> throw java.io.IOException("Failed to connect to $base") }
                HaAuth.signInStored("Signed in")
                until("the dashboards were asked for") { "dashboards failed" in printed.toString() }
                HaAuth.dashboardClient = { _, _ -> emptyList() }
                HaAuth.signInStored("Signed in")
                until("and came") { "Fetched 0" in printed.toString() }
            } finally {
                System.setOut(out)
            }
            val auth = PageAuth(prefs, Around()).apply { if (prefs.pocket) pageOpened() }
            val messages = PageMessages(app, prefs, auth, Around())
            val stranger = Port("http://192.0.2.66/history?authSig=EXAMPLE#view")
            auth.accessToken(stranger.url, topLevel = true, force = false) {}
            messages.onMessage(JSONObject().put("type", "dashboards").put("json", "[]"), stranger)
            messages.onMessage(JSONObject().put("type", "haTheme").put("dark", true), stranger)
            return (printed.toString().lines().map { it.substringAfter(": ").trim() } + ShadowLog.getLogs().map { it.msg })
                .filter { "127.0.0.1" in it || "192.0.2.66" in it }
        }
        two()
        assertEquals(emptyList<String>(), log())

        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        prefs.setHaUrl(x.base, "mdns")
        prefs.auth = x.signIn("one")
        assertEquals("a wall panel's says where, as ever", listOf(
            "Signed in for ${x.base}",
            "fetching Lovelace dashboards failed: Failed to connect to ${x.base}",
            "Signed in for ${x.base}",
            "Fetched 0 Lovelace dashboard(s) from ${x.base}",
            "getExternalAuth from http://192.0.2.66 refused (not the signed-in Home Assistant)",
            "dashboard list from http://192.0.2.66 ignored (not the Home Assistant in use)",
            "theme from http://192.0.2.66 ignored (not the Home Assistant in use)",
        ), log())
        app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
    }

    @Test fun whatFailsLateForOneHomeSaysNothingOverTheNextOnesPage() {
        val (_, b) = two()
        val around = Around()
        val auth = PageAuth(prefs, around).apply { pageOpened() }
        val state = OAuth.parseQuery(auth.loginPage()!!.substringAfter('?'))["state"]
        x.slow = "code"
        x.ended += "code"
        auth.redirect("${x.base}${PanelSignIn.CALLBACK}?code=code&state=$state")
        assertTrue(x.waiting.await(10, TimeUnit.SECONDS))
        val replies = LinkedBlockingQueue<JSONObject>()
        auth.accessToken("${x.base}/lovelace/0", topLevel = true, force = true) { replies += it }
        HaAuth.openHome(b)
        // Asked by the page that's about to close, with the next home open and its page not yet.
        auth.accessToken("${x.base}/lovelace/0", topLevel = true, force = true) { replies += it }
        repeat(2) { requireNotNull(replies.poll(10, TimeUnit.SECONDS)) { "no reply" } }
        assertEquals(listOf("finishing"), around.said.toList())
        auth.pageOpened()
        x.go.countDown()
        finished("panel-signin")
        assertEquals("no login page, and no uncovering", listOf("finishing"), around.said.toList())
    }

    @Test fun thePagesColorsAndStorageStayWithItsHome() {
        val (a, b) = two()
        val around = Around()
        val auth = PageAuth(prefs, around).apply { pageOpened() }
        val messages = PageMessages(app, prefs, auth, around)
        val port = Port("${x.base}/lovelace/0")
        // Force the report to be written after the switch, at the same address (#5195).
        val resume = CountDownLatch(1)
        val paused = pageWriter.submit<Boolean> { resume.await(10, TimeUnit.SECONDS) }
        try {
            messages.onMessage(JSONObject().put("type", "pageStorage").put("json", """{"theme":"\"one\""}"""), port)
            around.wait = true
            messages.onMessage(JSONObject().put("type", "haTheme").put("dark", true), port)
            assertTrue(HaAuth.openHome(b))
            auth.pageOpened()
        } finally {
            resume.countDown()
        }
        finishPageWrites()
        assertTrue(paused.get())
        around.later.forEach { it() }
        assertNull("said by a page that's closed", prefs.haDark)
        assertNull("another home, at the same address", HaPageStorage.of(app).items(x.base))
        assertTrue(HaAuth.openHome(a))
        assertEquals("\"one\"", HaPageStorage.of(app).items(x.base)!!.getString("theme"))
    }

    @Test fun atomicAuthStateDistinguishesPresentAbsentAndUnavailableInPanelAndPocket() {
        // 1. Panel mode: Absent -> Present -> Unavailable -> Present from one atomic read.
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        try {
            prefs.setHaUrl(x.base, "mdns")
            HaAuth.clearSignIn("reset")
            assertEquals(AuthRead.Absent, prefs.authState())
            assertEquals(AuthRead.Absent, HaAuth.authState)
            assertNull(prefs.signedInAt)

            val authA = x.signIn("panel")
            HaAuth.storeSignIn(authA, "panel-in", notify = false)
            assertEquals(AuthRead.Present(authA), prefs.authState())
            assertEquals(AuthRead.Present(authA), HaAuth.authState)
            assertEquals(x.base, prefs.signedInAt)

            // Fresh KioskPrefs over the same sealed file so SecretPrefs' in-memory opened cache is cold.
            dev.glassworks.testing.FakeAndroidKeyStore.down = true
            val cold = KioskPrefs(app)
            HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, cold)
            try {
                assertEquals("sealed token unreadable -> Unavailable", AuthRead.Unavailable, cold.authState())
                assertEquals(AuthRead.Unavailable, HaAuth.authState)
                assertEquals("panel keeps signedInAt during Keystore outage", x.base, cold.signedInAt)
                val other = HaService("second", "Garden Shed", listOf("http://192.0.2.20:8123"))
                assertEquals("discovery must ask before changing homes", HaChoice.Step.Other,
                    HaChoice.of(other, cold.haUrl, cold.haUrlId, cold.signedInAt, fromMdns = true))
                val ans = ask(force = true).get() as HaAuth.Access.Failed
                assertEquals("keystore_unavailable", ans.reason)
                assertFalse("Keystore outage must not sign out", ans.signedOut)
            } finally {
                dev.glassworks.testing.FakeAndroidKeyStore.down = false
                HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, prefs)
            }
            assertEquals("stored sign-in survived Keystore outage", AuthRead.Present(authA), prefs.authState())
        } finally {
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }

        // 2. Pocket mode: same atomic three-state read through Homes.signInState.
        val (a, _) = two()
        assertTrue(HaAuth.openHome(a))
        assertEquals(AuthRead.Present(x.signIn("one")), prefs.authState())
        dev.glassworks.testing.FakeAndroidKeyStore.down = true
        val coldPocket = KioskPrefs(app)
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, coldPocket)
        try {
            assertEquals("Pocket Keystore outage -> Unavailable", AuthRead.Unavailable, coldPocket.authState())
            assertEquals(AuthRead.Unavailable, HaAuth.authState)
            val ans = ask(force = true).get() as HaAuth.Access.Failed
            assertEquals("keystore_unavailable", ans.reason)
            assertFalse("Pocket Keystore outage must not sign out", ans.signedOut)
        } finally {
            dev.glassworks.testing.FakeAndroidKeyStore.down = false
            HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, prefs)
        }
        assertEquals("Pocket sign-in survived Keystore outage", AuthRead.Present(x.signIn("one")), prefs.authState())
    }

    @Test fun only400InvalidGrantRemovesSignInAnd4xxCapsAtThreeAutomaticRetriesWithWakeThrottleAndManualOverride() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        val realClock = HaAuth.clock
        val realHttp = HaAuth.http
        var nowMs = 10_000L
        HaAuth.clock = { nowMs }
        val response = java.util.concurrent.atomic.AtomicReference(403 to """{"error":"access_denied","error_description":"User is not active"}""")
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        val inFlightEntered = java.util.concurrent.atomic.AtomicReference<CountDownLatch?>(null)
        val inFlightRelease = java.util.concurrent.atomic.AtomicReference<CountDownLatch?>(null)
        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                if (url.endsWith("/auth/revoke")) return 200 to ""
                calls.incrementAndGet()
                inFlightEntered.get()?.countDown()
                inFlightRelease.get()?.await(5, TimeUnit.SECONDS)
                return response.get()
            }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        }
        try {
            prefs.setHaUrl(x.base, "mdns")
            val authA = x.signIn("one")
            HaAuth.storeSignIn(authA, "initial", notify = false)
            assertTrue(HaAuth.signedIn)

            // 1. Initial 403 access_denied: keeps sign-in, waits 5 min before auto try #1.
            val d0 = ask(force = true).get() as HaAuth.Access.Failed
            assertFalse("403 access_denied must not sign out", d0.signedOut)
            assertEquals("access_denied", d0.reason)
            assertTrue("stored sign-in kept on 403", HaAuth.signedIn)
            assertEquals(1, calls.get())
            assertEquals(HaAuth.AUTH_ERROR_WAITS_MS[0], HaAuth.nextRetryWaitMs())

            // Before 5 min: blocked without touching /auth/token.
            nowMs += HaAuth.AUTH_ERROR_WAITS_MS[0] - 1_000L
            assertEquals("access_denied", (ask(force = true).get() as HaAuth.Access.Failed).reason)
            assertEquals(1, calls.get())

            // Auto try #1 at +5 min: fails -> waits 30 min.
            nowMs += 1_000L
            assertEquals("access_denied", (ask(force = true).get() as HaAuth.Access.Failed).reason)
            assertEquals(2, calls.get())
            assertEquals(HaAuth.AUTH_ERROR_WAITS_MS[1], HaAuth.nextRetryWaitMs())

            // Auto try #2 at +30 min: fails -> waits 2 h.
            nowMs += HaAuth.AUTH_ERROR_WAITS_MS[1]
            assertEquals("access_denied", (ask(force = true).get() as HaAuth.Access.Failed).reason)
            assertEquals(3, calls.get())
            assertEquals(HaAuth.AUTH_ERROR_WAITS_MS[2], HaAuth.nextRetryWaitMs())

            // Auto try #3 at +2 h: fails -> NO further automatic tries (even 24 hours later).
            nowMs += HaAuth.AUTH_ERROR_WAITS_MS[2]
            assertEquals("access_denied", (ask(force = true).get() as HaAuth.Access.Failed).reason)
            assertEquals(4, calls.get())
            assertEquals(Long.MAX_VALUE, HaAuth.nextRetryWaitMs())
            nowMs += 24 * 60 * 60_000L
            assertEquals("access_denied", (ask(force = true).get() as HaAuth.Access.Failed).reason)
            assertEquals("no 4th automatic retry after 24 h", 4, calls.get())

            // Wake / foreground / network change: allowed once, then throttled for 10 min.
            HaAuth.onNetworkChanged()
            assertEquals("access_denied", (ask(force = true).get() as HaAuth.Access.Failed).reason)
            assertEquals("first wake/network retry went through", 5, calls.get())
            nowMs += HaAuth.WAKE_RETRY_MIN_MS - 1_000L
            HaAuth.lookAgain()
            assertEquals("access_denied", (ask(force = true).get() as HaAuth.Access.Failed).reason)
            assertEquals("second wake within 10 min is throttled", 5, calls.get())
            nowMs += 1_000L
            HaAuth.lookAgain()
            assertEquals("access_denied", (ask(force = true).get() as HaAuth.Access.Failed).reason)
            assertEquals("wake after 10 min goes through", 6, calls.get())

            // Explicit button press (retryNow): always asks immediately, but never while a request is already running.
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            inFlightEntered.set(entered)
            inFlightRelease.set(release)
            assertTrue(HaAuth.retryNow())
            val manualAns = ask(force = true)
            assertTrue("manual request started", entered.await(5, TimeUnit.SECONDS))
            assertFalse("second button press while request is running is ignored", HaAuth.retryNow())
            release.countDown()
            inFlightEntered.set(null)
            inFlightRelease.set(null)
            assertEquals("access_denied", (manualAns.get() as HaAuth.Access.Failed).reason)
            assertEquals(7, calls.get())

            // Recovery on 200 OK resets the counter so a later 403 starts fresh at 5 min.
            nowMs += HaAuth.MANUAL_RETRY_GAP_MS
            response.set(200 to """{"access_token":"recovered","expires_in":1800,"token_type":"Bearer"}""")
            assertTrue(HaAuth.retryNow())
            assertEquals("recovered", (ask(force = true).get() as HaAuth.Access.Ok).accessToken)
            assertEquals(0L, HaAuth.nextRetryWaitMs())

            // Plain http_403 (IP ban) and 400 invalid_request follow the same 3-try cap & 5 min first wait.
            response.set(403 to "<html>403: Forbidden</html>")
            val banned = ask(force = true).get() as HaAuth.Access.Failed
            assertFalse("plain 403 keeps sign-in", banned.signedOut)
            assertEquals("http_403", banned.reason)
            assertEquals(HaAuth.AUTH_ERROR_WAITS_MS[0], HaAuth.nextRetryWaitMs())

            // New sign-in resets the counter too.
            HaAuth.storeSignIn(x.signIn("two"), "replace", notify = false)
            assertEquals(0L, HaAuth.nextRetryWaitMs())
            response.set(400 to """{"error":"invalid_request","error_description":"Invalid client_id"}""")
            val ir = ask(force = true).get() as HaAuth.Access.Failed
            assertFalse("400 invalid_request keeps sign-in", ir.signedOut)
            assertEquals("invalid_request", ir.reason)
            assertEquals(HaAuth.AUTH_ERROR_WAITS_MS[0], HaAuth.nextRetryWaitMs())

            // 401 follows the same 3-try IP-ban road as 400 and 403.
            HaAuth.storeSignIn(x.signIn("three"), "replace-401", notify = false)
            assertEquals(0L, HaAuth.nextRetryWaitMs())
            response.set(401 to "<html>401: Unauthorized</html>")
            val unauth = ask(force = true).get() as HaAuth.Access.Failed
            assertFalse("401 keeps sign-in", unauth.signedOut)
            assertEquals("http_401", unauth.reason)
            assertEquals(HaAuth.AUTH_ERROR_WAITS_MS[0], HaAuth.nextRetryWaitMs())

            // 400 invalid_grant unambiguously removes the sign-in and bumps generation.
            val genBefore = HaAuth.signInGeneration
            response.set(400 to """{"error":"invalid_grant"}""")
            nowMs += HaAuth.MANUAL_RETRY_GAP_MS
            assertTrue(HaAuth.retryNow())
            val rev = ask(force = true).get() as HaAuth.Access.Failed
            assertTrue("400 invalid_grant removes sign-in", rev.signedOut)
            assertFalse("stored sign-in removed on 400 invalid_grant", HaAuth.signedIn)
            assertTrue("generation bumped", HaAuth.signInGeneration > genBefore)
        } finally {
            HaAuth.http = realHttp
            HaAuth.clock = realClock
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun networkErrorHasNoBackoffAnd502CapsAt30sAfterTenMinutes() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        val realClock = HaAuth.clock
        val realHttp = HaAuth.http
        var nowMs = 1_000L
        HaAuth.clock = { nowMs }
        val mode = java.util.concurrent.atomic.AtomicReference("net")
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                calls.incrementAndGet()
                return when (mode.get()) {
                    "net" -> -1 to "connect timed out"
                    "502" -> 502 to "<html>Bad Gateway</html>"
                    "404" -> 404 to "404 page not found"
                    "429" -> 429 to "Too Many Requests"
                    else -> 200 to """{"access_token":"back-online","expires_in":1800,"token_type":"Bearer"}"""
                }
            }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        }
        try {
            prefs.setHaUrl(x.base, "mdns")
            HaAuth.storeSignIn(x.signIn("powercut"), "initial", notify = false)

            // 10 minutes of network_error (power cut, HA not up yet): ZERO backoff of our own.
            repeat(20) {
                nowMs += 30_000L
                val r = ask(force = true).get() as HaAuth.Access.Failed
                assertEquals("network_error", r.reason)
                assertFalse(r.signedOut)
            }
            assertEquals("every network_error attempt went straight through without our backoff", 20, calls.get())
            // HA comes back 1 second later: next request goes out immediately, not blocked by a 5-minute wait.
            mode.set("ok")
            nowMs += 1_000L
            val recovered1 = ask(force = true).get() as HaAuth.Access.Ok
            assertEquals("back-online", recovered1.accessToken)
            assertEquals(21, calls.get())

            // 10 minutes of 502 (HA restarting): backoff caps at SERVER_MAX_BACKOFF_MS (30 s), never 5 min.
            mode.set("502")
            repeat(25) {
                nowMs += HaAuth.SERVER_MAX_BACKOFF_MS
                val r = ask(force = true).get() as HaAuth.Access.Failed
                assertEquals("http_502", r.reason)
                assertFalse(r.signedOut)
            }
            assertTrue("502 backoff capped at 30 s", HaAuth.nextRetryWaitMs() <= HaAuth.SERVER_MAX_BACKOFF_MS)
            // HA comes back: within 30 s the next request goes out and succeeds.
            mode.set("ok")
            nowMs += HaAuth.SERVER_MAX_BACKOFF_MS
            val recovered2 = ask(force = true).get() as HaAuth.Access.Ok
            assertEquals("back-online", recovered2.accessToken)

            // Reverse proxy 404 (e.g. Traefik while HA is down) three times, then 200: short server backoff
            // (5 s, 10 s, 20 s — NOT the 5 min / 30 min / 2 h auth-error cap), back within 30 s.
            mode.set("404")
            val expected404Waits = listOf(5_000L, 10_000L, 20_000L)
            for (wantWait in expected404Waits) {
                val r = ask(force = true).get() as HaAuth.Access.Failed
                assertEquals("http_404", r.reason)
                assertFalse(r.signedOut)
                assertEquals("404 wait follows 5 s doubling", wantWait, HaAuth.nextRetryWaitMs())
                nowMs += wantWait
            }
            mode.set("ok")
            val recovered404 = ask(force = true).get() as HaAuth.Access.Ok
            assertEquals("back-online", recovered404.accessToken)

            // 429 Too Many Requests waits 30 s at once (not 5 min, not 5 s), then recovers after 30 s.
            mode.set("429")
            val r429 = ask(force = true).get() as HaAuth.Access.Failed
            assertEquals("http_429", r429.reason)
            assertFalse(r429.signedOut)
            assertEquals("429 jumps straight to 30 s cap", HaAuth.SERVER_MAX_BACKOFF_MS, HaAuth.nextRetryWaitMs())
            mode.set("ok")
            nowMs += HaAuth.SERVER_MAX_BACKOFF_MS
            val recovered429 = ask(force = true).get() as HaAuth.Access.Ok
            assertEquals("back-online", recovered429.accessToken)
        } finally {
            HaAuth.http = realHttp
            HaAuth.clock = realClock
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun keystoreOutageKeepsHasAuthTrueAndNeitherRestoreNorFailedClearSignsOut() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        val realPost = HaAuth.postMain
        HaAuth.postMain = { it() }
        val authEvents = CopyOnWriteArrayList<Boolean>()
        val listener: (Boolean) -> Unit = { authEvents += it }
        HaAuth.addListener(listener)
        try {
            prefs.setHaUrl(x.base, "mdns")
            val authA = x.signIn("outage")
            HaAuth.storeSignIn(authA, "panel-in", notify = false)
            Dashboards.report(listOf(Dashboard("keep-me", "Keep Me")))
            authEvents.clear()

            dev.glassworks.testing.FakeAndroidKeyStore.down = true
            val cold = KioskPrefs(app)
            HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, cold)
            try {
                assertTrue("hasAuth stays true during Keystore outage (FirstRun)", cold.hasAuth)
                val genBefore = HaAuth.signInGeneration

                // signInStored during Keystore outage must NOT treat the unreadable sign-in as signed out.
                HaAuth.signInStored("outage-handover")
                assertEquals("generation unchanged while Keystore is down", genBefore, HaAuth.signInGeneration)
                assertNotNull("Dashboards.latest kept while Keystore is down", Dashboards.latest)
                assertTrue("no false signed-out notification from signInStored", authEvents.isEmpty())

                // A failed clear leaves the same sealed sign-in. The screen must stay put.
                val (cleared, _) = HaAuth.clearSignIn("outage-clear", target = cold)
                assertFalse("sealed token cannot be deleted while Keystore is down", cleared)
                assertEquals("", dev.glassworks.web.WebContexts.current(app, ""))
                assertTrue(authEvents.isEmpty())
                assertEquals(genBefore, HaAuth.signInGeneration)
            } finally {
                dev.glassworks.testing.FakeAndroidKeyStore.down = false
                HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, prefs)
            }
            assertEquals("stored sign-in intact once Keystore returns", AuthRead.Present(authA), prefs.authState())
        } finally {
            HaAuth.removeListener(listener)
            HaAuth.postMain = realPost
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        }
    }

    @Test fun onNetworkChangedLeavesPocketRefusedHomeWaitAloneWhileLookAgainShortensIt() {
        val realClock = HaAuth.clock
        val realHttp = HaAuth.http
        var nowMs = 10_000L
        HaAuth.clock = { nowMs }
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                calls.incrementAndGet()
                return 400 to """{"error":"invalid_grant"}"""
            }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        }
        try {
            val auth = x.signIn("refused-net")
            val h = homes.add(auth.haBase, "manual", signIn = auth)!!.id
            assertTrue(HaAuth.openHome(h))
            // First refresh gets HTTP 400 invalid_grant -> homeRefused = true, starts REFUSED_WAIT_MS cooldown.
            val first = ask(force = true).get() as HaAuth.Access.Failed
            assertFalse("http refusal keeps sign-in", first.signedOut)
            assertTrue("home marked refused", HaAuth.homeRefused)
            assertEquals(1, calls.get())

            // onNetworkChanged() must NOT shorten the refused-home cooldown.
            nowMs += 3_000L
            HaAuth.onNetworkChanged()
            val second = ask(force = false).get() as HaAuth.Access.Failed
            assertEquals("invalid_grant", second.reason)
            assertEquals("refused home not re-asked after onNetworkChanged", 1, calls.get())

            // Explicit lookAgain() ("Try now") DOES shorten the refused-home cooldown.
            HaAuth.lookAgain()
            ask(force = false).get()
            assertEquals("refused home asked again after lookAgain", 2, calls.get())
        } finally {
            HaAuth.http = realHttp
            HaAuth.clock = realClock
        }
    }

    @Test fun accessDeniedStateNotifiesCarriesReasonInBackoffAndClearsOnRecoverySignInOrHomeSwitch() {
        val realClock = HaAuth.clock
        val realHttp = HaAuth.http
        val realPost = HaAuth.postMain
        var nowMs = 10_000L
        HaAuth.clock = { nowMs }
        HaAuth.postMain = { it() }
        val mode = java.util.concurrent.atomic.AtomicReference("403_reason")
        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> = when (mode.get()) {
                "403_reason" -> 403 to """{"error":"access_denied","error_description":"User is not active"}"""
                "403_plain" -> 403 to "<html>403 Forbidden</html>"
                else -> 200 to """{"access_token":"back-ok","expires_in":1800}"""
            }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        }
        val events = CopyOnWriteArrayList<String?>()
        val listener: (String?) -> Unit = { events += it }
        HaAuth.addDeniedListener(listener)
        try {
            val auth1 = x.signIn("denied-1")
            val auth2 = y.signIn("denied-2")
            val h1 = homes.add(auth1.haBase, "manual", signIn = auth1)!!.id
            val h2 = homes.add(auth2.haBase, "manual", signIn = auth2)!!.id
            assertTrue(HaAuth.openHome(h1))

            // 1. 403 access_denied sets accessDenied with description, keeps sign-in, notifies listener.
            val r1 = ask(force = true).get() as HaAuth.Access.Failed
            assertFalse("403 must not sign out", r1.signedOut)
            assertEquals("User is not active", r1.deniedReason)
            assertEquals("User is not active", HaAuth.accessDenied)
            assertEquals(listOf<String?>("User is not active"), events.toList())

            // 2. Subsequent call during backoff still carries deniedReason so Vitro stops retrying.
            val blocked = ask(force = false).get() as HaAuth.Access.Failed
            assertFalse(blocked.signedOut)
            assertEquals("User is not active", blocked.deniedReason)

            // 3. Plain 403 sets empty string (never raw HTML) and notifies.
            mode.set("403_plain")
            assertTrue(HaAuth.retryNow())
            val r2 = ask(force = true).get() as HaAuth.Access.Failed
            assertEquals("", r2.deniedReason)
            assertEquals("", HaAuth.accessDenied)
            assertEquals(listOf<String?>("User is not active", ""), events.toList())

            // 4. Recovery (200 OK) clears accessDenied and notifies null.
            mode.set("ok")
            nowMs += HaAuth.MANUAL_RETRY_GAP_MS
            assertTrue(HaAuth.retryNow())
            val ok = ask(force = true).get() as HaAuth.Access.Ok
            assertEquals("back-ok", ok.accessToken)
            assertNull(HaAuth.accessDenied)
            assertEquals(listOf("User is not active", "", null), events.toList())

            // 5. Switching homes clears accessDenied and notifies null.
            mode.set("403_reason")
            ask(force = true).get()
            assertEquals("User is not active", HaAuth.accessDenied)
            assertTrue(HaAuth.openHome(h2))
            assertNull(HaAuth.accessDenied)
            assertNull(events.last())
        } finally {
            HaAuth.removeDeniedListener(listener)
            HaAuth.postMain = realPost
            HaAuth.http = realHttp
            HaAuth.clock = realClock
        }
    }

    @Test fun manualAndWakeTriesNeverEatAutomaticTriesAndExhausted5xxDoesNotRestartPolling() {
        val realClock = HaAuth.clock
        val realHttp = HaAuth.http
        var nowMs = 10_000L
        HaAuth.clock = { nowMs }
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        val response = java.util.concurrent.atomic.AtomicReference(
            403 to """{"error":"access_denied","error_description":"User is not active"}"""
        )
        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                calls.incrementAndGet()
                return response.get()
            }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        }
        try {
            val auth = x.signIn("taps-preserve-auto")
            val h = homes.add(auth.haBase, "manual", signIn = auth)!!.id
            assertTrue(HaAuth.openHome(h))

            // Initial automatic 403 starts the 5 min wait.
            assertEquals("access_denied", (ask(force = true).get() as HaAuth.Access.Failed).reason)
            assertEquals(1, calls.get())
            assertEquals(HaAuth.AUTH_ERROR_WAITS_MS[0], HaAuth.nextRetryWaitMs())

            // Three explicit "Try again" taps and a wake retry MUST NOT consume any of the 3 automatic tries.
            repeat(3) {
                nowMs += HaAuth.MANUAL_RETRY_GAP_MS
                assertTrue(HaAuth.retryNow())
                assertEquals("access_denied", (ask(force = true).get() as HaAuth.Access.Failed).reason)
            }
            HaAuth.lookAgain()
            assertEquals("access_denied", (ask(force = true).get() as HaAuth.Access.Failed).reason)
            assertEquals(5, calls.get())
            assertEquals("5 min wait preserved after taps and wake", HaAuth.AUTH_ERROR_WAITS_MS[0] - 3 * HaAuth.MANUAL_RETRY_GAP_MS, HaAuth.nextRetryWaitMs())

            // All 3 automatic retries still run at 5 min, 30 min, and 2 h.
            for ((idx, waitMs) in HaAuth.AUTH_ERROR_WAITS_MS.withIndex()) {
                nowMs += waitMs
                val before = calls.get()
                assertEquals("access_denied", (ask(force = true).get() as HaAuth.Access.Failed).reason)
                assertEquals("auto retry ${idx + 1} still ran", before + 1, calls.get())
            }
            assertEquals("exhausted after 3 automatic tries", Long.MAX_VALUE, HaAuth.nextRetryWaitMs())

            // A manual tap hitting 502 while exhausted must NOT overwrite Long.MAX_VALUE and restart automatic polling.
            response.set(502 to "<html>502</html>")
            assertTrue(HaAuth.retryNow())
            assertEquals("http_502", (ask(force = true).get() as HaAuth.Access.Failed).reason)
            assertEquals("exhausted stays exhausted after 502", Long.MAX_VALUE, HaAuth.nextRetryWaitMs())
        } finally {
            HaAuth.http = realHttp
            HaAuth.clock = realClock
        }
    }

    /** Each refusal counts toward Home Assistant's IP ban, and a double tap is one try. */
    @Test fun oneTapOnTryAgainIsOneRequest() {
        val realClock = HaAuth.clock
        val realHttp = HaAuth.http
        var nowMs = 10_000L
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        HaAuth.clock = { nowMs }
        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> { calls.incrementAndGet(); return 403 to """{"error":"access_denied"}""" }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        }
        fun tap() = HaAuth.retryNow().also { if (it) ask(force = true).get() }
        try {
            val auth = x.signIn("one-tap")
            assertTrue(HaAuth.openHome(homes.add(auth.haBase, "manual", signIn = auth)!!.id))
            ask(force = true).get()
            assertEquals(1, calls.get())
            assertTrue(HaAuth.retryNow())
            assertFalse("the first tap's request hasn't gone out", HaAuth.retryNow())
            ask(force = true).get()
            assertEquals(2, calls.get())
            assertFalse("its answer was quick", tap())
            nowMs += 999
            assertFalse(tap())
            assertEquals(2, calls.get())
            nowMs += 1
            assertTrue("a second later it's another try", tap())
            assertEquals(3, calls.get())
            val elsewhere = y.signIn("one-tap")
            assertTrue(HaAuth.openHome(homes.add(elsewhere.haBase, "manual", signIn = elsewhere)!!.id))
            ask(force = true).get()
            assertTrue("that was about another account", tap())
            assertEquals(5, calls.get())
        } finally {
            HaAuth.http = realHttp
            HaAuth.clock = realClock
        }
    }

    /** A home opens on a thread of its own, and the last one's request may still be out: its end is none of this one's. */
    @Test fun anEarlierHomesLateAnswerLeavesTheNewOnesButton() {
        val realClock = HaAuth.clock
        val realHttp = HaAuth.http
        val first = x.signIn("one")
        val second = y.signIn("two")
        class Held { val asked = CountDownLatch(1); val go = CountDownLatch(1) }
        val old = Held()
        val new = Held()
        var held = false
        var nowMs = 10_000L
        HaAuth.clock = { nowMs }
        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                val by = if (first.refreshToken in body) old else new
                if (by === old || held) { by.asked.countDown(); by.go.await(10, TimeUnit.SECONDS) }
                return 403 to """{"error":"access_denied"}"""
            }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        }
        try {
            val (_, b) = two(first, second)
            assertTrue(HaAuth.retryNow())
            val late = ask(force = true)
            assertTrue(old.asked.await(10, TimeUnit.SECONDS))
            assertTrue(HaAuth.openHome(b))
            ask(force = true).get()
            assertNotNull("the new home is refused too", HaAuth.accessDenied)
            held = true
            assertTrue("whatever the old one is at", HaAuth.retryNow())
            val now = ask(force = true)
            assertTrue(new.asked.await(10, TimeUnit.SECONDS))
            old.go.countDown()
            late.get()
            nowMs += HaAuth.MANUAL_RETRY_GAP_MS
            assertFalse("this home's request is still out", HaAuth.retryNow())
            new.go.countDown()
            now.get()
            nowMs += HaAuth.MANUAL_RETRY_GAP_MS
            assertTrue("and now it has ended", HaAuth.retryNow())
            ask(force = true).get()
        } finally {
            old.go.countDown(); new.go.countDown()
            HaAuth.http = realHttp
            HaAuth.clock = realClock
        }
    }

    /** Nor does its answer count as this home's last try. */
    @Test fun anEarlierHomesLateAnswerIsntThisOnesLastTry() {
        val realClock = HaAuth.clock
        val realHttp = HaAuth.http
        val first = x.signIn("one")
        val asked = CountDownLatch(1)
        val go = CountDownLatch(1)
        HaAuth.clock = { 10_000L }
        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                if (first.refreshToken in body) { asked.countDown(); go.await(10, TimeUnit.SECONDS) }
                return 403 to """{"error":"access_denied"}"""
            }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        }
        try {
            val (_, b) = two(first, y.signIn("two"))
            assertTrue(HaAuth.retryNow())
            val late = ask(force = true)
            assertTrue(asked.await(10, TimeUnit.SECONDS))
            assertTrue(HaAuth.openHome(b))
            ask(force = true).get()
            go.countDown()
            late.get()
            assertTrue("the first tap in this home", HaAuth.retryNow())
            ask(force = true).get()
        } finally {
            go.countDown()
            HaAuth.http = realHttp
            HaAuth.clock = realClock
        }
    }

    /** The key store is out as someone taps: that tap is over, and the button isn't dead after it. */
    @Test fun aTapThatSentNothingIsNotTheLastOne() {
        val aes = javax.crypto.spec.SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        var outage = false
        fun prefsNow(p: KioskPrefs) = HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, p)
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        val flaky = dev.glassworks.secrets.SecretStore { if (outage) null else aes }
        KioskPrefs(app, secrets = flaky).let { prefsNow(it); it.setHaUrl(x.base, "mdns"); it.auth = x.signIn("one") }
        outage = true
        prefsNow(KioskPrefs(app, secrets = flaky))
        assertTrue(HaAuth.retryNow())
        assertEquals("keystore_unavailable", (ask(force = true).get() as HaAuth.Access.Failed).reason)
        outage = false
        prefsNow(KioskPrefs(app, secrets = flaky))
        assertTrue("the next tap counts", HaAuth.retryNow())
        assertTrue(ask(force = true).get() is HaAuth.Access.Ok)
        prefsNow(prefs)
        app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
    }

    /** A panel sleeps past its wait: its screen and its activity both ask as it wakes, and Home Assistant counts each refusal toward an IP ban. */
    @Test fun oneWakeIsOneRefusedTryAndLeavesTheAutomaticOnes() {
        val realClock = HaAuth.clock
        val realHttp = HaAuth.http
        var nowMs = 10_000L
        var calls = 0
        HaAuth.clock = { nowMs }
        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> { calls++; return 403 to """{"error":"access_denied"}""" }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        }
        try {
            val auth = x.signIn("one-wake")
            assertTrue(HaAuth.openHome(homes.add(auth.haBase, "manual", signIn = auth)!!.id))
            ask(force = true).get()
            nowMs += 60 * 60_000L
            repeat(2) { HaAuth.lookAgain(); ask(force = true).get() }
            assertEquals("the first one and the wake's", 2, calls)
            assertEquals("the wait starts over, and isn't a longer one", HaAuth.AUTH_ERROR_WAITS_MS[0], HaAuth.nextRetryWaitMs())
            for (wait in HaAuth.AUTH_ERROR_WAITS_MS) { nowMs += wait; ask(force = true).get() }
            assertEquals("all three automatic tries still come", 5, calls)
            assertEquals(Long.MAX_VALUE, HaAuth.nextRetryWaitMs())
        } finally {
            HaAuth.http = realHttp
            HaAuth.clock = realClock
        }
    }

    @Test fun invalidRequest400SetsSanitizedAccessDeniedAndCapsRetries() {
        val realClock = HaAuth.clock
        val realHttp = HaAuth.http
        val realPost = HaAuth.postMain
        var nowMs = 10_000L
        HaAuth.clock = { nowMs }
        HaAuth.postMain = { it() }
        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String) =
                400 to """{"error":"invalid_request","error_description":"  Invalid\r\n\tclient_id\u0000  for\u0007host  "}"""
            override fun get(url: String, maxBytes: Int) = -1 to ""
        }
        val events = CopyOnWriteArrayList<String?>()
        val listener: (String?) -> Unit = { events += it }
        HaAuth.addDeniedListener(listener)
        try {
            val auth = x.signIn("invalid-req-ui")
            val h = homes.add(auth.haBase, "manual", signIn = auth)!!.id
            assertTrue(HaAuth.openHome(h))

            val res = ask(force = true).get() as HaAuth.Access.Failed
            assertFalse("400 invalid_request keeps sign-in", res.signedOut)
            assertEquals("invalid_request", res.reason)
            assertEquals("Invalid client_id for host", res.deniedReason)
            assertEquals("Invalid client_id for host", HaAuth.accessDenied)
            assertEquals(listOf<String?>("Invalid client_id for host"), events.toList())
            assertEquals(HaAuth.AUTH_ERROR_WAITS_MS[0], HaAuth.nextRetryWaitMs())

            // Sanitizer collapses whitespace/controls and cuts cleanly on a Unicode code-point boundary at 160 chars.
            val emojiAtBoundary = "a".repeat(159) + "\uD83D\uDE00" + "trailing"
            val sanitized = HaAuth.sanitizeDeniedReason(emojiAtBoundary)
            assertEquals(159, sanitized.length)
            assertFalse("must not leave an unpaired high surrogate", Character.isHighSurrogate(sanitized.last()))
            val huge = "word\r\n\t\u0000 ".repeat(400)
            val cut = HaAuth.sanitizeDeniedReason(huge)
            assertTrue("capped at 160 chars: ${cut.length}", cut.length <= HaAuth.DENIED_REASON_MAX_CHARS)
            assertFalse("no control chars remain", cut.any { Character.isISOControl(it) })
            assertFalse("no double spaces remain", "  " in cut)
        } finally {
            HaAuth.removeDeniedListener(listener)
            HaAuth.postMain = realPost
            HaAuth.http = realHttp
            HaAuth.clock = realClock
        }
    }

    @Test fun storeSignInRevokesReplacedTokenAfterStoringAndNeverRevokesSameToken() {
        val realHttp = HaAuth.http
        val revoked = CopyOnWriteArrayList<String>()
        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                if (url.endsWith("/auth/revoke")) revoked += body
                return 200 to ""
            }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        }
        try {
            // Wall-panel mode (home = null): replacing rt-old with rt-new revokes rt-old; same token never revokes.
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", false).commit()
            val panelPrefs = KioskPrefs(app)
            panelPrefs.setHaUrl(x.base, "manual")
            HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, panelPrefs)
            val oldAuth = StoredAuth(x.base, "http://192.0.2.20:8099/", "rt-old-panel")
            val newAuth = StoredAuth(x.base, "http://192.0.2.20:8099/", "rt-new-panel")
            HaAuth.storeSignIn(oldAuth, "first", notify = false, target = panelPrefs)
            assertTrue("initial store revokes nothing", revoked.isEmpty())

            // Re-storing the exact same refresh token must NEVER revoke it.
            HaAuth.storeSignIn(oldAuth, "same", notify = false, target = panelPrefs)
            val drain1 = CountDownLatch(1)
            HaAuth.accessToken(force = false) { drain1.countDown() }
            assertTrue(drain1.await(5, TimeUnit.SECONDS))
            assertTrue("same refresh token never revoked: $revoked", revoked.isEmpty())

            // Replacing with a new refresh token revokes the old one after storing the new one.
            HaAuth.storeSignIn(newAuth, "replace", notify = false, target = panelPrefs)
            val drain2 = CountDownLatch(1)
            HaAuth.accessToken(force = false) { drain2.countDown() }
            assertTrue(drain2.await(5, TimeUnit.SECONDS))
            assertEquals("new sign-in stored", newAuth, panelPrefs.auth)
            assertTrue("old refresh token revoked: $revoked", revoked.any { "rt-old-panel" in it })
            assertTrue("new refresh token never revoked: $revoked", revoked.none { "rt-new-panel" in it })
        } finally {
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
            HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, prefs)
            HaAuth.http = realHttp
        }
    }
}
