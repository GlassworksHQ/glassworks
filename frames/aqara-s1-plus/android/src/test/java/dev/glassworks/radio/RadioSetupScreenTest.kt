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
        var title = ""; var primary: (() -> Unit)? = null; var secondary: (() -> Unit)? = null; var view: View? = null; var more = emptyList<Pair<String, String>>(); var waiting = false; var go = ""; var enabled = true; var status: String? = null; var quiet: String? = null
        override fun more(title: String, items: List<Pair<String, String>>) { more = items }
        override fun title(text: String) { title = text; secondary = null; quiet = null; status = null }
        override fun body(text: String?) {}
        override fun status(text: String?, tone: SetupCard.Tone) { status = text }
        override fun qr(url: String?) {}
        override fun content(view: View?) { this.view = view }
        override fun primary(text: String, enabled: Boolean, onClick: () -> Unit) { primary = onClick; waiting = false; go = text; this.enabled = enabled }
        override fun notYet(text: String) { primary = null; waiting = true }
        override fun secondary(text: String?, onClick: () -> Unit) { quiet = text; secondary = if (text == null) null else onClick }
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
    private fun below(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) }.flatMap(::below) } ?: emptyList())
    /** Zigbee and Thread, where there are both to tap. */
    private fun Card.halves() = tiles().flatMap { t -> below(t).filter { it !== t && it.isClickable && it.visibility == View.VISIBLE } }.map { it as TextView }.associateBy { it.text.toString() }
    private fun Card.half() = halves().values.singleOrNull { it.isSelected }?.text?.toString()
    private fun Card.pick(name: String, half: String? = null) { tiles().first { it.name.text.toString() == name }.performClick(); half?.let { halves().getValue(it).performClick() } }

    /** Until the radio's request is through. */
    private fun settle(until: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000L
        while (!until() && System.nanoTime() < end) { Thread.sleep(10); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)) }
        assertTrue("still waiting", until())
    }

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
        assertEquals("nobody guesses what somebody owns", "Not now", card.lit())
        assertEquals(false, on)
        assertEquals(emptySet<String>(), card.halves().keys)
        assertEquals("all four by their own names", listOf("Zigbee repeater", "Thread repeater", "Zigbee coordinator", "Thread border router"), card.more.map { it.first })
        assertFalse("all four are here now", card.more.any { "Settings" in it.second })
        card.pick("Join the network you have")
        assertEquals("its tile lands on the stack", true, on)
    }

    @Test
    fun withoutANetworkOnlyJoinsThreadHalfIsHidden() {
        val screen = RadioSetupScreen(Mockup.activity(), host(false), definition(ThreadKnown.NONE))
        val card = Card()
        screen.tick(current = false)
        Mockup.idle()
        screen.bind(card, entered = true)
        assertEquals(listOf("Join the network you have", "Connect new devices here", "Not now"), card.names())
        assertEquals("Not now", card.lit())
        card.pick("Join the network you have")
        screen.bind(card, entered = false)
        assertEquals("no choice of one", emptySet<String>(), card.halves().keys)
        assertTrue(below(card.view!!).any { it is TextView && it.text.toString() == "Zigbee: Makes this panel a Zigbee repeater." })
        assertFalse(card.waiting)
        card.pick("Connect new devices here")
        assertEquals(setOf("Zigbee", "Thread"), card.halves().keys)
    }

    /** Every choice, with the radio as it's asked before and after Continue. */
    @Test
    fun nothingReachesTheRadioBeforeContinueAndThenTheSameFiveModes() {
        val ways = listOf(
            Triple("Join the network you have", "Zigbee", RadioMode.ZIGBEE_ROUTER), Triple("Join the network you have", "Thread", RadioMode.THREAD_ROUTER),
            Triple("Connect new devices here", "Zigbee", RadioMode.ZIGBEE_TCP), Triple("Connect new devices here", "Thread", RadioMode.THREAD),
        )
        for ((name, half, mode) in ways) {
            val (d, _) = runningPanel(RadioMode.OFF, "ok off: Aqara radio services stopped, radio idle")
            val card = Card()
            val screen = RadioSetupScreen(Mockup.activity(), host(false), d)
            screen.bind(card, entered = true)
            val before = HashMap(init.props)
            card.pick(name)
            screen.bind(card, entered = false)
            assertTrue("$name waits for Zigbee or Thread", card.waiting)
            assertEquals(null, card.half())
            card.pick(name, half)
            screen.bind(card, entered = false)
            assertFalse(card.waiting)
            assertEquals(half, card.half())
            card.tiles().first { it.on }.performClick()
            assertEquals("a tap on the same choice undoes nothing", half, card.half())
            assertEquals("$name, $half: not before Continue", before, HashMap(init.props))
            assertEquals(emptyList<String>(), init.restarts)
            init.statusOnRestart = "ok ${mode.id}: fine"
            card.primary!!()
            settle { d.followUpOpen }
            assertEquals(mode.id, init.props[RadioHelper.PROP_MODE])
        }
    }

    /** Setup again on a panel whose radio has a role. */
    @Test
    fun theRoleThePanelHasStaysUnlessAnotherIsPicked() {
        for ((mode, name, half) in listOf(
            Triple(RadioMode.ZIGBEE_ROUTER, "Join the network you have", "Zigbee"), Triple(RadioMode.THREAD_ROUTER, "Join the network you have", "Thread"),
            Triple(RadioMode.ZIGBEE_TCP, "Connect new devices here", "Zigbee"), Triple(RadioMode.THREAD, "Connect new devices here", "Thread"),
        )) for (status in listOf("ok ${mode.id}: fine", "error ${mode.id}: cpcd socket missing")) {
            val (d, _) = runningPanel(mode, status)
            var next = 0
            val card = Card()
            val screen = RadioSetupScreen(Mockup.activity(), host(false) { next++ }, d)
            screen.bind(card, entered = true)
            assertEquals(name, card.lit())
            assertEquals(half, card.half())
            // Somewhere else and back: as it was.
            card.pick("Not now"); card.pick(name)
            assertEquals(half, card.half())
            card.pick("Not now")
            screen.bind(card, entered = false)
            val before = HashMap(init.props)
            card.primary!!()
            assertEquals("$mode: on to the next step", 1, next)
            assertTrue(d.step.done())
            assertEquals("$mode, $status: nothing was asked of the radio", before, HashMap(init.props))
            assertEquals(emptyList<String>(), init.restarts)
            assertEquals(mode.id, panePrefs.radio.mode)
        }
    }

    /** Beside "Try again" stands "Turn off", which does that. "Not now" in the list leaves even what just failed: Settings says what's wrong. */
    @Test
    fun afterAFailedTryOnlyTurnOffTurnsItOff() {
        for (off in listOf(true, false)) {
            val (d, _) = runningPanel(RadioMode.OFF, "ok off: radio idle")
            d.stepDone = false
            val card = Card()
            var next = 0
            val screen = RadioSetupScreen(Mockup.activity(), host(false) { next++ }, d)
            screen.bind(card, entered = true)
            screen.tries(card, "Connect new devices here", "Zigbee", "error zigbee_tcp: cpcd socket missing") { card.secondary != null }
            assertEquals("Try again" to "Turn off", card.go to card.quiet)
            val before = HashMap(init.props)
            init.statusOnRestart = "ok off: radio idle"
            if (off) {
                card.secondary!!()
                screen.bind(card, entered = false)
                assertEquals("Turning the radio off…", card.go)
                settle { next == 1 }
                assertEquals("off", init.props[RadioHelper.PROP_MODE])
            } else {
                screen.notNow(card)
                assertEquals("at once", 1, next)
                assertEquals(before, HashMap(init.props))
            }
            assertTrue(d.step.done())
        }
    }

    /** "Turn off" that fails is what "Try again" does again. */
    @Test
    fun tryAgainAsksForWhatFailed() {
        val (d, _) = runningPanel(RadioMode.THREAD, "ok thread: otbr-agent running")
        val card = Card()
        val screen = RadioSetupScreen(Mockup.activity(), host(false), d)
        screen.bind(card, entered = true)
        screen.tries(card, "Connect new devices here", "Zigbee", "error zigbee_tcp: cpcd socket missing") { card.secondary != null }
        init.statusOnRestart = "error off: services still running"
        card.secondary!!()
        settle { screen.bind(card, entered = false); card.go == "Try again" }
        assertEquals("one way to turn it off is enough", null, card.quiet)
        init.statusOnRestart = "ok off: radio idle"
        card.primary!!()
        settle { d.step.done() && !d.answering }
        assertEquals("off", init.props[RadioHelper.PROP_MODE])
    }

    /** A frame that runs a mode it doesn't offer any longer. */
    @Test
    fun aModeWithNoChoiceOfItsOwnPicksNothing() {
        init.props += mapOf(RadioHelper.PROP_SVC_STATE to "running", RadioHelper.PROP_VERSION to "4", RadioHelper.PROP_MODE to "zigbee_router", RadioHelper.PROP_STATUS to "ok zigbee_router: joined")
        panePrefs.radio.mode = RadioMode.ZIGBEE_ROUTER.id
        var offered = setOf(RadioMode.OFF, RadioMode.ZIGBEE_TCP)
        val modes = { offered } // the app gives the controller and the definition the same ones
        val c = RadioController(S1Agent(init), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = true, log = {}, filesDir = tmp.root, supportedModes = modes)
        val d = RadioDefinition(panePrefs.radio, { false }, TestReadout(c, prefs), RunningRadio(), signedIn = { false }, modes = modes)
        val card = Card()
        val screen = RadioSetupScreen(Mockup.activity(), host(false), d)
        screen.bind(card, entered = true)
        assertEquals("Off stands in for it", RadioMode.OFF, c.mode)
        assertEquals(emptyList<ChoiceTile>(), card.tiles().filter { it.on })
        assertTrue(card.waiting)
        card.pick("Not now")
        screen.bind(card, entered = false)
        val before = HashMap(init.props)
        card.primary!!()
        assertTrue(d.step.done())
        assertEquals(RadioMode.ZIGBEE_ROUTER.id, panePrefs.radio.mode)
        assertEquals("nothing was asked of the radio", before, HashMap(init.props))
        // The agent answers: the role is back, and the step shows it.
        offered = RadioMode.entries.toSet()
        c.refresh()
        assertEquals(RadioMode.ZIGBEE_ROUTER, c.mode)
        screen.bind(card, entered = true)
        assertEquals("Join the network you have" to "Zigbee", card.lit() to card.half())
    }

    /** Continue on [name] and [half] of a fresh step, until the radio has said [status] of it. */
    private fun RadioSetupScreen.tries(card: Card, name: String, half: String, status: String, over: () -> Boolean) {
        card.pick(name, half)
        bind(card, entered = false)
        init.statusOnRestart = status
        card.primary!!()
        settle { bind(card, entered = false); over() }
    }

    private fun RadioSetupScreen.notNow(card: Card) {
        card.pick("Not now")
        bind(card, entered = false)
        card.primary!!()
    }

    /** Panel, Kiln and Home Assistant at once, on a radio that's busy with something else from [stall] until it [goesOn]. */
    private inner class Busy(mode: RadioMode = RadioMode.OFF) {
        val base = TestInit(helper = true).apply { props += mapOf(RadioHelper.PROP_MODE to mode.id, RadioHelper.PROP_STATUS to "ok ${mode.id}: fine") }
        private val gate = java.util.concurrent.CountDownLatch(1)
        val reached = java.util.concurrent.CountDownLatch(1)
        /** The mode that takes a while to start. */
        var slow = ""
        private val props = object : SysProps by base {
            override fun set(name: String, value: String) { base.set(name, value); if (name == RadioHelper.PROP_MODE) base.statusOnRestart = "${if (value == slow) "applying" else "ok"} $value: fine" }
        }
        val c = RadioController(S1Agent(props), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = false, log = {}, filesDir = tmp.root)
        val d: RadioDefinition
        val card = Card()
        val screen: RadioSetupScreen
        init {
            panePrefs.radio.mode = mode.id
            d = radioDefinition(app, TestReadout(c, prefs)).apply { acceptMs = 200; stepDone = false }
            screen = RadioSetupScreen(Mockup.activity(), host(false), d)
            screen.bind(card, entered = true)
        }
        fun stall() { c.afterPending { reached.countDown(); gate.await(10, java.util.concurrent.TimeUnit.SECONDS) }; reached.await() }
        /** The panel's own try, given up after a while: the radio never got to it. */
        fun timesOut(name: String, half: String) {
            stall()
            card.pick(name, half)
            screen.bind(card, entered = false)
            card.primary!!()
            hasOne()
            settle { screen.bind(card, entered = false); card.secondary != null }
        }
        /** A request stands in its queue. */
        fun hasOne() { val end = System.nanoTime() + 5_000_000_000L; while (!c.requestPending) { assertTrue(System.nanoTime() < end); Thread.sleep(10) } }
        fun goesOn() {
            gate.countDown()
            val end = System.nanoTime() + 10_000_000_000L
            while (c.requestPending) { assertTrue(System.nanoTime() < end); Thread.sleep(10) }
        }
        fun stays(mode: RadioMode) {
            goesOn()
            assertTrue(d.step.done())
            assertEquals(mode.id, panePrefs.radio.mode)
            assertEquals(mode.id, base.props[RadioHelper.PROP_MODE])
            c.stop()
        }
    }

    private fun RadioDefinition.kiln(mode: RadioMode) = step.ops.getValue("set_mode").run(org.json.JSONObject().put("mode", mode.id))

    @Test
    fun notNowWhileKilnSetsAModeLeavesIt() {
        val b = Busy()
        b.stall()
        b.d.acceptMs = 10_000
        val kiln = Thread { b.d.kiln(RadioMode.THREAD) }.apply { start() }
        b.hasOne()
        b.screen.notNow(b.card)
        b.goesOn()
        kiln.join(10_000)
        b.stays(RadioMode.THREAD)
    }

    /** It works, then another one comes to nothing: the one that works stays, and what was given up never happens. */
    @Test
    fun notNowAfterATimedOutSwitchKeepsTheRoleThatWorks() {
        val b = Busy(RadioMode.THREAD)
        b.timesOut("Join the network you have", "Zigbee")
        b.screen.notNow(b.card)
        b.stays(RadioMode.THREAD)
    }

    /** On a panel that is off: the mode comes just before, and just after the tap. */
    @Test
    fun notNowLeavesWhatHomeAssistantSetsAtTheSameMoment() {
        for (before in listOf(true, false)) {
            val b = Busy()
            b.stall()
            if (before) b.c.request(RadioMode.THREAD.label, "Home Assistant")
            b.screen.notNow(b.card)
            if (!before) b.c.request(RadioMode.THREAD.label, "Home Assistant")
            b.stays(RadioMode.THREAD)
        }
    }

    @Test
    fun notNowAfterATimedOutTryLeavesWhatHomeAssistantQueuedBehindIt() {
        val b = Busy()
        b.timesOut("Connect new devices here", "Zigbee")
        b.c.request(RadioMode.THREAD.label, "Home Assistant")
        b.screen.notNow(b.card)
        b.stays(RadioMode.THREAD)
    }

    /** Kiln answers the step for a panel that stands at an error, or at the card of the mode before. */
    @Test
    fun kilnsModeAnswersTheStepWhateverIsOpenHere() {
        for (works in listOf(true, false)) {
            val (d, _) = runningPanel(RadioMode.OFF, "ok off: radio idle")
            val card = Card()
            val screen = RadioSetupScreen(Mockup.activity(), host(false), d)
            screen.bind(card, entered = true)
            screen.tries(card, "Connect new devices here", "Zigbee", if (works) "ok zigbee_tcp: listening" else "error zigbee_tcp: cpcd socket missing") { d.followUpOpen || card.secondary != null }
            assertFalse(d.step.done())
            init.statusOnRestart = "ok thread: otbr-agent running"
            assertEquals(null, d.kiln(RadioMode.THREAD))
            assertTrue(d.step.done())
            assertTrue(d.step.channelState()!!.getBoolean("answered"))
        }
    }

    /** "Not now" in Kiln, whatever is open here and whatever the radio does. */
    @Test
    fun notNowInKilnAnswersTheStepAndAsksNothing() {
        fun RadioDefinition.answer() = step.ops.getValue("answer").run(org.json.JSONObject())
        for ((mode, status) in listOf(RadioMode.OFF to "ok off: radio idle", RadioMode.THREAD to "ok thread: fine", RadioMode.THREAD to "error thread: otbr-agent stopped")) {
            val (d, _) = runningPanel(mode, status)
            d.stepDone = false
            d.answering = true
            d.followUpOpen = true
            val before = HashMap(init.props)
            assertEquals(null, d.answer())
            assertTrue(d.step.done())
            assertTrue(d.step.channelState()!!.getBoolean("answered"))
            assertEquals(before, HashMap(init.props))
            assertEquals(emptyList<String>(), init.restarts)
            assertEquals(mode.id, panePrefs.radio.mode)
        }
        // While Home Assistant's mode is still on its way.
        val b = Busy()
        b.stall()
        b.c.request(RadioMode.THREAD.label, "Home Assistant")
        assertEquals(null, b.d.answer())
        b.stays(RadioMode.THREAD)
    }

    private fun setupThreadEnds() {
        val end = System.nanoTime() + 10_000_000_000L
        while (Thread.getAllStackTraces().keys.any { it.name == "s1-setup-radio" }) { assertTrue(System.nanoTime() < end); Thread.sleep(10) }
    }

    /** The radio has it, and is slow with it: that's no "didn't answer", as it changes. */
    @Test
    fun whatTheRadioHasTakenIsWaitedFor() {
        val base = TestInit(helper = true).apply { props += mapOf(RadioHelper.PROP_MODE to "off", RadioHelper.PROP_STATUS to "ok off: radio idle"); statusOnRestart = "ok zigbee_tcp: listening" }
        val gate = java.util.concurrent.CountDownLatch(1)
        val props = object : SysProps by base {
            override fun set(name: String, value: String) { if (value == "zigbee_tcp") gate.await(10, java.util.concurrent.TimeUnit.SECONDS); base.set(name, value) }
        }
        val c = RadioController(S1Agent(props), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = false, log = {}, filesDir = tmp.root)
        val d = radioDefinition(app, TestReadout(c, prefs)).apply { acceptMs = 100 }
        var said: String? = "nothing yet"
        val asks = Thread { said = d.setFromSetup(RadioMode.ZIGBEE_TCP) }.apply { start() }
        Thread.sleep(400) // well past it
        assertEquals("nothing yet", said)
        gate.countDown()
        asks.join(10_000)
        c.stop()
        assertEquals(null, said)
        assertEquals(RadioMode.ZIGBEE_TCP, c.mode)
    }

    /** The panel's choice came right after Kiln's and is what runs: Kiln isn't told that its own is on, and the panel's goes on. */
    @Test
    fun aModeThatWasReplacedIsNoSuccess() {
        val b = Busy()
        b.stall()
        b.slow = "thread"
        b.d.acceptMs = 10_000
        var said: String? = null
        val kiln = Thread { said = b.d.kiln(RadioMode.THREAD) }.apply { start() }
        b.hasOne()
        b.card.pick("Connect new devices here", "Zigbee")
        b.screen.bind(b.card, entered = false)
        b.card.primary!!()
        Thread.sleep(300) // it stands behind Kiln's now
        b.goesOn()
        kiln.join(15_000)
        assertEquals(RadioMode.ZIGBEE_TCP, b.c.mode)
        assertEquals("Zigbee coordinator is on", said)
        settle { b.screen.bind(b.card, entered = false); b.d.followUpOpen }
        b.c.stop()
    }

    /** As decided: a stored mode is an answer, also one that failed. Settings says what's wrong, and Kiln has said so itself. */
    @Test
    fun aFailedTryCountsAsAnsweredAfterARestartAndFromKiln() {
        for (kiln in listOf(true, false)) {
            val (d, _) = runningPanel(RadioMode.OFF, "ok off: radio idle")
            panePrefs.radio.mode = null
            d.stepDone = false
            init.statusOnRestart = "error zigbee_tcp: cpcd socket missing"
            if (kiln) {
                assertTrue(d.kiln(RadioMode.ZIGBEE_TCP)!!.isNotEmpty())
                assertTrue(d.step.done() && d.step.channelState()!!.getBoolean("answered"))
                continue
            }
            val card = Card()
            RadioSetupScreen(Mockup.activity(), host(false), d).apply {
                bind(card, entered = true)
                tries(card, "Connect new devices here", "Zigbee", "error zigbee_tcp: cpcd socket missing") { card.secondary != null }
            }
            assertFalse("not while it stands there", d.step.done())
            assertTrue("after a restart", radioDefinition(app, TestReadout(running, prefs)).step.done())
        }
    }

    /** The radio never got to it: said as soon as that's known, not when everything would have timed out. */
    @Test
    fun aRequestNobodyTookIsOverAtOnce() {
        val b = Busy()
        b.stall()
        b.card.pick("Connect new devices here", "Zigbee")
        b.screen.bind(b.card, entered = false)
        b.card.primary!!()
        setupThreadEnds()
        later(300)
        b.screen.bind(b.card, entered = false)
        assertEquals("Try again" to "Try again in a moment. The radio didn't answer in time.", b.card.go to b.card.status)
        b.goesOn()
        b.c.stop()
    }

    /** Android makes the screen again under an error: it's still there, with both ways on. "Not now" is one, also where it's picked already. */
    @Test
    fun aFailureStaysOnANewScreenUntilSomethingIsPicked() {
        val (d, _) = runningPanel(RadioMode.OFF, "ok off: radio idle")
        val card = Card()
        RadioSetupScreen(Mockup.activity(), host(false), d).apply {
            bind(card, entered = true)
            tries(card, "Connect new devices here", "Zigbee", "error zigbee_tcp: cpcd socket missing") { card.secondary != null }
        }
        val again = Card()
        val second = RadioSetupScreen(Mockup.activity(), host(false), d)
        second.bind(again, entered = true)
        assertEquals(listOf("Try again", "Turn off", card.status), listOf(again.go, again.quiet, again.status))
        assertEquals("Connect new devices here" to "Zigbee", again.lit() to again.half())
        init.statusOnRestart = "error off: services still running"
        again.secondary!!()
        settle { second.bind(again, entered = false); again.go == "Try again" }
        var next = 0
        val third = RadioSetupScreen(Mockup.activity(), host(false) { next++ }, d)
        third.bind(again, entered = true)
        assertEquals("picked already, as the radio is Off as far as it knows", "Not now" to "Try again", again.lit() to again.go)
        val before = init.restarts.size
        again.pick("Not now")
        third.bind(again, entered = false)
        assertEquals("Continue" to null, again.go to again.status)
        again.primary!!()
        assertEquals(1, next)
        assertEquals("the radio isn't asked", before, init.restarts.size)
        RadioSetupScreen(Mockup.activity(), host(false), d).bind(again, entered = true)
        assertEquals("it's over", "Continue", again.go)
    }

    /** Given up, it isn't refused later either: Settings and Home Assistant would show that as the radio's status. */
    @Test
    fun aRequestThatWasGivenUpLeavesTheStatusAlone() {
        val base = TestInit() // no helper: anything but Off is refused
        val gate = java.util.concurrent.CountDownLatch(1)
        val c = RadioController(S1Agent(base), load = { null }, store = {}, inline = false, log = {}, filesDir = tmp.root)
        c.start()
        val end = System.nanoTime() + 5_000_000_000L
        while (!c.statusText().startsWith("Off:")) { assertTrue(System.nanoTime() < end); Thread.sleep(10) }
        val status = c.statusText()
        c.afterPending { gate.await(10, java.util.concurrent.TimeUnit.SECONDS) }
        val d = radioDefinition(app, TestReadout(c, prefs)).apply { acceptMs = 100 }
        assertEquals("Try again in a moment. The radio didn't answer in time.", d.setFromSetup(RadioMode.ZIGBEE_TCP))
        gate.countDown()
        while (c.requestPending) { assertTrue(System.nanoTime() < end); Thread.sleep(10) }
        assertEquals(status, c.statusText())
        c.stop()
    }

    /** A definition whose setup thread stands still at its first request until [gate] opens. */
    private fun held(gate: java.util.concurrent.CountDownLatch): RadioDefinition {
        runningPanel(RadioMode.OFF, "ok off: radio idle")
        val first = java.util.concurrent.atomic.AtomicBoolean(true)
        return RadioDefinition(panePrefs.radio, { false }, TestReadout(running, prefs), RunningRadio(), signedIn = { false }, modes = {
            if (Thread.currentThread().name == "s1-setup-radio" && first.getAndSet(false)) { gate.await(10, java.util.concurrent.TimeUnit.SECONDS) }
            RadioMode.entries.toSet()
        })
    }
    private fun later(ms: Long) = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))

    /** Time's up with the request still on its way: it's given up, and the next one waits for its thread to end. */
    @Test
    fun aTryThatTimedOutDoesNothingLater() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val d = held(gate)
        val card = Card()
        val screen = RadioSetupScreen(Mockup.activity(), host(false), d)
        screen.bind(card, entered = true)
        init.statusOnRestart = "ok zigbee_tcp: listening"
        card.pick("Connect new devices here", "Thread")
        screen.bind(card, entered = false)
        card.primary!!()
        later(RadioSetupScreen.BUDGET_MS + 500)
        screen.bind(card, entered = false)
        assertEquals("Try again", card.go)
        card.pick("Connect new devices here", "Zigbee")
        screen.bind(card, entered = false)
        card.primary!!()
        Thread.sleep(200)
        assertEquals("one at a time", emptyList<String>(), init.restarts)
        gate.countDown()
        settle { d.followUpOpen }
        assertEquals("only the second", listOf(RadioHelper.SERVICE), init.restarts)
        assertEquals("zigbee_tcp", init.props[RadioHelper.PROP_MODE])
    }

    @Test
    fun aRadioThatWasStoppedIsNoSuccess() {
        // Its thread refuses the request, as when the app's service ends while setup is open.
        val c = RadioController(S1Agent(init), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = false, log = {}, filesDir = tmp.root)
        c.stop()
        val d = radioDefinition(app, TestReadout(c, prefs))
        val card = Card()
        val screen = RadioSetupScreen(Mockup.activity(), host(false), d)
        screen.bind(card, entered = true)
        screen.tries(card, "Connect new devices here", "Zigbee", "") { card.secondary != null }
        assertEquals(RadioSetupScreen.DIDNT_ANSWER, card.status)
        assertFalse(d.followUpOpen)
    }

    @Test
    fun aScreenThatIsGoneStopsLooking() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val d = held(gate)
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val card = Card()
        RadioSetupScreen(activity.get(), host(false), d).apply {
            bind(card, entered = true)
            card.pick("Connect new devices here", "Zigbee")
            bind(card, entered = false)
        }
        card.primary!!()
        activity.pause().stop().destroy()
        later(300)
        val next = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).nextScheduledTaskTime
        gate.countDown()
        assertEquals("nothing is planned for it", java.time.Duration.ZERO, next)
    }

    /** Two quick taps on it take one step. */
    @Test
    fun notNowTwiceGoesOnOnce() {
        for (preview in listOf(false, true)) {
            val (d, _) = runningPanel(RadioMode.THREAD, "ok thread: fine")
            var next = 0
            val card = Card()
            val screen = RadioSetupScreen(Mockup.activity(), host(preview) { next++ }, d)
            screen.bind(card, entered = true)
            card.pick("Not now")
            screen.bind(card, entered = false)
            val tap = card.primary!!
            tap()
            screen.bind(card, entered = false) // drawn once more before setup moves on
            tap()
            assertEquals(1, next)
        }
    }

    /** Android makes the activity again while the radio applies: the new screen goes on with it, and shows how it went. */
    @Test
    fun aNewScreenShowsWhatTheLastOneBegan() {
        for (works in listOf(true, false)) {
            runningPanel(RadioMode.OFF, "ok off: radio idle")
            val gate = java.util.concurrent.CountDownLatch(1)
            val c = RadioController(S1Agent(init), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = true, log = {}, filesDir = tmp.root).also { it.start() }
            val d = RadioDefinition(panePrefs.radio, { false }, TestReadout(c, prefs), RunningRadio(), signedIn = { false },
                modes = { if (Thread.currentThread().name == "s1-setup-radio") gate.await(10, java.util.concurrent.TimeUnit.SECONDS); RadioMode.entries.toSet() })
            init.restarts.clear()
            val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
            val card = Card()
            RadioSetupScreen(activity.get(), host(false), d).apply {
                bind(card, entered = true)
                card.pick("Connect new devices here", "Zigbee")
                bind(card, entered = false)
            }
            init.statusOnRestart = if (works) "ok zigbee_tcp: listening" else "error zigbee_tcp: cpcd socket missing"
            card.primary!!()
            activity.pause().stop().destroy()
            val next = Card()
            val screen = RadioSetupScreen(Mockup.activity(), host(false), d)
            screen.bind(next, entered = true)
            assertEquals("Turning it on", next.go)
            assertFalse("no second Continue", next.enabled)
            assertEquals("Connect new devices here" to "Zigbee", next.lit() to next.half())
            next.primary!!()
            gate.countDown()
            settle { screen.bind(next, entered = false); next.go != "Turning it on" }
            assertEquals("asked once", listOf(RadioHelper.SERVICE), init.restarts)
            if (works) { assertTrue(d.followUpOpen); assertEquals("Continue", next.go) }
            else { assertEquals("Try again", next.go); assertTrue(next.status!!.isNotEmpty()) }
        }
    }

    /** It was over before the new screen came: that shows how it went at once. */
    @Test
    fun aNewScreenThatComesLateShowsTheAnswerAtOnce() {
        for (works in listOf(true, false)) {
            val (d, _) = runningPanel(RadioMode.OFF, "ok off: radio idle")
            val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
            val card = Card()
            val screen = RadioSetupScreen(activity.get(), host(false), d)
            screen.bind(card, entered = true)
            card.pick("Connect new devices here", "Zigbee")
            screen.bind(card, entered = false)
            init.statusOnRestart = if (works) "ok zigbee_tcp: listening" else "error zigbee_tcp: cpcd socket missing"
            card.primary!!()
            activity.pause().stop().destroy()
            val end = System.nanoTime() + 10_000_000_000L
            while (Thread.getAllStackTraces().keys.any { it.name == "s1-setup-radio" } && System.nanoTime() < end) Thread.sleep(10)
            val fresh = Card()
            RadioSetupScreen(Mockup.activity(), host(false), d).bind(fresh, entered = true)
            assertEquals(if (works) "Continue" else "Try again", fresh.go)
            assertEquals(works, d.followUpOpen)
        }
    }

    /** Nothing is left to try again. */
    @Test
    fun anotherPickAfterAFailureIsAFreshQuestion() {
        val (d, _) = runningPanel(RadioMode.OFF, "ok off: radio idle")
        val card = Card()
        val screen = RadioSetupScreen(Mockup.activity(), host(false), d)
        screen.bind(card, entered = true)
        screen.tries(card, "Connect new devices here", "Zigbee", "error zigbee_tcp: cpcd socket missing") { card.secondary != null }
        assertEquals("Try again", card.go)
        card.pick("Not now")
        screen.bind(card, entered = false)
        assertEquals("Continue", card.go)
        assertEquals(null, card.secondary)
        assertEquals(null, card.status)
    }

    /** With only one to join the line that names it stands under the tile's own, not on it. */
    @Test
    fun aLineOnItsOwnHasRoomOverIt() {
        val screen = RadioSetupScreen(Mockup.activity(), host(false), definition(ThreadKnown.NONE))
        val card = Card()
        screen.tick(current = false)
        Mockup.idle()
        screen.bind(card, entered = true)
        card.pick("Join the network you have")
        val root = card.view as ViewGroup
        root.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        fun top(v: View) = android.graphics.Rect(0, 0, v.width, v.height).also { root.offsetDescendantRectToMyCoords(v, it) }.top
        val over = card.tiles()[0].line
        val own = below(root).single { it is TextView && it.text.startsWith("Zigbee: ") } as TextView
        val gap = top(own) + own.paddingTop - (top(over) + over.layout.height)
        assertTrue("$gap px between them", gap >= 5 * root.resources.displayMetrics.density)
    }

    /** Home Assistant answers while the question is up: it moves nothing under a finger. */
    @Test
    fun aLateAnswerDoesntChangeWhatSomebodyPicked() {
        var tell: ((ThreadKnown) -> Unit)? = null
        val c = RadioController(S1Agent(init), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = true, log = {}, filesDir = tmp.root)
        for (half in listOf("Zigbee", "Thread", null)) {
            val fresh = RadioDefinition(panePrefs.radio, { false }, TestReadout(c, prefs), RunningRadio(), signedIn = { true }, askThread = { tell = it })
            val screen = RadioSetupScreen(Mockup.activity(), host(false), fresh)
            val card = Card()
            screen.bind(card, entered = true)
            card.pick("Join the network you have", half)
            screen.bind(card, entered = false)
            tell!!(ThreadKnown.NONE)
            Mockup.idle()
            screen.bind(card, entered = false)
            assertEquals("Join the network you have", card.lit())
            if (half == "Thread") assertEquals("it stays where it's picked", "Thread", card.half())
            else assertEquals("gone, as nobody picked it", emptySet<String>(), card.halves().keys)
        }
    }

    @Test fun anUnknownAnswerIsAskedAgainOnlyOnEntry() {
        var calls = 0
        val d = RadioDefinition(panePrefs.radio, { false }, FixedReadout(null), RunningRadio(), signedIn = { true },
            askThread = { it(if (++calls == 1) ThreadKnown.UNKNOWN else ThreadKnown.NONE) })
        val screen = RadioSetupScreen(Mockup.activity(), host(false), d)
        val card = Card()
        screen.tick(false)
        Mockup.idle()
        repeat(3) { screen.tick(false) }
        assertEquals(1, calls)
        screen.bind(card, entered = true)
        Mockup.idle()
        screen.bind(card, entered = false)
        card.pick("Join the network you have")
        assertEquals("the second answer counts", emptySet<String>(), card.halves().keys)
        screen.bind(card, entered = true)
        assertEquals(2, calls)
    }

    @Test fun aLateOffDoesNotAdvanceADestroyedActivity() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val (d, _) = runningPanel(RadioMode.OFF, "ok off: radio idle")
        var next = 0
        val card = Card()
        val screen = RadioSetupScreen(activity.get(), host(false) { next++ }, d)
        screen.bind(card, entered = true)
        screen.tries(card, "Connect new devices here", "Zigbee", "error zigbee_tcp: cpcd socket missing") { card.secondary != null }
        init.statusOnRestart = "ok off: radio idle"
        card.secondary!!()
        activity.pause().stop().destroy()
        later(300)
        assertEquals(0, next)
        // The screen after it does, once.
        var again = 0
        RadioSetupScreen(Mockup.activity(), host(false) { again++ }, d).bind(Card(), entered = true)
        settle { again == 1 }
        assertTrue(d.step.done())
        assertEquals("off", init.props[RadioHelper.PROP_MODE])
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
            card.pick("Join the network you have", "Thread")
            screen.bind(card, entered = false)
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
    fun aModeSettingsChoseIsShownAsItIs() {
        panePrefs.radio.mode = RadioMode.THREAD.id
        val d = definition(ThreadKnown.THERE)
        val screen = RadioSetupScreen(Mockup.activity(), host(false), d)
        val card = Card()
        screen.bind(card, entered = true)
        assertEquals("Connect new devices here" to "Thread", card.lit() to card.half())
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
        card.pick("Connect new devices here", "Zigbee")
        screen.bind(card, entered = false)
        redraws = 0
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
        card.pick("Connect new devices here", "Zigbee")
        screen.bind(card, entered = false)
        card.primary!!() // Continue on the mode: the request runs on its thread
        panePrefs.radio.mode = RadioMode.ZIGBEE_TCP.id // stored before the helper's answer
        assertFalse(d.step.done()) // before: the 2 s tick read this as done and showed Done
    }

    /** The controller of the last [runningPanel]. */
    private lateinit var running: RadioController

    /** A panel whose helper runs [mode] and says [status] of it, on the radio step again with [mode] still picked. */
    private fun runningPanel(mode: RadioMode, status: String): Pair<RadioDefinition, Card> {
        init.props += mapOf(RadioHelper.PROP_SVC_STATE to "running", RadioHelper.PROP_VERSION to "4", RadioHelper.PROP_MODE to mode.id, RadioHelper.PROP_STATUS to status)
        panePrefs.radio.mode = mode.id
        val c = RadioController(S1Agent(init), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = true, log = {}, filesDir = tmp.root).also { it.start(); running = it }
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
