/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.VoiceOverlay
import dev.glassworks.i18n.Language
import dev.glassworks.testing.EndsScreens
import dev.glassworks.theme.Themes
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.voice.VoiceEvent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * Full-screen Assist overlay on [dev.glassworks.ui.OverlayStage]: listening, live heard transcript, thinking, short &
 * long answers, error state, follow-up questions, cancel/close, local-error filtering, announcements, no-touch panels,
 * TalkBack live region, reduced motion, German fit at 480×480, and zero lamp memory when hidden or on light homes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class VoiceOverlayTest {
    @get:Rule val screens = EndsScreens()
    @get:Rule val light = LightInPlace()

    @Before fun setUp() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        Mockup.interFromSources()
        setAnimatorScale(1f)
    }

    @After fun tearDown() {
        Language.reset()
        VoiceLevels.mic = 0f
        VoiceLevels.ttsPlaying = false
        setAnimatorScale(1f)
    }

    private fun setAnimatorScale(scale: Float) {
        Settings.Global.putFloat(
            RuntimeEnvironment.getApplication().contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            scale,
        )
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun stage(
        pick: Themes.Pick = Themes.DEFAULT,
        touch: Boolean = true,
        w: Int = 1440,
        h: Int = 720,
    ): Pair<FrameLayout, VoiceOverlay> {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(a)
        val voice = VoiceOverlay(a).apply {
            this.theme = { pick }
            this.touch = { touch }
            this.onCancel = {}
        }
        root.addView(voice, FrameLayout.LayoutParams(-1, -1))
        a.setContentView(root, ViewGroup.LayoutParams(-1, -1))
        Mockup.layout(root, w, h)
        return root to voice
    }

    private fun field(v: VoiceOverlay, name: String): View =
        VoiceOverlay::class.java.getDeclaredMethod("get" + name.replaceFirstChar(Char::uppercase)).apply { isAccessible = true }.invoke(v) as View

    private fun text(v: VoiceOverlay, name: String): String = (field(v, name) as TextView).text.toString()

    @Test fun fullRunTransitionsThroughListenHeardThinkAnswerAndQuietDone() {
        val (_, voice) = stage()
        val shown = ArrayList<Boolean>()
        voice.onShowingChanged = { shown += it }

        var ui = VoiceUi("idle")
        // 1. Listening (no heard text yet)
        ui = ui.on(VoiceEvent.Listening)
        voice.update(ui, enabled = true)
        idle(400)
        assertEquals(View.VISIBLE, voice.visibility)
        assertEquals(listOf(true), shown)
        assertEquals("Assist", text(voice, "eyebrow"))
        assertEquals("Listening", text(voice, "main"))
        assertEquals(View.VISIBLE, field(voice, "hint").visibility)
        assertEquals("Tap anywhere to cancel", text(voice, "hint"))

        // 2. Live heard transcript
        ui = ui.on(VoiceEvent.Heard("turn off the kitchen lights"))
        voice.update(ui, enabled = true)
        idle(100)
        assertEquals("Listening", text(voice, "eyebrow"))
        assertEquals("Turn off the kitchen lights", text(voice, "main"))

        // 3. Thinking
        ui = ui.on(VoiceEvent.Thinking)
        voice.update(ui, enabled = true)
        idle(100)
        assertEquals("Thinking", text(voice, "eyebrow"))
        assertEquals("Turn off the kitchen lights", text(voice, "main"))

        // 4. Speaking answer
        ui = ui.on(VoiceEvent.Reply("Turned off 3 lights in the kitchen.", announcement = false)).on(VoiceEvent.Speaking)
        voice.update(ui, enabled = true)
        idle(100)
        assertEquals(View.GONE, field(voice, "eyebrow").visibility)
        assertEquals("Turn off the kitchen lights", text(voice, "echo"))
        assertEquals("Turned off 3 lights in the kitchen.", text(voice, "main"))
        assertEquals("Tap anywhere to close", text(voice, "hint"))

        // 5. Idle after speaking holds briefly, then fades out and releases lamp memory
        ui = ui.on(VoiceEvent.Idle)
        voice.update(ui, enabled = true)
        idle(500)
        assertEquals(View.VISIBLE, voice.visibility)
        idle(2_000)
        assertEquals(View.GONE, voice.visibility)
        assertEquals(listOf(true, false), shown)
        assertEquals("lamp memory released on hide", 0, voice.lampBytes)
    }

    @Test fun followUpQuestionMovesDirectlyFromSpeakingToListening() {
        val (_, voice) = stage()
        var ui = VoiceUi("idle").on(VoiceEvent.Listening).on(VoiceEvent.Heard("Set a timer"))
            .on(VoiceEvent.Thinking).on(VoiceEvent.Reply("For how long?", announcement = false)).on(VoiceEvent.Speaking)
        voice.update(ui, enabled = true)
        idle(400)
        assertEquals("For how long?", text(voice, "main"))

        ui = ui.on(VoiceEvent.Listening)
        voice.update(ui, enabled = true)
        idle(100)
        assertEquals(View.VISIBLE, voice.visibility)
        assertEquals("Listening", text(voice, "main"))
    }

    /** The reply may still sound on a speaker in the room (#5423): the question stays, and a tap answers it. */
    @Test fun aQuestionThatWaitsKeepsItsWordsAndATapAnswersIt() {
        val (_, voice) = stage()
        var cancels = 0
        var answers = 0
        voice.onCancel = { cancels++ }
        voice.onAnswer = { answers++ }
        var ui = VoiceUi("idle").on(VoiceEvent.Listening).on(VoiceEvent.Heard("Set a timer"))
            .on(VoiceEvent.Thinking).on(VoiceEvent.Reply("For how long?", announcement = false)).on(VoiceEvent.Speaking).on(VoiceEvent.Question)
        voice.update(ui, enabled = true)
        idle(20_000)
        assertEquals("it doesn't go by itself", View.VISIBLE, voice.visibility)
        assertEquals("For how long?", text(voice, "main"))
        assertEquals("Tap to answer", text(voice, "hint"))

        voice.performClick()
        assertEquals(1, answers)
        assertEquals(0, cancels)
        ui = ui.on(VoiceEvent.Listening)
        voice.update(ui, enabled = true)
        idle(400)
        assertEquals("Listening", text(voice, "main"))

        // Nobody answers: it ends with the controller's Idle.
        voice.update(ui.on(VoiceEvent.Question), enabled = true)
        voice.update(ui.on(VoiceEvent.Question).on(VoiceEvent.Idle), enabled = true)
        idle(500)
        assertEquals(View.GONE, voice.visibility)
    }

    @Test fun tapCancelsAndIgnoresStaleEventsUntilNextRun() {
        val (_, voice) = stage()
        var cancels = 0
        voice.onCancel = { cancels++ }

        val ui = VoiceUi("idle").on(VoiceEvent.Listening)
        voice.update(ui, enabled = true)
        idle(400)
        voice.performClick()
        assertEquals(1, cancels)
        idle(500)
        assertEquals(View.GONE, voice.visibility)

        // Late thinking/speaking events from the cancelled run must not reopen the overlay.
        voice.update(ui.on(VoiceEvent.Thinking), enabled = true)
        assertEquals(View.GONE, voice.visibility)

        // Idle ends the run; a fresh WakeDetected opens again.
        voice.update(ui.on(VoiceEvent.Idle), enabled = true)
        voice.update(ui.on(VoiceEvent.Idle).on(VoiceEvent.WakeDetected), enabled = true)
        assertEquals(View.VISIBLE, voice.visibility)
    }

    @Test fun anAnnouncementAfterACancelledRunShows() {
        val (_, voice) = stage()
        var ui = VoiceUi("idle").on(VoiceEvent.Listening)
        fun send(e: VoiceEvent) { ui = ui.on(e); voice.update(ui, enabled = true) }
        voice.update(ui, enabled = true)
        idle(400)
        repeat(2) { // first a question is cancelled, then an announcement
            voice.performClick()
            idle(500)
            assertEquals(View.GONE, voice.visibility)
            send(VoiceEvent.Idle)
            send(VoiceEvent.Reply("Dinner is ready.", announcement = true))
            assertEquals("not before it's spoken", View.GONE, voice.visibility)
            send(VoiceEvent.Speaking)
            idle(400)
            assertEquals(View.VISIBLE, voice.visibility)
            assertEquals("Dinner is ready.", text(voice, "main"))
        }
    }

    @Test fun aLateAnswerOfACancelledRunStaysClosed() {
        val (_, voice) = stage()
        var ui = VoiceUi("idle").on(VoiceEvent.Listening)
        fun send(e: VoiceEvent) { ui = ui.on(e); voice.update(ui, enabled = true) }
        voice.update(ui, enabled = true)
        idle(400)
        voice.performClick()
        idle(500)
        for (e in listOf(VoiceEvent.Idle, VoiceEvent.Thinking, VoiceEvent.Reply("Too late.", announcement = false), VoiceEvent.Speaking)) {
            send(e)
            assertEquals("$e", View.GONE, voice.visibility)
        }
    }

    @Test fun localErrorsAreIgnoredWhenInactiveButShownDuringActiveRun() {
        val (_, voice) = stage()
        // Muted / local error while inactive does not pop up the stage.
        voice.update(VoiceUi("error: Microphone is muted", errorLocal = true, seq = 1), enabled = true)
        assertEquals(View.GONE, voice.visibility)

        // Real error shows rose dot, error title, subtitle, and auto-closes after hold.
        voice.update(VoiceUi("error: Home Assistant is not connected", errorLocal = false, seq = 2), enabled = true)
        idle(400)
        assertEquals(View.VISIBLE, voice.visibility)
        assertEquals(View.VISIBLE, field(voice, "errorDot").visibility)
        assertEquals("Can't reach Home Assistant", text(voice, "main"))
        assertEquals(View.VISIBLE, field(voice, "errorSub").visibility)
        idle(6_000)
        idle(600)
        assertEquals(View.GONE, voice.visibility)
    }

    @Test fun announcementShowsWithoutEcho() {
        val (_, voice) = stage()
        val ui = VoiceUi("speaking", reply = "Dinner is ready.", announcement = true, seq = 1)
        voice.update(ui, enabled = true)
        idle(400)
        assertEquals(View.GONE, field(voice, "echo").visibility)
        assertEquals("Dinner is ready.", text(voice, "main"))
    }

    @Test fun withoutTouchHintsAreHiddenAndTapsDoNothing() {
        val (_, voice) = stage(touch = false)
        var cancels = 0
        voice.onCancel = { cancels++ }
        voice.update(VoiceUi("listening", seq = 1), enabled = true)
        idle(400)
        assertEquals(View.GONE, field(voice, "hint").visibility)
        assertFalse(voice.isClickable)
        voice.performClick()
        assertEquals(0, cancels)
    }

    @Test fun withoutTouchAQuestionAsksForTheWakeWord() {
        val (_, voice) = stage(touch = false)
        var answers = 0
        voice.onAnswer = { answers++ }
        val ui = VoiceUi("idle").on(VoiceEvent.Listening).on(VoiceEvent.Heard("Set a timer"))
            .on(VoiceEvent.Thinking).on(VoiceEvent.Reply("For how long?", announcement = false)).on(VoiceEvent.Speaking).on(VoiceEvent.Question)
        voice.update(ui, enabled = true)
        idle(400)
        assertEquals("Say the wake word to answer", text(voice, "hint"))
        assertEquals(View.VISIBLE, field(voice, "hint").visibility)
        assertFalse(voice.isClickable)
        voice.performClick()
        assertEquals(0, answers)
        voice.update(ui.on(VoiceEvent.Listening), enabled = true)
        idle(400)
        assertEquals(View.GONE, field(voice, "hint").visibility)
    }

    @Test fun talkBackStaysQuietDuringListeningPartialsAndAnnouncesAnswersAndErrors() {
        val (_, voice) = stage()
        val main = field(voice, "main") as TextView

        var ui = VoiceUi("idle").on(VoiceEvent.Listening)
        voice.update(ui, enabled = true)
        idle(400)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, main.accessibilityLiveRegion)

        // Live partial transcripts update without triggering TalkBack per word.
        ui = ui.on(VoiceEvent.Heard("turn"))
        voice.update(ui, enabled = true)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, main.accessibilityLiveRegion)
        ui = ui.on(VoiceEvent.Heard("turn off the lights"))
        voice.update(ui, enabled = true)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, main.accessibilityLiveRegion)

        ui = ui.on(VoiceEvent.Thinking)
        voice.update(ui, enabled = true)
        idle(400)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, main.accessibilityLiveRegion)

        // Answers and errors are announced politely.
        ui = ui.on(VoiceEvent.Reply("Done.", announcement = false)).on(VoiceEvent.Speaking)
        voice.update(ui, enabled = true)
        assertEquals("new words are said once they can be seen", View.ACCESSIBILITY_LIVE_REGION_NONE, main.accessibilityLiveRegion)
        idle(400)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, main.accessibilityLiveRegion)

        ui = ui.on(VoiceEvent.Idle)
        voice.update(ui, enabled = true)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, main.accessibilityLiveRegion)

        ui = ui.on(VoiceEvent.Error("Home Assistant is not connected", local = false))
        voice.update(ui, enabled = true)
        assertEquals("new words are said once they can be seen", View.ACCESSIBILITY_LIVE_REGION_NONE, main.accessibilityLiveRegion)
        idle(400)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, main.accessibilityLiveRegion)
    }

    @Test fun lampHeightEasesSmoothlyAcrossEveryPhaseChangeAndStopsAtRest() {
        val (_, voice) = stage()
        // Max analytical 16 ms step of cubic ease-in-out over 500 ms on the largest 0.84 -> 0.24 drop is ~0.058.
        val maxStep = 0.06f

        fun stepFrames(frames: Int, label: String) {
            var prev = voice.lampScaleYNow
            repeat(frames) { i ->
                idle(16)
                val now = voice.lampScaleYNow
                val delta = kotlin.math.abs(now - prev)
                assertTrue("$label frame $i jumped by $delta ($prev -> $now)", delta <= maxStep)
                prev = now
            }
        }

        // Listening with loud mic (reaches ~0.84)
        VoiceLevels.mic = 0.55f
        var ui = VoiceUi("idle").on(VoiceEvent.Listening)
        voice.update(ui, enabled = true)
        repeat(30) { idle(16) }
        assertTrue("listening rises high: ${voice.lampScaleYNow}", voice.lampScaleYNow > 0.78f)

        // Listening -> Thinking (eases down to ~0.44 over ~460 ms)
        ui = ui.on(VoiceEvent.Heard("turn off the lights")).on(VoiceEvent.Thinking)
        voice.update(ui, enabled = true)
        stepFrames(35, "listening->thinking")
        assertTrue("thinking settles around 0.44: ${voice.lampScaleYNow}", voice.lampScaleYNow in 0.39f..0.49f)

        // Thinking -> Speaking (eases up with live TTS level on top)
        VoiceLevels.ttsPlaying = true
        ui = ui.on(VoiceEvent.Reply("Lights are off.", announcement = false)).on(VoiceEvent.Speaking)
        voice.update(ui, enabled = true)
        stepFrames(10, "thinking->speaking (first half)")

        // Mid-ease phase change: Speaking -> Done (no jump when interrupted mid-ease!)
        ui = ui.on(VoiceEvent.Idle)
        voice.update(ui, enabled = true)
        stepFrames(35, "mid-ease speaking->done")
        assertEquals(0.44f, voice.lampScaleYNow, 0.01f)
        assertFalse("loop stops at rest in DONE", voice.isLooping)

        // Done -> Listening (follow-up) -> Error -> stops at rest at 0.24
        VoiceLevels.mic = 0.55f
        ui = ui.on(VoiceEvent.Listening)
        voice.update(ui, enabled = true)
        stepFrames(35, "done->listening")
        ui = ui.on(VoiceEvent.Error("Home Assistant is not connected", local = false))
        voice.update(ui, enabled = true)
        stepFrames(35, "listening->error")
        assertEquals(0.24f, voice.lampScaleYNow, 0.01f)
        assertFalse("loop stops at rest in ERROR", voice.isLooping)
    }

    @Test fun mainWordsCrossFadeOnChangeButStayStillForSameWordsAndPartials() {
        val (_, voice) = stage()
        val main = field(voice, "main") as TextView
        val mainOut = field(voice, "mainOut") as TextView

        // Start listening
        var ui = VoiceUi("idle").on(VoiceEvent.Listening)
        voice.update(ui, enabled = true)
        idle(300)
        assertFalse("initial show does not cross-fade", voice.isFadingText)
        assertEquals(View.GONE, mainOut.visibility)
        assertEquals(1f, main.alpha, 0.001f)

        // Live partial transcripts update directly without a fade per word.
        ui = ui.on(VoiceEvent.Heard("turn"))
        voice.update(ui, enabled = true)
        assertFalse("partial word does not cross-fade", voice.isFadingText)
        assertEquals(View.GONE, mainOut.visibility)
        assertEquals(1f, main.alpha, 0.001f)

        ui = ui.on(VoiceEvent.Heard("turn off the lights"))
        voice.update(ui, enabled = true)
        assertFalse("growing partial does not cross-fade", voice.isFadingText)
        assertEquals(View.GONE, mainOut.visibility)
        assertEquals(1f, main.alpha, 0.001f)

        // Heard -> Thinking keeps the same words: nothing moves or fades.
        ui = ui.on(VoiceEvent.Thinking)
        voice.update(ui, enabled = true)
        assertFalse("same words from heard to thinking do not fade", voice.isFadingText)
        assertEquals(View.GONE, mainOut.visibility)
        assertEquals(1f, main.alpha, 0.001f)

        // Thinking -> Speaking changes to different words: cross-fades over ~200 ms.
        ui = ui.on(VoiceEvent.Reply("Turned off 3 lights.", announcement = false)).on(VoiceEvent.Speaking)
        voice.update(ui, enabled = true)
        assertTrue("new answer starts cross-fade", voice.isFadingText)
        assertEquals(View.VISIBLE, mainOut.visibility)
        assertEquals("Turn off the lights", mainOut.text.toString())
        idle(100)
        assertTrue("mid-fade outgoing alpha drops: ${mainOut.alpha}", mainOut.alpha < 0.5f)
        assertTrue("mid-fade incoming alpha rises: ${main.alpha}", main.alpha > 0f && main.alpha < 1f)
        idle(150)
        assertFalse("cross-fade finishes by 250 ms", voice.isFadingText)
        assertEquals(View.GONE, mainOut.visibility)
        assertEquals(1f, main.alpha, 0.001f)
    }

    @Test fun reducedMotionSnapsImmediatelyWithZeroLooping() {
        setAnimatorScale(0f)
        val (_, voice) = stage()
        voice.update(VoiceUi("listening", seq = 1), enabled = true)
        assertEquals(View.VISIBLE, voice.visibility)
        val looping = VoiceOverlay::class.java.getDeclaredField("looping").apply { isAccessible = true }
        assertFalse("reduced motion schedules no choreographer loop", looping.getBoolean(voice))
        voice.update(VoiceUi("idle", seq = 2), enabled = true)
        assertEquals(View.GONE, voice.visibility)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun lightHomeHoldsZeroLampBytesEvenWhileActive() {
        val haLight = Themes.Pick(Themes.ha(Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())), dark = false)
        val (root, voice) = stage(pick = haLight)
        voice.update(VoiceUi("listening", seq = 1), enabled = true)
        idle(400)
        val bmp = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        assertEquals("light home bakes no glow bitmap", 0, voice.lampBytes)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun darkHomeDrawsSingleLampAndRespondsToMicLevel() {
        val (root, voice) = stage()
        VoiceLevels.mic = 0.45f
        voice.update(VoiceUi("listening", seq = 1), enabled = true)
        idle(400)
        val bmp = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        assertTrue("dark home bakes lamp", voice.lampBytes > 0)
        assertEquals(LampLight.forOverlay(Themes.DEFAULT.palette), voice.stage.look.light)
    }

    @Test @Config(sdk = [34], qualifiers = "w480dp-h480dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun germanLongReplyFitsInside480x480WithoutOverlap() {
        Language.setProfile("de")
        val (root, voice) = stage(w = 480, h = 480)
        val heard = "Wie ist der Zustand im ganzen Haus?"
        val reply = "Die Lichter im Wohnzimmer sind aus und die Haustür ist abgeschlossen. " +
            "Der Thermostat steht auf 21 Grad, und die Waschmaschine ist in 25 Minuten fertig."
        voice.update(VoiceUi("speaking", heard = heard, reply = reply, seq = 1), enabled = true)
        repeat(3) { Mockup.layout(root, 480, 480); idle(200) }

        val echo = field(voice, "echo") as TextView
        val mainRow = field(voice, "mainRow")
        val hint = field(voice, "hint") as TextView
        assertEquals(View.VISIBLE, echo.visibility)
        assertEquals(View.VISIBLE, hint.visibility)
        assertTrue("echo above main", echo.bottom <= mainRow.top)
        assertTrue("main above hint", mainRow.bottom <= hint.top)
        val col = field(voice, "column")
        assertTrue("all text stays inside 480×480 height", col.top >= 0 && col.bottom <= 480)
        assertEquals("hint not ellipsized in German: ${hint.text}", 0, hint.layout!!.getEllipsisCount(0))
    }

    @Test @Config(sdk = [34]) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun measuresLampBitmapMemoryAndZeroIdleFramesAt1440x720() {
        val (darkRoot, darkVoice) = stage(pick = Themes.DEFAULT, w = 1440, h = 720)
        assertEquals("idle dark Assist bytes", 0, darkVoice.lampBytes)
        darkVoice.update(VoiceUi("listening", seq = 1), enabled = true)
        idle(400)
        darkRoot.draw(Canvas(Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)))
        val darkBytes = darkVoice.lampBytes
        assertTrue("dark Assist lamp bitmap under 2 MB: $darkBytes", darkBytes in 1..2_000_000)

        darkVoice.update(VoiceUi("idle", seq = 2), enabled = true)
        idle(2_000)
        assertEquals("released on hide", 0, darkVoice.lampBytes)

        val haLight = Themes.Pick(Themes.ha(Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())), dark = false)
        val (lightRoot, lightVoice) = stage(pick = haLight, w = 1440, h = 720)
        lightVoice.update(VoiceUi("listening", seq = 1), enabled = true)
        idle(400)
        lightRoot.draw(Canvas(Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)))
        assertEquals("light home lamp bytes", 0, lightVoice.lampBytes)
        println("MEASUREMENTS: darkStageLampBytes=$darkBytes lightStageLampBytes=${lightVoice.lampBytes} idleLampBytes=${darkVoice.lampBytes}")
    }

    /** Counts real draws and records which descendant view invalidated, like core's CountedWindow. */
    private class WindowSpy(activity: Activity, w: Int = 1440, h: Int = 720) : FrameLayout(activity) {
        var draws = 0
        val invalidated = LinkedHashSet<View>()
        private var waiting = false
        private val canvas = Canvas(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))

        init {
            activity.setContentView(this, ViewGroup.LayoutParams(-1, -1))
            shadowOf(Looper.getMainLooper()).idle()
            val window = org.robolectric.util.ReflectionHelpers.getField<Any?>(this, "mAttachInfo")
            if (window != null) org.robolectric.util.ReflectionHelpers.setField(window, "mWindowVisibility", View.VISIBLE)
        }

        fun clear() {
            draws = 0
            invalidated.clear()
        }

        @Deprecated("Deprecated in Java")
        override fun invalidateChildInParent(location: IntArray?, dirty: android.graphics.Rect?): android.view.ViewParent? {
            scheduleDraw()
            @Suppress("DEPRECATION")
            return super.invalidateChildInParent(location, dirty)
        }

        override fun onDescendantInvalidated(child: View, target: View) {
            super.onDescendantInvalidated(child, target)
            invalidated += target
            scheduleDraw()
        }

        private fun scheduleDraw() {
            if (waiting) return
            waiting = true
            postDelayed({
                waiting = false
                draws++
                draw(canvas)
            }, 16)
        }
    }

    private fun spiedStage(pick: Themes.Pick = Themes.DEFAULT, w: Int = 1440, h: Int = 720): Pair<WindowSpy, VoiceOverlay> {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val a = controller.create().get().apply {
            setTheme(android.R.style.Theme_Material_NoActionBar_Fullscreen)
        }
        val spy = WindowSpy(a, w, h)
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        val window = org.robolectric.util.ReflectionHelpers.getField<Any?>(spy, "mAttachInfo")
        if (window != null) org.robolectric.util.ReflectionHelpers.setField(window, "mWindowVisibility", View.VISIBLE)
        val voice = VoiceOverlay(a).apply {
            this.theme = { pick }
            this.touch = { true }
            this.onCancel = {}
        }
        spy.addView(voice, FrameLayout.LayoutParams(-1, -1))
        Mockup.layout(spy, w, h)
        return spy to voice
    }

    @Test fun restAfterDoneErrorAndCloseDrawsNothingAndSchedulesNothing() {
        val (spy, voice) = spiedStage()
        val looper = shadowOf(Looper.getMainLooper())

        // 1. Listening -> Thinking -> Speaking -> DONE (500 ms ease, 1000 ms hold).
        var ui = VoiceUi("idle").on(VoiceEvent.Listening).on(VoiceEvent.Heard("turn off the lights"))
            .on(VoiceEvent.Thinking).on(VoiceEvent.Reply("Done.", announcement = false)).on(VoiceEvent.Speaking)
        voice.update(ui, enabled = true)
        Mockup.layout(spy, 1440, 720)
        idle(400)
        ui = ui.on(VoiceEvent.Idle)
        voice.update(ui, enabled = true)
        idle(550) // past 500 ms ease
        idle(50)  // drain the single final draw from that last settled frame
        assertEquals(View.VISIBLE, voice.visibility)
        spy.clear()
        val doneNext = looper.nextScheduledTaskTime
        assertTrue("only the hold timer waits in DONE (not a 16 ms frame): ${doneNext.toMillis() - SystemClock.uptimeMillis()} ms",
            doneNext == Duration.ZERO || doneNext.toMillis() - SystemClock.uptimeMillis() >= 100L)
        idle(300) // 600..900 ms: still visible, at rest
        assertEquals(View.VISIBLE, voice.visibility)
        assertEquals("zero draws while DONE rests", 0, spy.draws)

        // After DONE hold + fade-out closes the overlay: zero draws and nothing scheduled for 10 s.
        idle(400)
        idle(50)
        assertEquals(View.GONE, voice.visibility)
        spy.clear()
        assertEquals("nothing scheduled after DONE closes", Duration.ZERO, looper.nextScheduledTaskTime)
        idle(10_000)
        assertEquals("zero draws after DONE closes", 0, spy.draws)

        // 2. Listening -> ERROR (500 ms ease, 6000 ms hold).
        ui = ui.on(VoiceEvent.Listening)
        voice.update(ui, enabled = true)
        Mockup.layout(spy, 1440, 720)
        idle(400)
        ui = ui.on(VoiceEvent.Error("Home Assistant is not connected", local = false))
        voice.update(ui, enabled = true)
        idle(550) // past 500 ms ease
        idle(50)  // drain the single final draw
        assertEquals(View.VISIBLE, voice.visibility)
        spy.clear()
        val errNext = looper.nextScheduledTaskTime
        assertTrue("only the hold timer waits in ERROR (not a 16 ms frame): ${errNext.toMillis() - SystemClock.uptimeMillis()} ms",
            errNext == Duration.ZERO || errNext.toMillis() - SystemClock.uptimeMillis() >= 1000L)
        idle(5_100) // 600..5700 ms: still visible, at rest
        assertEquals(View.VISIBLE, voice.visibility)
        assertEquals("zero draws while ERROR rests", 0, spy.draws)

        // After ERROR hold + fade-out closes: zero draws and nothing scheduled for 10 s.
        idle(600)
        idle(50)
        assertEquals(View.GONE, voice.visibility)
        spy.clear()
        assertEquals("nothing scheduled after ERROR closes", Duration.ZERO, looper.nextScheduledTaskTime)
        idle(10_000)
        assertEquals("zero draws after ERROR closes", 0, spy.draws)
    }

    @Test fun whileListeningOnlyLampViewInvalidatesAndStaysSmallerThanStage() {
        val haLight = Themes.Pick(Themes.ha(Themes.haPalette(Themes.Palette(0xff009ac7.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt()), accentChosen = false)), dark = false)
        for ((label, pick, lightMode) in listOf(
            Triple("dark", Themes.DEFAULT, false),
            Triple("light", haLight, true),
        )) {
            val (spy, voice) = spiedStage(pick = pick, w = 1440, h = 720)
            var layouts = 0
            voice.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layouts++ }
            VoiceLevels.mic = 0.20f
            voice.update(VoiceUi("listening", seq = 1), enabled = true)
            idle(400) // finish 260 ms opening fade
            Mockup.layout(spy, 1440, 720)
            idle(64)

            val lamp = voice.stage.lamp
            assertEquals("$label lamp sits at stage foot", voice.stage.height, lamp.bottom)
            assertTrue("$label lamp shorter than stage (${lamp.height} < ${voice.stage.height})", lamp.height < voice.stage.height)
            if (lightMode) {
                assertTrue("light lamp far shorter than stage (${lamp.height} << ${voice.stage.height})", lamp.height < voice.stage.height / 10)
                assertTrue("light lamp narrower than stage (${lamp.width} < ${voice.stage.width / 2})", lamp.width < voice.stage.width / 2)
            }

            spy.clear()
            layouts = 0
            val levels = floatArrayOf(0.12f, 0.38f, 0.52f, 0.22f, 0.46f)
            for (i in 0 until 20) {
                VoiceLevels.mic = levels[i % levels.size]
                idle(16)
            }
            assertTrue("$label listening really drew frames", spy.draws > 0)
            assertEquals("$label zero layout passes while listening", 0, layouts)
            if (Build.VERSION.SDK_INT >= 26) {
                assertEquals("$label only the lamp view invalidated while listening", setOf<View>(lamp), spy.invalidated)
            }
            println("LAMP_SIZE[$label 1440x720]: ${lamp.width}x${lamp.height} (stage ${voice.stage.width}x${voice.stage.height})")
        }
    }

    private fun VoiceOverlay.key(code: Int, vararg actions: Int = intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) = actions.map { takesKey(KeyEvent(it, code)) }

    private fun clickLabel(v: View) = v.createAccessibilityNodeInfo().actionList.single { it.id == AccessibilityNodeInfo.ACTION_CLICK }.label?.toString()

    /** TalkBack, a keyboard and a remote can do what a tap does, and hear what that is. */
    @Test fun withoutATouchItCancelsAnswersAndCloses() {
        for (touch in listOf(true, false)) {
            val (_, voice) = stage(touch = touch)
            var cancelled = 0
            var answered = 0
            voice.onCancel = { cancelled++ }
            voice.onAnswer = { answered++ }
            assertEquals("nothing shows: the keys are the dashboard's", listOf(false, false), voice.key(KeyEvent.KEYCODE_ENTER))
            voice.update(VoiceUi("listening", seq = 1), enabled = true)
            idle(400)
            assertTrue(voice.hidesBehind)
            if (touch) assertEquals("Cancel", clickLabel(voice))
            assertEquals("arrows move nothing under it", listOf(true, true), voice.key(KeyEvent.KEYCODE_DPAD_DOWN))
            assertEquals("the volume goes on", listOf(false, false), voice.key(KeyEvent.KEYCODE_VOLUME_UP))
            voice.key(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP) // pressed before it came
            assertEquals(0, cancelled)
            voice.key(KeyEvent.KEYCODE_DPAD_CENTER)
            assertEquals(1, cancelled)
            assertFalse(voice.coversScreen)
            idle(400)
            assertFalse(voice.hidesBehind)

            voice.update(VoiceUi("question", reply = "For how long?", seq = 2), enabled = true)
            voice.update(VoiceUi("idle", seq = 3), enabled = true)
            voice.update(VoiceUi("listening", seq = 4), enabled = true)
            voice.update(VoiceUi("question", reply = "For how long?", seq = 5), enabled = true)
            idle(400)
            if (touch) assertEquals("Answer", clickLabel(voice))
            voice.key(KeyEvent.KEYCODE_ENTER)
            assertEquals(1, answered)
            assertTrue("it stays for the answer", voice.coversScreen)
            if (touch) { assertTrue(voice.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)); assertEquals(2, answered) }
            voice.key(KeyEvent.KEYCODE_ESCAPE)
            assertEquals("Esc closes it", 2, cancelled)
            assertFalse(voice.coversScreen)
        }
    }

    /** The microphone opens only for a key or a finger that went down on the question that's asked now. */
    @Test fun onlyAPressOnThisQuestionAnswersIt() {
        val down = KeyEvent.ACTION_DOWN
        val up = KeyEvent.ACTION_UP
        val enter = KeyEvent.KEYCODE_ENTER
        fun answers(before: String, between: (FrameLayout, VoiceOverlay, (String) -> Unit) -> Unit): Int {
            val (root, voice) = stage()
            var answered = 0
            voice.onAnswer = { answered++ }
            var seq = 0
            val state = { s: String -> voice.update(VoiceUi(s, reply = "For how long?", seq = ++seq), enabled = true) }
            state(before)
            idle(400)
            voice.key(enter, down)
            between(root, voice, state)
            voice.key(enter, up)
            return answered
        }
        assertEquals("a real press", 1, answers("question") { _, _, _ -> })
        assertEquals("closed, and open again", 0, answers("question") { _, _, state -> state("idle"); idle(1_000); state("question"); idle(400) })
        assertEquals("open again while it was still fading", 0, answers("question") { _, _, state -> state("idle"); idle(50); state("question") })
        assertEquals("turned off in between", 0, answers("question") { _, v, state -> v.update(VoiceUi("question", seq = 1), enabled = false); idle(50); state("question") })
        assertEquals("taken out of the window and put back", 0, answers("question") { root, v, _ -> root.removeView(v); root.addView(v) })
        assertEquals("it was still listening", 0, answers("listening") { _, _, state -> state("question") })
        assertEquals("another question", 0, answers("question") { _, _, state -> state("question") })
        assertEquals("canceled", 0, answers("question") { _, v, _ -> v.takesKey(KeyEvent(0, 0, up, enter, 0, 0, 0, 0, KeyEvent.FLAG_CANCELED)) })
        @Suppress("DEPRECATION") val multiple = KeyEvent.ACTION_MULTIPLE
        assertEquals("repeats are no release", 1, answers("question") { _, v, _ -> v.key(enter, multiple); v.takesKey(KeyEvent(0, 0, down, enter, 3)) })
        assertEquals("of two keys the last one pressed", 0, answers("question") { _, v, _ -> v.key(KeyEvent.KEYCODE_SPACE, down) })
        // A finger.
        val (_, voice) = stage()
        var answered = 0
        voice.onAnswer = { answered++ }
        fun touch(action: Int) { val at = SystemClock.uptimeMillis(); MotionEvent.obtain(at, at, action, 700f, 300f, 0).let { voice.dispatchTouchEvent(it); it.recycle() } }
        voice.update(VoiceUi("listening", seq = 1), enabled = true)
        idle(400)
        touch(MotionEvent.ACTION_DOWN)
        voice.update(VoiceUi("question", reply = "For how long?", seq = 2), enabled = true)
        touch(MotionEvent.ACTION_UP)
        idle(50)
        assertEquals(0, answered)
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_UP)
        idle(50)
        assertEquals(1, answered)
    }

    /** What to do depends on what went wrong, and there's time to read it. */
    @Test fun anErrorSaysWhatHelps() {
        fun after(state: String, local: Boolean): Pair<String, String> {
            val (_, voice) = stage()
            voice.update(VoiceUi("listening", seq = 1), enabled = true)
            voice.update(VoiceUi("error: $state", errorLocal = local, seq = 2), enabled = true)
            var stays = 0
            while (voice.coversScreen && stays < 20_000) { idle(100); stays += 100 }
            assertTrue("$state stays for $stays ms", stays in 5_900..6_600)
            return (text(voice, "main") to text(voice, "errorSub"))
        }
        assertEquals("The microphone isn't working" to "Check the microphone in Settings → Assist.", after("Microphone read error -3", local = true))
        assertEquals("Can't reach Home Assistant" to "Check that Home Assistant is running and this panel is online.", after("Home Assistant is not connected", local = false))
        assertEquals("Try again, or say the wake word.", after("stt-no-text-recognized: none", local = false).second)
    }
}
