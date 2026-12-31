/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.StoredAuth
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.pocket.FirstRun
import dev.glassworks.pocket.Home
import dev.glassworks.pocket.HomeNetwork
import dev.glassworks.pocket.HomeReach
import dev.glassworks.pocket.HomesMove
import dev.glassworks.testing.FakeAndroidKeyStore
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** What the setup writes as it goes, and that nothing of it is left behind. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SetupHomeTest {
    private val app = RuntimeEnvironment.getApplication()
    private val prefs get() = KioskPrefs(app)
    private val base = "http://192.0.2.10:8123"
    private val other = "http://192.0.2.11:8123"
    private val ended = LinkedBlockingQueue<StoredAuth>()
    private val real = SetupHome.revoke
    private lateinit var haAuth: HaAuthForATest

    private val home = HomeNetwork(any = true, local = true, look = "home", which = 1)
    private val cafe = HomeNetwork(any = true, local = true, look = "cafe", which = 2)
    private val realNetwork = HomeNetwork.read
    private fun auth(at: String) = StoredAuth(at, "$at/glassworks/", "made-up-$at")

    @Before fun setUp() {
        haAuth = HaAuthForATest(app)
        SetupHome.revoke = { auth, connection ->
            connection.checkHttp("${auth.haBase}/auth/revoke")
            ended += auth
        }
    }

    @After fun tearDown() {
        SetupHome.revoke = real
        HomeNetwork.read = realNetwork
        haAuth.end()
    }

    @Test fun savingFirstRunAfterLeavingHomeDoesNotStartAPanelRefresh() {
        val signed = SetupHome(base, HaDiscovery.SOURCE_MANUAL, auth = auth(base), on = home)
        HomeNetwork.read = { cafe }
        val posts = LinkedBlockingQueue<String>()
        HaAuth.http = object : HttpPoster by HaAuthForATest.Nobody {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                posts += url
                return -1 to ""
            }
        }
        assertFalse(SetupHome.mayAsk(app, signed))
        assertTrue(SetupHome.save(app, signed))
        // Wait behind any queued refresh without asking for a token for this sign-in.
        val idle = CountDownLatch(1)
        HaAuth.accessToken(force = false, asked = "another-home") { idle.countDown() }
        assertTrue(idle.await(5, TimeUnit.SECONDS))
        assertEquals("panel requests", 0, posts.size)
        assertEquals(signed.auth, SetupHome.saved(app)?.auth)
    }

    @Test fun eachStepIsThereAfterTheAppWasLeft() {
        assertNull(SetupHome.saved(app))
        val home = SetupHome(base, HaDiscovery.SOURCE_MDNS)
        assertTrue(SetupHome.save(app, home))
        assertNull(SetupHome.saved(app)!!.auth)
        assertTrue("someone picked it", prefs.haUrlChosen)
        assertTrue(SetupHome.save(app, home.with(auth = auth(base))))
        assertEquals(auth(base), SetupHome.saved(app)!!.auth)
        assertTrue("the app is signed in with it", HaAuth.signedIn)
        assertTrue(SetupHome.save(app, home.with(auth = auth(base), dashboard = "upstairs")))
        assertEquals("$base/upstairs", prefs.url)
        assertEquals(HaDiscovery.SOURCE_MDNS, prefs.haUrlSource)
        assertTrue("the same sign-in all along", ended.isEmpty())
    }

    /** From before the question was asked, by the wall panel the app was until then. */
    @Test fun anAddressTheAppFoundByItselfIsNothingOfTheSetup() {
        prefs.setHaUrl(base, HaDiscovery.SOURCE_MDNS)
        assertNull(SetupHome.saved(app))
        prefs.setHaUrl(base, HaDiscovery.SOURCE_MDNS, chosen = true)
        assertEquals(base, SetupHome.saved(app)?.url)
        prefs.setHaUrl(base, HaDiscovery.SOURCE_MANUAL)
        assertEquals(base, SetupHome.saved(app)?.url)
    }

    @Test fun theNetworkAndTheTypedHttpOutlastAnAppThatWasEnded() {
        val net = HomeNetwork(any = true, local = true, look = "home", which = 1)
        assertTrue(SetupHome.save(app, SetupHome("http://harbour.example:8123", HaDiscovery.SOURCE_MANUAL, auth = auth("http://harbour.example:8123"), plain = true, on = net)))
        val left = SetupHome.saved(app)!!
        assertEquals("home", left.on?.look)
        assertTrue(left.plain)
        SetupHome.forget(app)
        assertNull(prefs.homesFile.firstRun)
    }

    @Test fun theDefaultStaysHomeAssistantsToChoose() {
        SetupHome.save(app, SetupHome(base, HaDiscovery.SOURCE_MANUAL, auth = auth(base)))
        assertTrue(prefs.isAutoUrl)
        assertEquals("$base/", prefs.url)
    }

    @Test fun anotherHomeEndsTheSignInAtTheFirst() {
        HomeNetwork.read = { home }
        SetupHome.save(app, SetupHome(base, HaDiscovery.SOURCE_MDNS, auth = auth(base), on = home))
        SetupHome.save(app, SetupHome(other, HaDiscovery.SOURCE_MDNS))
        assertEquals(auth(base), ended.poll(5, TimeUnit.SECONDS))
        assertNull(prefs.auth)
        assertEquals(other, prefs.haBase)
    }

    @Test fun forgettingLeavesAFreshInstall() {
        HomeNetwork.read = { home }
        SetupHome.save(app, SetupHome(base, HaDiscovery.SOURCE_MDNS, auth = auth(base), dashboard = "upstairs", on = home))
        SetupHome.forget(app)
        assertNull(prefs.auth)
        assertNull(prefs.haBase)
        assertTrue(prefs.isAutoUrl)
        assertEquals("", prefs.dashboardsJson)
        assertEquals(auth(base), ended.poll(5, TimeUnit.SECONDS))
    }

    /** Signed in at home, and in a café they'd rather have another one, or none: whoever has the home's address there gets no token. */
    @Test fun whatIsGivenUpElsewhereIsForgottenAndNobodyIsTold() {
        for (another in listOf({ SetupHome.forget(app) }, { SetupHome.save(app, SetupHome("https://harbour.example", HaDiscovery.SOURCE_MANUAL)); Unit })) {
            HomeNetwork.read = { home }
            SetupHome.save(app, SetupHome(base, HaDiscovery.SOURCE_MDNS, auth = auth(base), on = home))
            HomeNetwork.read = { cafe }
            another()
            assertNull(ended.poll(1, TimeUnit.SECONDS))
            assertNull(prefs.auth)
            assertNull(prefs.homesFile.firstRun)
        }
        val away = "https://harbour.example"
        SetupHome.save(app, SetupHome(away, HaDiscovery.SOURCE_MANUAL, auth = auth(away), on = home))
        SetupHome.forget(app)
        assertEquals("over https from anywhere", auth(away), ended.poll(5, TimeUnit.SECONDS))
    }

    /** At home as they gave it up, and out of the house as the token is about to go. */
    @Test fun whereThePhoneIsCountsAsTheTokenGoes() {
        HomeNetwork.read = { if (Thread.currentThread().name == "setup-revoke") cafe else home }
        SetupHome.save(app, SetupHome(base, HaDiscovery.SOURCE_MDNS, auth = auth(base), on = home))
        SetupHome.forget(app)
        assertNull(ended.poll(1, TimeUnit.SECONDS))
        assertNull(prefs.auth)
    }

    /** What's known of a sign-in stays with it, so that the next try can still end it. */
    @Test fun withTheKeyStoreOutAllOfItStays() {
        FakeAndroidKeyStore.install()
        try {
            HomeNetwork.read = { home }
            assertTrue(SetupHome.save(app, SetupHome(base, HaDiscovery.SOURCE_MDNS, auth = auth(base), on = home)))
            FakeAndroidKeyStore.down = true
            SetupHome.forget(app)
            assertEquals("what's known of it stays with it", listOf(base, "home"), listOf(prefs.haUrl, prefs.homesFile.firstRun?.first))
            assertFalse("nor does another one take its place", SetupHome.save(app, SetupHome(other, HaDiscovery.SOURCE_MDNS)))
            assertEquals(base, prefs.haUrl)
            assertFalse("not with a sign-in of its own either", SetupHome.save(app, SetupHome(other, HaDiscovery.SOURCE_MDNS, auth = auth(other))))
            assertEquals(base, prefs.haUrl)
            assertEquals("home", prefs.homesFile.firstRun?.first)
            FakeAndroidKeyStore.down = false
            SetupHome.forget(app)
            assertEquals(auth(base), ended.poll(5, TimeUnit.SECONDS))
            assertNull(prefs.homesFile.firstRun)
            assertEquals("", prefs.haUrl)
        } finally {
            FakeAndroidKeyStore.uninstall()
        }
    }

    /** The key store works, and has lost the key: the old sign-in never opens again. Nobody is stuck with it. */
    @Test fun aNewSignInTakesThePlaceOfOneWhoseKeyIsGone() {
        FakeAndroidKeyStore.install()
        try {
            HomeNetwork.read = { home }
            assertTrue(SetupHome.save(app, SetupHome(base, HaDiscovery.SOURCE_MDNS, auth = auth(base), on = home)))
            FakeAndroidKeyStore.keys.clear()
            assertNull("it reads as none", prefs.auth)
            assertTrue(SetupHome.save(app, SetupHome(other, HaDiscovery.SOURCE_MDNS, auth = auth(other), on = home)))
            assertEquals(auth(other), prefs.auth)
            assertEquals(other, prefs.haUrl)
            assertEquals("home", prefs.homesFile.firstRun?.first)
            SetupHome.forget(app)
        } finally {
            FakeAndroidKeyStore.uninstall()
        }
    }

    /** Android says that the disk is full. What it couldn't write still reads as written, until the app ends. */
    @Test fun aSignInWhoseNetworkCouldntBeWrittenIsntSavedAndTheNextTryWritesIt() {
        var full = true
        var written = 0
        val disk = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val real = super.getSharedPreferences(name, mode)
                return if (name != "homes") real else object : SharedPreferences by real {
                    override fun edit(): SharedPreferences.Editor = real.edit().let { e ->
                        object : SharedPreferences.Editor by e {
                            private var counts = false
                            override fun putString(key: String, value: String?) = apply { counts = counts || key == "first_run"; e.putString(key, value) }
                            override fun commit() = e.commit() && !(full && counts).also { if (counts) written++ }
                        }
                    }
                }
            }
        }
        val setup = SetupHome(base, HaDiscovery.SOURCE_MDNS, auth = auth(base), on = home)
        assertFalse(SetupHome.save(disk, setup))
        full = false
        assertTrue(SetupHome.save(disk, setup))
        assertEquals("the second try too", 2, written)
        assertEquals("home", prefs.homesFile.firstRun?.first)
    }

    /** Someone sends the log with a question. A panel's says where its Home Assistant is, as ever. */
    @Test fun aPhonesLogNamesNoAddressAlsoWhileItsBeingSetUp() {
        /** What the sign-in's log says meanwhile: outside Android it goes to the output. */
        fun said(work: () -> Unit): List<String> {
            val real = System.out
            val text = java.io.ByteArrayOutputStream()
            System.setOut(java.io.PrintStream(text, true))
            try { work() } finally { System.setOut(real) }
            return text.toString().lines().filter { "setup-in" in it }.map { it.substringAfter(": ") }
        }
        FirstRun.pickPocket(app, true)
        assertEquals(listOf("setup-in"), said { SetupHome.save(app, SetupHome(base, HaDiscovery.SOURCE_MDNS, auth = auth(base))) })
        FirstRun.done(app)
        assertEquals(listOf("setup-in for $other"), said { SetupHome.save(app, SetupHome(other, HaDiscovery.SOURCE_MDNS, auth = auth(other))) })
    }

    // ---- one more home, once the app is Pocket

    private fun pocket() {
        SetupHome.save(app, SetupHome(base, HaDiscovery.SOURCE_MDNS, auth = auth(base)))
        assertTrue(HomesMove.toPocket(prefs))
    }

    @Test fun anotherHomeLeavesTheOpenOneAsItIs() {
        pocket()
        val homes = prefs.homes!!
        val first = homes.current!!.id
        val space = homes.newSpace()
        val added = SetupHome.add(app, SetupHome(other, HaDiscovery.SOURCE_MANUAL, auth = auth(other)), space)!!
        homes.endSpace()
        assertEquals("not opened yet", first, prefs.homeId)
        assertEquals("nobody is signed out", auth(base), prefs.auth)
        assertEquals(space, homes.get(added.id!!)!!.space)

        assertTrue(SetupHome.open(app, added.with(name = "Cabin", dashboard = "upstairs")))
        assertEquals(added.id, prefs.homeId)
        assertEquals("$other/upstairs", prefs.url)
        assertEquals("Cabin", homes.current!!.title)
        assertEquals(auth(base), homes.signIn(first))
        assertTrue(ended.isEmpty())
    }

    @Test fun aHomeNobodySignedInToGoesAsAnotherOneOpens() {
        SetupHome.save(app, SetupHome(base, HaDiscovery.SOURCE_MANUAL))
        assertTrue(HomesMove.toPocket(prefs))
        val added = SetupHome.add(app, SetupHome(other, HaDiscovery.SOURCE_MANUAL, auth = auth(other)), prefs.homes!!.newSpace())!!
        prefs.homes!!.endSpace()
        assertTrue(SetupHome.open(app, added))
        assertEquals(listOf(added.id), prefs.homes!!.all.map { it.id })
    }

    @Test fun onlyAHomeThatWasNeverOpenedIsUnfinished() {
        pocket()
        assertNull("the first run's is open", SetupHome.unfinished(app))
        val added = SetupHome.add(app, SetupHome(other, HaDiscovery.SOURCE_MANUAL, "Cabin", auth(other)), null)!!
        val left = SetupHome.unfinished(app)!!
        assertEquals(listOf(added.id, other, "Cabin", HaDiscovery.SOURCE_MANUAL, auth(other)), listOf(left.id, left.url, left.name, left.source, left.auth))
        assertTrue(HaAuth.openHome(added.id!!))
        assertNull(SetupHome.unfinished(app))
        assertTrue("nothing to drop, and nothing went wrong", SetupHome.drop(app, added))
        assertEquals(2, prefs.homes!!.all.size)
        assertEquals(auth(other), prefs.auth)
    }

    /** The one line that keeps an old setup from taking a home that's in use. */
    @Test fun aHomeThatWasOpenedIsntDropped() {
        pocket()
        val added = SetupHome.add(app, SetupHome(other, HaDiscovery.SOURCE_MANUAL, auth = auth(other)), null)!!
        assertTrue(HaAuth.openHome(added.id!!))
        assertTrue(SetupHome.drop(app, added))
        assertEquals(auth(other), prefs.homes!!.signIn(added.id!!))
    }

    @Test fun whetherSomeoneTypedHttpOutlastsAnAppThatWasEnded() {
        pocket()
        for (plain in listOf(true, false)) {
            val added = SetupHome.add(app, SetupHome(other, HaDiscovery.SOURCE_MANUAL, auth = auth(other), plain = plain), null)!!
            assertEquals(plain, added.with(name = "Cabin").plain)
            assertEquals(plain, prefs.homes!!.get(added.id!!)!!.address!!.plain)
            assertEquals(plain, SetupHome.unfinished(app)!!.plain)
            assertTrue(SetupHome.drop(app, added))
        }
    }

    /** Signed in at home, and finished in a café. */
    @Test fun theNetworkOfASignInIsTheOneItWasMadeOn() {
        val at = "http://homeassistant.local:8123"
        pocket()
        fun added(now: HomeNetwork): Home { HomeNetwork.read = { now }; return prefs.homes!!.get(SetupHome.add(app, SetupHome(at, HaDiscovery.SOURCE_MANUAL, auth = auth(at), on = home), null)!!.id!!)!! }
        assertEquals(listOf("home"), added(home).networks)
        assertEquals("the café isn't the home", listOf("home"), added(cafe).networks)
        assertEquals(home.which, added(cafe).sure)
        for (left in listOf(SetupHome.unfinished(app)!!, SetupHome(at, HaDiscovery.SOURCE_MANUAL, auth = auth(at), on = home))) {
            HomeNetwork.read = { home }
            assertTrue(SetupHome.mayAsk(app, left))
            HomeNetwork.read = { cafe }
            assertFalse("whoever has that address there gets nothing", SetupHome.mayAsk(app, left))
            HomeNetwork.read = { home.copy(which = 3) }
            assertTrue("home again", SetupHome.mayAsk(app, left))
        }
        assertFalse("with no network to go by", SetupHome.mayAsk(app, SetupHome(at, HaDiscovery.SOURCE_MANUAL, auth = auth(at))))
        HomeNetwork.read = { cafe }
        assertTrue("over https from anywhere", SetupHome.mayAsk(app, SetupHome("https://harbour.example", HaDiscovery.SOURCE_MANUAL, auth = auth(at))))
        assertTrue("and where someone typed http://", SetupHome.mayAsk(app, SetupHome("http://harbour.example:8123", HaDiscovery.SOURCE_MANUAL, auth = auth(at), plain = true)))
    }

    /** [app], whose disk takes the next [writes] writes to the homes' file and is full then. */
    private class FullAfter(base: Context, var writes: Int) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val real = super.getSharedPreferences(name, mode)
            return if (name != "homes") real else object : SharedPreferences by real {
                override fun edit(): SharedPreferences.Editor = real.edit().let { e -> object : SharedPreferences.Editor by e { override fun commit() = writes-- > 0 && e.commit() } }
            }
        }
    }

    /** The disk is full, or the app ended, right after the home was written: with a sign-in and no network it would take the next Wi-Fi for its own. */
    @Test fun anotherHomeAndItsNetworkAreWrittenAtOnce() {
        pocket()
        HomeNetwork.read = { home }
        val haAuths = HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }
        haAuths.set(HaAuth, KioskPrefs(FullAfter(app, writes = 0))) // whatever it writes afterwards is too late
        val added = try { SetupHome.add(FullAfter(app, writes = 1), SetupHome(other, HaDiscovery.SOURCE_MANUAL, auth = auth(other), on = home), null)!! } finally { haAuths.set(HaAuth, KioskPrefs(app)) }
        val left = KioskPrefs(app).homes!!.get(added.id!!)!!
        assertEquals(listOf("home"), left.networks)
        assertEquals(home.which, left.sure)
        assertFalse(HomeReach.mayCarry(left, other, cafe))
    }

    /** The same for the first one, at the moment the app becomes Pocket. */
    @Test fun theFirstHomeAndItsNetworkAreWrittenAtOnce() {
        HomeNetwork.read = { home }
        SetupHome.save(app, SetupHome(base, HaDiscovery.SOURCE_MDNS, auth = auth(base), on = home))
        assertTrue(HomesMove.toPocket(prefs))
        val left = KioskPrefs(app).homes!!.current!!
        assertEquals(auth(base), KioskPrefs(app).auth)
        assertEquals(listOf("home"), left.networks)
        assertFalse(HomeReach.mayCarry(left, base, cafe))
    }

    /** Someone out in a café signs in to their home's address for outside: that says nothing of the café. */
    @Test fun aHomeSignedInToFromOutsideLearnsNoNetwork() {
        val away = "https://harbour.example"
        SetupHome.save(app, SetupHome(away, HaDiscovery.SOURCE_MANUAL, auth = auth(away), on = cafe))
        assertTrue(HomesMove.toPocket(prefs))
        assertEquals(emptyList<String>(), prefs.homes!!.current!!.networks)
        val added = SetupHome.add(app, SetupHome("https://cabin.example", HaDiscovery.SOURCE_MANUAL, auth = auth("https://cabin.example"), on = cafe), null)!!
        assertEquals(emptyList<String>(), prefs.homes!!.get(added.id!!)!!.networks)
    }

    @Test fun aHomeThatIsGoneIsntOpened() {
        pocket()
        val added = SetupHome.add(app, SetupHome(other, HaDiscovery.SOURCE_MANUAL, auth = auth(other)), null)!!
        assertTrue(HaAuth.removeHome(added.id!!))
        assertFalse(SetupHome.open(app, added))
        assertEquals(base, prefs.haBase)
    }
}
