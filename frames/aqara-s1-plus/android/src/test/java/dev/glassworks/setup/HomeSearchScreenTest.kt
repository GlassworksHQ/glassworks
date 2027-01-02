package dev.glassworks.setup

import android.app.Application
import android.view.ViewGroup
import android.widget.EditText
import dev.glassworks.discovery.HaDiscovery.Found
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.setup.SetupEyes.can
import dev.glassworks.setup.SetupEyes.sees
import dev.glassworks.setup.SetupEyes.tap
import dev.glassworks.setup.SetupEyes.texts
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock

/** Finding Home Assistant: the panel looks first, and asks for an address only when nothing turned up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeSearchScreenTest {
    @get:Rule val lightInPlace = LightInPlace()

    private val house = Found("Harbour House", "http://192.0.2.10:8123")
    private val boat = Found("Boat House", "http://192.0.2.40:8123")
    private val looked = mutableListOf<Unit>()
    private val typed = mutableListOf<String>()
    private val picked = mutableListOf<Found>()
    private var settings = 0

    /** The panel's answer to a pick. */
    private var saved: (String?) -> Unit = {}
    private lateinit var s: SetupOverlay

    @Before fun ready() {
        Mockup.interFromSources()
        val a = Mockup.activity()
        s = SetupOverlay(a, TestFrames.s1()).apply {
            onLookForHome = { looked += Unit }
            onManualUrl = { typed += it }
            onPickHome = { h, then -> picked += h; saved = then }
            onChooseNetwork = { settings++ }
        }
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        render(model())
    }

    private fun model(url: String? = null, homes: List<Found> = emptyList()) = SetupOverlay.Model(
        step = SetupFlow.SIGNIN, done = setOf(SetupFlow.WIFI), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Harbour"),
        haUrl = url, haSource = "mdns", panelIp = "192.0.2.20", signedIn = false, homes = homes,
    )

    private fun render(m: SetupOverlay.Model) { s.render(m); Mockup.idle(); Mockup.layout(s) }
    private fun after(ms: Long) { ShadowSystemClock.advanceBy(Duration.ofMillis(ms)); render(s.model!!) }
    private val field get() = SetupEyes.views(s).filterIsInstance<EditText>().firstOrNull { it.isShown }

    @Test fun itLooksBeforeItAsksForAnything() {
        assertTrue(texts(s).toString(), sees(s, "Looking for your home"))
        assertNull("no field to fill", field)
        assertEquals(1, looked.size)
        after(SetupTimes.FIND_STILL_MS)
        assertTrue(texts(s).toString(), sees(s, "Still looking"))
        after(SetupTimes.FIND_NOTHING_MS - SetupTimes.FIND_STILL_MS)
        assertTrue(texts(s).toString(), sees(s, "Where's your home?") && texts(s).any { it.startsWith("There's no Home Assistant on Harbour.") })
        assertTrue("it still looks meanwhile", s.looksForHome)
        assertEquals("one look so far", 1, looked.size)
        tap(s, "Look again")
        assertTrue(texts(s).toString(), sees(s, "Looking for your home"))
        assertEquals(2, looked.size)
    }

    @Test fun aHomeThatAnswersLateIsFoundAllTheSame() {
        after(SetupTimes.FIND_NOTHING_MS)
        render(model(house.url, listOf(house)))
        assertTrue(texts(s).toString(), sees(s, "There it is") && sees(s, "Harbour House") && sees(s, "192.0.2.10:8123"))
        tap(s, "That's my home")
        assertEquals("the one the panel has is a choice too", listOf(house), picked)
        saved(null)
        assertTrue(texts(s).toString(), sees(s, "Scan to sign in"))
    }

    @Test fun anAddressCanBeTypedAtOnceAndTheArrowGoesBackToLooking() {
        tap(s, "Type the address instead")
        assertTrue(field != null)
        assertTrue(s.back())
        assertTrue(texts(s).toString(), sees(s, "Looking for your home"))
        assertTrue("then to the step before, as the arrow does", s.back())
        Mockup.idle()
        assertFalse(texts(s).toString(), sees(s, "Looking for your home"))
        assertFalse("which has none before it", s.back())
    }

    @Test fun aDashboardPasteOffersJustTheServerAndConnectsOnlyToThat() {
        val server = "https://homeassistant.local"
        tap(s, "Type the address instead")
        field!!.setText("$server/lovelace/0")
        if (Mockup.dir != null) Mockup.save("server-paste", s)
        tap(s, "Connect")
        assertTrue(typed.isEmpty())
        assertEquals("$server/lovelace/0", field!!.text.toString())
        if (Mockup.dir != null) Mockup.save("server-hint", s)
        tap(s, server) // one tap: the address is right, and there's nothing left to ask
        assertEquals(listOf(server), typed)
        assertTrue(texts(s).toString(), sees(s, "Connecting to homeassistant.local"))
    }

    @Test fun aTypedAddressIsAskedAndSaysWhatWasWrong() {
        tap(s, "Type the address instead")
        tap(s, "Connect")
        assertEquals("nothing typed", 0, typed.size)
        field!!.setText("192.0.2.99")
        tap(s, "Connect")
        assertEquals(listOf("192.0.2.99"), typed)
        assertTrue(texts(s).toString(), sees(s, "Connecting to 192.0.2.99"))
        s.manualResult("Home Assistant didn't answer there. Check the address and try again.")
        assertTrue(texts(s).toString(), texts(s).any { it.startsWith("Home Assistant didn't answer there.") })
        assertEquals("there to correct", "192.0.2.99", field!!.text.toString())
        field!!.setText("192.0.2.10")
        tap(s, "Connect")
        s.manualResult(null)
        render(model(house.url))
        assertTrue("whoever typed it isn't asked whose it is: ${texts(s)}", sees(s, "Scan to sign in"))
    }

    @Test fun aHomeFoundWhileSomebodyTypesWaits() {
        tap(s, "Type the address instead")
        field!!.setText("192.0")
        render(model(house.url, listOf(house)))
        assertEquals(texts(s).toString(), "192.0", field?.text?.toString())
        s.back()
        render(s.model!!)
        assertTrue(texts(s).toString(), sees(s, "There it is"))
    }

    @Test fun anEmptyFieldGivesWayToAHomeThatWasFound() {
        tap(s, "Type the address instead")
        render(model(house.url, listOf(house)))
        assertTrue(texts(s).toString(), sees(s, "There it is"))
    }

    @Test fun whatWasWrongWithAnAddressIsntSaidOfAHomeThatWasFound() {
        tap(s, "Type the address instead")
        field!!.setText("home.example")
        tap(s, "Connect")
        s.manualResult(dev.glassworks.discovery.NoHome.SILENT.text)
        render(s.model!!)
        assertTrue(texts(s).toString(), sees(s, dev.glassworks.discovery.NoHome.SILENT.text))
        field!!.setText("")
        render(model(house.url, listOf(house)))
        assertTrue(texts(s).toString(), sees(s, "There it is"))
        assertFalse(texts(s).toString(), sees(s, dev.glassworks.discovery.NoHome.SILENT.text))
    }

    @Test fun anotherHomeHeardAfterLookingAgainIsOfferedAlongsideTheStoredOne() {
        after(SetupTimes.FIND_NOTHING_MS)
        tap(s, "Look again")
        render(model(house.url, listOf(boat)))
        assertTrue(texts(s).toString(), sees(s, "192.0.2.10:8123") && can(s, "Boat House"))
        tap(s, "Boat House")
        assertEquals(listOf(boat), picked)
    }

    @Test fun stepTitlesAreHeadings() {
        for (title in listOf("Looking for your home", "There it is")) {
            if (title == "There it is") render(model(house.url, listOf(house)))
            assertTrue(title, SetupEyes.shown(s).single { it.text.toString() == title }.isAccessibilityHeading)
        }
    }

    @Test fun ofSeveralSomebodyPicksTheirs() {
        render(model(house.url, listOf(house)))
        assertTrue(texts(s).toString(), sees(s, "There it is"))
        render(model(house.url, listOf(house, boat)))
        assertTrue(texts(s).toString(), sees(s, "Which one is yours?") && can(s, "Harbour House") && can(s, "Boat House"))
        assertFalse("no answer is the white one", can(s, "That's my home"))
        tap(s, "Boat House")
        assertEquals(listOf(boat), picked)
        assertTrue("until then the code would lead to the other home: ${texts(s)}", sees(s, "Connecting to Boat House") && SetupEyes.code(s) == null)
        render(s.model!!)
        assertTrue("nor at a refresh", SetupEyes.code(s) == null)
        render(model(boat.url, listOf(house, boat)))
        saved(null)
        assertTrue(texts(s).toString(), sees(s, "Scan to sign in"))
    }

    @Test fun aHomeThatCouldntBeSavedSaysSoWhereItWasPicked() {
        render(model(house.url, listOf(house, boat)))
        tap(s, "Boat House")
        saved("The panel couldn't save that. Try again.")
        Mockup.idle()
        assertTrue(texts(s).toString(), sees(s, "Which one is yours?") && sees(s, "The panel couldn't save that. Try again.") && SetupEyes.code(s) == null)
        s.render(s.model!!)
        assertFalse("a refresh doesn't say it again", s.isLayoutRequested)
        tap(s, "Boat House")
        assertEquals(2, picked.size)
    }

    /** Whoever tapped the wrong one goes back from its code to the homes there are. */
    @Test fun theArrowLeadsFromTheCodeBackToTheHomes() {
        render(model(house.url, listOf(house, boat)))
        tap(s, "Harbour House")
        render(model(house.url, listOf(house, boat)).copy(homeChosen = true))
        saved(null)
        assertTrue(texts(s).toString(), sees(s, "Scan to sign in"))
        assertTrue(s.back())
        assertTrue(texts(s).toString(), sees(s, "Which one is yours?"))
        render(s.model!!)
        assertTrue("it stays there", sees(s, "Which one is yours?"))
        tap(s, "Boat House")
        render(model(boat.url, listOf(house, boat)).copy(homeChosen = true))
        saved(null)
        assertTrue(texts(s).toString(), sees(s, "Scan to sign in"))
    }

    /** The one the panel has may be no announced one: it's among the others when somebody comes back to them. */
    @Test fun theHomeThePanelHasIsAmongTheOthers() {
        render(model("http://192.0.2.99:8123", listOf(house)).copy(homeChosen = true))
        assertTrue(s.back())
        Mockup.idle()
        assertTrue(texts(s).toString(), sees(s, "Which one is yours?") && sees(s, "192.0.2.99:8123") && can(s, "Harbour House"))
    }

    @Test fun aDifferentOneCanBeTypedFromThereItIs() {
        render(model(house.url, listOf(house)))
        tap(s, "Use a different one")
        assertTrue(field != null)
        assertTrue(s.back())
        assertTrue(texts(s).toString(), sees(s, "There it is"))
    }

    @Test fun aHomeSomebodyChoseIsntAskedAboutAgain() {
        render(model(house.url, listOf(house, boat)).copy(homeChosen = true))
        assertTrue(texts(s).toString(), sees(s, "Scan to sign in"))
    }

    @Test fun wifiCanBeChangedFromNothingFound() {
        after(SetupTimes.FIND_NOTHING_MS)
        tap(s, "Change Wi-Fi")
        assertTrue(texts(s).toString(), sees(s, "You're online"))
        render(s.model!!.copy(networks = Networks(listOf(WifiNetwork("Lighthouse", -40, true, "WPA2")))))
        tap(s, "Use another network")
        assertTrue(texts(s).toString(), sees(s, "Lighthouse"))
    }

    @Test fun aNetworkThatWentStartsTheLookAnew() {
        after(SetupTimes.FIND_NOTHING_MS)
        render(model().copy(step = SetupFlow.WIFI, done = emptySet(), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED)))
        assertFalse(s.looksForHome)
        render(model())
        assertTrue(texts(s).toString(), sees(s, "Looking for your home"))
        assertEquals(2, looked.size)
    }

    @Test fun theHomesNameIsThereWhileItConnects() {
        s.page = { SetupOverlay.PageState.LOADING }
        render(model(house.url, listOf(house)).copy(signinChecking = true, homeChosen = true))
        assertTrue(texts(s).toString(), sees(s, "Connecting to Harbour House"))
    }
}
