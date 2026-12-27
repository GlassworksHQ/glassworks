package dev.glassworks.setup

import android.app.Application
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import dev.glassworks.pane.PaneChoice
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.setup.SetupEyes.button
import dev.glassworks.setup.SetupEyes.scroll
import dev.glassworks.setup.SetupEyes.views
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.update.SilentUpdates
import dev.glassworks.update.SilentUpdatesStep
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A step's buttons are its foot (#422): under its words, its code and its view, and on the screen whatever those need. What
 * doesn't fit over them scrolls (#524, #2130).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupFootTest {
    @get:Rule val lightInPlace = LightInPlace()

    @Before fun interFromSources() = Mockup.interFromSources()
    @After fun reset() = RuntimeEnvironment.setFontScale(1f)

    private fun model(step: String, done: Set<String>) = SetupOverlay.Model(step = step, done = done,
        wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi"),
        haUrl = "http://homeassistant.local:8123", haSource = "mdns", panelIp = "192.0.2.10", signedIn = true)

    private fun box(s: View, v: View) = SetupEyes.seen(s, v)

    @Test fun continueIsBesideTheCode() {
        val a = Mockup.activity()
        val steps = listOf(SilentUpdatesStep({ SilentUpdates.OldAndroid("9") }, { false }, {}))
        val s = SetupOverlay(a, TestFrames.s1(), listOf(SetupPane(PaneChoice("Updates", "Silent updates", on = { true }, apply = { null }), steps)))
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.render(model(SilentUpdatesStep.ID, SetupFlow.ids(true).toSet()))
        Mockup.idle()
        Mockup.layout(s)
        val code = SetupEyes.held(s)!!
        val go = box(s, button(s, "Continue"))
        assertTrue("the code $code is beside Continue $go", code.right <= go.left)
        SetupEyes.assertWhole("S1", s, Mockup.W, Mockup.H)
    }

    private fun thisDevice(w: Int = Mockup.W, h: Int = Mockup.H): SetupOverlay {
        val a = Mockup.activity()
        val step = ThisDeviceStep({ ThisDeviceStep.Grants(home = false, admin = false) }, { false }, {}, { true }, { true })
        val s = SetupOverlay(a, TestFrames.tablet(a), emptyList(), listOf(step))
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.render(model(ThisDeviceStep.ID, setOf(SetupFlow.WIFI, SetupFlow.HA, SetupFlow.SIGNIN)))
        Mockup.idle()
        Mockup.layout(s, w, h)
        return s
    }

    /** This device's rows on a small screen with large letters (#524): they scroll over Continue, which stays. */
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun rowsScrollAndTheButtonStaysWithLargeLetters() {
        RuntimeEnvironment.setFontScale(2f)
        val s = thisDevice(480, 480)
        val go = button(s, "Continue")
        assertTrue("Continue is whole", SetupEyes.whole(s, go))
        val rows = scroll(s)
        assertTrue("the rows scroll", rows.canScrollVertically(1))
        // Scrolled to the end, the screen row's last line (how to undo it) is in view.
        rows.scrollTo(0, rows.getChildAt(0).height)
        Mockup.layout(s, 480, 480)
        assertTrue("the undo line ends in view", box(s, Mockup.label(s, ThisDeviceStep.SCREEN_OFF)).run { height() > 0 && bottom <= box(s, rows).bottom })
        SetupEyes.assertWhole("480x480 at 2", s, 480, 480)
    }

    /** A redraw of the same step (every couple of seconds) keeps the step's own view attached, so a drag isn't cut (#524). */
    @Test fun aRedrawOfTheSameStepKeepsItsViewAttached() {
        val s = thisDevice()
        val row = SetupEyes.tile(s, ThisDeviceStep.HOME)
        var detached = 0
        row.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { detached++ }
        })
        repeat(3) { s.render(s.model!!); Mockup.idle() }
        assertEquals("never detached by a redraw", 0, detached)
        assertTrue(row.isShown)
    }
}
