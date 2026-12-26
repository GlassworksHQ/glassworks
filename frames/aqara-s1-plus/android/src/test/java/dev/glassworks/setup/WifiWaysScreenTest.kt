package dev.glassworks.setup

import android.app.Activity
import android.app.Application
import android.view.FocusFinder
import android.view.View
import android.view.ViewGroup
import dev.glassworks.frame.Frame
import dev.glassworks.improv.ImprovState
import dev.glassworks.platform.HotspotFailure
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.setup.SetupEyes.button
import dev.glassworks.setup.SetupEyes.can
import dev.glassworks.setup.SetupEyes.tap
import dev.glassworks.setup.SetupEyes.texts
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Wi-Fi step where Android's own page chooses the network (#468, #1878): it leads, a phone can send it instead, and the
 * rest is under More. Bluetooth listens without a word until a phone asks. Keys reach everything, and it all fits.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text measurement, for the fit checks
class WifiWaysScreenTest {
    @get:Rule val lightInPlace = LightInPlace()

    @Before fun interFromSources() = Mockup.interFromSources()

    private val offline = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED)
    private val ready = HotspotPermission.Step.Ready
    private val offer = HotspotStep.card(SetupHotspot.View.Off(null, null), ready, null)
    private val wifiOff = HotspotStep.card(SetupHotspot.View.Off(null, HotspotFailure.WIFI_OFF), ready, null)
    private val btOn = ImprovFacts(running = true, advertising = true, state = ImprovState.AUTHORIZATION_REQUIRED)
    private val asks = btOn.copy(clients = 1)

    /** What the panel can do, and what's there to tap for it, from the top. */
    private class Ways(val name: String, val improv: ImprovFacts, val spot: HotspotStep.Card?, val taps: List<String>)

    private val ways = listOf(
        Ways("Bluetooth listens", btOn, offer, listOf("Choose a network", "Use your phone instead", "More")),
        Ways("Bluetooth is off", ImprovFacts(), offer, listOf("Choose a network", "Use your phone instead", "More")),
        Ways("Bluetooth timed out", ImprovFacts(expired = true), offer, listOf("Choose a network", "Use your phone instead", "More")),
        Ways("no Bluetooth", ImprovFacts(startError = "this panel has no Bluetooth adapter"), offer, listOf("Choose a network", "Use your phone instead", "More")),
        Ways("no hotspot in the app", btOn, null, listOf("Choose a network", "More")),
        Ways("Wi-Fi off", btOn, wifiOff, listOf("Turn on Wi-Fi", "More")),
        Ways("a phone asks", asks, offer, listOf("Allow", "Not now")),
        Ways("a phone may send", btOn.copy(state = ImprovState.AUTHORIZED, authLeftMs = 119_001), offer, listOf("Stop")),
    )
    private val every = ways.flatMap { it.taps }.toSet()

    private fun model(improv: ImprovFacts, spot: HotspotStep.Card?, step: String = SetupFlow.WIFI) = SetupOverlay.Model(
        step = step, done = emptySet(), wifi = offline, haUrl = null, haSource = "", panelIp = null,
        signedIn = false, improv = WifiStep.improv(improv), hotspot = spot,
    )

    private var w = Mockup.W
    private var h = Mockup.H

    private fun screen(improv: ImprovFacts, spot: HotspotStep.Card?, frame: (Activity) -> Frame = { TestFrames.s1() }): SetupOverlay {
        val a = Mockup.activity()
        val s = SetupOverlay(a, frame(a))
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.render(model(improv, spot))
        relayout(s)
        return s
    }

    private fun relayout(s: SetupOverlay) {
        Mockup.idle()
        Mockup.layout(s, w, h)
    }

    @Test fun eachWayIsThereAndNothingElse() {
        for (l in ways) {
            val s = screen(l.improv, l.spot)
            assertEquals("${l.name}: ${texts(s)}", l.taps, texts(s).filter { it in every })
            for (t in l.taps) assertTrue("${l.name}: \"$t\" takes a tap", can(s, t))
            if (l.improv.clients == 0 && l.improv.state != ImprovState.AUTHORIZED) assertFalse("${l.name}: nobody has to know of Bluetooth: ${texts(s)}", texts(s).any { "Bluetooth" in it })
        }
    }

    @Test fun eachDoesItsWay() {
        val s = screen(btOn, offer)
        val asked = mutableListOf<Any>()
        s.onHotspotAction = { asked += it }
        s.onChooseNetwork = { asked += "network" }
        tap(s, "Choose a network")
        tap(s, "Use your phone instead")
        assertEquals(listOf("network", HotspotStep.Action.OPEN), asked)
        val off = screen(btOn, wifiOff)
        off.onHotspotAction = { asked += it }
        tap(off, "Turn on Wi-Fi")
        assertEquals(HotspotStep.Action.WIFI_SETTINGS, asked.last())
    }

    @Test fun aPhoneThatAsksIsAllowedOrNot() {
        val s = screen(asks, offer)
        val asked = mutableListOf<WifiStep.Action>()
        s.onImprovAction = { asked += it }
        assertTrue(texts(s).toString(), "Get Wi-Fi from your phone?" in texts(s))
        tap(s, "Allow")
        tap(s, "Not now")
        assertEquals(listOf(WifiStep.Action.ALLOW, WifiStep.Action.NOT_NOW), asked)
        assertTrue("keys reach it", button(s, "Not now").isFocusable)
    }

    /** What the phone sent didn't work: said once, in the same words as for a password typed here. */
    @Test fun aJoinAPhoneSentThatFailedSaysWhatToDo() {
        val s = screen(btOn.copy(state = ImprovState.AUTHORIZED, authLeftMs = 60_000, ssid = "Harbour", failure = dev.glassworks.improv.WifiProvisioner.WRONG_PASSWORD), offer)
        assertTrue(texts(s).toString(), "Harbour didn't work" in texts(s) && texts(s).any { it.startsWith("That password didn't work.") })
    }

    @Test fun onceConnectedAnOlderFailedJoinLineGoes() {
        val s = screen(btOn, offer)
        s.render(s.model!!.copy(installer = InstallerWifi("Example-WiFi", InstallerWifi.Phase.FAILED, "wrong password")))
        relayout(s)
        assertTrue(texts(s).toString(), texts(s).any { it.startsWith("Couldn't join") })
        s.render(s.model!!.copy(wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi")))
        relayout(s)
        assertTrue(texts(s).toString(), "You're online" in texts(s) && "Example-WiFi" in texts(s))
        assertFalse(texts(s).toString(), texts(s).any { it.startsWith("Couldn't join") })
    }

    private fun focusOrder(s: SetupOverlay) {
        var at: View = button(s, "Choose a network")
        assertTrue(at.requestFocusFromTouch())
        for (r in listOf("Use your phone instead", "More")) {
            // Beside it, or the first on the next line.
            val next = listOf(View.FOCUS_RIGHT, View.FOCUS_DOWN).map { FocusFinder.getInstance().findNextFocus(s, at, it) }
            assertTrue("then $r, not $next", button(s, r) in next)
            at = button(s, r)
            assertTrue(at.requestFocus())
        }
    }

    @Test fun keysReachEveryWayInOrder() = focusOrder(screen(btOn, offer))

    @Test @Config(qualifiers = "w540dp-h960dp-port-xhdpi")
    fun keysReachEveryWayInOrderInPortrait() {
        w = 1080; h = 1920
        focusOrder(screen(btOn, offer) { TestFrames.tablet(it) })
    }

    /** A refresh (Bluetooth's state, a Wi-Fi scan) draws the step again: what the keys are on keeps its focus. */
    @Test fun aRefreshKeepsTheFocus() {
        for ((spot, label) in listOf(offer to "Choose a network", offer to "Use your phone instead", offer to "More", wifiOff to "Turn on Wi-Fi")) {
            val s = screen(btOn, spot)
            assertTrue(label, button(s, label).requestFocusFromTouch())
            s.render(s.model!!.copy(improv = WifiStep.improv(btOn.copy(clients = 0, ssid = "Example-${label.length}"))))
            relayout(s)
            assertTrue("$label keeps the focus, not ${s.findFocus()}", button(s, label).isFocused)
        }
    }

    private fun fits(size: String, frame: (Activity) -> Frame) {
        for (l in ways) SetupEyes.assertWhole("$size, ${l.name}", screen(l.improv, l.spot, frame), w, h)
    }

    @Test fun fitsTheS1() = fits("S1") { TestFrames.s1() }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun fitsATablet() {
        w = 1280; h = 800
        fits("tablet") { TestFrames.tablet(it) }
    }

    @Test @Config(qualifiers = "w540dp-h960dp-port-xhdpi")
    fun fitsPortrait() {
        w = 1080; h = 1920
        fits("portrait") { TestFrames.tablet(it) }
    }

    @Test @Config(qualifiers = Mockup.PORTRAIT)
    fun fitsNsPanel() {
        w = 750; h = 1334
        fits("NSPanel") { TestFrames.tablet(it) }
    }

    @Test @Config(qualifiers = "w480dp-h800dp-port-hdpi")
    fun fitsASmallPhone() {
        w = 720; h = 1200
        fits("small phone") { TestFrames.tablet(it) }
    }

    @Test fun withoutTouchNoneOfItShows() {
        val s = screen(btOn, offer) { TestFrames.mirror(it) }
        assertTrue(texts(s).toString(), texts(s).none { it in every })
    }
}
