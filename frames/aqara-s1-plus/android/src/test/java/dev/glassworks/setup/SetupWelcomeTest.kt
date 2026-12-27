package dev.glassworks.setup

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.RectF
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.i18n.Language
import dev.glassworks.theme.Themes
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.PlateStack
import dev.glassworks.welcome.GlassTry
import dev.glassworks.welcome.WelcomeGlass
import dev.glassworks.welcome.WelcomeScene
import java.time.Duration
import kotlin.math.abs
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

    // ---- the panel's screen goes off

    /** Counts what under it asks to be drawn. */
    private class Counter(context: android.content.Context) : android.widget.FrameLayout(context) {
        var draws = 0
        private val canvas = android.graphics.Canvas(android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888))
        /** Android draws what asked for it, and only then hears of it again. */
        fun frames(ms: Long) = repeat((ms / 16).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); draw(canvas) }
        override fun onDescendantInvalidated(child: View, target: View) { draws++; super.onDescendantInvalidated(child, target) }
    }

    private fun upIn(m: SetupOverlay.Model = offline, touch: Boolean = true): Pair<SetupOverlay, Counter> {
        val a = Mockup.activity()
        val s = SetupOverlay(a, if (touch) TestFrames.s1() else TestFrames.mirror(a))
        val c = Counter(a).apply { addView(s, ViewGroup.LayoutParams(-1, -1)) }
        a.setContentView(c, ViewGroup.LayoutParams(-1, -1))
        s.welcome()
        s.render(m)
        after(300)
        return s to c
    }

    @Test fun anEarlySleepWakesToTheFinishedWelcome() {
        for (ms in listOf(0L, 300L, 800L, 1_200L, 1_500L)) {
            val a = Mockup.activity()
            val s = SetupOverlay(a, TestFrames.s1())
            val c = Counter(a).apply { addView(s, ViewGroup.LayoutParams(-1, -1)) }
            a.setContentView(c, ViewGroup.LayoutParams(-1, -1))
            s.welcome()
            s.render(offline)
            after(ms)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms % 16))
            s.screenChanged(false)
            // Let the window handle any pending layout. Forcing a canvas draw here would start
            // Android's focus ripple on the overlay for the first time while the screen is off.
            after(80)
            c.draws = 0
            after(9_920)
            assertEquals("no drawing in the dark at $ms", 0, c.draws)
            assertFalse("still dark at $ms", SetupEyes.sees(s, "Get started"))
            s.screenChanged(true)
            after(16)
            assertTrue("first frame after sleep at $ms", SetupEyes.sees(s, "Get started"))
            val button = SetupEyes.button(s, "Get started")
            assertEquals(1f, button.alpha, 0f)
            assertEquals(0f, button.translationY, 0f)
            button.performClick()
            after(1_500)
            assertTrue(SetupEyes.sees(s, "Let's get you online"))
        }
    }

    @Test fun aLaterSleepPausesTheOpeningAndResumesItOnWake() {
        val (s, c) = upIn()
        c.frames(1_040)
        c.draws = 0
        c.frames(200)
        assertTrue("it moves", c.draws > 5)
        s.screenChanged(false)
        c.frames(100)
        c.draws = 0
        c.frames(5_000)
        assertEquals("in the dark", 0, c.draws)
        assertEquals("and gets no further", listOf(title), SetupEyes.texts(s).distinct())
        s.screenChanged(true)
        c.frames(16)
        assertFalse("still finishing", SetupEyes.sees(s, "Get started"))
        c.frames(2_000)
        assertTrue("on again, it goes on", c.draws > 5)
        assertEquals(listOf(title, "Get started"), SetupEyes.texts(s).distinct())
        SetupEyes.button(s, "Get started").performClick()
        after(1_500)
        assertTrue(SetupEyes.texts(s).toString(), SetupEyes.sees(s, "Let's get you online"))
    }

    /** Its time to go on runs in the dark: before its words were there, and after. */
    @Test fun inTheDarkItStillGoesOnByItself() {
        for (before in listOf(0L, 500L, 3_000L)) {
            val (s, _) = upIn()
            after(before)
            s.screenChanged(false)
            repeat(8) { after(2_000); s.render(offline) }
            assertTrue("$before: not yet", s.welcoming)
            repeat(4) { after(2_000); s.render(offline) }
            assertFalse("$before: over", s.welcoming)
            s.screenChanged(true)
            after(500)
            assertTrue("$before: ${SetupEyes.texts(s)}", SetupEyes.sees(s, "Let's get you online"))
            assertFalse(SetupEyes.sees(s, title))
            assertEquals("$before: lamp lit on next step", 1f, SetupEyes.stage(s).lamp!!.lit, 0f)
        }
    }

    @Test fun inTheDarkItGoesOnWhereNobodyCanTapAndItsBarStands() {
        val (s, c) = upIn(touch = false)
        c.frames(2_000)
        c.draws = 0
        c.frames(300)
        assertTrue("its words are there, and the bar runs", SetupEyes.sees(s, title) && c.draws > 5)
        s.screenChanged(false)
        c.frames(100)
        c.draws = 0
        c.frames(1_000)
        assertEquals("its bar stands still", 0, c.draws)
        after(20_000)
        assertFalse(s.welcoming)
        s.screenChanged(true)
        after(500)
        assertFalse(SetupEyes.sees(s, title))
    }

    /** With a screen reader it stays a minute, the dark included. */
    @Test fun aScreenReadersTimeIsTheSameInTheDark() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        shadowOf(app.getSystemService(android.view.accessibility.AccessibilityManager::class.java)).setTouchExplorationEnabled(true)
        val (s, _) = upIn()
        after(3_000)
        s.screenChanged(false)
        after(20_000)
        s.screenChanged(true)
        after(20_000)
        assertTrue("40 s", s.welcoming && SetupEyes.sees(s, "Get started"))
        after(25_000)
        assertTrue(SetupEyes.texts(s).toString(), SetupEyes.sees(s, "Let's get you online"))
    }

    /** "Get started" was tapped, and the screen goes off on the way: the step is there at once, and what waited comes. */
    @Test fun theWayOutIsOverWhenTheScreenGoesOff() {
        val (s, _) = upIn()
        after(3_000)
        var ran = 0
        s.afterWelcome { ran++ }
        SetupEyes.button(s, "Get started").performClick()
        after(100)
        assertEquals("on its way", 0, ran)
        s.screenChanged(false)
        assertEquals(1, ran)
        s.render(offline)
        s.screenChanged(true)
        after(500)
        assertTrue(SetupEyes.texts(s).toString(), SetupEyes.sees(s, "Let's get you online"))
    }

    /** Asked for while the screen is off: it waits for somebody to see it. */
    @Test fun itBeginsOnceTheScreenIsOn() {
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.s1())
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.screenChanged(false)
        s.welcome()
        s.render(offline)
        after(4_000)
        assertFalse(SetupEyes.sees(s, "Get started"))
        s.screenChanged(true)
        after(4_000)
        assertTrue(SetupEyes.texts(s).toString(), SetupEyes.sees(s, "Get started"))
    }

    /** One line of the log says which scene ran, and why it was the plain one. */
    @Test fun theLogSaysWhichSceneRan() {
        org.robolectric.shadows.ShadowLog.clear()
        fun said() = org.robolectric.shadows.ShadowLog.getLogsForTag(WelcomeGlass.TAG).map { it.msg }.filter { it.startsWith("ran as") }
        val (s, _) = upIn()
        after(3_000)
        SetupEyes.button(s, "Get started").performClick()
        after(1_500)
        assertEquals(listOf("ran as plain:no-opengl-es3"), said())
    }

    /** First frame matches the boot screen's stack within 1 px, and the lamp stays centered within 1 px from its first visible frame. */
    @Test @Config(qualifiers = "w1024dp-h600dp-land-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun firstFrameMatchesBootStackAndLampStaysCentered() = checkBootAndLamp(1024, 600)

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun firstFrameMatchesBootStackAndLampStaysCenteredOnS1() = checkBootAndLamp(1440, 720)

    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun firstFrameMatchesBootStackAndLampStaysCenteredOnSquare() = checkBootAndLamp(480, 480)

    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun firstFrameMatchesBootStackAndLampStaysCenteredUpright() = checkBootAndLamp(800, 1280)

    private fun checkBootAndLamp(w: Int, h: Int) {
        Mockup.interFromSources()
        for (priorStep in listOf(false, true)) {
            val a = Mockup.activity()
            val host = FrameLayout(a)
            val loading = LoadingOverlay(a).apply { show(LoadingOverlay.State.Connecting("Starting up", "")); hold() }
            val s = SetupOverlay(a, if (w == 1440) TestFrames.s1() else TestFrames.tablet(a)).apply { boot = { loading.bootLook() } }
            host.addView(loading, FrameLayout.LayoutParams(w, h))
            host.addView(s, FrameLayout.LayoutParams(w, h))
            a.setContentView(host, ViewGroup.LayoutParams(w, h))
            after(16)
            Mockup.layout(host, w, h)
            Mockup.layout(host, w, h)
            // TextView with EXACTLY width+height builds its Layout on first draw, just like the live boot screen before welcome.
            loading.draw(Canvas(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)))
            if (priorStep) {
                // Aim the lamp for the Wi-Fi step (off to the left on wide screens) before welcome starts.
                s.render(offline)
                Mockup.layout(host, w, h)
                after(400)
            }
            s.welcome()
            s.render(offline)
            Mockup.layout(host, w, h)

            val boot = requireNotNull(loading.bootLook()) { "boot stack laid out" }
            val scene = SetupEyes.views(s).filterIsInstance<WelcomeScene>().single()
            val plates = SetupEyes.views(scene).filterIsInstance<PlateStack>().single()
            val lamp = requireNotNull(SetupEyes.stage(s).lamp)

            // First frame: all three plates lie at the boot stack's exact place and size (within 1 px), no flat front-on shape.
            val actual = RectF()
            val expected = RectF()
            val path = Path()
            for (i in 0..2) {
                val p = plates.plates[i]
                assertEquals("plate $i lies flat on frame 0 (priorStep=$priorStep)", 0f, p.look.standing, 0f)
                path.reset(); p.pose.addTo(path); path.computeBounds(actual, true)
                path.reset(); plates.stacked(i, boot.stack).lift(LoadingOverlay.BOOT_LIFTS[i]).addTo(path); path.computeBounds(expected, true)
                assertTrue("plate $i left ${actual.left} vs ${expected.left}", abs(actual.left - expected.left) <= 1f)
                assertTrue("plate $i top ${actual.top} vs ${expected.top}", abs(actual.top - expected.top) <= 1f)
                assertTrue("plate $i right ${actual.right} vs ${expected.right}", abs(actual.right - expected.right) <= 1f)
                assertTrue("plate $i bottom ${actual.bottom} vs ${expected.bottom}", abs(actual.bottom - expected.bottom) <= 1f)
            }
            assertEquals("top plate lit at boot", 1f, plates.plates[0].look.glass, 0f)
            assertTrue("lower plates outlined at boot", plates.plates[1].look.line > 0f && plates.plates[2].look.line > 0f)
            assertEquals("lamp dark on frame 0", 0f, lamp.lit, 0f)

            // Lamp stays centered within 1 px of the mark from frame 0 through the finished picture.
            val markCenterX = scene.mark.left + 60f * scene.mark.unit
            assertTrue("frame 0 lamp.x=${lamp.x} vs mark=$markCenterX (priorStep=$priorStep)", abs(lamp.x - markCenterX) <= 1f)
            var sawLit = false
            for (step in 1..200) {
                after(16)
                if (lamp.lit > 0f) sawLit = true
                assertTrue("step $step lamp.x=${lamp.x} vs mark=$markCenterX (priorStep=$priorStep)", abs(lamp.x - markCenterX) <= 1f)
            }
            assertTrue("lamp turned on during welcome (priorStep=$priorStep)", sawLit && lamp.lit > 0.99f)
        }
    }

    /** Closing a searching setup preview, letting it hide completely, and opening the welcome keeps the lamp centered. */
    @Test @Config(qualifiers = "w1024dp-h600dp-land-mdpi")
    fun reopeningWelcomeAfterHiddenSearchingPreviewKeepsLampCentered() {
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.tablet(a))
        a.setContentView(s, ViewGroup.LayoutParams(1024, 600))
        after(16)
        // Lay out once visible so SetupStage has a real width when entering the searching scene.
        s.render(offline.copy(preview = true))
        Mockup.layout(s, 1024, 600)
        after(16)
        val searching = offline.copy(
            preview = true,
            step = SetupFlow.HA,
            done = setOf(SetupFlow.WIFI),
            wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi"),
            haUrl = null,
        )
        s.render(searching)
        Mockup.layout(s, 1024, 600)
        after(400)
        assertTrue("searching preview animates the stage", SetupEyes.stage(s).running)

        s.hide()
        after(500)
        assertEquals("preview is completely gone", View.GONE, s.visibility)
        assertFalse("stage stopped when hidden", SetupEyes.stage(s).running)

        s.welcome()
        s.render(offline.copy(preview = true))
        Mockup.layout(s, 1024, 600)
        val scene = SetupEyes.views(s).filterIsInstance<WelcomeScene>().single()
        val lamp = requireNotNull(SetupEyes.stage(s).lamp)
        val markCenterX = scene.mark.left + 60f * scene.mark.unit
        assertEquals("lamp starts dark", 0f, lamp.lit, 0f)
        assertTrue("frame 0 lamp.x=${lamp.x} vs mark=$markCenterX", abs(lamp.x - markCenterX) <= 1f)
        for (step in 1..200) {
            after(16)
            assertTrue("step $step lamp.x=${lamp.x} vs mark=$markCenterX", abs(lamp.x - markCenterX) <= 1f)
        }
        assertTrue("lamp turned on during welcome", lamp.lit > 0.99f)
    }

    /** Closed in the middle of the welcome, it fades without a stack nobody has seen yet, in the corner or anywhere. */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun closingAPreviewDuringTheWelcomeShowsNoStack() {
        val s = up(offline.copy(preview = true))
        Mockup.layout(s, 1440, 720)
        after(500)
        assertTrue("still the welcome", s.welcoming)
        s.hide()
        after(100)
        val stage = SetupEyes.stage(s)
        assertEquals("on its way out", View.VISIBLE, s.visibility)
        assertTrue("the stage fades with it", stage.alpha > 0f)
        val drawn = Bitmap.createBitmap(stage.width, stage.height, Bitmap.Config.ARGB_8888)
        stage.draw(Canvas(drawn))
        assertTrue("no stack on it", drawn.sameAs(Bitmap.createBitmap(stage.width, stage.height, Bitmap.Config.ARGB_8888)))
        after(500)
        assertEquals(View.GONE, s.visibility)
    }

    /** With reduced motion, the finished picture and centered lamp appear at once. */
    @Test @Config(qualifiers = "w1024dp-h600dp-land-mdpi")
    fun reducedMotionShowsFinishedPictureAndCenteredLampAtOnce() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            val a = Mockup.activity()
            val s = SetupOverlay(a, TestFrames.tablet(a))
            a.setContentView(s, ViewGroup.LayoutParams(1024, 600))
            after(16)
            s.welcome()
            s.render(offline)
            Mockup.layout(s, 1024, 600)
            val scene = SetupEyes.views(s).filterIsInstance<WelcomeScene>().single()
            val lamp = requireNotNull(SetupEyes.stage(s).lamp)
            assertTrue("button immediately visible", SetupEyes.sees(s, "Get started"))
            assertEquals(1f, SetupEyes.button(s, "Get started").alpha, 0f)
            assertEquals(1f, lamp.lit, 0f)
            assertTrue("lamp centered at once: ${lamp.x}", abs(lamp.x - (scene.mark.left + 60f * scene.mark.unit)) <= 1f)
        } finally {
            Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    /** Title and button contrast over the welcome lamp is at least 4.5:1. */
    @Test @Config(qualifiers = "w1024dp-h600dp-land-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun textOverTheLampMeetsContrastRatio() {
        Mockup.interFromSources()
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.tablet(a))
        a.setContentView(s, ViewGroup.LayoutParams(1024, 600))
        shadowOf(Looper.getMainLooper()).idle()
        s.welcome(still = true)
        s.render(offline)
        Mockup.layout(s, 1024, 600)
        after(300)
        assertEquals(1f, SetupEyes.stage(s).lamp!!.lit, 0f)
        val scene = SetupEyes.views(s).filterIsInstance<WelcomeScene>().single()
        val headings = SetupEyes.views(scene).filterIsInstance<TextView>().filter { "Glassworks" in it.text }.toList()
        assertEquals(2, headings.size)
        val softInk = 0xA6F4F6FA.toInt()
        val brightInk = 0xFFF4F6FA.toInt()
        for ((index, label) in headings.withIndex()) {
            val box = SetupEyes.box(s, label)
            val bmp = Bitmap.createBitmap(label.width, label.height, Bitmap.Config.ARGB_8888)
            fun draw() = IntArray(label.width * label.height).also {
                bmp.eraseColor(Color.TRANSPARENT)
                s.draw(Canvas(bmp).apply { translate(-box.left.toFloat(), -box.top.toFloat()) })
                bmp.getPixels(it, 0, label.width, 0, 0, label.width, label.height)
            }
            val shown = draw()
            label.visibility = View.INVISIBLE
            val backing = draw()
            label.visibility = View.VISIBLE
            val ink = if (index == 0) softInk else brightInk
            var lowest = Double.POSITIVE_INFINITY
            for (i in shown.indices) {
                if (shown[i] == backing[i]) continue
                val blended = Themes.mix(backing[i], ink and 0xFFFFFF or (0xFF shl 24), Color.alpha(ink) / 255f)
                lowest = minOf(lowest, Themes.contrast(blended, backing[i]))
            }
            assertTrue("heading $index contrast $lowest < 4.5", lowest.isFinite() && lowest >= 4.5)
        }
    }
}
