/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.manage.HaUser
import dev.glassworks.manage.WhoIs
import dev.glassworks.testing.AuthThread
import dev.glassworks.testing.FakeAndroidKeyStore
import dev.glassworks.web.finishPageWrites
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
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

/** When whoever had the panel has gone: after a sign-out and when somebody else signs in, and not when the same person does again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PersonAtThePanelTest {
    private val app = RuntimeEnvironment.getApplication()
    private lateinit var prefs: KioskPrefs
    private val httpField = HaAuth::class.java.getDeclaredField("http").apply { isAccessible = true }
    private val prefsField = HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }
    private lateinit var realHttp: HttpPoster
    private val left = LinkedBlockingQueue<String>()
    private val asked = LinkedBlockingQueue<String>()
    private val listener: () -> Unit = { left += "left" }
    @Volatile private var person: String? = "id-alex"
    @Volatile private var refuses = false
    /** An answer stays away until this opens. */
    @Volatile private var opens = CountDownLatch(0)

    @Before fun setUp() {
        AuthThread.renew()
        FakeAndroidKeyStore.install()
        for (f in listOf("kiosk", "auth")) app.getSharedPreferences(f, Context.MODE_PRIVATE).edit().clear().commit()
        realHttp = httpField.get(HaAuth) as HttpPoster
        HaAuth.init(app)
        prefs = KioskPrefs(app)
        prefsField.set(HaAuth, prefs)
        HaAuth::class.java.getDeclaredField("personCheck").apply { isAccessible = true }.set(HaAuth, null) // another test's
        prefs.setHaUrl(HOME, "mdns", "id-home")
        httpField.set(HaAuth, object : HttpPoster {
            override fun postForm(url: String, body: String) = 200 to """{"access_token":"made-up","expires_in":1800}"""
            override fun get(url: String, maxBytes: Int) = -1 to ""
        })
        HaAuth.dashboardClient = { _, _ -> emptyList() }
        HaAuth.personClient = { _, _ ->
            // Who it is as the question comes in: the test goes on once it hears of it, and changes that for the next one.
            val answer = if (refuses) WhoIs.Refused else person?.let { WhoIs.Known(HaUser("Alex", isAdmin = false, id = it)) } ?: WhoIs.NoAnswer
            val gate = opens
            asked += "asked"
            gate.await(10, TimeUnit.SECONDS)
            answer
        }
        HaAuth.addPersonListener(listener)
    }

    @After fun tearDown() {
        opens.countDown()
        HaAuth.removePersonListener(listener)
        val drained = CountDownLatch(1)
        HaAuth.accessToken(force = false) { drained.countDown() }
        drained.await(5, TimeUnit.SECONDS)
        httpField.set(HaAuth, realHttp)
        HaAuth.dashboardClient = null
        HaAuth.personClient = null
        runCatching { prefs.auth = null }
        finishPageWrites()
        FakeAndroidKeyStore.uninstall()
    }

    private fun signIn(as_: String?, token: String) {
        person = as_
        HaAuth.storeSignIn(StoredAuth(HOME, "http://192.0.2.41:8099/", token), "test")
        answered("asked who it is")
    }

    /** One question came in, and what its answer changes is done, whether or not somebody has left. */
    private fun answered(what: String) {
        assertNotNull(what, asked.poll(10, TimeUnit.SECONDS))
        for (t in questions()) { t.join(10_000); assertFalse("$what, and answered", t.isAlive) }
    }

    /** The questions still open. */
    private fun questions() = Thread.getAllStackTraces().keys.filter { it.name == "ha-person" }

    /** True once somebody has left; false after a moment without. */
    private fun someoneLeft(ms: Long = 5_000) = left.poll(ms, TimeUnit.MILLISECONDS) != null

    private fun settled() {
        signIn("id-alex", "made-up-1")
        assertEquals("nobody had it before", false, someoneLeft(300))
        assertEquals("id-alex", prefs.signedInPerson)
    }

    /** A panel that had a sign-in, however it ended, isn't at its first one. */
    @Test fun onlyAPanelNobodySignedInOnIsAtItsFirstSignIn() {
        assertTrue(HaAuth.firstSignIn)
        settled()
        assertEquals("signed in", false, HaAuth.firstSignIn)
        prefs.auth = null
        assertEquals("it ran out", false, HaAuth.firstSignIn)
        signIn("id-alex", "made-up-2")
        val done = CountDownLatch(1)
        HaAuth.signOut("test") { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals("signed out", false, HaAuth.firstSignIn)
        assertTrue("a factory reset", prefs.resetSettings())
        assertTrue(HaAuth.firstSignIn)
        prefs.auth = StoredAuth("http://192.0.2.99:8123", "http://192.0.2.41:8099/", "made-up-3")
        assertEquals("Home Assistant moved", false, HaAuth.firstSignIn)
    }

    @Test fun signingOutIsLeaving() {
        settled()
        val done = CountDownLatch(1)
        HaAuth.signOut("test") { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertTrue(someoneLeft())
        assertEquals("", prefs.signedInPerson)
        signIn("id-alex", "made-up-2")
        assertTrue("what came while nobody was signed in goes too", someoneLeft())
    }

    @Test fun theSamePersonAfterTheSignInRanOutHasNotLeft() {
        settled()
        prefs.auth = null // ran out: nobody signed out
        assertEquals(false, someoneLeft(300))
        signIn("id-alex", "made-up-2")
        assertEquals(false, someoneLeft(700))
    }

    /** The app restarted before Home Assistant said who signed in. */
    @Test fun anotherPersonIsNoticedAfterARestartToo() {
        for (next in listOf("id-sam", "id-alex")) {
            prefs.personBefore = "id-alex"
            prefs.signedInPerson = ""
            prefs.auth = StoredAuth(HOME, "http://192.0.2.41:8099/", "made-up-$next")
            person = next
            HaAuth.accessToken(force = true) { }
            answered(next)
            assertEquals(next != "id-alex", someoneLeft(700))
            assertEquals(next to null, prefs.signedInPerson to prefs.personBefore)
        }
    }

    /** As above, and a tick looks just while the answer is being kept. */
    @Test fun aTickWhileThePersonIsSettledKeepsNoOldQuestion() {
        settled()
        val check = HaAuth::class.java.getDeclaredField("personCheck").apply { isAccessible = true }
        val lock = HaAuth::class.java.getDeclaredField("homeLock").apply { isAccessible = true }.get(HaAuth)
        check.set(HaAuth, null); prefs.signedInPerson = ""; prefs.personBefore = "id-alex"
        val tick = Thread { HaAuth.personTick() }
        synchronized(lock) {
            tick.start()
            while (tick.state != Thread.State.BLOCKED) Thread.sleep(1)
            check.set(HaAuth, null); prefs.personBefore = null; prefs.signedInPerson = "id-alex"
        }
        tick.join()
        later { it(30_000); HaAuth.personTick() }
        assertEquals("nobody left", false, someoneLeft(300))
    }

    @Test fun anotherPersonsSignInIs() {
        settled()
        signIn("id-sam", "made-up-2")
        assertTrue(someoneLeft())
        assertEquals("id-sam", prefs.signedInPerson)
    }

    @Test fun oneNobodyCanNameCountsAsAnother() {
        settled()
        later {
            signIn(null, "made-up-2")
            assertEquals("not at once", false, someoneLeft(300))
            it(30_000)
            HaAuth.personTick()
            assertTrue(someoneLeft())
        }
        assertEquals("", prefs.signedInPerson)
        signIn("id-sam", "made-up-3")
        assertTrue("and whoever comes after them", someoneLeft())
    }

    /** As above, with Home Assistant down at its first start and the sign-in over before it could learn. */
    @Test fun anUpdatedPanelThatNeverLearnedItKeepsEverythingAtTheNextSignIn() {
        prefs.auth = StoredAuth(HOME, "http://192.0.2.41:8099/", "made-up-1")
        assertNull(prefs.signedInPerson)
        prefs.auth = null // ran out
        signIn("id-alex", "made-up-2")
        assertEquals(false, someoneLeft(700))
        assertEquals("id-alex", prefs.signedInPerson)
        signIn("id-sam", "made-up-3")
        assertTrue("from then on it knows", someoneLeft())
    }

    /** A panel from before this was kept: it learns who it is, and nobody has left. */
    @Test fun anUpdatedPanelLearnsWhoItIsAndKeepsEverything() {
        prefs.auth = StoredAuth(HOME, "http://192.0.2.41:8099/", "made-up-1")
        HaAuth.accessToken(force = true) { }
        answered("asked")
        assertEquals(false, someoneLeft(500))
        assertEquals("id-alex", prefs.signedInPerson)
    }

    /** Home Assistant is out of reach: nobody can say who signed in, and after a while that's another person. */
    @Test fun withoutAnAnswerItIsAnotherPersonAfterAWhile() {
        settled()
        var now = HaAuth.clock()
        val clock = HaAuth.clock
        HaAuth.clock = { now }
        try {
            httpField.set(HaAuth, object : HttpPoster {
                override fun postForm(url: String, body: String) = -1 to ""
                override fun get(url: String, maxBytes: Int) = -1 to ""
            })
            HaAuth.storeSignIn(StoredAuth(HOME, "http://192.0.2.41:8099/", "made-up-2"), "test")
            HaAuth.personTick()
            assertEquals(false, someoneLeft(300))
            now += 30_000
            HaAuth.personTick()
            assertTrue(someoneLeft())
            HaAuth.personTick()
            assertEquals("once", false, someoneLeft(300))
        } finally { HaAuth.clock = clock }
    }

    /** Home Assistant doesn't answer the first time it's asked, and does the second time. */
    @Test fun oneMissedAnswerDoesntMakeTheSamePersonAnother() {
        settled()
        prefs.auth = null // ran out: nobody signed out
        signIn(null, "made-up-2")
        person = "id-alex"
        HaAuth.personTick()
        answered("asked again, with the token the page has")
        assertEquals(false, someoneLeft(700))
        assertEquals("id-alex", prefs.signedInPerson)
    }

    /** As above, and the first question is still open then: the second answer counts, and the first says nothing any more. */
    @Test fun aQuestionStillOpenDoesntKeepTheNextOneBack() {
        settled()
        prefs.auth = null // ran out: nobody signed out
        val first = CountDownLatch(1)
        opens = first
        person = null
        HaAuth.storeSignIn(StoredAuth(HOME, "http://192.0.2.41:8099/", "made-up-2"), "test")
        assertNotNull(asked.poll(10, TimeUnit.SECONDS))
        val open = questions().single()
        opens = CountDownLatch(0)
        person = "id-alex"
        HaAuth.personTick()
        assertNotNull("asked again meanwhile", asked.poll(10, TimeUnit.SECONDS))
        for (t in questions() - open) t.join(10_000)
        assertEquals("id-alex", prefs.signedInPerson)
        assertTrue(open.isAlive)
        first.countDown()
        open.join(10_000)
        assertEquals("id-alex", prefs.signedInPerson)
        assertEquals(false, someoneLeft(300))
    }

    /** Each refusal counts toward Home Assistant's IP ban: one is enough. */
    @Test fun aTokenHomeAssistantTurnsAwayIsNotAskedWithAgain() {
        settled()
        later {
            refuses = true
            signIn("id-alex", "made-up-2")
            assertEquals(false, someoneLeft(300))
            repeat(3) { _ -> it(5_000); HaAuth.personTick() }
            assertNull("not asked again", asked.poll(500, TimeUnit.MILLISECONDS))
            it(20_000)
            HaAuth.personTick()
            assertTrue("and nobody can say who it is", someoneLeft())
        }
    }

    /** Runs [work] on a clock it moves itself. */
    private fun later(work: ((Long) -> Unit) -> Unit) {
        val clock = HaAuth.clock
        var now = clock()
        HaAuth.clock = { now }
        try { work { now += it } } finally { HaAuth.clock = clock }
    }

    private companion object { const val HOME = "http://192.0.2.10:8123" }
}
