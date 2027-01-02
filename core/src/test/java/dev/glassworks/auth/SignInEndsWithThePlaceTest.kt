/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.discovery.HaService
import dev.glassworks.discovery.HomeMoves
import dev.glassworks.manage.HaUser
import dev.glassworks.manage.WhoIs
import dev.glassworks.secrets.SecretPrefs
import dev.glassworks.testing.AuthThread
import dev.glassworks.testing.FakeAndroidKeyStore
import dev.glassworks.web.finishPageWrites
import java.util.Collections
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The panel's sign-in ends with the place of its Home Assistant, and only then. Illustrative addresses. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SignInEndsWithThePlaceTest {
    private val app = RuntimeEnvironment.getApplication()
    private lateinit var prefs: KioskPrefs
    private lateinit var moves: HomeMoves
    private val httpField = HaAuth::class.java.getDeclaredField("http").apply { isAccessible = true }
    private val prefsField = HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }
    private lateinit var realHttp: HttpPoster
    private val sent: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val lists: MutableList<String> = Collections.synchronizedList(ArrayList())
    /** What an answer waits for. */
    @Volatile private var answers = CountDownLatch(0)
    private val asked = CountDownLatch(1)

    @Before fun setUp() {
        AuthThread.renew()
        FakeAndroidKeyStore.install()
        for (f in listOf("kiosk", "auth")) app.getSharedPreferences(f, Context.MODE_PRIVATE).edit().clear().commit()
        realHttp = httpField.get(HaAuth) as HttpPoster
        HaAuth.init(app)
        prefs = KioskPrefs(app)
        prefsField.set(HaAuth, prefs)
        moves = HomeMoves(prefs)
        httpField.set(HaAuth, object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                sent += url
                asked.countDown()
                answers.await(10, TimeUnit.SECONDS)
                return 200 to """{"access_token":"made-up-access","expires_in":1800}"""
            }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        })
        HaAuth.dashboardClient = { base, _ -> lists += base; emptyList() }
        HaAuth.personClient = { _, _ -> WhoIs.Known(HaUser("Alex", isAdmin = false, id = "id-alex")) }
        prefs.setHaUrl(HOME, "mdns", "id-home")
        prefs.apiEncryption = true
        signIn("made-up-1")
    }

    @After fun tearDown() {
        answers.countDown()
        FakeAndroidKeyStore.down = false
        token()
        httpField.set(HaAuth, realHttp)
        HaAuth.dashboardClient = null
        HaAuth.personClient = null
        Dashboards.clear()
        runCatching { prefs.auth = null }
        finishPageWrites()
        FakeAndroidKeyStore.uninstall()
    }

    private fun signIn(token: String, at: String = HOME) {
        HaAuth.storeSignIn(StoredAuth(at, "http://192.0.2.41:8099/", token), "test")
        assertTrue("signed in", token() is HaAuth.Access.Ok)
    }

    private fun token(force: Boolean = false): HaAuth.Access {
        val got = CompletableFuture<HaAuth.Access>()
        HaAuth.accessToken(force) { got.complete(it) }
        return got.get(10, TimeUnit.SECONDS)
    }

    /** At the address the panel has, one with the id [id] announces itself. */
    private fun announces(id: String) {
        moves.hear(HaService(id, "Home", listOf(HOME)))
        assertTrue(prefs.setHaUrl(HOME, "mdns", id, also = moves.sameAddress(id)))
    }

    private fun waitFor(what: String, met: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!met() && System.nanoTime() < end) Thread.sleep(10)
        assertTrue(what, met())
    }

    private fun stored() = app.getSharedPreferences("auth", Context.MODE_PRIVATE).all.keys.intersect(setOf("refresh_token", "ha_base", "client_id"))

    /** Nobody gets a token any more, and none goes out. */
    private fun assertOver(had: HaAuth.Access.Ok) {
        assertFalse(HaAuth.signedIn)
        assertFalse("nobody is asked to sign in again somewhere else", HaAuth.movedAway)
        assertNull("the page's questions are refused", HaAuth.signedInBase)
        assertNull(prefs.auth)
        assertEquals("nor does an installer carry it over", SecretPrefs.Secret.Absent, prefs.refreshTokenSecret())
        for (force in listOf(false, true)) (token(force) as HaAuth.Access.Failed).let { assertTrue("$force: ${it.reason}", it.signedOut) }
        assertFalse("nor does one from before count", HaAuth.stillFor(had, HOME))
        assertEquals(emptyList<String>(), sent.toList())
    }

    @Test fun itEndsInTheStepThatEndsThePlace() {
        for (outage in listOf(false, true)) for (atOnce in listOf(true, false)) {
            tearDown(); setUp()
            waitFor("its person is known") { prefs.signedInPerson == "id-alex" }
            val had = token() as HaAuth.Access.Ok
            announces("id-other")
            assertTrue("nobody has said anything yet", HaAuth.signedIn)
            sent.clear()
            FakeAndroidKeyStore.down = outage
            if (atOnce) assertTrue(prefs.answerLeftHome(another = true))
            else {
                assertTrue(prefs.setHaUrl(HOME, "mdns", "id-other") { prefs.endPlace(it, keepsNewer = true) }) // the app ends here
                assertOver(had)
                assertTrue(stored().isNotEmpty())
                HaAuth.endWithPlace()
            }
            assertEquals("key store out: $outage", emptySet<String>(), stored())
            assertEquals("", prefs.signedInPerson)
            assertFalse(prefs.signInEnded)
            FakeAndroidKeyStore.down = false
            assertOver(had)
        }
    }

    /** Home Assistant answers the panel after the place has ended. */
    @Test fun aTokenOnItsWayIsForNobody() {
        announces("id-other")
        answers = CountDownLatch(1)
        sent.clear()
        val late = CompletableFuture<HaAuth.Access>()
        HaAuth.accessToken(force = true) { late.complete(it) }
        waitFor("asked") { sent.size == 1 }
        assertTrue(prefs.answerLeftHome(another = true))
        answers.countDown()
        assertTrue("${late.get(10, TimeUnit.SECONDS)}", late.get() is HaAuth.Access.Failed)
        assertTrue("and it isn't kept", token() is HaAuth.Access.Failed)
        assertEquals(1, sent.size)
    }

    /** Another one was chosen at another address, and later the panel gets the first address again. */
    @Test fun itDoesntComeBackWithTheAddress() {
        for (removed in listOf(true, false)) {
            tearDown(); setUp()
            val had = token() as HaAuth.Access.Ok
            moves.hear(HaService("id-home", "Brightside", listOf(HOME)))
            moves.hear(HaService("id-other", "Lakeview", listOf(OTHER)))
            assertNotNull("the question named who loses the panel", moves.asks(OTHER, "id-other"))
            assertTrue(prefs.setHaUrl(OTHER, "mdns", "id-other", chosen = true, also = moves.chosen(OTHER, "id-other")))
            assertFalse(prefs.hasPlace)
            sent.clear()
            if (removed) HaAuth.endWithPlace()
            assertTrue(prefs.setHaUrl(HOME, "manual"))
            assertOver(had)
        }
    }

    /** As above, answered later: the sign-in was for the one the panel left. */
    @Test fun itDoesntComeBackAfterTheQuestionEither() {
        val had = token() as HaAuth.Access.Ok
        assertTrue(prefs.setHaUrl(OTHER, "manual", also = moves.changed(OTHER)))
        assertTrue("the same one, maybe", HaAuth.movedAway)
        assertTrue(prefs.answerLeftHome(another = true))
        sent.clear()
        HaAuth.endWithPlace()
        assertTrue(prefs.setHaUrl(HOME, "manual"))
        assertOver(had)
    }

    /** Somebody signs in anew, on the panel or by its code. */
    @Test fun aReplacedSignInIsEndedWhereItIsFrom() {
        fun ended() = sent.filter { it.endsWith("/auth/revoke") }
        val onSignedIn = HaAuth::class.java.getDeclaredMethod("onSignedIn", StoredAuth::class.java, TokenResult.Ok::class.java).apply { isAccessible = true }
        for (byCode in listOf(false, true)) {
            fun next(token: String) {
                if (byCode) onSignedIn.invoke(HaAuth, StoredAuth(HOME, "http://192.0.2.41:8099/", token), TokenResult.Ok("made-up-access", 1800, token)) else signIn(token)
                token() // after all that was queued
            }
            tearDown(); setUp()
            sent.clear()
            next("made-up-2")
            assertEquals("the same one, $byCode", listOf("$HOME/auth/revoke"), ended())
            announces("id-other")
            sent.clear()
            next("made-up-3")
            assertEquals("another one is there now, $byCode", emptyList<String>(), ended())
            next("made-up-4")
            assertEquals("and that one ends its own, $byCode", listOf("$HOME/auth/revoke"), ended())
            assertEquals("made-up-4", prefs.auth?.refreshToken)
        }
    }

    /** Somebody signed in to the one that's there now, and then says that it's another. */
    @Test fun aNewerSignInIsForTheNextOneAndStays() {
        for (at in listOf(HOME, OTHER)) {
            tearDown(); setUp()
            if (at == HOME) announces("id-other") else prefs.setHaUrl(OTHER, "manual", also = moves.changed(OTHER))
            signIn("made-up-2", at)
            assertTrue(prefs.answerLeftHome(another = true))
            HaAuth.endWithPlace()
            assertFalse(prefs.hasPlace)
            assertTrue(HaAuth.signedIn)
            assertEquals("made-up-2", prefs.auth?.refreshToken)
            assertTrue(token() is HaAuth.Access.Ok)
            waitFor("its dashboards") { Dashboards.latest != null }
            lists.clear()
            Dashboards.clear() // with what the earlier one left
            HaAuth.dashboardsAgain()
            waitFor("they're asked for again") { lists.toList() == listOf(at) }
        }
    }

    /** It's sealed anew, as an installer that carries it over a reinstall leaves it: still the one from before. */
    @Test fun aCarriedOverSignInIsNoNewerOne() {
        announces("id-other")
        val file = app.getSharedPreferences("auth", Context.MODE_PRIVATE)
        val before = file.getString("refresh_token", null)
        assertEquals(SecretPrefs.CarryOver.SAME, prefs.carryOverRefreshToken("made-up-1"))
        assertFalse(before == file.getString("refresh_token", null))
        assertTrue(prefs.answerLeftHome(another = true))
        HaAuth.endWithPlace()
        assertFalse(HaAuth.signedIn)
    }

    /** Signed in to a second one, and then a third was chosen: neither's stays. */
    @Test fun aSignInForNeitherOfTheTwoEndsToo() {
        assertTrue(prefs.setHaUrl(OTHER, "manual", also = moves.changed(OTHER)))
        signIn("made-up-2", OTHER)
        assertTrue(prefs.setHaUrl("http://192.0.2.67:8123", "manual", also = moves.changed("http://192.0.2.67:8123")))
        assertTrue(prefs.answerLeftHome(another = true))
        HaAuth.endWithPlace()
        assertEquals(emptySet<String>(), stored())
    }

    /** The panel only moved with its own Home Assistant, or that was set up again. */
    @Test fun withTheSameHomeAssistantItStays() {
        announces("id-again")
        assertTrue(prefs.answerLeftHome(another = false))
        HaAuth.endWithPlace()
        assertTrue(token() is HaAuth.Access.Ok)
        // Found at another address, known to be the same one, and back again later.
        moves.hear(HaService("id-again", "Home", listOf(HOME, OTHER)))
        assertTrue(prefs.setHaUrl(OTHER, "mdns", "id-again", also = moves.followed(OTHER, "id-again")))
        assertNull(prefs.leftHome)
        HaAuth.endWithPlace()
        assertEquals("made-up-1", prefs.auth?.refreshToken)
        assertTrue(prefs.setHaUrl(HOME, "mdns", "id-again", also = moves.followed(HOME, "id-again")))
        assertTrue(HaAuth.signedIn && token() is HaAuth.Access.Ok)
    }

    /** What's saved about the one that ended says nothing of the next, also one stored with the same words. */
    @Test fun theNextSignInIsItsOwn() {
        announces("id-other")
        assertTrue(prefs.answerLeftHome(another = true))
        signIn("made-up-1")
        HaAuth.endWithPlace()
        assertTrue(HaAuth.signedIn && !prefs.signInEnded)
    }

    private companion object {
        const val HOME = "http://homeassistant.local:8123"
        const val OTHER = "http://192.0.2.66:8123"
    }
}
