package dev.glassworks.setup

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.SetupLight
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** The panel's screen goes off while somebody sets it up: setup draws nothing, and it's whole when the screen is on again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupInTheDarkTest {
    @get:Rule val lightInPlace = LightInPlace()

    @Before fun aFrameAtATime() { ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(16)) }
    @After fun reset() { ShadowChoreographer.setPaused(false); SetupLight.now = SetupLight.BRAND }

    /** Counts what under it asks to be drawn. */
    private class Counter(context: Context) : FrameLayout(context) {
        var draws = 0
        var last = ""
        override fun onDescendantInvalidated(child: View, target: View) {
            draws++
            last = target.javaClass.simpleName
            super.onDescendantInvalidated(child, target)
        }
    }

    private val a = Mockup.activity()
    private val s = SetupOverlay(a, TestFrames.s1()).apply { can = SetupMove.ALL }
    private val counter = Counter(a).apply { addView(s, ViewGroup.LayoutParams(-1, -1)); a.setContentView(this, ViewGroup.LayoutParams(-1, -1)) }

    private fun pass(ms: Long) = repeat((ms / 16).toInt() + 1) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
    private fun at(step: String, vararg done: String, url: String? = "http://192.0.2.10:8123", signedIn: Boolean = false) = SetupOverlay.Model(
        step = step, done = done.toSet(), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi"), haUrl = url, haSource = "mdns", panelIp = "192.0.2.10", signedIn = signedIn, homeChosen = true)
    private fun render(m: SetupOverlay.Model) { s.render(m); pass(100) }

    @Test fun hidingMidStepSettlesTheWords() {
        android.provider.Settings.Global.putFloat(a.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        render(at(SetupFlow.SIGNIN, SetupFlow.WIFI))
        pass(2000)
        s.render(at(SetupFlow.WIFI))
        val moving = SetupEyes.shown(s).flatMap { SetupEyes.up(it).takeWhile { v -> v !== s } }.filter { it.alpha == 0f }.toList()
        assertTrue("caught the start of the move", moving.isNotEmpty())
        s.hideNow()
        assertTrue("all the words are ready for next time", moving.all { it.alpha == 1f && it.translationX == 0f && it.translationY == 0f })
    }

    @Test fun hidingStopsTheMeasurementAndRestoresBothLayers() {
        render(at(SetupFlow.SIGNIN, SetupFlow.WIFI).copy(preview = true))
        val lamp = SetupEyes.stage(s).lamp!!
        val before = s.can
        assertTrue(s.measure("light", setOf(SetupMove.LIGHT), .8f, 1700, "lamp"))
        s.hide()
        assertEquals(before, s.can)
        assertEquals(dev.glassworks.ui.Uplight.Draws.BOTH, lamp.draws)
        pass(4500)
        assertFalse(lamp.spreads)
    }

    private val canvas by lazy { Canvas(Bitmap.createBitmap(counter.width, counter.height, Bitmap.Config.ARGB_8888)) }

    private fun draws(ms: Long): Int {
        // Robolectric doesn't draw the window. A view that is still dirty needn't ask for another frame.
        counter.draw(canvas)
        counter.draws = 0
        pass(ms)
        return counter.draws
    }

    /** Off for a while: at most what's on its way out for half a second draws, and then nothing. */
    private fun dark(what: String, afterWake: Long = 3_000, meanwhile: () -> Unit = {}) {
        counter.draw(canvas)
        s.screenChanged(false)
        meanwhile()
        counter.draw(canvas)
        pass(500)
        counter.draws = 0
        pass(2_000)
        assertEquals("$what draws in the dark: ${counter.last}", 0, counter.draws)
        s.screenChanged(true)
        pass(afterWake)
        assertEquals("$what: nothing is half there", emptyList<String>(), SetupEyes.shown(s).filter { t -> SetupEyes.up(t).takeWhile { it !== s }.any { it.alpha < 1f || it.translationX != 0f || it.translationY != 0f } }.map { it.text.toString() }.toList())
    }

    @Test fun aStepThatRests() {
        render(at(SetupFlow.SIGNIN, SetupFlow.WIFI))
        pass(4_000)
        val said = SetupEyes.texts(s)
        assertTrue("$said", "Scan to sign in" in said)
        dark("the code")
        assertEquals("the same step", said, SetupEyes.texts(s))
    }

    @Test fun aHomesColorsOnTheirWay() {
        render(at(SetupFlow.SIGNIN, SetupFlow.WIFI))
        pass(4_000)
        s.greet("Alex", SetupLight.of("#fbbf6b", "#2dd4bf"))
        assertTrue("the new colors are on their way", s.lampSpreads)
        pass(700)
        assertTrue("they spread", draws(200) > 0)
        dark("the light")
        assertFalse(s.lampSpreads)
    }

    /** It looks for a home, somebody typed half an address: a line blinks there. */
    @Test fun whatLoopsAndBlinks() {
        render(at(SetupFlow.SIGNIN, SetupFlow.WIFI, url = null))
        assertTrue("it looks", draws(500) > 0)
        // Robolectric ends even an infinite animator after its second round.
        dark("the search", afterWake = 1_000)
        assertTrue("and goes on with the screen", draws(500) > 0)
        SetupEyes.button(s, "Type the address instead").performClick()
        pass(1_000)
        val field = SetupEyes.views(s).filterIsInstance<EditText>().first { it.isShown }
        field.requestFocus(); field.setText("192.0.2")
        dark("the address")
        assertTrue(field.isShown && field.isCursorVisible && field.text.toString() == "192.0.2")
    }

    /** Setup goes on in the dark, by a phone or by itself: whoever switches the screen on finds the step it's at. */
    @Test fun aStepThatCameInTheDark() {
        render(at(SetupFlow.SIGNIN, SetupFlow.WIFI))
        pass(4_000)
        dark("Add this panel") { s.render(at(SetupFlow.HA, SetupFlow.WIFI, SetupFlow.SIGNIN, signedIn = true)); pass(SetupOverlay.HELLO_MS + 1_000) }
        assertFalse("${SetupEyes.texts(s)}", "Scan to sign in" in SetupEyes.texts(s))
        SetupEyes.assertWhole("the step that came", s, s.width, s.height)
    }
}
