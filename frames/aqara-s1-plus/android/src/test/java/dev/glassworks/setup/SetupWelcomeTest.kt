package dev.glassworks.setup

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.i18n.Language
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.welcome.GlassTry
import dev.glassworks.welcome.WelcomeGlass
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** "Welcome to Glassworks" (#1878): one tap to the first step, and never a place to be stuck in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class SetupWelcomeTest {
    @get:Rule val lightInPlace = LightInPlace()

    private val title = "Welcome to Glassworks"
    private val offline = SetupOverlay.Model(step = SetupFlow.WIFI, done = emptySet(), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED),
        haUrl = null, haSource = "", panelIp = null, signedIn = false)
    private val found = offline.copy(step = SetupFlow.SIGNIN, done = setOf(SetupFlow.WIFI), haUrl = "http://homeassistant.local:8123", haSource = "mdns", panelIp = "192.0.2.10",
        wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi"))

    /** Frames 16 ms apart: by itself a test's animation runs to its end at once. */
    @Before fun frames() { ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(16)) }
    @After fun noFrames() { ShadowChoreographer.setPaused(false); ShadowChoreographer.setFrameDelay(Duration.ofMillis(1)) }

    private fun after(ms: Long) = repeat((ms / 16).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    private fun up(m: SetupOverlay.Model = offline, touch: Boolean = true): SetupOverlay {
        val a = Mockup.activity()
        val s = SetupOverlay(a, if (touch) TestFrames.s1() else TestFrames.mirror(a))
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.welcome()
        s.render(m)
        after(300)
        return s
    }

    @Test @Config(qualifiers = "w480dp-h480dp-land-hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theLampStaysAboveTheWelcomesWords() {
        Mockup.interFromSources()
        fun check(text: String, lines: Int) {
            val a = Mockup.activity()
            val s = SetupOverlay(a, TestFrames.tablet(a))
            a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
            s.welcome(still = true)
            s.render(offline)
            Mockup.layout(s, 720, 720)
            val heading = Mockup.label(s, text)
            val light = SetupEyes.stage(s).lamp!!.y
            assertEquals(text, lines, heading.lineCount)
            assertTrue("$text starts at ${heading.top}, lamp at $light", light > 0f && light + 14 * s.resources.displayMetrics.density <= heading.top)
        }
        check(title, 1)
        try {
            Language.setProfile("de")
            org.robolectric.RuntimeEnvironment.setFontScale(2f)
            check("Willkommen bei Glassworks", 2)
        } finally {
            Language.setProfile(null)
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test fun itComesFirstAndOneTapLeadsToTheFirstStep() {
        val s = up()
        assertEquals("nothing to tap yet", listOf(title), SetupEyes.texts(s).distinct())
        after(2_000)
        assertEquals(listOf(title, "Get started"), SetupEyes.texts(s).distinct())
        SetupEyes.button(s, "Get started").performClick()
        after(1_500)
        assertTrue(SetupEyes.texts(s).toString(), SetupEyes.sees(s, "Let's get you online"))
        assertFalse(SetupEyes.sees(s, title))
        s.render(offline)
        assertFalse("once", SetupEyes.sees(s, title))
    }

    /** The steps go on under it: whatever setup is at by then is what comes. */
    @Test fun theStepsGoOnUnderIt() {
        val s = up()
        s.render(found)
        after(2_000)
        assertTrue(SetupEyes.sees(s, title))
        SetupEyes.button(s, "Get started").performClick()
        after(1_500)
        assertTrue(SetupEyes.texts(s).toString(), SetupEyes.sees(s, "There it is"))
        assertEquals("its plate landed", 1, SetupEyes.stage(s).plateCount)
    }

    @Test fun withoutTouchItGoesOnByItself() {
        val s = up(touch = false)
        assertFalse("nothing to tap", SetupEyes.views(s).any { it !== s && it.isShown && it.isClickable })
        after(1_500)
        assertTrue(SetupEyes.sees(s, title))
        after(5_500)
        assertFalse(SetupEyes.sees(s, title))
        assertTrue("a step is there", SetupEyes.texts(s).isNotEmpty())
    }

    /** Kiln over USB, a phone on the setup page, Bluetooth: somebody is busy elsewhere, and not in front of it. */
    @Test fun whoeverSetsItUpFromElsewhereNeedntTap() {
        for (m in listOf(offline.copy(helped = true), offline.copy(installer = InstallerWifi("Example-WiFi", InstallerWifi.Phase.CONNECTING)),
            offline.copy(improv = WifiStep.improv(ImprovFacts(running = true, advertising = true, state = dev.glassworks.improv.ImprovState.PROVISIONING))))) {
            val s = up()
            after(3_000)
            assertTrue(SetupEyes.sees(s, title))
            s.render(m)
            after(3_000)
            assertFalse("${m.helped} ${m.installer} ${m.improv.phase}", SetupEyes.sees(s, title))
        }
    }

    @Test fun nobodyTapsForAWhile() {
        val s = up()
        repeat(8) { after(2_000); s.render(offline) } // the app's own refresh doesn't start its time again
        assertTrue(SetupEyes.sees(s, title))
        repeat(4) { after(2_000); s.render(offline) }
        assertTrue(SetupEyes.texts(s).toString(), SetupEyes.sees(s, "Let's get you online"))
    }

    /** The restart that Home Assistant's address needs comes in the next scene's place, not in the middle of this one. */
    @Test fun whatWaitsForItComesInTheNextScenesPlace() {
        val s = up()
        var ran = 0
        assertTrue(s.afterWelcome { ran++ })
        after(3_000)
        assertEquals(0, ran)
        SetupEyes.button(s, "Get started").performClick()
        // The app draws setup every other second, and at any news: no step flashes up on the way out.
        repeat(6) {
            after(100)
            s.render(found)
            assertEquals("${it * 100} ms on the way out", emptyList<String>(), SetupEyes.texts(s).filter { t -> t != title && t != "Get started" })
        }
        after(1_000)
        assertEquals(1, ran)
        assertEquals("nothing in between", emptyList<String>(), SetupEyes.texts(s))
        assertFalse("not up any more: whoever asks now does it at once", s.afterWelcome { ran++ })
    }

    /** All of setup was done from a computer meanwhile. */
    @Test fun theEndOfSetupWaitsForIt() {
        val s = up()
        s.finish(found) {}
        after(1_500)
        assertTrue(SetupEyes.sees(s, title))
        var done = false
        repeat(80) { after(100); done = done || SetupEyes.sees(s, "You're all set") }
        assertTrue(SetupEyes.texts(s).toString(), done)
        after(5_000)
        assertFalse(s.isShowing)
    }

    @Test fun hiddenItComesToNothing() {
        val s = up()
        var ran = 0
        s.afterWelcome { ran++ }
        s.hide()
        after(30_000)
        assertFalse(s.isShowing || s.welcoming)
        assertEquals(0, ran)
        s.render(offline)
        after(500)
        assertTrue(SetupEyes.sees(s, "Let's get you online"))
        assertEquals(1f, SetupEyes.stage(s).alpha, 0f)
    }

    /** The activity is made again, with the restart still waiting: the old one's timers restart nothing. */
    @Test fun takenOffItsWindowItRestartsNothing() {
        val s = up()
        var ran = 0
        s.afterWelcome { ran++ }
        val window = s.parent as ViewGroup
        window.removeView(s)
        after(30_000)
        assertEquals(0, ran)
        window.addView(s)
        s.render(offline)
        after(500)
        assertTrue("on a window again, it's at its step: ${SetupEyes.texts(s)}", SetupEyes.sees(s, "Let's get you online"))
        assertFalse(SetupEyes.sees(s, title))
        assertEquals(1f, SetupEyes.stage(s).alpha, 0f)
    }

    /** A graphics driver took the app down in its first try: the next start has the plain one, once. */
    @Test fun aTryThatTookTheAppDownIsNotMadeAgainAtOnce() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        GlassTry.begin(app)
        assertFalse("this process is still in it", GlassTry.failed(app))
        GlassTry.anotherProcess()
        assertTrue(GlassTry.failed(app))
        assertFalse(WelcomeGlass.possible(app))
        val s = up()
        assertTrue("the plain one", SetupEyes.sees(s, title))
        assertFalse("and it may try again after that", GlassTry.failed(app))
        GlassTry.begin(app); GlassTry.end(app); GlassTry.anotherProcess()
        assertFalse("one that ended well", GlassTry.failed(app))
    }

    /** A screen reader reads the title as it comes, and has a name for the button. */
    @Test fun itIsReadOut() {
        val s = up()
        val t = Mockup.label(s, title)
        assertTrue(t.accessibilityLiveRegion != View.ACCESSIBILITY_LIVE_REGION_NONE)
        after(2_000)
        val b = SetupEyes.button(s, "Get started")
        assertTrue(b.isFocusable && b.height >= 48 * s.resources.displayMetrics.density)
        SetupEyes.assertWhole("welcome", s, s.width, s.height)
    }
}
