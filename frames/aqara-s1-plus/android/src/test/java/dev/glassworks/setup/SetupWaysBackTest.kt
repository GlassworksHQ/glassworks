package dev.glassworks.setup

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.camera.CameraDefinition
import dev.glassworks.pane.PaneChoice
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.RadioController
import dev.glassworks.s1.radio.RadioHelper
import dev.glassworks.s1.frame.S1Agent
import dev.glassworks.radio.TestInit
import dev.glassworks.radio.TestReadout
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.radioDefinition
import dev.glassworks.s1.PanePrefs
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.update.SilentUpdates
import dev.glassworks.update.SilentUpdatesStep
import java.time.Duration
import java.util.Collections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Setup has no list of its steps to tap: Back and Continue are the only ways through it, so from every step the arrow
 * leads to, Continue has to lead on again (#1878). With every pane's real step, and the panel's own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class SetupWaysBackTest {
    @get:Rule val lightInPlace = LightInPlace()
    @get:Rule val tmp = org.junit.rules.TemporaryFolder()

    @Test fun aRadioReopenedFromTheDashboardDoesNotAskAboutPanesAgain() = reopenRadio(askedWithPanes = true)

    @Test fun afterTheRadioAnUnansweredShardQuestionStillComesBeforeTheDashboard() = reopenRadio(askedWithPanes = false)

    private fun reopenRadio(askedWithPanes: Boolean) {
        val a = Mockup.activity()
        val mode = RadioMode.ZIGBEE_TCP
        val init = TestInit(helper = true).apply {
            props[RadioHelper.PROP_MODE] = mode.id
            props[RadioHelper.PROP_STATUS] = "ok zigbee_tcp: listening"
        }
        val prefs = PanePrefs(a).radio
        prefs.mode = mode.id
        val c = RadioController(S1Agent(init), load = { prefs.mode }, store = { prefs.mode = it }, inline = true, log = {}, filesDir = tmp.root)
        c.start()
        try {
            val radio = radioDefinition(a, TestReadout(c, dev.glassworks.KioskPrefs(a))).apply { stepDone = true }
            val dashboard = DashboardStep({ DashboardChoices("vitro", listOf("Home", "Kitchen"), "Home", mapOf("Home" to 0)) }, { false }, {}) { _, _ -> null }
            val panes = listOf(SetupPane(PaneChoice("Music", "", on = { true }, apply = { null }), emptyList()),
                SetupPane(radio.setupChoice, radio.setupSteps, "radio"))
            val shards = ShardsInSetup({ TestShards.BOTH }, { _, _ -> error("nothing picked") })
            if (askedWithPanes) shards.askedWithPanes()
            val own = listOf(ShardsStep(shards, { false }, {}), dashboard)
            val next = if (askedWithPanes) "Familiar or faster?" else "Add a little extra?"
            val s = SetupOverlay(a, TestFrames.s1(), panes, own, shards = shards)
            a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
            val screens = mutableListOf<String>()
            fun record() {
                val title = SetupEyes.shown(s).first { it.isAccessibilityHeading }.text
                screens += "$title / ${SetupEyes.go(s)?.text}"
            }
            fun refresh() {
                val facts = HaOrderCases.all.first { it.first == "both" }.second.copy(
                    panesChosen = s.panesChosen,
                    paneSteps = listOf(s.paneFacts(radio.step)),
                    ownSteps = own.map { PaneStepFacts(it.id, it.done(), it.reason) })
                s.render(HaOrderCases.model(facts))
                record()
            }
            s.onStepDone = { refresh() }
            s.onPanesDone = { refresh() }
            refresh()
            assertTrue(s.back())
            record()
            SetupEyes.go(s)!!.performClick()
            record()
            val end = System.nanoTime() + 5_000_000_000L
            while (!radio.followUpOpen && System.nanoTime() < end) {
                Thread.sleep(10)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
            }
            assertTrue(radio.followUpOpen)
            record()
            refresh() // MainActivity's next setup tick
            refresh()
            assertEquals(listOf("$next / Continue", "Got smart lights or sensors? / Continue", "Got smart lights or sensors? / Turning it on",
                "Zigbee coordinator is on / Continue", "Zigbee coordinator is on / Continue", "Zigbee coordinator is on / Continue"), screens)
            SetupEyes.go(s)!!.performClick()
            assertEquals("$next / Continue", screens.last())
            assertTrue("the radio page did not apply Panes", !s.panesChosen)
            prefs.mode = null
            radio.stepDone = false
            refresh()
            assertEquals("a genuinely unanswered step still needs Panes", SetupFlow.PANES, s.model?.step)
        } finally {
            c.stop()
        }
    }

    private val applied: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val on = mutableMapOf("Voice" to true, "Music" to false, "Bluetooth proxy" to true)

    /** Every step setup can have, over a screen that draws them as the app does. */
    private inner class Setup(offers: List<dev.glassworks.PanelExtensions.Offer> = TestShards.BOTH + TestShards.ELSES) {
        private val a = Mockup.activity()
        private val camera = CameraDefinition(PanePrefs(a).paneFile("camera"), granted = { true }).apply { switch.on = true }
        val radio = radioDefinition(a, FixedReadout(null, mode = RadioMode.ZIGBEE_TCP, haBase = "http://homeassistant.local:8123", panelIp = "192.0.2.10"))
        private val panes = on.keys.map { name ->
            SetupPane(PaneChoice(name, "", on = { on.getValue(name) }, apply = { v -> applied += "$name $v"; on[name] = v; null }), emptyList())
        } + SetupPane(camera.setupChoice!!, camera.setupSteps, "camera") +
            SetupPane(PaneChoice("Radio", "", on = { true }, apply = { v -> applied += "Radio $v"; null }, asksItself = true), radio.setupSteps, "radio")
        val shards = ShardsInSetup({ offers }, { _, done -> done(null) })
        private val own = listOf(
            ShardsStep(shards, { false }, {}),
            ThisDeviceStep({ ThisDeviceStep.Grants(home = true, admin = false) }, { false }, {}, { true }, { true }),
            SilentUpdatesStep({ SilentUpdates.OldAndroid("10") }, { false }, {}),
            DashboardStep({ DashboardChoices("vitro", listOf("Home", "Kitchen"), "Home", mapOf("Home" to 0)) }, { false }, {}) { _, _ -> null },
        )
        val s = SetupOverlay(a, TestFrames.s1(), panes, own, shards = shards).also { a.setContentView(it, ViewGroup.LayoutParams(-1, -1)) }
        val flow = SetupFlow.ids(true, listOf("camera", "radio"), own.map { it.id }).filter { it != SetupFlow.DONE }

        /** The step the rules are at. Every answer draws it again, as MainActivity.refreshSetup does. */
        lateinit var current: SetupOverlay.Model

        init {
            s.onPanesDone = { s.render(current) }
            s.onStepDone = { s.render(current) }
        }

        fun at(step: String, signedIn: Boolean = true) = SetupOverlay.Model(
            step = step, done = flow.takeWhile { it != step }.toSet(), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi"),
            haUrl = "http://homeassistant.local:8123", haSource = "mdns", panelIp = "192.0.2.10", signedIn = signedIn,
        )

        /** Until what only shows for a moment and goes on by itself is over: "Hi" is the longest. */
        fun go(m: SetupOverlay.Model) { current = m; s.render(m); settle(); pass(SetupOverlay.HELLO_MS) }

        fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

        fun hasBack() = SetupEyes.views(s).any { it.isShown && it.contentDescription == "Back" }

        fun title() = SetupEyes.views(s).filterIsInstance<TextView>().first { it.accessibilityLiveRegion != View.ACCESSIBILITY_LIVE_REGION_NONE && it.isShown }.text.toString()

        /** The button that goes on: the one white one. */
        fun go() = SetupEyes.go(s)!!.also { assertTrue("${title()}: \"${it.text}\" can be tapped", it.isEnabled) }

        fun back() { assertTrue("\"${title()}\" has a way back", hasBack()); SetupEyes.button(s, "Back").performClick(); settle() }

        /** Advancing the animation clock doesn't give pane workers any real time. */
        fun settle() {
            pass(2_400)
            val end = System.nanoTime() + 5_000_000_000L
            while (SetupEyes.go(s)?.isEnabled == false) {
                assertTrue("${title()}: still waiting for '${SetupEyes.go(s)?.text}' after 5 seconds", System.nanoTime() < end)
                Thread.sleep(10)
                pass(50)
            }
        }
    }

    /** "Hi" goes on by itself, so it has no arrow. The step after it has: nobody is left without a way back. */
    @Test
    fun theArrowIsBackOnceHiIsOver() {
        val x = Setup()
        x.go(x.at(SetupFlow.SIGNIN, signedIn = false))
        x.s.render(x.at(SetupFlow.HA))
        x.pass(SetupOverlay.HELLO_MS - 300)
        val hi = x.title()
        assertTrue("\"$hi\" is still up, without an arrow", !x.hasBack())
        x.pass(700)
        assertTrue("then comes the step itself: ${x.title()}", x.title() != hi)
        assertTrue("\"${x.title()}\" has a way back", x.hasBack())
    }

    @Test
    fun fromEveryStepBackToEveryEarlierOneContinueLeadsOnAgain() {
        val x = Setup()
        val stuck = ArrayList<String>()
        for (later in x.flow.drop(1)) for (steps in 1..x.flow.indexOf(later)) {
            x.radio.followUpOpen = false
            x.go(x.at(later))
            val here = x.title()
            val earlier = x.flow[x.flow.indexOf(later) - steps]
            // The radio's Continue asks its helper, which a test hasn't: its card for what comes next does without.
            x.radio.followUpOpen = earlier == "radio"
            repeat(steps) { x.back() }
            assertTrue("$later: Back opens $earlier: ${x.title()}", x.title() != here)
            var taps = 0
            while (x.title() != here && taps < 12) {
                x.go().performClick()
                x.settle()
                taps++
            }
            if (x.title() != here) stuck += "from $later back to $earlier: still at \"${x.title()}\""
        }
        assertEquals(emptyList<String>(), stuck)
    }

    private val covers = listOf("There it is", "Hi", "Checking")

    /**
     * Panes becomes the current step under each scene that covers it: when it shows, its tiles say what is on, and
     * Continue changes nothing that wasn't touched. The radio, which has no tile there, stays on.
     */
    @Test
    fun panesThatCameUnderAnotherSceneShowWhatIsOn() {
        for (cover in covers) {
            applied.clear()
            on["Voice"] = true; on["Music"] = false; on["Bluetooth proxy"] = true
            val x = Setup()
            when (cover) {
                "There it is" -> {
                    x.s.page = { SetupOverlay.PageState.LOADING }
                    x.go(x.at(SetupFlow.PANES, signedIn = false))
                    assertEquals("There it is", x.title())
                    x.s.page = { SetupOverlay.PageState.READY }
                    x.go(x.current)
                }
                "Checking" -> {
                    x.s.page = { SetupOverlay.PageState.LOADING }
                    x.go(x.at(SetupFlow.PANES, signedIn = false))
                    SetupEyes.tap(x.s, "That's my home")
                    assertEquals("Connecting to Home Assistant", x.title())
                    x.s.page = { SetupOverlay.PageState.READY }
                    x.go(x.current)
                }
                else -> {
                    x.go(x.at(SetupFlow.SIGNIN, signedIn = false))
                    x.current = x.at(SetupFlow.PANES)
                    x.s.render(x.current)
                    x.s.greet("Alex Rivera", null)
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
                    assertEquals("Hi, Alex", x.title())
                    x.s.render(x.current) // the app's own refresh, while it's up
                    x.settle(); x.settle()
                }
            }
            assertEquals(cover, "What should it do?", x.title())
            assertEquals("after \"$cover\"", listOf(true, false, true, true, false, false), SetupEyes.tiles(x.s).map(ChoiceTile::on))
            x.go().performClick()
            x.settle()
            assertEquals("after \"$cover\": Continue changes nothing", listOf("Bluetooth proxy true", "Music false", "Radio true", "Voice true"), applied.sorted())
        }
    }

    /** What nobody touched and the screen doesn't show can't be turned off by it. */
    @Test
    fun thePaneThatAsksForItselfIsNeverTurnedOffHere() {
        val x = Setup()
        x.go(x.at(SetupFlow.PANES))
        SetupEyes.tap(x.s, "Voice")
        x.go().performClick()
        x.settle()
        assertTrue(applied.toString(), "Voice false" in applied && "Radio true" in applied)
    }

    /** While Continue does its work there's no way back: setup goes on by itself after it. */
    @Test
    fun noBackWhileItWorks() {
        val x = Setup()
        val release = java.util.concurrent.CountDownLatch(1)
        val a = Mockup.activity()
        val slow = SetupPane(PaneChoice("Music", "", on = { true }, apply = { release.await(5, java.util.concurrent.TimeUnit.SECONDS); null }), emptyList())
        val s = SetupOverlay(a, TestFrames.s1(), listOf(slow))
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        fun back() = SetupEyes.views(s).any { it.isShown && it.contentDescription == "Back" }
        s.render(x.at(SetupFlow.PANES))
        Mockup.idle()
        assertTrue(back())
        SetupEyes.button(s, "Continue").performClick()
        Mockup.idle()
        assertTrue("it applies", s.holdsPanes && !back())
        release.countDown()
    }

    /** The panel's own shards were asked about with the panes. With no other there's nothing left to ask, so the arrow goes past it. */
    @Test
    fun whatWasAskedWithThePanesIsNotAskedAgain() {
        val x = Setup(offers = TestShards.BOTH)
        x.go(x.at(SetupFlow.PANES))
        x.go().performClick()
        x.settle()
        assertTrue("answered", x.shards.left.isEmpty())
        assertTrue("the rules never choose it then", ShardsStep(x.shards, { false }, {}).done())
        x.go(x.at(ThisDeviceStep.ID))
        x.back()
        assertTrue(x.title(), x.title() != "Add a little extra?")
        assertTrue("\"${x.title()}\" has a way back", x.hasBack())
    }

    /** Nothing to add: the arrow after it leads past it, not to an empty scene. */
    @Test
    fun withoutOffersThereIsNoShardsStep() {
        val x = Setup(offers = emptyList())
        x.go(x.at(ThisDeviceStep.ID))
        x.back()
        assertTrue(x.title(), x.title() != "Add a little extra?")
        val y = Setup()
        y.go(y.at(ThisDeviceStep.ID))
        y.back()
        assertEquals("Add a little extra?", y.title())
    }
}
