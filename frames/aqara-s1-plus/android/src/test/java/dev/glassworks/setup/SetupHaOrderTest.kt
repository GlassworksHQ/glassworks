package dev.glassworks.setup

import android.app.Application
import dev.glassworks.frame.Frame
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.setup.SetupEyes.texts
import dev.glassworks.ui.Mockup

/**
 * Sign in comes before Add it, in every state, on a touch frame and on one without, and the screen shows the step that is
 * current.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class SetupHaOrderTest {

    /** Per case: the current step and its heading. */
    private val s1 = mapOf(
        "neither" to (SetupFlow.SIGNIN to "There it is"),
        "neither-page-loading" to (SetupFlow.SIGNIN to "There it is"),
        "signed-in-not-added" to (SetupFlow.HA to "Add it in Home Assistant"),
        "added-not-signed-in" to (SetupFlow.SIGNIN to "There it is"),
        "both" to (SetupFlow.PANES to "What should it do?"),
        "moved" to (SetupFlow.SIGNIN to "Please sign in again"),
        "not-found" to (SetupFlow.SIGNIN to "Looking for your home"),
    )

    /** Without touch, Sign in is the setup page's until Home Assistant added the panel. */
    private val mirror = s1 + mapOf(
        "neither" to (SetupFlow.SIGNIN to "Choose the rest on your phone"),
        "neither-page-loading" to (SetupFlow.SIGNIN to "Choose the rest on your phone"),
        "not-found" to (SetupFlow.SIGNIN to "Choose the rest on your phone"),
        "both" to (SetupFlow.PANES to "Choose the rest on your phone"),
        "added-not-signed-in" to (SetupFlow.SIGNIN to "Scan to sign in"),
    )

    private fun check(frame: (android.content.Context) -> Frame, expected: Map<String, Pair<String, String>>) {
        for ((name, i) in HaOrderCases.all) {
            val (step, title) = expected.getValue(name)
            val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
            val f = frame(a)
            val s = HaOrderCases.screen(a, f, i)
            assertEquals(name, step, SetupState.decide(HaOrderCases.inputs(i, f.input)).step)
            assertEquals("$name: ${texts(s)}", true, title in texts(s))
        }
    }

    @Test fun aTouchFrameSignsInThenAdds() = check({ TestFrames.s1() }, s1)

    /** "There it is" comes once, before the first sign-in: one tap, and the code is there. */
    @Test fun thatsMyHomeLeadsToTheCode() {
        val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val s = HaOrderCases.screen(a, TestFrames.s1(), HaOrderCases.all.toMap().getValue("neither"))
        SetupEyes.tap(s, "That's my home")
        assertEquals(texts(s).toString(), true, "Scan to sign in" in texts(s))
        s.render(s.model!!)
        assertEquals("a redraw keeps it", true, "Scan to sign in" in texts(s))
    }

    @Test fun continueOnAnAddItDoneBeforeTheSignInGoesBackToSignIn() {
        // Home Assistant added the panel first: Add it is done but Panes isn't open yet, so Continue returns to Sign in.
        val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val s = HaOrderCases.screen(a, TestFrames.s1(), HaOrderCases.all.toMap().getValue("added-not-signed-in"))
        SetupEyes.tap(s, "That's my home")
        SetupEyes.tap(s, "Back") // to Wi-Fi, which is done, and on again
        assertEquals(texts(s).toString(), true, "You're online" in texts(s))
        SetupEyes.tap(s, "Continue")
        assertEquals(texts(s).toString(), true, "Scan to sign in" in texts(s))
    }

    /** The page shows its login behind "There it is", so Sign in comes first after all: the scene stays as it is. */
    @Test fun aStepThatChangesUnderAMomentDoesntDrawItAnew() {
        val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val s = HaOrderCases.screen(a, TestFrames.s1(), HaOrderCases.all.toMap().getValue("neither"))
        a.setContentView(s, android.view.ViewGroup.LayoutParams(-1, -1))
        s.page = { SetupOverlay.PageState.LOADING }
        val m = s.model!!
        s.render(m.copy(step = SetupFlow.HA, done = m.done + SetupFlow.SIGNIN))
        Mockup.idle()
        fun seen(text: String) = SetupEyes.up(Mockup.label(s, text)).fold(1f) { k, v -> k * v.alpha }
        s.render(m)
        assertEquals("it comes in once", 1f, seen("There it is"), 0f)
        SetupEyes.button(s, "That's my home").performClick()
        assertEquals("another scene does come in", 0f, seen("Scan to sign in"), 0f)
    }

    /** Android makes the screen again when Glassworks becomes the home screen: it's in the home's light, not the brand's. */
    @Test fun aScreenMadeAgainKeepsTheLight() {
        try {
            val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
            HaOrderCases.screen(a, TestFrames.s1(), HaOrderCases.all.toMap().getValue("both"))
                .greet("Alex Rivera", dev.glassworks.ui.SetupLight.of("#fbbf6b", "#2dd4bf"))
            val b = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
            val again = HaOrderCases.screen(b, TestFrames.s1(), HaOrderCases.all.toMap().getValue("both"))
            assertEquals(dev.glassworks.ui.SetupLight.of("#fbbf6b", "#2dd4bf"), again.lampColors)
        } finally { dev.glassworks.ui.SetupLight.now = dev.glassworks.ui.SetupLight.BRAND }
    }

    /**
     * Right after the app's restart the page has the dashboard's address, though Home Assistant is about to send it to its
     * login page: "Add it in Home Assistant" doesn't flash by before the code. A page that did have a session goes on to it.
     */
    @Test fun addItDoesntFlashByWhileThePageSettles() {
        val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val s = HaOrderCases.screen(a, TestFrames.s1(), HaOrderCases.all.toMap().getValue("neither"))
        s.page = { SetupOverlay.PageState.LOADING }
        val m = s.model!!
        val early = m.copy(step = SetupFlow.HA, done = m.done + SetupFlow.SIGNIN)
        s.render(early)
        assertEquals(texts(s).toString(), true, "There it is" in texts(s))
        SetupEyes.tap(s, "That's my home")
        assertEquals(texts(s).toString(), true, "Connecting to Home Assistant" in texts(s))
        s.render(m) // the login page
        assertEquals(texts(s).toString(), true, "Scan to sign in" in texts(s))
        s.page = { SetupOverlay.PageState.READY }
        s.render(early)
        assertEquals("drawn without asking: a session it has", true, "Add it in Home Assistant" in texts(s))
    }

    /** A page with a session of its own goes on, and stays there when the page loads again. */
    @Test fun aPageThatLoadsAgainTakesNothingBack() {
        val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val s = HaOrderCases.screen(a, TestFrames.s1(), HaOrderCases.all.toMap().getValue("added-not-signed-in"))
        val m = s.model!!.let { it.copy(step = SetupFlow.PANES, done = it.done + SetupFlow.SIGNIN) }
        s.render(m) // drawn, and it asked for nothing
        assertEquals(texts(s).toString(), true, "What should it do?" in texts(s))
        s.page = { SetupOverlay.PageState.LOADING }
        s.render(m)
        assertEquals(texts(s).toString(), true, "What should it do?" in texts(s))
    }

    /**
     * After "Reset the panel" Home Assistant still has it (its key stays), so Add it is done before anybody sees it: setup
     * starts as the first time, and goes from Hi to the next step that asks, with Add it never on screen.
     */
    @Test fun afterAResetItStartsOverAndAddItNeverShows() {
        val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val s = HaOrderCases.screen(a, TestFrames.s1(), HaOrderCases.all.toMap().getValue("added-not-signed-in"))
        assertEquals(texts(s).toString(), true, "There it is" in texts(s))
        val m = s.model!!
        // The page has the dashboard's address and hasn't shown its login yet: the next step doesn't show before the code.
        s.page = { SetupOverlay.PageState.LOADING }
        s.render(m.copy(step = SetupFlow.PANES, done = m.done + SetupFlow.SIGNIN))
        assertEquals(texts(s).toString(), true, "There it is" in texts(s))
        val stage = SetupEyes.views(s).filterIsInstance<SetupStage>().single()
        assertEquals("no tile lands before its plate does", 0, stage.lit)
        s.render(m)
        SetupEyes.tap(s, "That's my home")
        assertEquals(texts(s).toString(), true, "Scan to sign in" in texts(s))
        s.render(m.copy(step = SetupFlow.PANES, done = m.done + SetupFlow.SIGNIN, signedIn = true))
        assertEquals("until the name is known, the code stays", true, "Scan to sign in" in texts(s))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
        s.greet("Alex Rivera", null)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
        val face = SetupEyes.shown(s).single { it.text.toString() == "A" }
        assertEquals("the face is on screen, though there was nothing under the heading before it", true, face.width > 0 && SetupEyes.whole(s, face))
        val seen = ArrayList<String>()
        repeat(40) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
            seen += texts(s).first { t -> t.isNotBlank() && t != "A" }
        }
        assertEquals(listOf("Hi, Alex", "What should it do?"), seen.distinct())
        assertEquals("what's on lies on its plate now", 1, stage.lit)
    }

    @Test
    @Config(qualifiers = "w540dp-h960dp-port-xhdpi")
    fun theMirrorSignsInThenAdds() = check({ TestFrames.mirror(RuntimeEnvironment.getApplication()) }, mirror)
}
