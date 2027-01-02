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
import org.junit.Assert.assertArrayEquals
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
 * Who has the panel when its address changes: an update, a start or the same Home Assistant somewhere else changes nothing,
 * another one that a person chose starts afresh, and where the panel can't tell, it asks. Illustrative addresses.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeMovesTest {
    private val app = RuntimeEnvironment.getApplication()
    private lateinit var prefs: KioskPrefs
    private val up = Collections.synchronizedSet(hashSetOf(HOME, OTHER, MOVED))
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

    /** A panel that [HOME] added with a key and somebody signed in to. */
    private fun added(typed: Boolean = false, id: String? = "id-home") {
        if (typed) prefs.urlSetting = "$HOME/wall/0" else prefs.setHaUrl(HOME, HaDiscovery.SOURCE_MDNS, id)
        prefs.auth = StoredAuth(HOME, "http://192.0.2.41:8099/", "made-up-refresh-token")
        assertTrue(prefs.noiseKeyStore.save(key))
        prefs.apiEncryption = true
        prefs.haSeen = true
    }

    private fun assertKept(why: String) {
        val now = KioskPrefs(app)
        assertTrue(why, now.haSeen)
        assertTrue(why, now.apiEncryption)
        assertArrayEquals(why, key, now.effectiveApiKey())
        assertFalse(why, now.placeEnded)
    }

    private fun assertAfresh(why: String) {
        val now = KioskPrefs(app)
        assertFalse(why, now.haSeen)
        assertFalse(why, now.apiEncryption)
        assertNull(why, now.effectiveApiKey())
        assertFalse(why, now.haSetupSkipped)
        assertTrue("what runs hears of it, also after a restart", now.placeEnded)
        assertNull("nothing left to ask", now.leftHome)
    }

    // ---- the one that matters most: a panel that stays where it is

    @Test fun anUpdateOrAStartNeverTouchesAPanelThatStays() {
        for (typed in listOf(false, true)) for (id in listOf("id-home", null)) {
            added(typed, id)
            repeat(2) {
                val again = discovery()
                again.onService(other)
                again.onService(home)
                again.onService(home.copy(id = "id-home-set-up-anew"))
                again.onService(HaService(null, "", listOf(HOME)))
                again.stop()
                assertKept("typed $typed, id $id")
                assertNull("nothing to ask either", KioskPrefs(app).leftHome)
            }
            rows().forEach { it.confirm }
            assertKept("looking at the settings")
        }
    }

    @Test fun theSameHomeAtANewAddressKeepsEverything() {
        added()
        up -= HOME
        d.onService(home.copy(urls = listOf(MOVED)))
        assertEquals("followed there", MOVED, prefs.haUrl)
        assertKept("found at its new address")
        assertNull(prefs.leftHome)
    }

    @Test fun theSameHomeTypedAtANewAddressKeepsEverything() {
        added()
        d.onService(home.copy(urls = listOf(HOME, MOVED)))
        assertNull("nobody is asked", question(MOVED))
        assertNull(save(MOVED))
        assertEquals(MOVED, prefs.haBase)
        assertKept("typed")
        assertNull(prefs.leftHome)
    }

    @Test fun anotherDashboardOfTheSameHomeKeepsEverything() {
        added(typed = true)
        assertNull(question("$HOME/kitchen/1"))
        assertNull(save("$HOME/kitchen/1"))
        assertKept("same address")
        assertNull(prefs.leftHome)
    }

    // ---- another home, chosen

    @Test fun choosingTheOtherOneSaysWhoLosesThePanelAndStartsAfresh() {
        added()
        d.onService(home)
        d.onService(other)
        val a = row(CoreSettings.OTHER_HOME)!!
        assertTrue(a.confirm!!.detail, a.confirm!!.detail.endsWith("Brightside won't be able to use this panel anymore."))
        assertNull(run(a))
        assertEquals(OTHER, prefs.haUrl)
        assertAfresh("chosen")
        assertEquals("where its sign-ins can be ended", HOME, d.moves.takeEndedAt())
        assertNull("once", d.moves.takeEndedAt())
    }

    /** Its id is remembered, and nobody has heard it since the start: the panel may be on another network, where that address is another device's. */
    @Test fun whereTheOldOneWasNotHeardNothingIsSentThere() {
        added()
        d.onService(other)
        assertNull(run(row(CoreSettings.OTHER_HOME)!!))
        assertAfresh("chosen")
        assertNull(d.moves.takeEndedAt())
    }

    @Test fun typingTheOtherOnesAddressSaysSoToo() {
        for (typed in listOf(false, true)) {
            setUpAgain()
            added(typed)
            d.onService(home)
            d.onService(other)
            val q = question("$OTHER/wall/0")
            assertEquals("Switch to 192.0.2.66?", q?.title)
            assertTrue(q!!.detail, q.detail.endsWith("Brightside won't be able to use this panel anymore."))
            assertNull(save("$OTHER/wall/0"))
            assertEquals(OTHER, prefs.haBase)
            assertAfresh("typed $typed")
        }
    }

    @Test fun whatTheRadioLetsInAndTheNameInThatHomeGoToo() {
        added()
        val sp = app.getSharedPreferences("kiosk", Context.MODE_PRIVATE)
        sp.edit().putString("radio_ha_ipv4", "192.0.2.10").putString("radio_allow", "198.51.100.23").commit()
        prefs.heardNameInHome("Hallway", HOME)
        prefs.armLanSetup()
        d.onService(home)
        d.onService(other)
        // In one step: whoever sees that the place is another one finds the address gone already.
        val place = prefs.places
        var atTheChange: String? = "not told"
        val told = android.content.SharedPreferences.OnSharedPreferenceChangeListener { p, _ -> if (prefs.places != place && atTheChange == "not told") atTheChange = p.getString("radio_ha_ipv4", null) }
        sp.registerOnSharedPreferenceChangeListener(told)
        assertNull(run(row(CoreSettings.OTHER_HOME)!!))
        assertAfresh("chosen")
        assertEquals(place + 1, prefs.places)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertNull(atTheChange)
        assertNull(sp.getString("radio_ha_ipv4", null))
        assertEquals("a list somebody wrote is theirs", "198.51.100.23", sp.getString("radio_allow", null))
        assertNull(sp.getString(KioskPrefs.KEY_NAME_IN_HOME, null))
    }

    // ---- where the panel can't tell

    @Test fun whenTheOldOneIsntKnownNothingEndsAndTheSettingsAsk() {
        added(typed = true)
        d.onService(other)
        assertNull("nothing to promise", question("$OTHER/wall/0"))
        assertNull(save("$OTHER/wall/0"))
        assertKept("not known")
        assertEquals("192.0.2.10", prefs.leftHome?.name)
        assertEquals("192.0.2.10 can still use this panel", row(CoreSettings.LEFT_HOME)!!.title)
        assertTrue(row(CoreSettings.LEFT_HOME)!!.detail().startsWith("If the panel is with another"))
        assertNull(run(row(CoreSettings.SAME_HOME)!!))
        assertKept("the same one")
        assertNull(prefs.leftHome)
        assertNull("answered", row(CoreSettings.LEFT_HOME))
    }

    @Test fun anAnswerThatItIsAnotherOneStartsAfresh() {
        added(typed = true)
        save("$OTHER/wall/0")
        val a = row(CoreSettings.LEFT_HOME)!!
        assertEquals("192.0.2.10 won't be able to use this panel anymore. You can then add it in the Home Assistant it uses now.", a.confirm!!.detail)
        assertNull(run(a))
        assertAfresh("answered")
        assertNull(row(CoreSettings.LEFT_HOME))
    }

    @Test fun backAtTheOldAddressThereIsNothingToAsk() {
        added(typed = true)
        save("$OTHER/wall/0")
        assertNotNull(prefs.leftHome)
        save("$HOME/wall/0")
        assertNull(prefs.leftHome)
        assertKept("back")
    }

    /** The panel is at another one meanwhile, and nobody has answered: going back to the one that has it ends nothing. */
    @Test fun goingBackToTheOneThatHasItEndsNothing() {
        added()
        d.onService(home)
        d.onService(other)
        prefs.setUrlSetting(OTHER, d.moves.changed(OTHER))
        assertNotNull(prefs.leftHome)
        assertNull("nobody loses it", question(HOME))
        assertNull(save(HOME))
        assertKept("back")
        assertNull(prefs.leftHome)
        // and nothing is left to come up once that one moves
        d.onService(home.copy(urls = listOf(HOME, MOVED)))
        prefs.setUrlSetting(MOVED, d.moves.changed(MOVED))
        assertNull(prefs.leftHome)
    }

    @Test fun fromASecondToAThirdItIsTheFirstThatLosesIt() {
        added()
        d.onService(home)
        d.onService(other)
        d.onService(HaService("id-third", "Hillside", listOf(MOVED)))
        prefs.setUrlSetting(OTHER, d.moves.changed(OTHER))
        val q = question(MOVED)!!
        assertTrue(q.detail, q.detail.endsWith("Brightside won't be able to use this panel anymore."))
        assertNull(save(MOVED))
        assertAfresh("chosen")
    }

    @Test fun theSameOneHeardAtTheNewAddressAnswersIt() {
        added()
        assertNull(save(MOVED))
        assertEquals("id-home", prefs.leftHome?.id)
        d.onService(other)
        assertNotNull("another one says nothing about it", prefs.leftHome)
        d.onService(home.copy(urls = listOf(MOVED)))
        assertNull(prefs.leftHome)
        assertKept("it was the same one")
    }

    /** Nobody was told anything there, so nothing ends, however well both are known. */
    @Test fun anAddressThatComesWithoutTheQuestionAsksAfterwards() {
        added()
        d.onService(home)
        d.onService(other)
        prefs.setUrlSetting(OTHER, d.moves.changed(OTHER))
        assertKept("no question before")
        assertEquals("Brightside", prefs.leftHome?.name)
    }

    @Test fun aSignedOutPanelInAnotherHomeIsAsked() {
        added()
        prefs.auth = null
        up -= HOME
        d.onService(other)
        assertEquals("set-up finds the one that's there", OTHER, prefs.haUrl)
        assertKept("found")
        assertEquals("id-home", prefs.leftHome?.id)
        up += HOME
    }

    /** ESPHome's client with the panel's key is the one that has it, wherever it is now. */
    @Test fun theOneWithTheKeyAtANewAddressIsTheSame() {
        prefs.setHaUrl(HOME, HaDiscovery.SOURCE_ESPHOME)
        added(id = null)
        prefs.setHaUrl(HOME, HaDiscovery.SOURCE_ESPHOME)
        up -= HOME
        d.onApiHello("Home Assistant 2026.12.1", InetAddress.getByName("192.0.2.12"))
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (prefs.haUrl != MOVED && System.nanoTime() < end) Thread.sleep(10)
        assertEquals(MOVED, prefs.haUrl)
        assertKept("it has the key")
        assertNull(prefs.leftHome)
    }

    @Test fun aPanelNobodyAddedHasNothingToAsk() {
        prefs.setHaUrl(HOME, HaDiscovery.SOURCE_MDNS, "id-home")
        d.onService(home)
        d.onService(other)
        assertNull(question(OTHER))
        assertNull(save(OTHER))
        assertNull(prefs.leftHome)
        assertFalse(prefs.placeEnded)
    }

    /** Somebody removed the panel in Home Assistant, which took its key back: nobody loses anything, and the next one can add it. */
    @Test fun aPanelRemovedThereIsAskedNothingAndReadyForTheNextOne() {
        added()
        d.onService(home)
        d.onService(other)
        assertTrue(prefs.noiseKeyStore.save(null))
        assertTrue(prefs.haRemoved)
        assertNull(question(OTHER))
        assertNull(save(OTHER))
        assertNull(prefs.leftHome)
        assertFalse("added nowhere, as far as setup knows", prefs.haSeen)
        assertFalse(prefs.haRemoved)
    }

    /** As above, at home: its address changes, and setup doesn't come up over that. */
    @Test fun aPanelRemovedThereStaysAsItIsWhereItIs() {
        added()
        d.onService(home)
        prefs.noiseKeyStore.save(null)
        up -= HOME
        d.onService(home.copy(urls = listOf(MOVED)))
        assertEquals(MOVED, prefs.haUrl)
        assertTrue(prefs.haSeen && prefs.haRemoved)
        assertNull(prefs.leftHome)
    }

    /** From one to a second to a third: the key is still the first one's. */
    @Test fun theFirstOneStaysInQuestion() {
        added(typed = true)
        save("$OTHER/wall/0")
        save("$MOVED/wall/0")
        assertEquals("192.0.2.10", prefs.leftHome?.name)
        assertKept("nobody answered")
    }

    /** What the sign-in page says: a new address of the same one, or the one somebody chose. */
    @Test fun sinceTheSignInTheAddressIsTheSameOnesOrNot() {
        added()
        d.onService(home.copy(urls = listOf(HOME, MOVED)))
        d.onService(other)
        prefs.urlSetting = MOVED
        assertEquals(HomeMove.SAME, d.moves.since(HOME))
        prefs.urlSetting = OTHER
        assertEquals(HomeMove.ANOTHER, d.moves.since(HOME))
        prefs.urlSetting = "http://192.0.2.99:8123"
        assertEquals(HomeMove.UNKNOWN, d.moves.since(HOME))
    }

    // ----

    private fun setUpAgain() { tearDown(); setUp() }

    private fun items() = CoreSettings(
        prefs, "0.4.3", status = { "" }, deviceSettings = null, licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {},
        hardware = ScreenHardware(ScreenHardware.Presence.Sensor(ranged = true), light = true, touch = true), discovery = { d },
    ).sections().getValue(SettingsPlace.DASHBOARD).items

    private fun rows() = items().filterIsInstance<SettingsItem.Action>()
    private fun row(key: String) = rows().singleOrNull { it.copyKey == key }
    private fun address() = items().filterIsInstance<SettingsItem.Text>().first { it.title == "Home Assistant" }

    /** As the panel's menu and the Manage page both ask it. */
    private fun question(typed: String) = ManageApi.question(address(), typed)

    private fun answer(run: ((String?) -> Unit) -> Unit): String? {
        val q = LinkedBlockingQueue<Optional<String>>()
        run { q += Optional.ofNullable(it) }
        return q.poll(10, TimeUnit.SECONDS)!!.orElse(null)
    }

    private fun save(typed: String) = answer { address().save(typed, it) }
    private fun run(a: SettingsItem.Action) = answer(a.run)

    private companion object {
        const val HOME = "http://192.0.2.10:8123"
        const val OTHER = "http://192.0.2.66:8123"
        const val MOVED = "http://192.0.2.12:8123"
    }
}
