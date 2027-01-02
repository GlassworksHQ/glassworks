/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.discovery

import android.app.Application
import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.StoredAuth
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.pane.copyKey
import dev.glassworks.screen.ScreenHardware
import dev.glassworks.settings.CoreSettings
import dev.glassworks.settings.PinLock
import dev.glassworks.testing.FakeAndroidKeyStore
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.Collections
import java.util.Optional
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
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
import org.robolectric.shadows.ShadowLog

/**
 * Two Home Assistants on one network: a panel that is signed in stays with its own, follows it to a new address once the
 * old one is silent, and only offers another one, on the Home Assistant & dashboard page. Illustrative addresses.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OwnHomeAssistantTest {
    private val app = RuntimeEnvironment.getApplication()
    private lateinit var prefs: KioskPrefs
    /** The addresses that answer as Home Assistant now, and every one that was asked. */
    private val up = Collections.synchronizedSet(hashSetOf(HOME, TEST))
    private val asked = Collections.synchronizedList(ArrayList<String>())
    private val used = LinkedBlockingQueue<String>()
    /** What isn't Home Assistant and answers all the same, and what goes wrong at an address. */
    private val others = HashMap<String, Pair<Int, String>>()
    private val why = HashMap<String, IOException>()
    private lateinit var d: HaDiscovery

    private val http = object : HttpPoster {
        override fun postForm(url: String, body: String) = -1 to ""
        override fun get(url: String, maxBytes: Int): Pair<Int, String> {
            val base = url.removeSuffix("/manifest.json")
            asked += base
            return if (base in up) 200 to """{"name":"Home Assistant"}""" else others[base] ?: (-1 to "")
        }
        override fun getOrThrow(url: String, maxBytes: Int): Pair<Int, String> {
            why[url.removeSuffix("/manifest.json")]?.let { asked += url.removeSuffix("/manifest.json"); throw it }
            return super.getOrThrow(url, maxBytes)
        }
    }

    private val home = HaService("id-home", "Brightside", listOf(HOME))
    private val moved = home.copy(urls = listOf(MOVED))
    private val test = HaService("id-test", "Test bench", listOf(TEST))

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
        app.getSharedPreferences("kiosk", Context.MODE_PRIVATE).edit().clear().commit()
        prefs = KioskPrefs(app)
        prefs.auth = null
        d = HaDiscovery(app, http, againMs = 0) { url, _ -> used += url }
    }

    @After fun tearDown() {
        d.stop()
        runCatching { prefs.auth = null }
        FakeAndroidKeyStore.uninstall()
    }

    private fun signIn(at: String) { prefs.auth = StoredAuth(at, "http://192.0.2.41:8099/", "made-up-refresh-token") }

    /** Set up with [home], signed in there, and its id known. */
    private fun settled() {
        d.onService(home)
        signIn(HOME)
        used.clear()
        asked.clear()
    }

    @Test fun beforeSigningInTheOneFoundIsUsed() {
        d.onService(home)
        assertEquals(HOME, prefs.haUrl)
        assertEquals("id-home", prefs.haUrlId)
        assertEquals(HOME, used.poll())
        assertNull(d.other)
    }

    /** Whoever sets the panel up picks: the last one to answer used to win. */
    @Test fun beforeSigningInTheFirstStaysAndBothAreThereToPick() {
        var told = 0
        d.onHomes = { told++ }
        d.onService(home)
        d.onService(test)
        assertEquals(HOME, prefs.haUrl)
        assertEquals(listOf(HaDiscovery.Found("Brightside", HOME), HaDiscovery.Found("Test bench", TEST)), d.homes)
        assertEquals("only the first one moved the dashboard", listOf(HOME), used.toList())
        assertEquals(2, told)
        d.onService(home)
        assertEquals("the same one again is no news", 2, told)
        val saved = LinkedBlockingQueue<Boolean>()
        d.use(d.homes[1]) { saved += it }
        assertEquals(true, saved.poll(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(TEST, prefs.haUrl)
        assertEquals("id-test", prefs.haUrlId)
        assertTrue("nobody asks whose it is again", prefs.haUrlChosen)
        assertEquals(TEST, used.last())
        d.onService(home)
        assertEquals("and it stays picked", TEST, prefs.haUrl)
    }

    private fun pick(home: HaDiscovery.Found): Boolean? {
        val saved = LinkedBlockingQueue<Boolean>()
        d.use(home) { saved += it }
        return saved.poll(5, TimeUnit.SECONDS)
    }

    /** "That's my home" to the one the panel has already is a choice too. */
    @Test fun theOneThePanelHasIsPickedForGoodAsWell() {
        d.onService(home)
        d.onService(test)
        used.clear()
        assertEquals(true, pick(d.homes[0]))
        assertTrue(prefs.haUrlChosen)
        assertEquals("id-home", prefs.haUrlId)
        assertTrue("nothing moved", used.isEmpty())
        up -= HOME
        d.onService(test)
        assertEquals("another one doesn't take its place while it's silent", HOME, prefs.haUrl)
        assertEquals("but it's there to pick", 2, d.homes.size)
    }

    /** Anybody can announce the same id, so it moves only once its own address is silent. Then it's still the one that was picked. */
    @Test fun oneThatWasPickedMovesOnlyOnceItsAddressIsSilent() {
        up += MOVED
        d.onService(home)
        pick(d.homes[0])
        d.onService(moved)
        assertEquals(HOME, prefs.haUrl)
        assertEquals(listOf(HOME), d.homes.map { it.url })
        up -= HOME
        d.onService(moved)
        assertEquals(MOVED, prefs.haUrl)
        assertEquals(listOf(MOVED), d.homes.map { it.url })
        assertTrue(prefs.haUrlChosen)
    }

    /** On another network, or when somebody asks to look anew, nobody has picked yet. */
    @Test fun lookingAnewLetsGoOfTheChoice() {
        d.onService(home)
        pick(d.homes[0])
        assertTrue(prefs.haUrlChosen)
        d.lookAgain()
        val q = LinkedBlockingQueue<Boolean>()
        d.check(emptyList()) { _, _ -> q += true }
        q.poll(5, TimeUnit.SECONDS)
        assertFalse(prefs.haUrlChosen)
        assertEquals(HOME, prefs.haUrl)
    }

    @Test fun aPickAfterItStoppedSaysSo() {
        d.onService(home)
        d.stop()
        assertEquals(false, pick(HaDiscovery.Found("Brightside", HOME)))
    }

    @Test fun beforeSigningInASecondOneIsTakenOnceTheFirstIsSilent() {
        d.onService(home)
        up -= HOME
        d.onService(test)
        assertEquals(TEST, prefs.haUrl)
    }

    @Test fun oneThatMovedIsStillOneHome() {
        up += MOVED
        d.onService(home)
        d.onService(moved)
        assertEquals(listOf(MOVED), d.homes.map { it.url })
        assertEquals("before a sign-in it's followed at once", MOVED, prefs.haUrl)
    }

    /** One that says no id is told by its address. */
    @Test fun twoWithoutAnIdAreTwo() {
        d.onService(home.copy(id = null))
        d.onService(test.copy(id = null))
        assertEquals(HOME, prefs.haUrl)
        assertEquals(2, d.homes.size)
    }

    @Test @Config(sdk = [28]) fun aTlsVersionAlertIsMoreSpecificThanAnHttpErrorOnAnotherPort() {
        val name = "homeassistant.local"
        others["http://$name:8123"] = 503 to ""
        why["https://$name:8123"] = SSLHandshakeException("Received fatal alert: protocol_version")
        others["http://$name"] = 404 to ""
        assertEquals(Triple(HaDiscovery.Typed.NOT_THERE, null, NoHome.TLS_VERSION), type(name))
        assertEquals("", prefs.haUrl)
    }

    @Test fun aSignedInPanelListsNobody() {
        settled()
        val before = d.homes
        d.onService(test)
        assertEquals(before, d.homes)
    }

    private fun type(raw: String): Triple<HaDiscovery.Typed, String?, NoHome?> {
        val q = LinkedBlockingQueue<Triple<HaDiscovery.Typed, String?, NoHome?>>()
        d.type(raw) { how, url, why -> q += Triple(how, url, why) }
        return q.poll(5, java.util.concurrent.TimeUnit.SECONDS)!!
    }

    @Test fun aPastedDashboardIsNeverProbedOrSavedAsAHome() {
        assertEquals(HaDiscovery.Typed.FOUND, type(TEST).first)
        asked.clear()
        assertEquals(Triple(HaDiscovery.Typed.NOT_ONE, null, null), type("$HOME/lovelace/0"))
        d.setManual("$HOME/ha") { ok, url -> assertFalse(ok); assertNull(url) }
        assertTrue(asked.isEmpty())
        assertEquals(TEST, prefs.haUrl)
    }

    @Test fun aTemporaryFailureKeepsTheHostOutOfTheLogAndWaitsForTheUser() {
        val url = "https://homeassistant.local:8123"
        others[url] = 503 to "Unavailable at $url"
        val reason = type(url).third!!
        assertEquals(listOf(url), asked.toList())
        assertEquals("", prefs.haUrl)
        val lines = ShadowLog.getLogsForTag("Glassworks.Discovery").map { it.msg }
        assertFalse(lines.toString(), lines.any { "homeassistant.local" in it })
        assertTrue(lines.toString(), lines.any { "503" in it && reason.name in it })
        assertEquals(NoHome.UNAVAILABLE, reason)
    }

    @Test fun aTypedAddressSaysWhatWasWrongWithIt() {
        assertEquals(Triple(HaDiscovery.Typed.NOT_ONE, null, null), type("http://"))
        assertEquals(Triple(HaDiscovery.Typed.NOT_THERE, null, NoHome.SILENT), type("192.0.2.99"))
        assertEquals("", prefs.haUrl)
        assertEquals(Triple(HaDiscovery.Typed.FOUND, TEST, null), type(TEST))
        assertEquals(TEST, prefs.haUrl)
        assertEquals(HaDiscovery.SOURCE_MANUAL, prefs.haUrlSource)
    }

    /** An address without a scheme is tried in several ways. Whichever says most is what the person hears, in any order. */
    @Test fun ofSeveralAddressesTheOneThatSaysMostWins() {
        val refused = ConnectException("Connection refused")
        val late = SocketTimeoutException("connect timed out")
        val certificate = SSLHandshakeException("no").apply { initCause(CertificateException("no trust anchor")) }
        val name = "homeassistant.local"
        val (plain, secure, web) = Triple("http://$name:8123", "https://$name:8123", "http://$name")
        fun says(vararg those: Pair<String, IOException>): NoHome? {
            why.clear(); asked.clear()
            why += those
            return type(name).also { assertEquals(HaDiscovery.Typed.NOT_THERE, it.first); assertEquals("all of them are asked", listOf(plain, secure, web), asked.toList()) }.third
        }
        assertEquals(NoHome.UNTRUSTED, says(plain to refused, secure to certificate, web to refused))
        assertEquals(NoHome.REFUSED, says(plain to refused, secure to late, web to late))
        assertEquals(NoHome.REFUSED, says(plain to late, secure to late, web to refused))
        assertEquals(NoHome.NAME, says(plain to UnknownHostException(name), secure to UnknownHostException(name), web to UnknownHostException(name)))
        others[web] = 200 to "<html>a router</html>"
        assertEquals("something is there", NoHome.OTHER, says(plain to refused, secure to refused))
        assertEquals("but a certificate says more", NoHome.UNTRUSTED, says(plain to refused, secure to certificate))
        others[web] = 502 to ""
        assertEquals(NoHome.UNAVAILABLE, says(plain to late, secure to late))
        others[plain] = 200 to "<html>a router</html>"
        assertEquals(NoHome.UNAVAILABLE, says(secure to late))
        assertEquals(NoHome.UNTRUSTED, says(secure to certificate))
        assertEquals("nothing was kept", "", prefs.haUrl)
        up += web
        assertEquals("one that answers is the one, whatever the others did", Triple(HaDiscovery.Typed.FOUND, web, null), type(name))
    }

    @Test fun signedInAnotherOneIsOnlyOffered() {
        settled()
        d.onService(test)
        assertEquals("the address stays", HOME, prefs.haUrl)
        assertTrue("and the dashboard", used.isEmpty())
        assertEquals(TEST, d.other?.url)
        up -= HOME
        d.onService(test)
        assertEquals("also while its own is silent", HOME, prefs.haUrl)
    }

    @Test fun itFollowsItsOwnOnlyOnceTheOldAddressIsSilent() {
        settled()
        up += MOVED
        d.onService(moved)
        assertEquals("a copied id moves nothing while the panel's own answers", HOME, prefs.haUrl)
        up -= HOME
        d.onService(moved)
        assertEquals(MOVED, prefs.haUrl)
        assertEquals(MOVED, used.poll())
        assertFalse(prefs.haUrlChosen)
        assertEquals("the sign-in isn't taken along", HOME, prefs.auth?.haBase)
        d.onService(home.copy(urls = listOf(HOME)))
        assertEquals("nothing to go back to", MOVED, prefs.haUrl)
    }

    @Test fun oneMissedAnswerMovesNothing() {
        settled()
        up += MOVED
        up -= HOME
        val flaky = object : HttpPoster by http {
            private var first = true
            override fun getOrThrow(url: String, maxBytes: Int): Pair<Int, String> {
                if (first) { first = false; throw IOException() }
                up += HOME
                return http.getOrThrow(url, maxBytes)
            }
        }
        val d2 = HaDiscovery(app, flaky, againMs = 0) { url, _ -> used += url }
        d2.onService(moved)
        d2.stop()
        assertEquals(HOME, prefs.haUrl)
    }

    /** From a version that kept no id: the first announcement that has the sign-in's address tells it. */
    @Test fun aPanelSetUpEarlierLearnsWhichOneIsIts() {
        prefs.setHaUrl(HOME, HaDiscovery.SOURCE_MDNS)
        signIn(HOME)
        d.onService(test)
        assertEquals(HOME, prefs.haUrl)
        assertNull("not from another one", prefs.haUrlId)
        d.onService(home)
        assertEquals("id-home", prefs.haUrlId)
        assertTrue("nothing to load again", used.isEmpty())
    }

    /** An earlier version moved the panel to the other one; its sign-in still says where it belongs. */
    @Test fun aPanelThatWasTakenOverGoesBackToWhereItIsSignedIn() {
        prefs.setHaUrl(TEST, HaDiscovery.SOURCE_MDNS)
        signIn(HOME)
        d.onService(test)
        assertEquals("the one it is on isn't another one", null, d.other)
        d.onService(home)
        assertEquals(HOME, prefs.haUrl)
        assertEquals("id-home", prefs.haUrlId)
        d.onService(test)
        assertEquals(HOME, prefs.haUrl)
    }

    /** Anything on the network can announce the panel's own address beside its own. */
    @Test fun aStrangerThatGivesThePanelsAddressTakesNothing() {
        val stranger = HaService("id-stranger", "", listOf(TEST, HOME))
        // Taken over earlier, with no id: back to the sign-in's own address, not to the stranger's.
        prefs.setHaUrl(MOVED, HaDiscovery.SOURCE_MDNS)
        signIn(HOME)
        d.onService(stranger)
        assertEquals(HOME, prefs.haUrl)
        // Its own silent: a stranger that says it is there moves nothing, with or without an id known.
        for (id in listOf(null, "id-home")) {
            prefs.setHaUrl(HOME, HaDiscovery.SOURCE_MDNS, id)
            up -= HOME
            d.onService(stranger)
            assertEquals(HOME, prefs.haUrl)
            assertEquals("and its id isn't learned", id, prefs.haUrlId)
            assertEquals("a person may still choose it", TEST, d.other?.url)
        }
        // The real one says what is there now, whatever was learned.
        up += HOME
        d.onService(stranger)
        d.onService(home)
        assertEquals("id-home", prefs.haUrlId)
    }

    @Test fun aHomeAssistantSetUpAgainAtTheSameAddressIsKnownByItsNewId() {
        settled()
        d.onService(home.copy(id = "id-new"))
        assertEquals("id-new", prefs.haUrlId)
        assertTrue(used.isEmpty())
        assertNull(d.other)
    }

    @Test fun anEspHomeHelloAtTheSameAddressKeepsTheId() {
        prefs.setHaUrl(HOME, HaDiscovery.SOURCE_ESPHOME, "id-home")
        signIn(HOME)
        prefs.apiEncryption = true
        d.onApiHello("Home Assistant 2026.12.1", InetAddress.getByName("192.0.2.10"))
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (HOME !in asked && System.nanoTime() < end) Thread.sleep(10)
        Thread.sleep(200) // the rest of that task
        assertEquals("id-home", prefs.haUrlId)
    }

    @Test fun withoutAnIdItIsNeitherFollowedNorOffered() {
        settled()
        up -= HOME
        d.onService(HaService(null, "", listOf(TEST)))
        assertEquals(HOME, prefs.haUrl)
        assertNull(d.other)
    }

    @Test fun aTypedAddressIsLeftAlone() {
        prefs.setHaUrl(HOME, HaDiscovery.SOURCE_MANUAL)
        signIn(HOME)
        d.onService(test)
        assertEquals(HOME, prefs.haUrl)
        assertNull(d.other)
    }

    /** ESPHome's client: the one with the panel's key, and only while the panel's own address is silent. */
    @Test fun anEspHomeClientMovesASignedInPanelOnlyWithItsKeyAndWhenItsOwnIsSilent() {
        fun hello(): String {
            val again = HaDiscovery(app, http, againMs = 0) { url, _ -> used += url }
            again.onApiHello("Home Assistant 2026.12.1", InetAddress.getByName("192.0.2.66"))
            again.stop()
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (System.nanoTime() < end && prefs.haUrl == HOME) Thread.sleep(20)
            return prefs.haUrl
        }
        prefs.setHaUrl(HOME, HaDiscovery.SOURCE_ESPHOME)
        signIn(HOME)
        prefs.apiEncryption = true
        assertEquals("its own answers", HOME, hello())
        up -= HOME
        prefs.apiEncryption = false
        assertEquals("anyone can say hello without a key", HOME, hello())
        prefs.apiEncryption = true
        assertEquals(TEST, hello())
    }

    @Test fun theServiceReadsWhatHomeAssistantAnnounces() {
        val s = HaUrls.service(mapOf("uuid" to "id-home".toByteArray(), "location_name" to "Bright\nside".toByteArray(),
            "internal_url" to HOME.toByteArray(), "external_url" to "https://ha.example.com".toByteArray()), InetAddress.getByName("192.0.2.10"), 8123)
        assertEquals(HaService("id-home", "Brightside", listOf(HOME)), s)
        assertTrue(s.isAt("$HOME/lovelace"))
        assertFalse("anybody can write an outside address into theirs", s.isAt("https://ha.example.com"))
        assertNull(HaUrls.service(mapOf("uuid" to ByteArray(0)), null, 0).id)
        assertFalse("the log line has no name or id", "Brightside" in s.toString() || "id-home" in s.toString())
    }

    // ---- the row

    private fun row(pin: PinLock? = null, homeProblem: (String?) -> String? = { null }): SettingsItem.Action? =
        page(pin, homeProblem).items.filterIsInstance<SettingsItem.Action>().singleOrNull { it.copyKey == CoreSettings.OTHER_HOME }

    private fun page(pin: PinLock? = null, homeProblem: (String?) -> String? = { null }) = CoreSettings(
        prefs, "0.4.3", status = { "" }, deviceSettings = null, licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {},
        hardware = ScreenHardware(ScreenHardware.Presence.Sensor(ranged = true), light = true, touch = true),
        pin = pin, homeProblem = homeProblem, discovery = { d },
    ).sections().getValue(SettingsPlace.DASHBOARD)

    private fun run(a: SettingsItem.Action): String? {
        val answer = LinkedBlockingQueue<Optional<String>>()
        a.run { answer += Optional.ofNullable(it) }
        return answer.poll(10, TimeUnit.SECONDS)!!.orElse(null)
    }

    /** Another home may come onto the network long after the app's own look at the start. */
    @Test fun openingTheSettingsPageLooksAgain() {
        val looks = HaDiscovery::class.java.getDeclaredField("browse").apply { isAccessible = true }
        fun looking(): Boolean {
            val q = LinkedBlockingQueue<Boolean>()
            d.check(emptyList()) { _, _ -> q += true } // after what's queued
            q.poll(5, TimeUnit.SECONDS)
            return looks.get(d) != null
        }
        settled()
        val page = page()
        assertFalse("not by being made, which Manage and Home Assistant's entities do all the time", looking())
        page.opened()
        assertTrue(looking())
    }

    /** A dashboard picked in setup is the found address with a path: that isn't somebody's typed address. */
    @Test fun aPickedDashboardStillOffersTheOtherOneAndGoesWithTheOld() {
        settled()
        prefs.pickDashboard("$HOME/wall-board")
        prefs.pickDashboard("$HOME/kitchen")
        d.onService(test)
        assertNull(run(row()!!))
        assertEquals(TEST, prefs.haBase)
        assertTrue("its dashboard isn't there", prefs.isAutoUrl)
        assertEquals(TEST, used.poll(5, TimeUnit.SECONDS))
    }

    /** Somebody typed the address, and picked another dashboard of it later: it's still the one they typed. */
    @Test fun aDashboardPickedAtATypedAddressOffersNothing() {
        settled()
        d.onService(test)
        prefs.urlSetting = "$HOME/wall-board"
        prefs.pickDashboard("$HOME/kitchen")
        assertNull(row())
    }

    @Test fun theOneThePanelUsesIsNotOffered() {
        settled()
        d.onService(test)
        prefs.urlSetting = "$TEST/wall-board"
        assertNull(row())
    }

    @Test fun anAddressTypedForAnotherOneOffersNothing() {
        settled()
        prefs.urlSetting = "http://192.0.2.99:8123/wall-board"
        d.onService(test)
        assertNull(row())
    }

    @Test fun theRowAsksAndThenSwitches() {
        settled()
        assertNull("nothing to offer", row())
        d.onService(test)
        val a = row()!!
        assertEquals("Test bench · 192.0.2.66", a.detail())
        assertEquals("Switch to 192.0.2.66?", a.confirm!!.title)
        assertTrue(a.confirm!!.detail, "leaves the Home Assistant at 192.0.2.10" in a.confirm!!.detail)
        assertNull(run(a))
        assertEquals(TEST, prefs.haUrl)
        assertEquals("id-test", prefs.haUrlId)
        assertTrue("so the sign-in screen doesn't say it moved", prefs.haUrlChosen)
        assertEquals("the dashboard follows", TEST, used.poll(10, TimeUnit.SECONDS))
        assertNull(row())
        d.onService(home)
        assertEquals("chosen: it stays, though the sign-in is still the old one's", TEST, prefs.haUrl)
        assertEquals("and there is a way back", HOME, d.other?.url)
    }

    @Test fun aPortThatTellsThemApartIsShown() {
        settled()
        val bench = "http://192.0.2.10:8124"
        up += bench
        d.onService(HaService("id-test", "Test bench", listOf(bench)))
        val a = row()!!
        assertEquals("Test bench · 192.0.2.10:8124", a.detail())
        assertEquals("Switch to 192.0.2.10:8124?", a.confirm!!.title)
        assertTrue(a.confirm!!.detail, "at 192.0.2.10:8123" in a.confirm!!.detail)
    }

    /** A found address stands in for the host of a typed `.local` name, not for its port. */
    @Test @Config(sdk = [29]) fun aTypedLocalNameOffersOnlyWhatItWouldReach() {
        settled()
        prefs.urlSetting = "http://homeassistant.local:8123/lovelace/0"
        d.onService(test)
        assertNotNull(row())
        assertNull(run(row()!!))
        assertEquals(TEST, prefs.haBase)
        d.onService(HaService("id-home", "Brightside", listOf("http://192.0.2.10:8124")).also { up += "http://192.0.2.10:8124" })
        assertNull("it would go to port 8123 there", row())
    }

    @Test fun oneThatIsGoneChangesNothing() {
        settled()
        d.onService(test)
        val a = row()!!
        up -= TEST
        assertTrue(run(a)!!.contains("doesn't answer any more"))
        assertEquals(HOME, prefs.haUrl)
        assertNull("no longer offered", row())
    }

    @Test fun aTypedDashboardAddressHasNoRow() {
        settled()
        d.onService(test)
        prefs.urlSetting = "http://192.0.2.10:8123/lovelace/0"
        assertNull(row())
    }

    @Test fun withAPinItHasToBeOneItsAdministratorsCanSignInThrough() {
        settled()
        val pin = PinLock(app.getSharedPreferences("kiosk", Context.MODE_PRIVATE), home = { prefs.haBase })
        assertNull(pin.set("2580"))
        d.onService(test)
        assertEquals("away", run(row(pin) { "away" }!!))
        assertEquals(HOME, prefs.haUrl)
        assertNotNull("still offered", row(pin))
        assertNull(run(row(pin)!!))
        assertEquals(TEST, prefs.haUrl)
        assertTrue("changed past the PIN", pin.trustsHome())
    }

    private companion object {
        const val HOME = "http://192.0.2.10:8123"
        const val MOVED = "http://192.0.2.30:8123"
        const val TEST = "http://192.0.2.66:8123"
    }
}
