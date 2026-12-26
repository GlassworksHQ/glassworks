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
import dev.glassworks.ui.Mockup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Wi-Fi step on the setup screen (#468, #1878): every way the panel can get online now is a row, the one it leads
 * with ([WifiWays]) first. Not now is the quietest thing there, keys reach every way, and it all fits at each size.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text measurement, for the fit checks
class WifiWaysScreenTest {
    @Before fun interFromSources() = Mockup.interFromSources()

    private val offline = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED)
    private val ready = HotspotPermission.Step.Ready
    private val offer = HotspotStep.card(SetupHotspot.View.Off(null, null), ready, null)
    private val wifiOff = HotspotStep.card(SetupHotspot.View.Off(null, HotspotFailure.WIFI_OFF), ready, null)
    private val btOn = ImprovFacts(running = true, advertising = true, state = ImprovState.AUTHORIZATION_REQUIRED)
    private val btOff = ImprovFacts()
    private val noBt = ImprovFacts(startError = "this panel has no Bluetooth adapter")

    /** What the panel can do, and its rows from the top: the way it leads with, then the others. */
    private class Ways(val name: String, val improv: ImprovFacts, val spot: HotspotStep.Card, val rows: List<String>)

    private val ways = listOf(
        Ways("Bluetooth on", btOn, offer, listOf("Bluetooth setup is ready", "Set up from a phone", "Choose a network")),
        // Wi-Fi off: the hotspot can't open, so it isn't offered, and Turn on Wi-Fi says what fixes it. It opens the Wi-Fi
        // settings, as Choose a network would, and stands in its place.
        Ways("Bluetooth on, Wi-Fi off", btOn, wifiOff, listOf("Bluetooth setup is ready", "Turn on Wi-Fi")),
        Ways("Bluetooth switched off, Wi-Fi off", btOff, wifiOff, listOf("Bluetooth setup is off", "Turn on Wi-Fi")),
        Ways("Bluetooth switched off", btOff, offer, listOf("Set up from a phone", "Use Bluetooth", "Choose a network")),
        // Bluetooth couldn't start: it never leads, but a retry stays.
        Ways("no Bluetooth", noBt, offer, listOf("Set up from a phone", "Try Bluetooth again", "Choose a network")),
        Ways("neither", noBt, wifiOff, listOf("Turn on Wi-Fi", "Try Bluetooth again")),
    )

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

    @Test fun everyWayThereIsHasARowTheLeadingOneFirst() {
        for (l in ways) {
            val s = screen(l.improv, l.spot)
            assertTrue("${l.name}: ${texts(s)}", "Let's get you online" in texts(s))
            assertEquals(l.name, l.rows, texts(s).filter { it in l.rows })
            for (r in l.rows - "Bluetooth setup is ready") assertTrue("${l.name}: \"$r\" takes a tap", can(s, r))
        }
    }

    @Test fun eachRowDoesItsWay() {
        val s = screen(btOff, offer)
        val asked = mutableListOf<Any>()
        s.onImprovAction = { asked += it }
        s.onHotspotAction = { asked += it }
        s.onChooseNetwork = { asked += "network" }
        for (r in listOf("Set up from a phone", "Use Bluetooth", "Choose a network")) tap(s, r)
        assertEquals(listOf(HotspotStep.Action.OPEN, WifiStep.Action.START, "network"), asked)
        val off = screen(noBt, wifiOff)
        off.onImprovAction = { asked += it }
        off.onHotspotAction = { asked += it }
        tap(off, "Turn on Wi-Fi")
        tap(off, "Try Bluetooth again")
        assertEquals(listOf(HotspotStep.Action.WIFI_SETTINGS, WifiStep.Action.RETRY), asked.drop(3))
    }

    @Test fun bluetoothsRowAllowsAPhoneThatAsksAndNotNowEndsIt() {
        val s = screen(btOn.copy(clients = 1), offer)
        val asked = mutableListOf<WifiStep.Action>()
        s.onImprovAction = { asked += it }
        assertTrue(texts(s).toString(), "A device wants to send Wi-Fi" in texts(s))
        tap(s, "Allow")
        tap(s, "Not now")
        assertEquals(listOf(WifiStep.Action.ALLOW, WifiStep.Action.NOT_NOW), asked)
        assertTrue("keys reach it", button(s, "Not now").isFocusable)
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
        val rows = listOf("Set up from a phone", "Choose a network")
        var at: View = button(s, "Allow")
        assertTrue(at.requestFocusFromTouch())
        for (r in rows + "Not now") {
            at = FocusFinder.getInstance().findNextFocus(s, at, View.FOCUS_DOWN)
            assertTrue("then $r, not $at", at === button(s, r))
            assertTrue(at.requestFocus())
        }
    }

    @Test fun keysReachEveryWayInOrder() = focusOrder(screen(btOn.copy(clients = 1), offer))

    @Test @Config(qualifiers = "w540dp-h960dp-port-xhdpi")
    fun keysReachEveryWayInOrderInPortrait() {
        w = 1080; h = 1920
        focusOrder(screen(btOn.copy(clients = 1), offer) { TestFrames.tablet(it) })
    }

    /** A refresh (Bluetooth's state, a Wi-Fi scan) draws the step again: what the keys are on keeps its focus. */
    @Test fun aRefreshKeepsTheFocus() {
        for ((spot, label) in listOf(offer to "Not now", offer to "Choose a network", offer to "Set up from a phone", wifiOff to "Turn on Wi-Fi")) {
            val s = screen(btOn, spot)
            assertTrue(label, button(s, label).requestFocusFromTouch())
            s.render(s.model!!.copy(improv = WifiStep.improv(btOn.copy(clients = 0, ssid = "Example-${label.length}"))))
            relayout(s)
            assertTrue("$label keeps the focus, not ${s.findFocus()}", button(s, label).isFocused)
        }
    }

    /**
     * Android 13+ before anyone asked for the hotspot: its row says Allow (Android's permission) and why. Bluetooth setup
     * still leads, and the reason is that row's own line, not the step's.
     */
    @Test fun aFirstVisitsAllowDoesNotTakeTheLeadFromBluetooth() {
        val why = "the reason for Nearby devices"
        val firstVisit = HotspotStep.card(SetupHotspot.View.Off(null, null),
            HotspotPermission.Step.Explain("android.permission.NEARBY_WIFI_DEVICES", why), null)
        val s = screen(btOn, firstVisit)
        val asked = mutableListOf<HotspotStep.Action>()
        s.onHotspotAction = { asked += it }
        assertEquals("Bluetooth setup is ready", texts(s).first { it in ways[0].rows })
        assertEquals(texts(s).toString(), 1, texts(s).count { it == why })
        assertTrue("in the row", button(s, why) === button(s, "Set up from a phone"))
        tap(s, "Set up from a phone")
        assertEquals(listOf(HotspotStep.Action.ALLOW), asked)
    }

    @Test fun expiredBluetoothSaysSoAndRestarts() {
        val expired = ImprovFacts(expired = true)
        val asked = mutableListOf<WifiStep.Action>()
        // Hotspot available: it leads, with a quiet line that Bluetooth timed out.
        val hs = screen(expired, offer)
        hs.onImprovAction = { asked += it }
        assertTrue(texts(hs).toString(), texts(hs).any { "timed out" in it })
        tap(hs, "Restart Bluetooth")
        // No hotspot (Wi-Fi off): Bluetooth leads, and its own row says it.
        val bt = screen(expired, wifiOff)
        bt.onImprovAction = { asked += it }
        assertTrue(texts(bt).toString(), "Bluetooth setup timed out" in texts(bt))
        tap(bt, "Restart Bluetooth")
        assertEquals(listOf(WifiStep.Action.START, WifiStep.Action.START), asked)
    }

    @Test fun authorizedShowsItsCountdownOverTheHeading() {
        val allowed = btOn.copy(state = ImprovState.AUTHORIZED, authLeftMs = 119_001)
        val s = screen(allowed, offer)
        assertTrue(texts(s).toString(), texts(s).any { it.contains("allowed for 2:00", ignoreCase = true) })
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
        assertTrue(texts(s).toString(), texts(s).none { it == "Not now" || it == "Choose a network" || it == "Use Bluetooth" })
    }
}
