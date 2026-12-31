package dev.glassworks.radio

import dev.glassworks.s1.frame.S1Agent
import dev.glassworks.s1.radio.RadioHelper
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

    @Test fun anUnknownAnswerIsAskedAgainOnlyOnEntry() {
        var calls = 0
        val d = RadioDefinition(panePrefs.radio, { false }, FixedReadout(null), RunningRadio(), signedIn = { true },
            askThread = { it(if (++calls == 1) ThreadKnown.UNKNOWN else ThreadKnown.THERE) })
        val screen = RadioSetupScreen(Mockup.activity(), host(false), d)
        val card = Card()
        screen.tick(false)
        Mockup.idle()
        repeat(3) { screen.tick(false) }
        assertEquals(1, calls)
        screen.bind(card, entered = true)
        Mockup.idle()
        screen.bind(card, entered = false)
        assertEquals("Join the network you have", card.lit())
        screen.bind(card, entered = true)
        assertEquals(2, calls)
    }

    @Test fun aLateOffDoesNotAdvanceADestroyedActivity() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val d = definition(ThreadKnown.NONE)
        var next = 0
        val screen = RadioSetupScreen(activity.get(), host(false) { next++ }, d)
        val card = Card()
        screen.bind(card, entered = true)
        card.primary!!()
        activity.pause().stop().destroy()
        val end = System.nanoTime() + 10_000_000_000L
        while (d.answering && System.nanoTime() < end) {
            Thread.sleep(10)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
        }
        assertTrue("the radio still finished", d.step.done())
        assertEquals(0, next)
    }

    /** "Join the network you have" asks Home Assistant for it by itself only when the radio has said that it has none: one it has is never replaced. */
    @Test
    fun onlyARadioWithoutANetworkJoinsByItself() {
        for ((initial, asks) in listOf(true to 0, null to 1, false to 1)) {
            var stored = initial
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
            if (initial == null) {
                assertEquals("still waiting for the radio", 0, asked)
                val again = RadioSetupScreen(Mockup.activity(), host(false), d)
                val fresh = Card()
                again.bind(fresh, entered = true)
                stored = false
                repeat(3) { again.bind(fresh, entered = false) }
            }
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
        card.primary!!() // a queued second tap can't take the next step too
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
    fun aSecondContinueWaitsForTheFirstEvenWhenTheStepIsShownAgain() {
        val d = definition()
        var redraws = 0
        val host = object : SetupHost by host(false) {
            override fun redraw() { redraws++ }
        }
        val screen = RadioSetupScreen(Mockup.activity(), host, d)
        val card = Card()
        screen.bind(card, entered = true)
        val tap = card.primary!!
        tap()
        // Another click queued before the button was disabled, then a return from an earlier step.
        tap()
        screen.bind(card, entered = true)
        card.primary!!()
        assertEquals("only the first tap starts applying", 1, redraws)
        assertFalse(d.step.done())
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

    /** A panel whose helper runs [mode] and says [status] of it, on the radio step again with [mode] still picked. */
    private fun runningPanel(mode: RadioMode, status: String): Pair<RadioDefinition, Card> {
        init.props += mapOf(RadioHelper.PROP_SVC_STATE to "running", RadioHelper.PROP_VERSION to "4", RadioHelper.PROP_MODE to mode.id, RadioHelper.PROP_STATUS to status)
        panePrefs.radio.mode = mode.id
        val c = RadioController(S1Agent(init), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = true, log = {}, filesDir = tmp.root).also { it.start() }
        val d = radioDefinition(app, TestReadout(c, prefs)).apply { stepDone = true }
        val card = Card()
        RadioSetupScreen(Mockup.activity(), host(false), d).bind(card, entered = true)
        init.restarts.clear()
        return d to card
    }

    /** Continue on the mode, and the request it makes, through to its answer. */
    private fun Card.goesOn(d: RadioDefinition) {
        primary!!()
        val until = System.currentTimeMillis() + 10_000
        while (d.answering && !d.followUpOpen && System.currentTimeMillis() < until) { Thread.sleep(20); Mockup.idle() }
    }

    @Test
    fun continueOnTheModeThatRunsLeavesTheRadioAlone() {
        for ((mode, status) in listOf(RadioMode.ZIGBEE_TCP to "ok zigbee_tcp: listening", RadioMode.THREAD_ROUTER to "ok thread_router: router Example-Net")) {
            val (d, card) = runningPanel(mode, status)
            val before = HashMap(init.props)
            card.goesOn(d)
            assertTrue("$mode: on to its card", d.followUpOpen)
            assertEquals("$mode: its network stays up", emptyList<String>(), init.restarts)
            assertEquals("$mode: nothing was asked of the radio", before, init.props)
        }
    }

    @Test
    fun anotherModeOrOneThatFailedOrStoppedIsAskedFor() {
        val failed = runningPanel(RadioMode.ZIGBEE_TCP, "error zigbee_tcp: cpcd socket missing").first
        assertEquals("Try restarting the panel. The radio didn't answer.", failed.setFromSetup(RadioMode.ZIGBEE_TCP))
        assertEquals("it failed", listOf(RadioHelper.SERVICE), init.restarts)

        val stopped = runningPanel(RadioMode.ZIGBEE_TCP, "ok zigbee_tcp: listening").first
        init.props[RadioHelper.PROP_SVC_STATE] = "stopped"
        stopped.setFromSetup(RadioMode.ZIGBEE_TCP)
        assertEquals("its helper has stopped", listOf(RadioHelper.SERVICE), init.restarts)

        val off = runningPanel(RadioMode.OFF, "ok off: Aqara radio services stopped, radio idle").first
        // The helper must answer for the new mode. Leaving the old status would poll forever on Robolectric's paused clock.
        init.statusOnRestart = "ok zigbee_tcp: listening"
        assertEquals(null, off.setFromSetup(RadioMode.ZIGBEE_TCP))
        assertEquals("another mode", listOf(RadioHelper.SERVICE), init.restarts)
        assertEquals(RadioMode.ZIGBEE_TCP.id, init.props[RadioHelper.PROP_MODE])
    }

    @Test
    fun aModeStillQueuedIsAskedForAgainAfterIt() {
        // Zigbee runs, and Off is on its way from somewhere else: Continue on Zigbee has to come after it.
        val gate = java.util.concurrent.CountDownLatch(1)
        val hold = java.util.concurrent.atomic.AtomicBoolean(false)
        val base = TestInit(helper = true).apply { props[RadioHelper.PROP_MODE] = RadioMode.ZIGBEE_TCP.id; props[RadioHelper.PROP_STATUS] = "ok zigbee_tcp: listening" }
        val props = object : SysProps by base {
            override fun get(name: String): String { if (hold.get() && Thread.currentThread().name == "s1-radio") gate.await(5, java.util.concurrent.TimeUnit.SECONDS); return base.get(name) }
        }
        panePrefs.radio.mode = RadioMode.ZIGBEE_TCP.id
        val c = RadioController(S1Agent(props), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = false, log = {}, filesDir = tmp.root)
        val applying = java.util.concurrent.CountDownLatch(1)
        val d = RadioDefinition(panePrefs.radio, { false }, TestReadout(c, prefs), RunningRadio(),
            modes = { applying.countDown(); RadioMode.entries.toSet() })
        hold.set(true)
        c.request(RadioMode.OFF.label, "test")
        assertTrue(c.requestPending)
        val zigbee = Thread { d.setFromSetup(RadioMode.ZIGBEE_TCP) }.apply { start() }
        // It must get past the same-mode shortcut and request Zigbee while Off is still pending.
        val requested = applying.await(3, java.util.concurrent.TimeUnit.SECONDS)
        hold.set(false)
        gate.countDown()
        zigbee.join(20_000)
        c.stop()
        assertTrue("setup asked for Zigbee before Off completed", requested)
        assertFalse("the queued choice finished", zigbee.isAlive)
        assertEquals("Zigbee ran after the queued Off", RadioMode.ZIGBEE_TCP, c.mode)
        assertEquals(RadioMode.ZIGBEE_TCP.id, base.props[RadioHelper.PROP_MODE])
    }

    @Test
    fun anotherThreadNetworkStillGoesThroughInTheSameMode() {
        val (d, card) = runningPanel(RadioMode.THREAD_ROUTER, "ok thread_router: router Example-Net")
        card.goesOn(d)
        val network = "0e080000000000010000" // a timestamp only, no key
        fun handedOver() = tmp.root.walk().filter { it.isFile }.map { it.name to it.readText() }.toList()
        val before = handedOver()
        assertEquals(null, d.setDataset(network))
        assertTrue("the helper gets the new network", (handedOver() - before.toSet()).any { it.second == network })
        assertEquals("without a restart", emptyList<String>(), init.restarts)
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

    /** The field for a pasted Thread dataset showed it, its network key too. Emptied and typed in again, it's hidden too. */
    @Test
    fun aPastedThreadDatasetStandsAsDots() {
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) }.flatMap(::all) } ?: emptyList())
        val a = Mockup.activity()
        val section = RadioSectionView(a)
        a.setContentView(section.panel, ViewGroup.LayoutParams(-1, -1))
        section.bind(RadioFollowUp.Facts(
            RadioMode.THREAD_ROUTER, "ok Thread router (repeater): no dataset yet", HelperFacts(true, 4), ZigbeeStack.AQARA,
            true, ThreadRouterState(false, null, null), "http://homeassistant.local:8123", "192.0.2.10",
        ))
        section.previewOpen(dataset = true)
        Mockup.idle()
        val field = all(section.panel).filterIsInstance<android.widget.EditText>().single { it.isShown }
        repeat(2) { dev.glassworks.testing.PasswordDots.check("time ${it + 1}", field) }
    }
}
