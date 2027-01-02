package dev.glassworks.setup

import dev.glassworks.s1.frame.TestFrames
import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.pane.PaneChoice
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupHost
import dev.glassworks.pane.SetupScreen
import dev.glassworks.pane.SetupStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Rule

/**
 * Setup's Panes group (#63 round 2): the Panes step only chooses which panes are on, Continue applies
 * every card; a pane that is on then has its own steps under Panes. And moving between steps: a step
 * that is done says so with Continue, and Back goes to the one before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class SetupPanesTest {
    @get:Rule val lightInPlace = LightInPlace()


    private val applied = Collections.synchronizedList(ArrayList<String>())
    private var voice = true
    private var radioOn = false

    /** A pane step that only shows its title, answered with its own Continue. */
    private fun step(id: String, title: String) = object : SetupStep {
        override val id = id
        override val title = title
        override val reason = "$id not set up"
        override fun done() = false
        override fun screen(context: Context, host: SetupHost) = object : SetupScreen {
            override fun bind(card: SetupCard, entered: Boolean) {
                card.title("$title, set up")
                card.body(null)
                card.content(null)
                card.primary("Continue") { host.next() }
            }
        }
    }

    private val radioStep = step("radio", "Radio")

    private val panes = listOf(
        SetupPane(PaneChoice("Voice", "Assist and timers", on = { voice }, apply = { on -> applied += "voice $on"; null }), emptyList()),
        SetupPane(PaneChoice("Zigbee / Thread radio", "For your devices", on = { radioOn }, apply = { on -> applied += "radio $on"; null }), listOf(radioStep)),
    )

    private fun model(step: String, done: Set<String> = SetupFlow.ids(true).takeWhile { it != step }.toSet(), preview: Boolean = false, online: Boolean = true) =
        SetupOverlay.Model(
            step = step, done = done,
            wifi = if (online) WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi") else WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED),
            haUrl = "http://homeassistant.local:8123", haSource = "mdns", panelIp = "192.0.2.10", signedIn = true, preview = preview,
        )

    private fun overlay(ps: List<SetupPane> = panes, m: SetupOverlay.Model = model(SetupFlow.PANES)): SetupOverlay {
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.s1(), ps)
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.render(m)
        Mockup.idle()
        return s
    }

    private fun <T : View> all(root: View, type: Class<T>): List<T> = buildList {
        fun walk(v: View) {
            if (type.isInstance(v) && v.isShown) add(type.cast(v)!!)
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
    }

    /** The text view on screen that says exactly [text]. */
    private fun shown(root: View, text: String): TextView? = all(root, TextView::class.java).firstOrNull { it.text.toString() == text }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond() && System.currentTimeMillis() < until) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(10) }
        assertEquals(what, true, cond())
    }

    /** Taps Continue on Panes and waits for the cards to be applied; whether onPanesDone came. */
    private fun continueAndWait(s: SetupOverlay): Boolean {
        val done = CountDownLatch(1)
        s.onPanesDone = { done.countDown() }
        shown(s, "Continue")!!.performClick()
        val until = System.currentTimeMillis() + 5_000
        while (done.count > 0 && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            done.await(20, TimeUnit.MILLISECONDS)
        }
        return done.count == 0L
    }

    @Test
    fun panesOnlyChoosesAndContinueAppliesWhatWasChanged() {
        val s = overlay()
        assertEquals(null, shown(s, "Zigbee coordinator")) // no mode here: the radio's own step asks it
        assertFalse(s.wanted("radio"))
        all(s, ChoiceTile::class.java)[1].performClick() // the radio on
        assertTrue(continueAndWait(s))
        assertEquals(listOf("radio true"), applied)
        assertTrue(s.panesChosen)
        assertTrue(s.wanted("radio")) // its step now sits under Panes
    }

    @Test
    fun anOpenCardUpdatesItsTitleWithoutLosingAnUnsavedToggle() {
        var title = "Zigbee radio"
        val choice = PaneChoice({ title }, "For your devices", on = { false }, apply = { null })
        val s = overlay(listOf(SetupPane(choice, listOf(radioStep), "radio")))
        val label = checkNotNull(shown(s, title))
        all(s, ChoiceTile::class.java).single().performClick()

        title = "Zigbee / Thread radio"
        s.render(model(SetupFlow.PANES))
        assertEquals(title, label.text.toString())
        assertTrue(all(s, ChoiceTile::class.java).single().on)
    }

    @Test
    fun turningVoiceOffAppliesItLikeAnyCard() {
        val s = overlay()
        all(s, ChoiceTile::class.java)[0].performClick()
        assertTrue(continueAndWait(s))
        assertEquals(listOf("voice false"), applied)
    }

    /** It may have been turned in Home Assistant since the step was read: Continue doesn't turn it back. */
    @Test
    fun whatNobodyChangedIsLeftAlone() {
        val s = overlay()
        all(s, ChoiceTile::class.java)[1].performClick()
        all(s, ChoiceTile::class.java)[1].performClick() // on and off again
        voice = false
        assertTrue(continueAndWait(s))
        assertEquals(emptyList<String>(), applied)
        assertTrue("an answer all the same", s.panesChosen)
    }

    @Test
    fun anotherTryLeavesAloneWhatNobodyChangedToo() {
        // Voice is turned off in Home Assistant while Panes is open. Its tile still says on, and nobody touched it.
        voice = true
        val s = overlay(listOf(
            SetupPane(PaneChoice("Voice", "Assist and timers", on = { voice }, apply = { on -> applied += "voice $on"; null }), emptyList()),
            SetupPane(PaneChoice("Music", "A Sendspin speaker", on = { false }, apply = { on -> applied += "music $on"; "the player didn't start".takeIf { applied.size == 1 } }), emptyList()),
        ))
        var done = false
        s.onPanesDone = { done = true }
        all(s, ChoiceTile::class.java)[1].performClick()
        voice = false
        shown(s, "Continue")!!.performClick()
        waitFor("refused") { shown(s, "Music: the player didn't start") != null }
        shown(s, "Try again")!!.performClick()
        waitFor("done") { done }
        assertEquals(listOf("music true", "music true"), applied)
    }

    /** After a refusal: what didn't start is applied again, also when it's given up; what worked isn't. */
    @Test
    fun anotherTryAppliesOnlyWhatDidNotStart() {
        for (again in listOf("Try again", "Go on without it")) {
            applied.clear()
            voice = true
            var refuse = true
            val s = overlay(listOf(
                SetupPane(PaneChoice("Voice", "Assist and timers", on = { voice }, apply = { on -> applied += "voice $on"; voice = on; null }), emptyList()),
                SetupPane(PaneChoice("Music", "A Sendspin speaker", on = { false }, apply = { on -> applied += "music $on"; "the player didn't start".takeIf { refuse } }), emptyList()),
            ))
            var done = false
            s.onPanesDone = { done = true }
            all(s, ChoiceTile::class.java).forEach { it.performClick() }
            shown(s, "Continue")!!.performClick()
            waitFor("refused") { shown(s, "Music: the player didn't start") != null }
            applied.clear()
            refuse = false
            shown(s, again)!!.performClick()
            waitFor("done") { done }
            assertEquals(again, listOf("music ${again == "Try again"}"), applied)
        }
    }

    @Test @Config(qualifiers = Mockup.PORTRAIT) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun portraitErrorsFit() = everyProblemShowsAndTheStepHolds()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun everyProblemShowsAndTheStepHolds() {
        Mockup.interFromSources()
        val failing = listOf(
            SetupPane(PaneChoice("Music", "A Sendspin speaker", on = { false }, apply = { "the player didn't start" }), emptyList()),
            SetupPane(PaneChoice("Voice", "Assist and timers", on = { false }, apply = { "the microphone is busy" }), emptyList()),
        )
        val s = overlay(failing)
        var called = false
        s.onPanesDone = { called = true }
        all(s, ChoiceTile::class.java).forEach { it.performClick() }
        shown(s, "Continue")!!.performClick()
        waitFor("refused") { shown(s, "Music: the player didn't start\nVoice: the microphone is busy") != null }
        assertFalse(called)
        assertTrue(s.holdsPanes)
        Mockup.assertFits("setup-pane-errors", s)
    }

    @Test
    fun aCardThatDoesntAnswerIsNamed() {
        val stuck = CountDownLatch(1)
        val slow = listOf(SetupPane(PaneChoice("Music", "A Sendspin speaker", on = { false }, apply = { stuck.await(10, TimeUnit.SECONDS); null }), emptyList()))
        val s = overlay(slow)
        s.panesBudgetMs = 300
        all(s, ChoiceTile::class.java)[0].performClick()
        shown(s, "Continue")!!.performClick()
        waitFor("named") { shown(s, "Music didn't start. Everything else is on. Try again, or go on without it.") != null }
        assertTrue(s.holdsPanes) // there is a way out: try again, or turn it off
        assertTrue(shown(s, "Try again")!!.isEnabled && shown(s, "Go on without it")!!.isEnabled)
        stuck.countDown()
    }

    @Test
    fun cardsAreLockedWhileContinueApplies() {
        val release = CountDownLatch(1)
        var music = false
        val s = overlay(listOf(SetupPane(PaneChoice("Music", "A Sendspin speaker", on = { music }, apply = { on -> release.await(5, TimeUnit.SECONDS); music = on; null }), emptyList())))
        all(s, ChoiceTile::class.java)[0].performClick()
        shown(s, "Continue")!!.performClick()
        waitFor("applying") { s.holdsPanes }
        val t = all(s, ChoiceTile::class.java)[0]
        t.performClick() // the person taps while it applies
        assertEquals(true, t.on) // nothing changes
        release.countDown()
        waitFor("done") { !s.holdsPanes }
        assertEquals(true, music)
    }

    @Test
    fun kilnsAnswerClearsTheScreensEarlierRefusal() {
        // CodeRabbit on #699: the panel's refused Continue, then Kiln's panes.set goes through: the step no longer holds.
        var refuse = true
        val ps = listOf(SetupPane(PaneChoice("Music", "A Sendspin speaker", on = { false }, apply = { if (refuse) "the player didn't start" else null }), emptyList(), "sendspin"))
        val shared = PanesStep(ps)
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.s1(), ps, panesStep = shared)
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.render(model(SetupFlow.PANES))
        Mockup.idle()
        all(s, ChoiceTile::class.java)[0].performClick()
        shown(s, "Continue")!!.performClick()
        waitFor("refused") { shown(s, "Music: the player didn't start") != null }
        assertTrue(s.holdsPanes)
        refuse = false
        assertEquals(null, shared.set(setOf("sendspin"))) // Kiln, over the setup channel
        assertTrue(s.panesChosen)
        assertFalse(s.holdsPanes)
    }

    @Test
    fun aBusyWhileKilnAppliesShowsThoughAnEarlierAnswerStands() {
        // CodeRabbit on #699: the panel's Continue is refused while Kiln's panes.set applies. That refusal is current
        // (an earlier answer doesn't hide it) until Kiln's is in; then it goes, and a redraw leaves no stale line.
        val release = CountDownLatch(1)
        val applying = CountDownLatch(1)
        var block = false
        val ps = listOf(SetupPane(PaneChoice("Music", "A Sendspin speaker", on = { true }, apply = { if (block) { applying.countDown(); release.await(5, TimeUnit.SECONDS) }; null }), emptyList(), "sendspin"))
        val shared = PanesStep(ps)
        assertEquals(null, shared.set(setOf("sendspin"))) // answered earlier
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.s1(), ps, panesStep = shared)
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.render(model(SetupFlow.PANES))
        Mockup.idle()
        block = true
        val kiln = Thread { shared.set(setOf("sendspin")) }.apply { start() }
        assertTrue("Kiln applying", applying.await(5, TimeUnit.SECONDS))
        shown(s, "Continue")!!.performClick()
        waitFor("busy shown") { shown(s, PanesStep.BUSY) != null }
        assertTrue(s.holdsPanes)
        release.countDown()
        kiln.join(5_000)
        assertFalse(s.holdsPanes)
        s.render(model(SetupFlow.PANES)) // the same step, drawn again
        Mockup.idle()
        assertEquals(null, shown(s, PanesStep.BUSY))
    }

    @Test
    fun aRefusalHoldsTheStepUntilEveryCardApplies() {
        var refuse = true
        val s = overlay(listOf(
            SetupPane(PaneChoice("Voice", "Assist and timers", on = { voice }, apply = { on -> voice = on; null }), emptyList()),
            SetupPane(PaneChoice("Music", "A Sendspin speaker", on = { false }, apply = { if (refuse) "the player didn't start" else null }), emptyList()),
        ))
        var done = false
        s.onPanesDone = { done = true }
        all(s, ChoiceTile::class.java).forEach { it.performClick() } // voice off, music on
        shown(s, "Continue")!!.performClick()
        waitFor("refused") { shown(s, "Music: the player didn't start") != null }
        assertTrue(s.holdsPanes)
        assertFalse(done)
        assertFalse(voice) // applied live: no restart owed
        refuse = false
        shown(s, "Try again")!!.performClick()
        waitFor("done") { done }
        assertFalse(s.holdsPanes)
    }

    @Test
    fun aPreviewNeverAppliesAndMovesOn() {
        radioOn = true
        val s = overlay(m = model(SetupFlow.PANES, preview = true))
        shown(s, "Continue")!!.performClick()
        Mockup.idle()
        assertEquals(emptyList<String>(), applied)
        assertTrue(shown(s, "Radio, set up") != null) // on to the radio's own step
    }

    @Test
    fun aPreviewLeavesTheLiveAnswerAlone() {
        // Verifier 4bc205dc: a preview's Continue marked the live Panes step chosen.
        radioOn = false
        val s = overlay(m = model(SetupFlow.PANES, preview = true))
        all(s, ChoiceTile::class.java)[1].performClick() // the radio on, in the preview
        shown(s, "Continue")!!.performClick()
        Mockup.idle()
        s.hide()
        s.render(model(SetupFlow.PANES)) // the live setup
        Mockup.idle()
        assertFalse(s.panesChosen)
        assertFalse(s.wanted("radio"))
        assertEquals(emptyList<String>(), applied)
    }

    @Test
    fun aNewPreviewStartsFromThePanesAsTheyRun() {
        // forgetPreview: what a closed preview answered doesn't carry into the next one.
        radioOn = false
        val s = overlay(m = model(SetupFlow.PANES, preview = true))
        all(s, ChoiceTile::class.java)[1].performClick()
        shown(s, "Continue")!!.performClick()
        Mockup.idle()
        s.hide()
        s.render(model(SetupFlow.PANES, preview = true))
        Mockup.idle()
        assertFalse(all(s, ChoiceTile::class.java)[1].on) // the radio as it runs: off
    }

    /** The address to add the panel by hand, also once it's added: under More, which closes with the step. */
    @Test
    fun theAddressForAddingItByHandIsUnderMore() {
        val s = overlay(m = model(SetupFlow.HA, done = setOf(SetupFlow.WIFI, SetupFlow.SIGNIN, SetupFlow.HA), preview = true))
        val address = { all(s, TextView::class.java).any { it.isShown && "192.0.2.10" in it.text && "6053" in it.text } }
        assertFalse(address())
        SetupEyes.tap(s, "More")
        assertTrue(address())
        assertTrue(s.back())
        Mockup.idle()
        assertFalse(address())
        SetupEyes.tap(s, "More")
        s.hide()
        s.render(model(SetupFlow.HA, done = setOf(SetupFlow.WIFI, SetupFlow.SIGNIN, SetupFlow.HA), preview = true))
        Mockup.idle()
        assertFalse("nor after the screen was closed", address())
    }

    @Test
    fun aWifiStepThatIsDoneLeadsWithContinue() {
        // Reopened on a connected panel (a preview here): Continue moves on, another network is second.
        val s = overlay(m = model(SetupFlow.WIFI, done = setOf(SetupFlow.WIFI), preview = true))
        assertTrue(shown(s, "Example-WiFi") != null)
        assertTrue(shown(s, "Use another network") != null)
        shown(s, "Continue")!!.performClick()
        Mockup.idle()
        assertTrue(shown(s, "There it is") != null) // Home Assistant's first step
        SetupEyes.tap(s, "That's my home")
        assertTrue(shown(s, "Scan to sign in") != null)
    }

    @Test
    fun backGoesToTheStepBeforeWhereThatIsDone() {
        val s = overlay()
        SetupEyes.tap(s, "Back")
        assertTrue(shown(s, "You're connected") != null)
        SetupEyes.tap(s, "Back")
        assertTrue(shown(s, "Signed in") != null)
        SetupEyes.tap(s, "Back")
        assertTrue(shown(s, "Example-WiFi") != null)
        assertTrue("the first step has none", SetupEyes.views(s).none { it.isShown && it.contentDescription == "Back" })
        repeat(3) { SetupEyes.tap(s, "Continue") }
        assertTrue("and Continue comes back to it", shown(s, "What should it do?") != null)
    }

    /** A pane that asks for itself (the radio) has no tile: Continue turns it on, and its own step asks. */
    @Test
    fun aPaneThatAsksForItselfHasNoTile() {
        val asks = SetupPane(PaneChoice("Zigbee / Thread radio", "For your devices", on = { false }, apply = { on -> applied += "radio $on"; null }, asksItself = true), listOf(radioStep))
        val s = overlay(listOf(panes[0], asks))
        assertEquals(listOf("Voice"), SetupEyes.tiles(s).map { it.name.text.toString() })
        assertTrue(continueAndWait(s))
        assertEquals(listOf("radio true"), applied)
        assertTrue(s.wanted("radio"))
    }
}
