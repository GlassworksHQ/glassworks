package dev.glassworks.s1

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.OverlayHost
import dev.glassworks.PaneOverlay
import dev.glassworks.TimerBoard
import dev.glassworks.TimerOverlay
import dev.glassworks.VoiceOverlay
import dev.glassworks.frame.Capability
import dev.glassworks.frame.Frame
import dev.glassworks.glassworksRuntime
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.timers.TimerDoneView
import dev.glassworks.pane.SettingsSection
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.voice.VoiceEvent
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLog

/**
 * A voice run keeps the screen on past the idle timeout, in both Assist looks, from the wake word or push-to-talk,
 * through a follow-up question; the timeout counts again from the end of the run. Driven through the S1 app's own
 * voice path ([S1Panes.onVoiceEvent]) and its own overlays ([S1Panes.overlays]), on the app's screen policy. No
 * MainActivity: its setup tick makes minutes of test time slow, and the overlays are what shows a run.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = KioskApp::class, qualifiers = "w960dp-h480dp-land-hdpi")
class VoiceRunScreenTest {
    private val app = RuntimeEnvironment.getApplication()
    private val runtime get() = app.glassworksRuntime
    private var overlays: List<PaneOverlay> = emptyList()
    private lateinit var menu: KioskSettingsOverlay

    @Before fun setUp() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @After fun tearDown() {
        TimerBoard.dismissFinished()
        TimerBoard.update(emptyList())
        runtime.voiceCancel = null
        overlays.forEach { it.destroy() }
        runtime.screen.stop()
        ShadowChoreographer.setPaused(false)
    }

    /**
     * [ms] of test time, a second at a time as the screen policy ticks: one long idleFor moves the clock to its end
     * before it runs what was due, so a look that closes 1 s after the run would seem to close at the end of the jump.
     */
    private fun advance(ms: Long) {
        var left = ms
        while (left > 0) {
            val step = minOf(left, 1_000L)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(step))
            left -= step
        }
    }

    /** The S1 app's overlays in an activity, and its screen policy started with [look] and the overlay [overlay]. */
    private fun panel(look: String, overlay: Boolean = true, runtime: GlassworksRuntime = this.runtime): S1Panes {
        KioskPrefs(app).apply {
            screenMode = "presence"
            idleOffSec = IDLE_S
            assistLook = look
        }
        PanePrefs(app).voice.overlay = overlay
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        menu = KioskSettingsOverlay(activity)
        val main = Handler(Looper.getMainLooper())
        val parts = runtime.app as S1Panes
        overlays = parts.overlays(runtime, object : OverlayHost {
            override val activity = activity
            override fun openInPage(url: String?) {}
            override fun hideMenu() = menu.hide()
            override fun post(block: () -> Unit) { main.post(block) }
        })
        val root = FrameLayout(activity)
        overlays.forEach { o -> o.view?.let { root.addView(it, o.layoutParams) } }
        root.addView(menu, FrameLayout.LayoutParams(-1, -1))
        activity.setContentView(root, ViewGroup.LayoutParams(-1, -1))
        runtime.screen.start(app)
        ShadowLog.clear()
        advance(50)
        return parts
    }

    @Test fun aFrameWithoutAMicrophonePreparesNeitherOrbEvenWithVoiceOnByDefault() {
        val s1 = AqaraS1Plus()
        val frame = object : Frame by s1 {
            override val provides = s1.provides - Capability.MICROPHONE
        }
        val noMic = KioskApp.runtime(frame, build = runtime.build)
        assertTrue(noMic.paneDefinitions(app).single { it.id == "assist" }.switch == null)
        try {
            panel(KioskPrefs.ASSIST_ORB, runtime = noMic)
            advance(5_000)
            val views = overlays.mapNotNull { it.view }
            val timer = views.filterIsInstance<TimerOverlay>().single()
            val done = (0 until timer.childCount).map(timer::getChildAt).filterIsInstance<TimerDoneView>().single()
            val orbs = listOf(views.filterIsInstance<VoiceOverlay>().single(), done)
            assertEquals(listOf(false, false), orbs.map {
                it.javaClass.getDeclaredField("baked").apply { isAccessible = true }.getBoolean(it)
            })
        } finally {
            noMic.screen.stop()
        }
    }

    /** The idle sleeps the screen policy logged so far. */
    private fun idleSleeps() = ShadowLog.getLogsForTag("Glassworks.Screen").count { it.msg.startsWith("sleep (idle ${IDLE_S}s)") }

    private fun openSettings() {
        menu.show(KioskSettingsOverlay.Model(listOf(SettingsSection("screen", "Screen", emptyList())), "1.2.0"))
        advance(300)
        assertTrue(menu.isShowing)
    }

    /** Dispatch through the window so a menu still covering the layer would take the tap. */
    private fun tapCenter() {
        val activity = menu.context as Activity
        val decor = activity.window.decorView
        // Let the menu's fade finish on the paused choreographer before sending the touch.
        repeat(20) { advance(16) }
        assertFalse("the menu still intercepts taps", menu.isShown)
        assertTrue("the window is laid out", decor.width > 0 && decor.height > 0)
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, now, action, decor.width / 2f, decor.height / 2f, 0)
            try { activity.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        advance(50)
    }

    @Test fun aRingingTimerClosesSettingsOnceAndTakesTheTap() {
        panel(KioskPrefs.ASSIST_ORB)
        val timer = overlays.map { it.view }.filterIsInstance<TimerOverlay>().single()
        openSettings()
        TimerBoard.update(listOf(TimerBoard.Entry("tea", "Tea", 60, 5, true)))
        timer.refresh()
        assertTrue("a countdown stays behind Settings", menu.isShowing)
        TimerBoard.finished("Tea")
        TimerBoard.update(emptyList())
        timer.refresh()
        advance(500)
        assertFalse(menu.isShowing)
        assertTrue(TimerBoard.done.isNotEmpty())
        tapCenter()
        assertTrue(TimerBoard.done.isEmpty())

        openSettings()
        TimerBoard.finished("Toast")
        timer.refresh()
        assertFalse(menu.isShowing)
        openSettings()
        TimerBoard.finished("Coffee")
        timer.refresh()
        advance(1_100)
        assertTrue("the same done screen updated", menu.isShowing)
    }

    @Test fun theOrbClosesSettingsOnceAndTakesTheTap() = voiceReveal(KioskPrefs.ASSIST_ORB)

    @Test fun theEdgeGlowClosesSettingsOnceAndTakesTheTap() = voiceReveal(KioskPrefs.ASSIST_GLOW)

    private fun voiceReveal(look: String) {
        val parts = panel(look)
        var cancelled = false
        runtime.voiceCancel = { cancelled = true }
        openSettings()
        parts.onVoiceEvent(runtime, VoiceEvent.WakeDetected)
        advance(500)
        assertFalse(menu.isShowing)
        openSettings()
        parts.onVoiceEvent(runtime, VoiceEvent.Listening)
        advance(300)
        assertTrue(menu.isShowing)
        menu.hide()
        advance(500)
        tapCenter()
        assertTrue(cancelled)
    }

    @Test fun aRunWithNoVisibleLayerLeavesSettingsOpen() {
        val parts = panel(KioskPrefs.ASSIST_ORB, overlay = false)
        openSettings()
        parts.onVoiceEvent(runtime, VoiceEvent.Listening)
        advance(300)
        assertTrue(menu.isShowing)
    }

    @Test fun changingTheAssistLookDoesNotRevealTheSameRunAgain() {
        val parts = panel(KioskPrefs.ASSIST_ORB)
        parts.onVoiceEvent(runtime, VoiceEvent.Listening)
        openSettings()
        KioskPrefs(app).assistLook = KioskPrefs.ASSIST_GLOW
        parts.onVoiceEvent(runtime, VoiceEvent.Thinking)
        advance(300)
        assertTrue(menu.isShowing)
    }

    /**
     * Runs [events] (each followed by twice the idle timeout with no other voice event), then Idle, and checks the
     * screen stayed on through all of it and turns off one full idle timeout after the run is over.
     */
    private fun S1Panes.runHoldsTheScreen(vararg events: VoiceEvent) {
        assertEquals("on before the run", 0, idleSleeps())
        for (e in events) {
            onVoiceEvent(runtime, e)
            advance(2 * IDLE_S * 1000L)
            assertEquals("still on after $e and twice the idle timeout", 0, idleSleeps())
        }
        onVoiceEvent(runtime, VoiceEvent.Idle)
        advance(IDLE_S * 1000L - 1_000)
        assertEquals("on for a whole idle timeout after the run", 0, idleSleeps())
        advance(LOOK_GONE_MS + 2_000) // the look's closing moment and exit, then the rest of the timeout
        assertEquals("then off", 1, idleSleeps())
    }

    @Test fun aWakeWordRunWithTheEdgeGlowHoldsTheScreen() =
        panel(KioskPrefs.ASSIST_GLOW).runHoldsTheScreen(VoiceEvent.WakeDetected, VoiceEvent.Listening, VoiceEvent.Thinking, VoiceEvent.Speaking)

    @Test fun aWakeWordRunWithTheOrbHoldsTheScreen() =
        panel(KioskPrefs.ASSIST_ORB).runHoldsTheScreen(VoiceEvent.WakeDetected, VoiceEvent.Listening, VoiceEvent.Thinking, VoiceEvent.Speaking)

    /** Push-to-talk starts at listening; the answer asks back, and the follow-up listens with no Idle in between. */
    @Test fun aPushToTalkRunWithAFollowUpQuestionHoldsTheScreen() = panel(KioskPrefs.ASSIST_GLOW).runHoldsTheScreen(
        VoiceEvent.Listening, VoiceEvent.Thinking, VoiceEvent.Speaking,
        VoiceEvent.Listening, VoiceEvent.Thinking, VoiceEvent.Speaking,
    )

    /** With the voice overlay off nothing shows the run, and it still holds the screen. */
    @Test fun aRunHoldsTheScreenWithTheOverlayOff() =
        panel(KioskPrefs.ASSIST_ORB, overlay = false).runHoldsTheScreen(VoiceEvent.WakeDetected, VoiceEvent.Listening, VoiceEvent.Thinking, VoiceEvent.Speaking)

    private companion object {
        /** The shortest idle timeout the panel's settings offer. */
        const val IDLE_S = 30
        /** Longer than either look's closing hold and exit (an error's 2.8 s is the longest). */
        const val LOOK_GONE_MS = 4_000L
    }
}
