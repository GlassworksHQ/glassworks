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
import java.net.InetAddress
import java.util.Collections
import java.util.Optional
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
    private lateinit var d: HaDiscovery

    private val http = object : HttpPoster {
        override fun postForm(url: String, body: String) = -1 to ""
        override fun get(url: String, maxBytes: Int): Pair<Int, String> {
            val base = url.removeSuffix("/manifest.json")
            asked += base
            return if (base in up) 200 to """{"name":"Home Assistant"}""" else -1 to ""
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
            override fun get(url: String, maxBytes: Int): Pair<Int, String> {
                if (first) { first = false; return -1 to "" }
                up += HOME
                return http.get(url, maxBytes)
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
        assertEquals(HaService("id-home", "Brightside", listOf(HOME), "https://ha.example.com"), s)
        assertTrue("recognized by its outside address too", s.isAt("https://ha.example.com/lovelace"))
        assertNull(HaUrls.service(mapOf("uuid" to ByteArray(0)), null, 0).id)
        assertFalse("the log line has no name or id", "Brightside" in s.toString() || "id-home" in s.toString())
    }

    // ---- the row

    private fun row(pin: PinLock? = null, homeProblem: (String?) -> String? = { null }): SettingsItem.Action? = CoreSettings(
        prefs, "0.4.3", status = { "" }, deviceSettings = null, licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {},
        hardware = ScreenHardware(ScreenHardware.Presence.Sensor(ranged = true), light = true, touch = true),
        pin = pin, homeProblem = homeProblem, discovery = { d },
    ).sections().getValue(SettingsPlace.DASHBOARD).items.filterIsInstance<SettingsItem.Action>().singleOrNull { it.copyKey == CoreSettings.OTHER_HOME }

    private fun run(a: SettingsItem.Action): String? {
        val answer = LinkedBlockingQueue<Optional<String>>()
        a.run { answer += Optional.ofNullable(it) }
        return answer.poll(10, TimeUnit.SECONDS)!!.orElse(null)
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
        assertEquals("the dashboard follows", TEST, used.poll(10, TimeUnit.SECONDS))
        assertNull(row())
        d.onService(home)
        assertEquals("chosen: it stays, though the sign-in is still the old one's", TEST, prefs.haUrl)
        assertEquals("and there is a way back", HOME, d.other?.url)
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
