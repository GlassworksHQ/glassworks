/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.discovery

import android.app.Application
import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.StoredAuth
import dev.glassworks.manage.ManageApi
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.pane.copyKey
import dev.glassworks.screen.ScreenHardware
import dev.glassworks.settings.CoreSettings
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

/** Who has the panel where that is hard to tell: addresses two homes give, a reset, and an answer nobody gave. Illustrative addresses. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WhoseThePanelIsTest {
    private val app = RuntimeEnvironment.getApplication()
    private lateinit var prefs: KioskPrefs
    private val up = Collections.synchronizedSet(hashSetOf(HOME, OTHER, NAME))
    private lateinit var d: HaDiscovery
    private val key = ByteArray(32) { (it + 3).toByte() }

    private val http = object : HttpPoster {
        override fun postForm(url: String, body: String) = -1 to ""
        override fun get(url: String, maxBytes: Int): Pair<Int, String> =
            if (url.removeSuffix("/manifest.json") in up) 200 to """{"name":"Home Assistant"}""" else -1 to ""
    }

    private val home = HaService("id-home", "Brightside", listOf(HOME))
    private val other = HaService("id-other", "Lakeview", listOf(OTHER))

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
        app.getSharedPreferences("kiosk", Context.MODE_PRIVATE).edit().clear().commit()
        prefs = KioskPrefs(app)
        prefs.auth = null
        d = discovery()
    }

    @After fun tearDown() {
        d.stop()
        runCatching { prefs.auth = null }
        FakeAndroidKeyStore.uninstall()
    }

    private fun discovery() = HaDiscovery(app, http, againMs = 0) { _, _ -> }

    private fun added(typed: Boolean = false, id: String? = "id-home", at: String = HOME) {
        if (typed) prefs.urlSetting = "$at/wall/0" else prefs.setHaUrl(at, HaDiscovery.SOURCE_MDNS, id)
        prefs.auth = StoredAuth(at, "http://192.0.2.41:8099/", "made-up-refresh-token")
        assertTrue(prefs.noiseKeyStore.save(key))
        prefs.apiEncryption = true
        prefs.haSeen = true
    }

    /** Typed address, nothing ever found by mDNS; the app restarts for the new address; the earlier one reconnects. */
    @Test fun theEarlierOneComingBackWithItsKeyDoesntAnswerTheQuestion() {
        added(typed = true)
        assertNull(save("$OTHER/wall/0"))
        assertNotNull(prefs.leftHome)
        d.stop()
        d = discovery()
        d.onApiHello("Home Assistant 2026.12.1", InetAddress.getByName("192.0.2.10"))
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (prefs.haUrl != HOME && System.nanoTime() < end) Thread.sleep(10)
        assertEquals("heard", HOME, prefs.haUrl)
        assertEquals("the panel is still at the typed one", OTHER, prefs.haBase)
        assertNotNull("nobody answered: the question stays", prefs.leftHome)
    }

    /** The question named who loses the panel; the address in it is silent by then, and the same one's next address is used. */
    @Test fun theSameOneAtItsOtherAddressEndsWhatTheQuestionSaid() {
        added()
        d.onService(home)
        d.onService(other.copy(urls = listOf(NAME, OTHER)))
        val a = row(CoreSettings.OTHER_HOME)!!
        assertTrue(a.confirm!!.detail, a.confirm!!.detail.endsWith("Brightside won't be able to use this panel anymore."))
        up -= NAME
        assertNull(run(a))
        assertEquals(OTHER, prefs.haUrl)
        assertFalse("the question said Brightside can't use the panel", prefs.hasPlace)
    }

    /** Both give the same internal address, as two fresh installations do: it says nothing about which one is there. */
    @Test fun anAddressThatTwoGiveIsNobodys() {
        for ((a, b) in listOf("id-home" to "id-other", "id-other" to "id-home")) {
            tearDown(); setUp()
            added(id = a)
            d.onService(home.copy(id = a, urls = listOf(HOME, NAME)))
            d.onService(other.copy(id = b, urls = listOf(OTHER, NAME)))
            assertEquals("panel with $a, other $b", HomeMove.UNKNOWN, d.moves.to(NAME))
        }
    }

    /** As above, with the question open: hearing the earlier one mustn't answer it. */
    @Test fun hearingTheEarlierOneDoesntAnswerForAnAddressTwoGive() {
        for ((a, b) in listOf("id-home" to "id-other", "id-other" to "id-home")) {
            tearDown(); setUp()
            added(id = a)
            assertNull(save(NAME)) // nobody heard yet
            assertEquals(a, prefs.leftHome?.id)
            d.onService(other.copy(id = b, urls = listOf(NAME, OTHER)))
            d.onService(home.copy(id = a, urls = listOf(HOME, NAME)))
            assertNotNull("panel with $a, other $b", prefs.leftHome)
        }
    }

    /** "Reset the panel" keeps the key; set up with another one afterwards, somebody has to be asked. */
    @Test fun afterAResetAnotherOneIsAskedAbout() {
        added()
        prefs.auth = null
        assertTrue(prefs.resetSettings())
        assertTrue("the reset keeps the key", KioskPrefs(app).apiEncryption)
        d.stop()
        d = discovery()
        d.onService(other)
        assertEquals(OTHER, prefs.haUrl)
        assertNotNull("who has the key isn't the one the panel is with", prefs.leftHome)
    }

    /** The panel moves house; both homes are at homeassistant.local. */
    @Test fun anotherOneAtTheSameAddressCanBeSaid() {
        added(at = NAME)
        d.onService(HaService("id-other", "Lakeview", listOf(NAME)))
        assertEquals("the panel knows it's another one", "id-other", prefs.haUrlId)
        assertNotNull("some way to end the earlier one's place", row(CoreSettings.LEFT_HOME))
        assertTrue("setup doesn't ask", prefs.leftHomeToAsk()!!.here)
        d.onService(HaService("id-home", "Brightside", listOf(OTHER))) // somewhere else now
        assertNotNull("that says nothing", prefs.leftHome)
        assertNull(run(row(CoreSettings.LEFT_HOME)!!))
        assertFalse(prefs.hasPlace)
        assertNull(row(CoreSettings.LEFT_HOME))
    }

    /** The one the panel knows there is back: nothing is left to say. */
    @Test fun theOneBeforeBackAtTheSameAddressSettlesIt() {
        added(at = NAME)
        d.onService(HaService("id-other", "Lakeview", listOf(NAME)))
        assertNotNull(prefs.leftHome)
        d.stop()
        d = discovery()
        d.onService(home.copy(urls = listOf(NAME)))
        assertNull(prefs.leftHome)
        assertEquals("id-home", prefs.haUrlId)
        assertTrue(prefs.hasPlace)
    }

    /** Two on the network give the panel's address: whoever spoke last doesn't become the one it has. */
    @Test fun twoAtOneAddressDontTakeTurns() {
        added(at = NAME)
        d.onService(home.copy(urls = listOf(NAME, HOME)))
        d.onService(other.copy(urls = listOf(NAME, OTHER)))
        assertEquals("id-home", prefs.haUrlId)
        assertNull(prefs.leftHome)
        assertNull(row(CoreSettings.LEFT_HOME))
        // The other way around: the one the panel knows is heard last.
        d.stop()
        d = discovery()
        d.onService(other.copy(urls = listOf(NAME, OTHER)))
        d.onService(home.copy(urls = listOf(NAME, HOME)))
        assertEquals("id-home", prefs.haUrlId)
        assertNull(prefs.leftHome)
    }

    /** Two on one machine, each on a port of its own: where the one with the key connects from tells nothing. */
    @Test fun twoOnOneMachineAreNotToldApartByWhereTheyConnectFrom() {
        added(typed = true)
        assertNull(save("http://192.0.2.10:8124"))
        d.moves.heldBy(InetAddress.getByName("192.0.2.10"))
        assertNotNull(prefs.leftHome)
        assertNull(save("$OTHER/wall/0"))
        d.moves.heldBy(InetAddress.getByName("192.0.2.10"))
        assertNotNull("from the earlier one's", prefs.leftHome)
        d.moves.heldBy(InetAddress.getByName("192.0.2.66"))
        assertNull("from the panel's own, and only from there", prefs.leftHome)
    }

    @Test fun afterAResetTheSameOneIsNotAskedAbout() {
        for (at in listOf(HOME, OTHER)) {
            tearDown(); setUp()
            added()
            prefs.auth = null
            assertTrue(prefs.resetSettings())
            assertNull("no address yet, so nothing to ask", prefs.leftHomeToAsk())
            d.stop()
            d = discovery()
            d.onService(home.copy(urls = listOf(at)))
            assertEquals(at, prefs.haUrl)
            assertNull("at $at", prefs.leftHome)
            assertTrue(prefs.apiEncryption)
        }
    }

    /** Both homes are at homeassistant.local: the row names the one that can still use the panel, not the one there now. */
    @Test fun theRowNamesTheEarlierOne() {
        added(at = NAME)
        d.onService(HaService("id-other", "Lakeview", listOf(NAME)))
        assertEquals("id-home", prefs.leftHome?.id)
        assertFalse("the new one's name: " + prefs.leftHome?.name, prefs.leftHome?.name == "Lakeview")
    }

    /** As above, and somebody only opens another page of the dashboard there. */
    @Test fun anotherPageAtTheSameAddressAsksNothing() {
        added(typed = true, at = NAME)
        prefs.setHaUrl(NAME, HaDiscovery.SOURCE_MDNS, "id-home")
        d.onService(HaService("id-other", "Lakeview", listOf(NAME)))
        assertNotNull(prefs.leftHome)
        assertNull(ManageApi.question(address(), "$NAME/kitchen/1")?.title)
        assertNull(save("$NAME/kitchen/1"))
        assertTrue("and ends nothing", prefs.hasPlace)
        assertNotNull("the settings still have the two rows", row(CoreSettings.LEFT_HOME))
    }

    /** A typed address, signed out: what is at the address that was only found says nothing about the panel's own home. */
    @Test fun aPanelAtATypedAddressIsNotAskedAboutAFoundOne() {
        added(typed = true, id = null)
        prefs.auth = null
        prefs.setHaUrl(NAME, HaDiscovery.SOURCE_MDNS, "id-home")
        d.onService(HaService("id-other", "Lakeview", listOf(NAME)))
        assertEquals("still at its own", HOME, prefs.haBase)
        assertNull("nothing is asked", prefs.leftHomeToAsk())
    }

    /** Two on one machine; the earlier one was known by a name that can't be looked up now. */
    @Test fun aNameThatCantBeLookedUpProvesNothing() {
        added(typed = true, at = "http://no-such-name.invalid:8123")
        assertNull(save("http://192.0.2.10:8124"))
        assertNotNull(prefs.leftHome)
        d.moves.heldBy(InetAddress.getByName("192.0.2.10"))
        assertNotNull("nobody answered", prefs.leftHome)
    }

    /** Both are known, and different: wherever the one with the key connects from, the panel is at the other. */
    @Test fun whereBothAreKnownToDifferAConnectionSettlesNothing() {
        added()
        d.onService(home)
        d.onService(other)
        prefs.setUrlSetting(OTHER, d.moves.changed(OTHER))
        d.moves.heldBy(InetAddress.getByName("192.0.2.66"))
        assertNotNull(prefs.leftHome)
    }

    /** What's saved for what runs to follow: whether the next one is at the address the earlier one had. */
    @Test fun whatEndsSaysWhetherTheAddressIsTheSame() {
        added(at = NAME)
        d.onService(HaService("id-other", "Lakeview", listOf(NAME)))
        assertNull(run(row(CoreSettings.LEFT_HOME)!!))
        assertTrue(prefs.placeEnded && prefs.placeEndedHere)
        tearDown(); setUp()
        added(typed = true)
        assertNull(save("$OTHER/wall/0"))
        assertNull(run(row(CoreSettings.LEFT_HOME)!!))
        assertTrue(prefs.placeEnded)
        assertFalse(prefs.placeEndedHere)
    }

    /** "Reset the panel", then another household; both homes are at homeassistant.local. */
    @Test fun afterAResetAnotherOneAtTheSameAddressCanBeSaid() {
        added(at = NAME)
        prefs.auth = null
        assertTrue(prefs.resetSettings())
        d.stop()
        d = discovery()
        d.onService(HaService("id-other", "Lakeview", listOf(NAME)))
        assertEquals(NAME, prefs.haUrl)
        assertEquals("the panel knows it's another one", "id-other", prefs.haUrlId)
        assertTrue("the earlier one's key is still there", prefs.apiEncryption)
        assertNotNull("some way to end the earlier one's place", row(CoreSettings.LEFT_HOME))
    }

    /** Another one is at the address; the panel goes somewhere else for a while, and back. */
    @Test fun awayAndBackDoesntForgetWhoHasThePanel() {
        added(at = NAME)
        d.onService(HaService("id-other", "Lakeview", listOf(NAME)))
        assertEquals("id-home", prefs.leftHome?.id)
        assertNull(save(OTHER))
        assertEquals("id-home", prefs.leftHome?.id)
        assertNull(save(NAME))
        assertEquals("id-other", prefs.haUrlId)
        assertNotNull("still not the one that has it", prefs.leftHome)
        assertTrue("nothing ended on the way", prefs.hasPlace)
        assertNull("no dialog names one of two", ManageApi.question(address(), NAME))
    }

    /** Both are at the address, so neither row names one, or says that an address is new. */
    @Test fun atTheSameAddressTheRowsSayWhoItWasAndNotWhere() {
        added(at = NAME)
        d.onService(HaService("id-other", "Lakeview", listOf(NAME)))
        val end = row(CoreSettings.LEFT_HOME)!!
        assertEquals("The Home Assistant that was here before can still use this panel", end.title)
        assertEquals("Stop the earlier Home Assistant from using this panel?", end.confirm!!.title)
        assertEquals("It was only set up again. It keeps this panel.", row(CoreSettings.SAME_HOME)!!.detail())
        prefs.setUrlSetting(OTHER, d.moves.changed(OTHER))
        assertEquals("homeassistant.local can still use this panel", row(CoreSettings.LEFT_HOME)!!.title)
    }

    private fun items() = CoreSettings(
        prefs, "0.4.3", status = { "" }, deviceSettings = null, licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {},
        hardware = ScreenHardware(ScreenHardware.Presence.Sensor(ranged = true), light = true, touch = true), discovery = { d },
    ).sections().getValue(SettingsPlace.DASHBOARD).items

    private fun row(key: String) = items().filterIsInstance<SettingsItem.Action>().singleOrNull { it.copyKey == key }
    private fun address() = items().filterIsInstance<SettingsItem.Text>().first { it.title == "Home Assistant" }

    private fun answer(run: ((String?) -> Unit) -> Unit): String? {
        val q = LinkedBlockingQueue<Optional<String>>()
        run { q += Optional.ofNullable(it) }
        return q.poll(10, TimeUnit.SECONDS)!!.orElse(null)
    }

    private fun save(typed: String): String? {
        ManageApi.question(address(), typed)
        return answer { address().save(typed, it) }
    }
    private fun run(a: SettingsItem.Action) = answer(a.run)

    private companion object {
        const val HOME = "http://192.0.2.10:8123"
        const val OTHER = "http://192.0.2.66:8123"
        const val NAME = "http://homeassistant.local:8123"
    }
}
