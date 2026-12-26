package dev.glassworks.radio

import dev.glassworks.s1.frame.S1Agent
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.glassworks.KioskPrefs
import dev.glassworks.s1.PanePrefs
import dev.glassworks.radio.ui.RadioFollowUp
import dev.glassworks.radio.ui.RadioFollowUp.Action
import dev.glassworks.radio.ui.RadioFollowUp.Request
import dev.glassworks.radio.ui.RadioSectionView
import dev.glassworks.radio.ui.RadioSetupScreen
import dev.glassworks.auth.ThreadKnown
import dev.glassworks.s1.radio.RadioHelper
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.Mockup

/**
 * The radio's own step in setup (#63 round 2, verifier 4bc205dc): it holds until its follow-up's
 * Continue, a preview never reaches the radio or Home Assistant, and setup leaves out the controls that
 * ask first (it has nowhere to ask).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class RadioSetupScreenTest {

    @get:Rule val tmp = TemporaryFolder()

    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = KioskPrefs(app)
    private val panePrefs get() = PanePrefs(app)
    private val init = TestInit()

    private fun definition(thread: ThreadKnown? = null): RadioDefinition {
        val c = RadioController(S1Agent(init), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = true, log = {}, filesDir = tmp.root)
        return radioDefinition(app, TestReadout(c, prefs), thread)
    }

    /** A card that keeps its buttons, so the test can press them. */
    private class Card : SetupCard {
        var title = ""; var primary: (() -> Unit)? = null; var secondary: (() -> Unit)? = null; var view: View? = null; var more = emptyList<Pair<String, String>>()
        override fun more(title: String, items: List<Pair<String, String>>) { more = items }
        override fun title(text: String) { title = text }
        override fun body(text: String?) {}
        override fun status(text: String?, tone: SetupCard.Tone) {}
        override fun qr(url: String?) {}
        override fun content(view: View?) { this.view = view }
        override fun primary(text: String, enabled: Boolean, onClick: () -> Unit) { primary = onClick }
        override fun secondary(text: String?, onClick: () -> Unit) { secondary = if (text == null) null else onClick }
        override fun tightButtons() {}
    }

    private fun host(preview: Boolean, onNext: () -> Unit = {}) = object : SetupHost {
        override val preview = preview
        override fun redraw() {}
        override fun next() = onNext()
    }

    private fun Card.tiles() = (view as ViewGroup).let { g -> (0 until g.childCount).map { g.getChildAt(it) as ChoiceTile } }
    private fun Card.names() = tiles().map { it.name.text.toString() }
    private fun Card.lit() = tiles().single { it.on }.name.text.toString()

    @Test
    fun aFreshPanelIsAskedAboutWhatPeopleOwn() {
        val d = definition(ThreadKnown.THERE)
        var on: Boolean? = null
        val screen = RadioSetupScreen(Mockup.activity(), object : SetupHost by host(false) { override fun picked(v: Boolean) { on = v } }, d)
        val card = Card()
        screen.tick(current = false) // while setup is still at an earlier step
        Mockup.idle()
        screen.bind(card, entered = true)
        assertEquals("Got smart lights or sensors?", card.title)
        assertEquals(listOf("Join the network you have", "Connect new devices here", "Not now"), card.names())
        assertEquals("Join the network you have", card.lit())
        assertEquals(true, on)
        assertEquals("all four by their own names", 4, card.more.size)
    }

    @Test
    fun withoutANetworkNotNowIsTheAnswerThatsThere() {
        val screen = RadioSetupScreen(Mockup.activity(), host(false), definition(ThreadKnown.NONE))
        val card = Card()
        screen.tick(current = false)
        Mockup.idle()
        screen.bind(card, entered = true)
        assertEquals(listOf("Connect new devices here", "Not now"), card.names())
        assertEquals("Not now", card.lit())
    }

    /** Home Assistant answers while the question is up: it moves nothing under a finger. */
    @Test
    fun aLateAnswerDoesntChangeWhatSomebodyPicked() {
        var tell: ((ThreadKnown) -> Unit)? = null
        val c = RadioController(S1Agent(init), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = true, log = {}, filesDir = tmp.root)
        val d = RadioDefinition(panePrefs.radio, { false }, TestReadout(c, prefs), RunningRadio(), signedIn = { true }, askThread = { tell = it })
        for (picks in listOf(false, true)) {
            val screen = RadioSetupScreen(Mockup.activity(), host(false), d)
            val card = Card()
            screen.bind(card, entered = true)
            if (picks) { card.tiles().first { it.name.text.startsWith("Connect new") }.performClick(); screen.bind(card, entered = false) }
            else {
                assertEquals("Not now", card.lit())
                tell!!(ThreadKnown.THERE)
                Mockup.idle()
                screen.bind(card, entered = false)
            }
            assertEquals(if (picks) "Connect new devices here" else "Join the network you have", card.lit())
        }
    }

    /** "Join the network you have" asks Home Assistant for it by itself only when the radio has said that it has none: one it has is never replaced. */
    @Test
    fun onlyARadioWithoutANetworkJoinsByItself() {
        for ((stored, asks) in listOf(true to 0, null to 0, false to 1)) {
            init.props[RadioHelper.PROP_SVC_STATE] = "running"; init.props[RadioHelper.PROP_VERSION] = "4"
            init.props[RadioHelper.PROP_MODE] = RadioMode.THREAD_ROUTER.id
            init.props[RadioHelper.PROP_STATUS] = "ok thread_router: ready to join: waiting for a Thread dataset"
            val c = RadioController(S1Agent(init), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = true, log = {}, filesDir = tmp.root)
            val readout = object : RadioReadout by TestReadout(c, prefs) {
                override fun facts() = RadioFollowUp.Facts(RadioMode.THREAD_ROUTER, "ok thread_router: ready to join", HelperFacts(true, 4), ZigbeeStack.AQARA, stored, null, "http://homeassistant.local:8123", "192.0.2.10")
            }
            var asked = 0
            val join = dev.glassworks.auth.ThreadJoin(dev.glassworks.auth.HaThreadClient { error("not reached") }, dev.glassworks.auth.HaTokenClient(dev.glassworks.auth.UrlConnectionPoster()),
                haBase = { "http://homeassistant.local:8123" }, panelToken = { asked++ }, exec = { })
            val d = RadioDefinition(panePrefs.radio, { false }, readout, RunningRadio(), threadJoin = { join }, signedIn = { true }, askThread = { it(ThreadKnown.THERE) })
            val screen = RadioSetupScreen(Mockup.activity(), host(false), d)
            val card = Card()
            screen.tick(current = false)
            Mockup.idle()
            screen.bind(card, entered = true)
            assertEquals("Join the network you have", card.lit())
            card.primary!!()
            val end = System.nanoTime() + 10_000_000_000L
            while (!d.followUpOpen && System.nanoTime() < end) { Thread.sleep(10); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250)) }
            assertTrue("applied: ${c.statusText()}", d.followUpOpen)
            repeat(3) { screen.bind(card, entered = false) }
            assertEquals("a network is stored: $stored", asks, asked)
        }
    }

    @Test
    fun aModeSettingsChoseIsShownByItsNameAndStays() {
        panePrefs.radio.mode = RadioMode.THREAD.id
        val d = definition(ThreadKnown.THERE)
        val screen = RadioSetupScreen(Mockup.activity(), host(false), d)
        val card = Card()
        screen.bind(card, entered = true)
        assertEquals(dev.glassworks.radio.ui.RadioStep.shortName(RadioMode.THREAD), card.lit())
    }

    @Test
    fun changeTheModeKeepsTheStepUntilItsCardIsClosed() {
        val d = definition()
        panePrefs.radio.mode = RadioMode.ZIGBEE_TCP.id // applied: the controller stores it before the helper answers
        d.followUpOpen = true
        var next = 0
        val screen = RadioSetupScreen(Mockup.activity(), host(false) { next++ }, d)
        val card = Card()
        screen.bind(card, entered = true)
        card.secondary!!() // "Change the mode"
        assertFalse(d.followUpOpen)
        assertFalse(d.step.done()) // before: done, and setup ended on Done
        d.answering = false; d.followUpOpen = true
        screen.bind(card, entered = true)
        card.primary!!() // the follow-up's Continue
        assertTrue(d.step.done())
        assertEquals(1, next)
    }

    @Test
    fun aPreviewsChangeTheModeLeavesTheLiveStepAlone() {
        // Verifier 6d0f2cd7: a preview's tap closed the live follow-up, and setup went to Done.
        val d = definition()
        panePrefs.radio.mode = RadioMode.ZIGBEE_TCP.id
        d.followUpOpen = true // the live setup shows the card
        val screen = RadioSetupScreen(Mockup.activity(), host(true), d)
        val card = Card()
        screen.bind(card, entered = true)
        card.secondary!!() // "Change the mode", in the preview
        assertTrue(d.followUpOpen)
        assertFalse(d.answering)
        assertFalse(d.step.done())
    }

    @Test
    fun aPreviewDoesntPollTheHelper() {
        // Verifier 6d0f2cd7 / 72dfae7d: the follow-up's 2 s tick asked the controller to refresh, also in a preview.
        val c = RadioController(S1Agent(init), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = true, log = {}, filesDir = tmp.root)
        var asked = 0
        val readout = object : RadioReadout by TestReadout(c, prefs) {
            override fun controller(): RadioController? { asked++; return c }
        }
        val d = radioDefinition(app, readout)
        panePrefs.radio.mode = RadioMode.ZIGBEE_TCP.id
        val preview = RadioSetupScreen(Mockup.activity(), host(true), d)
        val card = Card()
        preview.bind(card, entered = true)
        card.primary!!() // Continue in the preview: on to the follow-up, nothing applied
        asked = 0
        repeat(3) { preview.tick(current = true) }
        assertEquals(0, asked)
        // The live screen does refresh it.
        d.followUpOpen = true
        val live = RadioSetupScreen(Mockup.activity(), host(false), d)
        live.bind(card, entered = true)
        live.tick(current = true)
        assertTrue(asked > 0)
    }

    @Test
    fun continueHoldsTheStepWhileTheRadioApplies() {
        val d = definition()
        val screen = RadioSetupScreen(Mockup.activity(), host(false), d)
        val card = Card()
        screen.bind(card, entered = true)
        card.primary!!() // Continue on the mode: the request runs on its thread
        panePrefs.radio.mode = RadioMode.ZIGBEE_TCP.id // stored before the helper's answer
        assertFalse(d.step.done()) // before: the 2 s tick read this as done and showed Done
    }

    @Test
    fun aPreviewNeverReachesTheRadioOrHomeAssistant() {
        val d = definition()
        val screen = RadioSetupScreen(Mockup.activity(), host(true), d)
        val before = HashMap(init.props)
        val answers = ArrayList<String?>()
        for (r in listOf(Request.Act(Action.THREAD_JOIN_HA), Request.Act(Action.THREAD_LEAVE), Request.Act(Action.ROUTER_JOIN),
            Request.Act(Action.ROUTER_LEAVE), Request.Stack(ZigbeeStack.SISDK), Request.Mode(RadioMode.THREAD))) {
            screen.section.onRun!!(r) { answers += it }
        }
        assertEquals(List(6) { RadioSetupScreen.PREVIEW_INERT }, answers)
        assertEquals(RadioSetupScreen.PREVIEW_INERT, screen.section.onDataset!!("0e080000000000010000"))
        assertEquals(before, init.props) // no property, no service, nothing
        assertFalse(dev.glassworks.auth.HaAuth.threadJoin.state.let { it is dev.glassworks.auth.ThreadJoin.State.Working })
        // ... and the setup step itself stays as it was.
        assertFalse(d.answering)
    }

    @Test
    fun setupLeavesOutTheControlsThatAskFirst() {
        fun shownTexts(v: View): List<String> = buildList {
            fun walk(x: View) {
                if (x is TextView && x.isShown) add(x.text.toString())
                if (x is ViewGroup) for (i in 0 until x.childCount) walk(x.getChildAt(i))
            }
            walk(v)
        }
        val facts = RadioFollowUp.Facts(
            RadioMode.ZIGBEE_TCP, "ok Zigbee coordinator (TCP): listening on :6638", HelperFacts(true, 4), ZigbeeStack.AQARA,
            null, null, "http://homeassistant.local:8123", "192.0.2.10",
        )
        val a = Mockup.activity()
        val inSetup = RadioSectionView(a)
        a.setContentView(inSetup.panel, ViewGroup.LayoutParams(-1, -1))
        inSetup.bind(facts)
        Mockup.idle()
        assertFalse(shownTexts(inSetup.panel).any { it.startsWith("Silicon Labs") }) // the stack asks first
        val b = Mockup.activity()
        val inSettings = RadioSectionView(b).apply { onAsk = { _, _ -> } }
        b.setContentView(inSettings.panel, ViewGroup.LayoutParams(-1, -1))
        inSettings.bind(facts)
        Mockup.idle()
        assertTrue(shownTexts(inSettings.panel).any { it.startsWith("Silicon Labs") })
    }
}
