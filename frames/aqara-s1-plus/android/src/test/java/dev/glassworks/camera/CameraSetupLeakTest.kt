package dev.glassworks.camera

import dev.glassworks.s1.frame.TestFrames
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.camera.CameraDefinition
import dev.glassworks.camera.CameraSetupStep
import dev.glassworks.camera.CameraUse
import dev.glassworks.camera.CameraUsePickers
import dev.glassworks.pane.PaneChoice
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupHost
import dev.glassworks.pane.SetupScreen
import dev.glassworks.pane.SetupStep
import dev.glassworks.setup.SetupEyes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.glassworks.s1.PanePrefs
import dev.glassworks.setup.ImprovFacts
import dev.glassworks.setup.SetupFlow
import dev.glassworks.setup.SetupOverlay
import dev.glassworks.setup.SetupPane
import dev.glassworks.setup.WifiSetupStatus
import dev.glassworks.setup.WifiStep
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import org.junit.Rule

/**
 * The tablet run on 28c157d: setup's Sign in step showed "Android allows the camera." The camera was
 * allowed at first launch, so its step was done; opened again, its Continue went back to the current step
 * without a step change, and the shared status line kept its words.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class CameraSetupLeakTest {
    @get:Rule val lightInPlace = LightInPlace()

    private val app get() = RuntimeEnvironment.getApplication()
    private val file get() = PanePrefs(app).paneFile("camera")

    @After fun tearDown() { file.edit().clear().commit() }

    private val cameraLines = setOf(CameraSetupStep.ALLOWED, CameraSetupStep.ASKS_ONCE, CameraSetupStep.REFUSED)

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun visible(v: View): Boolean = generateSequence(v) { it.parent as? View }.all { it.visibility == View.VISIBLE }

    /** The camera's words anywhere on screen. */
    private fun cameraLineShown(s: SetupOverlay) = all(s).filterIsInstance<TextView>().any { it.text.toString() in cameraLines && visible(it) }

    internal fun tap(s: SetupOverlay, text: String) {
        val t = all(s).filterIsInstance<TextView>().firstOrNull { it.text.toString() == text && visible(it) }
            ?: error("no \"$text\" on screen: " + all(s).filterIsInstance<TextView>().filter { visible(it) && it.text.isNotBlank() }.map { it.text.toString() })
        generateSequence(t as View) { it.parent as? View }.first { it.isClickable }.performClick()
        Mockup.idle()
    }

    /** The step after the camera's: one of the device's own, which says nothing. */
    private val after = object : SetupStep {
        override val id = "after"
        override val title = "After"
        override val reason = "test"
        override fun done() = false
        override fun screen(context: android.content.Context, host: SetupHost) = object : SetupScreen {
            override fun bind(card: SetupCard, entered: Boolean) = card.title("The step after")
        }
    }

    /** Setup with the camera's card on and its step done (use picked, Android allows it), the next one current. */
    internal fun setUp(onStepDone: (SetupOverlay, SetupOverlay.Model) -> Unit = { s, m -> s.render(m) }): Pair<SetupOverlay, SetupOverlay.Model> {
        val a = Mockup.activity()
        val def = CameraDefinition(file, granted = { true }, pickers = CameraUsePickers { CameraUseCards(it) })
        def.switch.on = true
        def.prefs.use = CameraUse.PRESENCE
        val panes = listOf(
            SetupPane(PaneChoice("Voice", "Assist and timers", on = { true }, apply = { null }), emptyList()),
            SetupPane(def.setupChoice!!, def.setupSteps),
        )
        val s = SetupOverlay(a, TestFrames.s1(), panes, listOf(after))
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        val m = SetupOverlay.Model(
            step = "after", done = setOf(SetupFlow.WIFI, SetupFlow.SIGNIN, SetupFlow.HA, SetupFlow.PANES, "camera"),
            wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi"), haUrl = "http://homeassistant.local:8123",
            haSource = "mdns", panelIp = "192.0.2.41", signedIn = true, improv = WifiStep.improv(ImprovFacts()), installer = null, preview = false,
        )
        s.onStepDone = { onStepDone(s, m) } // the live screen draws the same state again: it is still current
        s.render(m)
        Mockup.idle()
        return s to m
    }

    @Test fun theCameraLineStaysOnTheCameraStep() {
        val (s, _) = setUp()
        assertTrue(all(s).filterIsInstance<TextView>().any { it.text.toString() == "The step after" && visible(it) })
        assertEquals(false, cameraLineShown(s))
        repeat(2) {
            SetupEyes.tap(s, "Back")
            assertTrue("the camera's step says Android allows it", cameraLineShown(s))
            tap(s, "Continue") // its Continue: the step is answered, back to the current step
            assertEquals("the current step shows no camera line", false, cameraLineShown(s))
        }
        // And no other step shows it either, gone back to past the camera's.
        SetupEyes.tap(s, "Back")
        repeat(4) {
            SetupEyes.tap(s, "Back")
            assertEquals(false, cameraLineShown(s))
        }
    }

    @Test fun aStepsOwnStatusSurvivesARedrawOfThatStep() {
        // The fix must not over-clear: the Home Assistant step's own line stays through a redraw of the same step.
        val (s, m) = setUp()
        val find = m.copy(step = SetupFlow.SIGNIN, done = setOf(SetupFlow.WIFI), haUrl = null, signedIn = false)
        s.render(find)
        s.manualResult("No Home Assistant answered at that address.")
        fun shown() = all(s).filterIsInstance<TextView>().any { it.text.toString() == "No Home Assistant answered at that address." && visible(it) }
        assertTrue(shown())
        s.render(find) // the screen draws the same state again (every discovery or Wi-Fi refresh)
        assertTrue("still there after a redraw of the same step", shown())
    }
}
