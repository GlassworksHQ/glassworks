package dev.glassworks.setup

import android.app.Application
import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.ImageView
import dev.glassworks.frame.Frame
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.SetupLight
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Setup in each shape it has a layout for, and with letters twice their size (#1878): on every scene nothing is cut or
 * lies over anything else, the way on is on screen, and a screen reader has a name for all that takes a tap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupShapesTest {
    @Before fun ready() = Mockup.interFromSources()
    @After fun reset() { RuntimeEnvironment.setFontScale(1f); SetupLight.now = SetupLight.BRAND }

    private fun walk(w: Int, h: Int, letters: Float = 1f, frame: (Context) -> Frame = { TestFrames.tablet(it) }) {
        RuntimeEnvironment.setFontScale(letters)
        val seen = ArrayList<String>()
        val wrong = ArrayList<String>()
        SetupScenes(w, h, frame) { name, s ->
            seen += name
            for (check in listOf(::whole, ::wayOn, ::spoken)) try { check(name, s, w, h) } catch (e: AssertionError) { wrong += e.message.orEmpty() }
        }.all()
        assertEquals(emptyList<String>(), wrong)
        assertEquals("every scene: $seen", 16, seen.size)
    }

    private fun whole(at: String, s: View, w: Int, h: Int) = SetupEyes.assertWhole(at, s, w, h)

    /** The button that goes on is whole on the screen, not under its edge or its scroll. */
    private fun wayOn(at: String, s: View, w: Int, h: Int) {
        val go = SetupEyes.shown(s).firstOrNull { it.isClickable && it.text.toString() in listOf("That's my home", "Continue", "Open Home", "Connect", "Allow camera access") }
        assertEquals("$at has a button that goes on", at !in byThemselves, go != null)
        if (go == null) return
        assertTrue("$at: '${go.text}' is whole on the screen", SetupEyes.whole(s, go))
    }

    /** The scenes that go on by themselves, or by something on a row or on a phone. */
    private val byThemselves = setOf("01-wifi", "02-wifi-joining", "05-signin", "06-hello", "07-add", "14-opening")

    private fun spoken(at: String, s: View, w: Int, h: Int) {
        val dp = s.resources.displayMetrics.density
        for (v in SetupEyes.views(s).filter { it !== s && it.isShown && it.isClickable }) {
            val info = AccessibilityNodeInfo.obtain(v)
            v.onInitializeAccessibilityNodeInfo(info)
            val name = info.contentDescription ?: info.text ?: SetupEyes.shown(v).firstOrNull()?.text ?: (v as? EditText)?.hint
            assertTrue("$at: a ${v::class.java.simpleName} that takes a tap has a name", !name.isNullOrBlank())
            assertTrue("$at: '$name' is big enough for a finger (${v.width / dp} by ${v.height / dp})", v.height >= 47 * dp && v.width >= 47 * dp)
        }
        // What the scene is about is read as it comes.
        val title = SetupEyes.shown(s).maxByOrNull { it.textSize }!!
        assertTrue("$at: '${title.text}' is read out", SetupEyes.up(title).any { it.accessibilityLiveRegion != View.ACCESSIBILITY_LIVE_REGION_NONE })
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun theS1() = walk(1440, 720) { TestFrames.s1() }
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun theS1WithLargeLetters() = walk(1440, 720, 2f) { TestFrames.s1() }
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun tablet() = walk(1280, 800)
    @Test @Config(qualifiers = "w1024dp-h600dp-land-mdpi") fun smallTablet() = walk(1024, 600)
    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi") fun tabletUpright() = walk(800, 1280)
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun square480() = walk(480, 480)
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun square480WithLargeLetters() = walk(480, 480, 2f)
    @Test @Config(qualifiers = "w480dp-h480dp-land-hdpi") fun square720() = walk(720, 720)
    @Test @Config(qualifiers = Mockup.PORTRAIT) fun portraitPanel() = walk(750, 1334)
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun phone() = walk(720, 1600) { TestFrames.phone(it) }
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun phoneWithLargeLetters() = walk(720, 1600, 2f) { TestFrames.phone(it) }

    /** A slow panel keeps no picture of the step that goes, and nothing on it moves for ever. */
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun aSlowPanelDrawsLess() {
        var rings = false
        var turned = 1f
        fun pictures(slow: Boolean): Int {
            var most = 0
            rings = false
            turned = 1f
            SetupScenes(1440, 720, { TestFrames.s1() }) { _, _ -> }.apply {
                overlay.slow = slow
                watch = {
                    rings = rings || SetupEyes.views(overlay).filterIsInstance<SetupStage>().single().rings
                    turned = minOf(turned, (overlay.background as SetupSky).mix)
                    most = maxOf(most, SetupEyes.views(overlay).filterIsInstance<ImageView>().count { it.isShown && (it.drawable as? BitmapDrawable)?.bitmap?.let { b -> b.width > 300 } == true })
                }
            }.all()
            return most
        }
        assertEquals("a slow panel", 0, pictures(slow = true))
        assertTrue("no rings that go on for ever", !rings)
        assertEquals("the sky has its new light at once", 1f, turned, 0f)
        SetupLight.now = SetupLight.BRAND // it turns again
        assertEquals("any other: the step that goes fades as a picture", 1, pictures(slow = false))
        assertTrue("its rings go on, and the sky turns", rings && turned < 1f)
    }
}
