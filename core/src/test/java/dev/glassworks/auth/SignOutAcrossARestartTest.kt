/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import dev.glassworks.KioskPrefs
import dev.glassworks.manage.WhoIs
import dev.glassworks.pocket.HomesMove
import dev.glassworks.testing.AuthThread
import dev.glassworks.testing.FakeAndroidKeyStore
import dev.glassworks.web.finishPageWrites
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Somebody signs out of a wall panel, and the app ends at every moment of that: a restart, a crash, a power cut. Illustrative addresses. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SignOutAcrossARestartTest {
    private val app = RuntimeEnvironment.getApplication()
    private val realHttp = HaAuth.http
    private val clock = HaAuth.clock
    private var now = clock()
    private lateinit var prefs: KioskPrefs
    /** What Home Assistant was asked, by address and token. */
    private val revoked = CopyOnWriteArrayList<String>()
    private val asked = CopyOnWriteArrayList<String>()
    @Volatile private var status = 200
    /** An answer waits for this. */
    @Volatile private var gate = CountDownLatch(0)
    private val http = object : HttpPoster {
        override fun postForm(url: String, body: String): Pair<Int, String> {
            val wait = gate
            (if (url.endsWith("/auth/revoke")) revoked else asked) += url + " " + body.substringAfter("token=").substringBefore('&')
            wait.await(20, TimeUnit.SECONDS)
            return if (url.endsWith("/auth/revoke")) status to "" else 200 to """{"access_token":"made-up-access","expires_in":1800}"""
        }
        override fun get(url: String, maxBytes: Int) = -1 to ""
    }

    private fun field(name: String) = HaAuth::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Before fun setUp() {
        AuthThread.renew()
        FakeAndroidKeyStore.install()
        for (f in listOf("kiosk", "auth", "homes")) app.getSharedPreferences(f, Context.MODE_PRIVATE).edit().clear().commit()
        HaAuth.init(app)
        HaAuth.http = http
        HaAuth.clock = { now }
        HaAuth.dashboardClient = { _, _ -> emptyList() }
        HaAuth.personClient = { _, _ -> WhoIs.NoAnswer }
        status = 200
        gate = CountDownLatch(0)
        revoked.clear()
        starts()
        prefs.setHaUrl(HOME, "mdns", "id-home")
    }

    @After fun tearDown() {
        gate.countDown()
        starts()
        idle()
        HaAuth.http = realHttp
        HaAuth.clock = clock
        HaAuth.dashboardClient = null
        HaAuth.personClient = null
        runCatching { prefs.auth = null }
        finishPageWrites()
        dev.glassworks.web.HaPageStorage.closed = false // a reset closes it until the process ends: the next test starts open
        FakeAndroidKeyStore.uninstall()
    }

    /** The app starts: nothing but what's on disk is left of before. */
    private fun starts(context: Context = app) {
        prefs = KioskPrefs(context)
        field("prefs").set(HaAuth, prefs)
        (field("cache").get(HaAuth) as AccessTokenCache).clear()
        for (set in listOf("inHand", "lentLeft")) (field(set).get(HaAuth) as MutableSet<*>).clear()
        for (zero in listOf("finishTries", "signIns")) field(zero).setInt(HaAuth, 0)
        field("finishAt").setLong(HaAuth, 0)
        field("unfinished").setBoolean(HaAuth, false)
        field("knownRefreshToken").set(HaAuth, null)
    }

    private fun idle() { val done = CountDownLatch(1); HaAuth.accessToken(force = false) { done.countDown() }; done.await(20, TimeUnit.SECONDS) }

    private fun until(what: String, met: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!met() && System.nanoTime() < end) Thread.sleep(5)
        assertTrue(what, met())
    }

    private fun signIn(token: String = "made-up-1", at: String = HOME) = HaAuth.storeSignIn(StoredAuth(at, "$at/", token), "test", notify = false)

    private fun token(): HaAuth.Access { val a = CompletableFuture<HaAuth.Access>(); HaAuth.accessToken(force = true) { a.complete(it) }; return a.get(20, TimeUnit.SECONDS) }

    /** Nobody is signed in, from the first moment of the start on, and nothing can be had for the page. */
    private fun assertOut() {
        assertFalse(HaAuth.signedIn)
        assertNull(prefs.auth)
        assertNull(HaAuth.signedInBase)
        asked.clear()
        assertTrue((token() as HaAuth.Access.Failed).signedOut)
        assertEquals(emptyList<String>(), asked.toList())
    }

    private fun ending() = prefs.endingSignIns()!!.map { it.auth.refreshToken }

    private fun tick(ms: Long = 30_000) { now += ms; HaAuth.finishSignOuts() }

    /** While Home Assistant takes its time. */
    @Test fun theTapCountsWhileHomeAssistantTakesItsTime() {
        cutWhileWaiting()
        HaAuth.finishSignOuts()
        until("asked again, and done") { revoked.size == 2 && ending().isEmpty() && !HaAuth.signOutUnfinished }
        assertEquals(List(2) { "$HOME/auth/revoke made-up-1" }, revoked.toList())
        tick()
        Thread.sleep(50)
        assertEquals("once", 2, revoked.size)
        assertOut()
    }

    private fun assertOutAtOnce() { assertFalse("as the tap returns", HaAuth.signedIn); assertEquals(listOf("made-up-1"), ending()) }
    private fun assertOut2() { assertFalse(HaAuth.signedIn); assertNull(prefs.auth); assertEquals(listOf("made-up-1"), ending()) }

    /** An update of the sign-in is on its way just then, which the auth thread waits for. */
    @Test fun theTapCountsBehindARefreshToo() {
        signIn()
        gate = CountDownLatch(1)
        val late = CompletableFuture<HaAuth.Access>()
        asked.clear()
        HaAuth.accessToken(force = true) { late.complete(it) }
        until("on its way") { asked.size == 1 }
        HaAuth.signOut("test")
        assertOutAtOnce()
        assertEquals("Home Assistant is told after it", 0, revoked.size)
        gate.countDown()
        assertTrue(late.get(20, TimeUnit.SECONDS) is HaAuth.Access.Failed)
        until("told") { revoked.size == 1 && ending().isEmpty() }
        starts()
        assertOut()
    }

    /** The app ends just before each of the saves, with a home in Pocket that gave the panel its sign-in. */
    @Test fun whereverTheAppEndsTheNextStartFinishesIt() {
        var cuts = 0
        while (true) {
            for (f in listOf("kiosk", "auth", "homes")) app.getSharedPreferences(f, Context.MODE_PRIVATE).edit().clear().commit()
            starts()
            prefs.setHaUrl(HOME, "mdns", "id-home")
            signIn()
            assertTrue(HomesMove.toPocket(prefs) && HomesMove.toPanel(prefs))
            status = 503
            gate = CountDownLatch(1)
            val dying = Dying(app, cuts)
            starts(dying)
            val cut = runCatching { HaAuth.signOut("test") }.isFailure
            gate.countDown()
            idle()
            starts()
            if (cuts == 0) {
                assertTrue("nothing was saved yet: the tap never came", cut && HaAuth.signedIn)
            } else {
                assertOut()
                gate = CountDownLatch(0)
                status = 200
                HaAuth.finishSignOuts()
                until("cut $cuts") { ending().isEmpty() && !HaAuth.signOutUnfinished }
                assertTrue(HomesMove.toPocket(prefs))
                assertNull("cut $cuts: and not back in Pocket", prefs.homes!!.let { it.signIn(it.current!!.id) })
            }
            if (!cut) break
            cuts++
        }
        assertTrue("$cuts", cuts >= 2)
    }

    /** As after a power cut: the panel is up first. It's said on the settings until Home Assistant has confirmed it. */
    @Test fun homeAssistantComesUpLater() {
        cutWhileWaiting()
        status = -1
        HaAuth.finishSignOuts()
        until("asked") { revoked.size == 2 }
        until("nobody answered") { (field("inHand").get(HaAuth) as Set<*>).isEmpty() }
        assertTrue(HaAuth.signOutUnfinished)
        tick(1_000)
        status = 200
        tick()
        until("and now it's done") { ending().isEmpty() && !HaAuth.signOutUnfinished }
        assertEquals(3, revoked.size)
    }

    /** The next try is due while the one before still waits for its answer: that one may fail. */
    @Test fun aTryThatIsStillWaitingIsNotTheLastOne() {
        cutWhileWaiting()
        status = -1
        val first = CountDownLatch(1)
        gate = first
        HaAuth.finishSignOuts()
        until("asked") { revoked.size == 2 }
        repeat(3) { tick() }
        assertEquals("one at a time", 2, revoked.size)
        gate = CountDownLatch(0)
        first.countDown()
        until("it failed") { (field("inHand").get(HaAuth) as Set<*>).isEmpty() }
        assertEquals(listOf("made-up-1"), ending())
        status = 200
        tick(5_000)
        until("asked again, and done") { ending().isEmpty() && !HaAuth.signOutUnfinished }
        assertEquals(3, revoked.size)
    }

    @Test fun afterSomeMinutesItIsLeftToWhoeverReadsIt() {
        cutWhileWaiting()
        status = -1
        repeat(40) { n -> HaAuth.finishSignOuts(); until("$n") { (field("inHand").get(HaAuth) as Set<*>).isEmpty() }; now += 30_000 }
        assertTrue("${revoked.size}", revoked.size in 5..20)
        assertEquals(emptyList<String>(), ending())
        assertTrue("the page still says what to do there", HaAuth.signOutUnfinished)
        signIn("made-up-2")
        assertFalse("until somebody signs in", HaAuth.signOutUnfinished)
        assertEquals("made-up-2", prefs.auth?.refreshToken)
    }

    /** Somebody else signed in before the old one is through: theirs stays. */
    @Test fun theNextSignInIsLeftAlone() {
        cutWhileWaiting()
        signIn("made-up-2")
        HaAuth.finishSignOuts()
        until("the old one") { ending().isEmpty() }
        assertEquals("made-up-1", revoked.last().substringAfterLast(' '))
        assertTrue(HaAuth.signedIn && token() is HaAuth.Access.Ok)
    }

    /** It's told to its own Home Assistant, at its own address. */
    @Test fun noOtherHomeAssistantHearsOfIt() {
        for (other in listOf(HOME to "id-other", "http://192.0.2.66:8123" to "id-home", HOME to null)) {
            tearDown(); setUp()
            cutWhileWaiting()
            revoked.clear()
            prefs.setHaUrl(other.first, "manual", other.second)
            HaAuth.finishSignOuts()
            until("looked") { (field("inHand").get(HaAuth) as Set<*>).isEmpty() }
            assertEquals("$other", emptyList<String>(), revoked.toList())
            assertTrue(HaAuth.signOutUnfinished)
            HaAuth.forgetSignOuts()
            assertEquals(emptyList<String>(), ending())
        }
    }

    /** Another one is at the address already, and the panel knows it. A sign-in made there since is that one's. */
    @Test fun oneThatIsKnownToBeThereHearsOnlyOfItsOwn() {
        for ((id, since) in listOf("id-home" to false, null to false, "id-home" to true)) {
            tearDown(); setUp()
            prefs.setHaUrl(HOME, "mdns", id)
            prefs.apiEncryption = true
            signIn()
            val moves = dev.glassworks.discovery.HomeMoves(prefs)
            assertTrue(prefs.setHaUrl(HOME, "mdns", "id-other", also = moves.sameAddress("id-other", others = true)))
            assertEquals(true, prefs.leftHome?.here)
            if (since) { signIn("made-up-2"); idle() } // a sign-in that replaces another ends that one, which isn't this test's
            revoked.clear()
            HaAuth.signOut("test")
            until("through") { (field("inHand").get(HaAuth) as Set<*>).isEmpty() }
            assertEquals("$id $since", if (since) listOf("$HOME/auth/revoke made-up-2") else emptyList(), revoked.toList())
        }
    }

    @Test fun aFactoryResetForgetsWhatIsLeft() {
        cutWhileWaiting()
        status = -1
        HaAuth.finishSignOuts()
        until("looked") { (field("inHand").get(HaAuth) as Set<*>).isEmpty() }
        assertTrue(HaAuth.signOutUnfinished)
        assertTrue(dev.glassworks.settings.S1Settings.clearSettings(prefs, app))
        assertEquals(emptyList<String>(), ending())
        assertFalse("nor does the next owner read of it", HaAuth.signOutUnfinished)
    }

    /** The home in Pocket waits for no Home Assistant. */
    @Test fun afterARestartTheHomeInPocketGoesFirst() {
        signIn()
        assertTrue(HomesMove.toPocket(prefs) && HomesMove.toPanel(prefs))
        val auth = prefs.auth!!
        prefs.storeAuth(null, retire = true, ending = auth) // and the app ended here
        starts()
        gate = CountDownLatch(1)
        revoked.clear()
        HaAuth.finishSignOuts()
        until("asked") { revoked.size == 1 }
        assertNull(prefs.homesFile.lent!!.let { prefs.homesFile.signIn(it.id) })
        gate.countDown()
        until("done") { ending().isEmpty() }
    }

    private fun cutWhileWaiting() {
        signIn()
        gate = CountDownLatch(1)
        status = 503
        HaAuth.signOut("test")
        assertOutAtOnce()
        until("asked") { revoked.size == 1 }
        // The old process's thread is held for good: here it must not get to the files of the new one.
        val old = gate
        field("prefs").set(HaAuth, KioskPrefs(Dying(app, 0)))
        runCatching { old.countDown() }
        gate = CountDownLatch(0)
        Thread.sleep(50)
        starts()
        status = 200
        assertOut2()
    }

    private class Killed : RuntimeException()

    /** The app's files, whose process ends just before write number [left] reaches the disk. */
    private class Dying(base: Context, var left: Int) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val real = super.getSharedPreferences(name, mode)
            return object : SharedPreferences by real { override fun edit() = editor(real.edit()) }
        }
        private fun editor(e: SharedPreferences.Editor): SharedPreferences.Editor = object : SharedPreferences.Editor by e {
            private fun on(work: () -> Unit) = apply { work() }
            override fun putString(k: String?, v: String?) = on { e.putString(k, v) }
            override fun putBoolean(k: String?, v: Boolean) = on { e.putBoolean(k, v) }
            override fun putLong(k: String?, v: Long) = on { e.putLong(k, v) }
            override fun putInt(k: String?, v: Int) = on { e.putInt(k, v) }
            override fun putFloat(k: String?, v: Float) = on { e.putFloat(k, v) }
            override fun remove(k: String?) = on { e.remove(k) }
            override fun clear() = on { e.clear() }
            override fun commit(): Boolean { if (left-- <= 0) throw Killed(); return e.commit() }
            override fun apply() { if (left-- <= 0) throw Killed(); e.apply() }
        }
    }

    private companion object { const val HOME = "http://192.0.2.10:8123" }
}
