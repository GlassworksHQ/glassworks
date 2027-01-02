/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.TimerBoard
import dev.glassworks.pane.PanelEvent
import dev.glassworks.i18n.Language
import dev.glassworks.testing.EndsScreens
import dev.glassworks.theme.Themes
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * [TimerDoneView] on the shared [dev.glassworks.ui.OverlayStage]: fits landscape (1440×720), portrait (1080×1920),
 * 480×480 square, and German; shows a primary "Stop" button on touch screens and a self-closing hint on no-touch
 * screens; uses zero lamp bytes when hidden or on light homes; snaps cleanly under reduced motion.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class)
class TimerDoneLayoutTest {
    @get:Rule val screens = EndsScreens()
    @get:Rule val light = LightInPlace()

    @Before fun setUp() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        Mockup.interFromSources()
        setAnimatorScale(1f)
    }

    @After fun tearDown() {
        TimerBoard.reset()
        Language.reset()
        setAnimatorScale(1f)
    }

    private fun setAnimatorScale(scale: Float) {
        Settings.Global.putFloat(
            RuntimeEnvironment.getApplication().contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            scale,
        )
    }

    private fun idle(ms: Long = 800) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** The done stage at [w] by [h] px, a timer with a long name just finished. */
    private fun done(
        w: Int,
        h: Int,
        touch: Boolean = true,
        pick: Themes.Pick = Themes.DEFAULT,
        finishedName: String = "Laundry in the basement washer",
    ): TimerDoneView {
        val root = Mockup.show(FrameLayout(Mockup.activity()))
        val v = TimerDoneView(root.context).apply {
            this.touch = touch
            theme(pick)
        }
        root.addView(v, FrameLayout.LayoutParams(-1, -1))
        TimerBoard.update(listOf(
            TimerBoard.Entry("l", finishedName, 2700, 0, true),
            TimerBoard.Entry("p", "Pasta for the whole family", 600, 491, true),
            TimerBoard.Entry("r", "Rice in the big pot", 1200, 890, true),
            TimerBoard.Entry("t", "Tea", 300, 200, true),
        ))
        TimerBoard.finished(finishedName)
        TimerBoard.update(TimerBoard.timers.filter { it.id != "l" }.map {
            TimerBoard.Entry(it.id, it.name, it.totalSeconds, it.pausedLeft, it.active)
        })
        v.refresh()
        idle()
        Mockup.layout(root, w, h)
        idle()
        Mockup.layout(root, w, h)
        return v
    }

    private fun field(v: TimerDoneView, name: String): View =
        TimerDoneView::class.java.getDeclaredField(name).apply { isAccessible = true }.get(v) as View

    private fun screenPos(v: View): IntArray = IntArray(2).also { v.getLocationInWindow(it) }

    /** How long ago missed timers ended, in every language, on the narrowest panels. */
    @Test @Config(sdk = [34], qualifiers = "w320dp-h480dp-port-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun missedTimersFitInEveryLanguage() {
        val wrong = ArrayList<String>()
        for (language in listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")) for ((w, h) in listOf(320 to 480, 480 to 480)) for (count in 1..2) {
            screens.end()
            Language.setProfile(language)
            TimerBoard.reset()
            val root = Mockup.show(FrameLayout(Mockup.activity()))
            val v = TimerDoneView(root.context).apply { touch = true; theme(Themes.DEFAULT) }
            root.addView(v, FrameLayout.LayoutParams(-1, -1))
            TimerBoard.finished("Pasta", id = "p", totalSeconds = 600, missedByMs = 131 * 60_000L)
            if (count == 2) TimerBoard.finished("Tea", id = "t", totalSeconds = 300, missedByMs = 45 * 60_000L)
            v.refresh()
            idle()
            Mockup.layout(root, w, h)
            idle()
            Mockup.layout(root, w, h)
            val sub = field(v, "sub") as TextView
            val stop = field(v, "stopButton")
            val lines = sub.layout
            val what = "$language, $count at ${w}x$h: “${sub.text}”"
            if (language != "en" && "ago" in sub.text.split(" ")) wrong += "$what is English"
            if (lines.lineCount > 2 || (0 until lines.lineCount).any { lines.getEllipsisCount(it) > 0 }) wrong += "$what is cut, or takes ${lines.lineCount} lines"
            if (sub.left < 0 || sub.right > w || (0 until lines.lineCount).any { lines.getLineWidth(it) > sub.width + 1 }) wrong += "$what is too wide"
            if (stop.bottom > h || sub.bottom > stop.top) wrong += "$what leaves no room for Stop"
        }
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
    }

    /** Stop is whole and on the screen whatever else there is to say: small and short screens, large text, every language. */
    @Test @Config(sdk = [34], qualifiers = "w480dp-h480dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun stopIsAlwaysWhole() {
        val wrong = ArrayList<String>()
        for (scale in listOf(1f, 1.3f, 1.5f)) {
            RuntimeEnvironment.setFontScale(scale)
            for (language in listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")) {
                Language.setProfile(language)
                for ((w, h) in listOf(640 to 320, 780 to 360, 360 to 640, 360 to 780, 480 to 480)) for (touch in listOf(true, false)) {
                    screens.end()
                    TimerBoard.reset()
                    val v = done(w, h, touch = touch, finishedName = "Kartoffelgratin mit Bergkäse · Küche")
                    val last = field(v, if (touch) "stopButton" else "selfHint") as TextView
                    val what = "$language at ${w}x$h, text $scale, ${if (touch) "Stop" else "hint"}"
                    val line = last.layout
                    val room = last.height - last.paddingTop - last.paddingBottom
                    if (room < line.height) wrong += "$what: ${line.height} px of text in $room"
                    if (touch && last.height < 48) wrong += "$what: only ${last.height} px high"
                    if (touch && line.getEllipsisCount(0) > 0) wrong += "$what: “${last.text}” is cut"
                    var above = 0
                    for (row in listOf("label", "main", "sub", "restPill").map { field(v, it) } + last) {
                        if (row.visibility != View.VISIBLE) continue
                        if (row.top < above) wrong += "$what: a row at ${row.top} starts above $above"
                        above = row.bottom
                    }
                    if (above > h) wrong += "$what: ends at $above"
                    if (field(v, "main").visibility != View.VISIBLE) wrong += "$what: no name"
                }
            }
        }
        RuntimeEnvironment.setFontScale(1f)
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
    }

    /** Taken out of its window while it fades, it's gone: nothing would ever end the fade, and it would keep every touch and Back. */
    @Test @Config(sdk = [34])
    fun aFadeCutOffByItsWindowGoingIsOver() {
        val v = done(1440, 720)
        val root = v.parent as FrameLayout
        TimerBoard.dismissFinished()
        v.refresh()
        idle(60)
        assertEquals("still fading", View.VISIBLE, v.visibility)
        root.removeView(v)
        root.addView(v)
        assertEquals(View.GONE, v.visibility)
        assertFalse(v.back())
    }

    @Test fun onlyVisibleQuietTimersCountAsShown() {
        val shown = mutableSetOf<String>()
        TimerBoard.onShown = { shown.addAll(it) }
        val root = Mockup.show(FrameLayout(Mockup.activity()))
        val view = TimerDoneView(root.context)
        root.addView(view)
        TimerBoard.finished("Tea", id = "t", silent = true)
        TimerBoard.finished("Rice", id = "r")
        view.refresh()
        assertTrue(shown.isEmpty())
        idle()
        assertEquals(setOf("t"), shown)
        val pane = TimersPane(
            TimerChimes({ _, _ -> error("unused") }, { 0 }, {}),
            ui = { it() }, wakeScreen = {}, screenChanged = {}, screenUsed = {}, screenOn = { true },
        )
        pane.onEvent(PanelEvent.VolumeGain(1f, 0.1f))
        view.refresh()
        assertEquals(setOf("t"), shown)
        pane.onEvent(PanelEvent.VolumeGain(1f, 0.09f))
        assertEquals(setOf("t"), shown)
        view.refresh()
        assertEquals(setOf("t", "r"), shown)
    }

    @Test @Config(sdk = [34], qualifiers = Mockup.PORTRAIT) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun portraitFit() = Mockup.assertFits("timer-done-portrait", done(750, 1334))

    @Test @Config(sdk = [34], qualifiers = Mockup.LANDSCAPE) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun landscapeFit() = Mockup.assertFits("timer-done-landscape", done(Mockup.W, Mockup.H))

    @Test @Config(sdk = [34], qualifiers = "w480dp-h480dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun square480FitsWithoutOverlap() {
        val v = done(480, 480)
        val label = field(v, "label")
        val main = field(v, "main")
        val sub = field(v, "sub")
        val pill = field(v, "restPill")
        val stop = field(v, "stopButton")
        assertTrue("label above main", label.bottom <= main.top)
        assertTrue("main above sub", main.bottom <= sub.top)
        assertTrue("sub above running pill", sub.bottom <= pill.top)
        assertTrue("running pill above stop button", pill.bottom <= stop.top)
        assertTrue("stop button stays inside 480×480", stop.bottom <= 480)
    }

    @Test @Config(sdk = [34], qualifiers = "w480dp-h480dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun germanFitsAt480x480WithTouchAndNoTouch() {
        Language.setProfile("de")
        val v = done(480, 480, touch = true, finishedName = "Waschmaschine im Keller")
        val stop = field(v, "stopButton") as TextView
        assertEquals(View.VISIBLE, stop.visibility)
        assertEquals("Stopp", stop.text.toString())
        assertEquals("Stopp not ellipsized", 0, stop.layout!!.getEllipsisCount(0))
        assertTrue("Stopp button inside screen", stop.bottom <= 480)

        v.touch = false
        Mockup.layout(v.parent as View, 480, 480)
        val hint = field(v, "selfHint") as TextView
        assertEquals(View.VISIBLE, hint.visibility)
        assertEquals(TimerDoneView.SELF_HINT, hint.text.toString())
        assertTrue("German self-close hint inside screen", hint.bottom <= 480)
    }

    @Config(qualifiers = "w540dp-h960dp-port-xhdpi")
    @Test fun onAPortraitScreenTheTextsStayInsideMargins() {
        val v = done(1080, 1920)
        val main = field(v, "main") as TextView
        val pos = screenPos(main)
        assertTrue("main left inside screen: ${pos[0]}", pos[0] >= 0)
        assertTrue("main right inside screen: ${pos[0] + main.width}", pos[0] + main.width <= 1080)
        val layout = main.layout!!
        for (i in 0 until layout.lineCount) {
            assertTrue("line $i fits width", layout.getLineWidth(i) <= main.width + 1)
        }
    }

    @Config(qualifiers = "w540dp-h960dp-port-xhdpi")
    @Test fun withoutTouchItShowsSelfClosingHintAndTakesNoTaps() {
        val v = done(1080, 1920, touch = false)
        assertEquals(View.GONE, field(v, "stopButton").visibility)
        val hint = field(v, "selfHint") as TextView
        assertEquals(View.VISIBLE, hint.visibility)
        assertEquals(TimerDoneView.SELF_HINT, hint.text.toString())
        assertFalse(v.isClickable)
        // Closes by itself a minute after the last timer finished.
        assertTrue(TimerBoard.expire(TimerBoard.done.last().at + TimerBoard.DONE_HOLD_MS))
        v.refresh()
        assertFalse(v.showing)
        idle()
        assertEquals("lamp memory released on hide", 0, v.lampBytes)
    }

    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    @Test fun withTouchStopButtonAndStageTapDismiss() {
        val v = done(1440, 720, touch = true)
        val stop = field(v, "stopButton") as TextView
        assertEquals(View.VISIBLE, stop.visibility)
        assertEquals(TimerDoneView.STOP_LABEL, stop.text.toString())
        assertEquals(View.GONE, field(v, "selfHint").visibility)
        assertTrue(v.isClickable)

        stop.performClick()
        assertFalse(v.showing)
        assertTrue(TimerBoard.done.isEmpty())
    }

    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun lightHomeBakesZeroLampBytes() {
        val haLight = Themes.Pick(Themes.ha(Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())), dark = false)
        val v = done(1440, 720, pick = haLight)
        val bmp = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        assertEquals("light home bakes zero glow bitmaps", 0, v.lampBytes)
    }

    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    @Test fun reducedMotionSnapsImmediatelyWithZeroLooping() {
        setAnimatorScale(0f)
        val v = done(1440, 720)
        val looping = TimerDoneView::class.java.getDeclaredField("looping").apply { isAccessible = true }
        assertFalse("no choreographer loop under reduced motion", looping.getBoolean(v))
        assertEquals(View.VISIBLE, v.visibility)
        TimerBoard.dismissFinished()
        v.refresh()
        assertEquals(View.GONE, v.visibility)
        assertEquals(0, v.lampBytes)
    }

    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    @Test fun stopButtonMeets48dpTargetAndSelfHintUsesSentenceStyle() {
        val v = done(1440, 720, touch = true)
        val dp = v.resources.displayMetrics.density
        val stop = field(v, "stopButton") as TextView
        assertTrue("stop button minHeight >= 48 dp (${stop.minHeight} vs ${48 * dp})", stop.minHeight >= (48f * dp).toInt())
        assertTrue("stop button measured height >= 48 dp (${stop.height} vs ${48 * dp})", stop.height >= (48f * dp).toInt())

        v.touch = false
        Mockup.layout(v.parent as View, 1440, 720)
        val hint = field(v, "selfHint") as TextView
        assertNull("self-close sentence is not all-caps", hint.transformationMethod)
        assertEquals("self-close sentence has normal letter spacing", 0f, hint.letterSpacing, 0.001f)
    }

    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    @Test fun talkBackAnnouncesOnceOnOpenAndOnNewFinishNotEverySecondTick() {
        val root = Mockup.show(FrameLayout(Mockup.activity()))
        val v = TimerDoneView(root.context)
        root.addView(v, FrameLayout.LayoutParams(-1, -1))
        val t0 = 100_000L
        TimerBoard.update(listOf(
            TimerBoard.Entry("p", "Pasta", 600, 0, true),
            TimerBoard.Entry("b", "Bread", 600, 252, true),
        ), now = t0)
        TimerBoard.finished("Pasta", now = t0)
        TimerBoard.update(listOf(TimerBoard.Entry("b", "Bread", 600, 252, true)), now = t0)
        v.refresh(now = t0)
        idle()

        val main = field(v, "main") as TextView
        val rest = field(v, "rest") as TextView
        assertEquals("root is not a live region (avoids subtree ticks)", View.ACCESSIBILITY_LIVE_REGION_NONE, v.accessibilityLiveRegion)
        assertEquals("main announces finished timers politely", View.ACCESSIBILITY_LIVE_REGION_POLITE, main.accessibilityLiveRegion)
        assertEquals("running countdown is not a live region", View.ACCESSIBILITY_LIVE_REGION_NONE, rest.accessibilityLiveRegion)

        val opened = main.contentDescription.toString()
        assertTrue("announcement names finished timer: $opened", opened.contains("Pasta"))
        assertFalse("announcement excludes ticking countdown: $opened", opened.contains("Bread") || opened.contains("4:12"))
        assertEquals(opened, v.contentDescription.toString())

        // 1-second tick updates the running countdown pill, NOT the announcement.
        v.refresh(now = t0 + 1_000L)
        assertTrue("running countdown ticked", rest.text.toString().contains("4:11"))
        assertEquals("announcement unchanged across ticks", opened, main.contentDescription.toString())

        // A second timer finishes: announcement updates once for the new finish.
        TimerBoard.finished("Bread", now = t0 + 2_000L)
        TimerBoard.update(emptyList(), now = t0 + 2_000L)
        v.refresh(now = t0 + 2_000L)
        val second = main.contentDescription.toString()
        assertTrue("second finish updates announcement: $second", second != opened && second.contains("Bread"))
    }

    /** What Android really sends to a screen reader: words set on a hidden or see-through view go nowhere. */
    @Test fun aScreenReaderHearsAFinishedTimerEveryTimeOneOpens() {
        val root = Mockup.show(FrameLayout(Mockup.activity()))
        shadowOf(root.context.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
        val heard = ArrayList<String>()
        val v = TimerDoneView(root.context)
        // Android calls a view see-through, so not visible, when any view from it up to the window is.
        fun seen() = generateSequence(field(v, "main") as View) { it.parent as? View }.all { it.isShown && it.alpha > 0f }
        root.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onRequestSendAccessibilityEvent(host: ViewGroup, child: View, event: AccessibilityEvent): Boolean {
                if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) event.contentDescription?.let { heard += "$it seen=${seen()}" }
                return true
            }
        }
        root.addView(v, FrameLayout.LayoutParams(-1, -1))
        idle()
        assertTrue("in a window, or nothing is ever sent", v.isAttachedToWindow)
        val t0 = 100_000L
        fun finish(now: Long) {
            TimerBoard.update(listOf(TimerBoard.Entry("p", "Pasta", 600, 0, true), TimerBoard.Entry("b", "Bread", 600, 252, true)), now = now)
            TimerBoard.finished("Pasta", now = now)
            TimerBoard.update(listOf(TimerBoard.Entry("b", "Bread", 600, 252, true)), now = now)
            v.refresh(now = now)
            idle()
        }
        finish(t0)
        assertTrue("heard on opening: $heard", heard.any { "Pasta" in it && "seen=true" in it })
        heard.clear()
        v.refresh(now = t0 + 1_000L)
        assertEquals("a tick says nothing", emptyList<String>(), heard)

        TimerBoard.dismissFinished()
        v.refresh(now = t0 + 2_000L)
        idle()
        assertEquals(View.GONE, v.visibility)
        finish(t0 + 3_000L)
        assertTrue("the same timer is heard again next time: $heard", heard.any { "Pasta" in it && "seen=true" in it })

        // The same again while the last one is still fading out.
        heard.clear()
        TimerBoard.dismissFinished()
        v.refresh(now = t0 + 4_000L)
        idle(60)
        assertEquals("still fading out", View.VISIBLE, v.visibility)
        finish(t0 + 4_060L)
        assertTrue("heard when it opens during the fade: $heard", heard.any { "Pasta" in it && "seen=true" in it })
    }

    /** A finger that went down on Stop for the last timer, before or during its fade, doesn't dismiss the next one. */
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    @Test fun aPressOnStopFromTheLastTimerLeavesTheNextOneStanding() {
        for (downDuringFade in listOf(false, true)) {
            TimerBoard.reset()
            val v = done(1440, 720)
            val stop = field(v, "stopButton")
            // A dashboard tile under it all, and touches that go in where Android's do.
            val root = v.parent as FrameLayout
            var tileTaps = 0
            root.addView(View(root.context).apply { setOnClickListener { tileTaps++ } }, 0, FrameLayout.LayoutParams(-1, -1))
            Mockup.layout(root, 1440, 720)
            val at = screenPos(stop).let { p -> screenPos(root).let { o -> (p[0] - o[0] + stop.width / 2f) to (p[1] - o[1] + stop.height / 2f) } }
            fun touch(action: Int) = MotionEvent.obtain(0L, 0L, action, at.first, at.second, 0).let { root.dispatchTouchEvent(it); it.recycle() }
            if (!downDuringFade) { touch(MotionEvent.ACTION_DOWN); assertTrue("the press lands on Stop", stop.isPressed) }
            TimerBoard.dismissFinished()
            v.refresh()
            idle(60)
            assertEquals("still fading out", View.VISIBLE, v.visibility)
            if (downDuringFade) touch(MotionEvent.ACTION_DOWN)
            TimerBoard.finished("Tea")
            TimerBoard.update(TimerBoard.timers.filter { it.name != "Tea" }.map { TimerBoard.Entry(it.id, it.name, it.totalSeconds, it.pausedLeft, it.active) })
            v.refresh()
            idle(60)
            assertTrue("the next one opens", v.showing)
            touch(MotionEvent.ACTION_UP)
            idle()
            assertTrue("and stands (down during the fade: $downDuringFade)", v.showing)
            assertEquals(1, TimerBoard.done.size)

            touch(MotionEvent.ACTION_DOWN)
            touch(MotionEvent.ACTION_UP)
            idle(60)
            assertFalse("a tap of its own dismisses it", v.showing)
            assertEquals("still fading out", View.VISIBLE, v.visibility)
            touch(MotionEvent.ACTION_DOWN)
            touch(MotionEvent.ACTION_UP)
            idle()
            assertEquals("a second quick tap doesn't reach the dashboard", 0, tileTaps)
            assertEquals(View.GONE, v.visibility)
            touch(MotionEvent.ACTION_DOWN)
            touch(MotionEvent.ACTION_UP)
            idle()
            assertEquals("once it's gone, the dashboard takes taps again", 1, tileTaps)
        }
    }

    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    @Test fun standingAndClosedFinishedTimerDrawsNothingAndSchedulesNothing() {
        val controller = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java)
        val a = controller.create().get().apply { setTheme(android.R.style.Theme_Material_NoActionBar_Fullscreen) }
        var draws = 0
        var waiting = false
        val canvas = Canvas(Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888))
        val spy = object : FrameLayout(a) {
            init {
                a.setContentView(this, ViewGroup.LayoutParams(-1, -1))
                controller.start().resume().visible()
                shadowOf(Looper.getMainLooper()).idle()
                val window = org.robolectric.util.ReflectionHelpers.getField<Any?>(this, "mAttachInfo")
                if (window != null) org.robolectric.util.ReflectionHelpers.setField(window, "mWindowVisibility", View.VISIBLE)
            }
            @Deprecated("Deprecated in Java")
            override fun invalidateChildInParent(location: IntArray?, dirty: android.graphics.Rect?): android.view.ViewParent? {
                scheduleDraw()
                @Suppress("DEPRECATION")
                return super.invalidateChildInParent(location, dirty)
            }
            override fun onDescendantInvalidated(child: View, target: View) {
                super.onDescendantInvalidated(child, target); scheduleDraw()
            }
            private fun scheduleDraw() {
                if (waiting) return
                waiting = true
                postDelayed({ waiting = false; draws++; draw(canvas) }, 16)
            }
        }
        val v = TimerDoneView(a)
        spy.addView(v, FrameLayout.LayoutParams(-1, -1))
        TimerBoard.update(listOf(TimerBoard.Entry("e", "Eggs", 420, 0, true)))
        TimerBoard.finished("Eggs")
        TimerBoard.update(emptyList())
        v.refresh()
        Mockup.layout(spy, 1440, 720)
        idle(300) // finish 260 ms opening fade
        idle(50)  // run final draw (bakes Uplight)
        idle(50)  // run post-bake draw; everything now at rest

        assertEquals(View.VISIBLE, v.visibility)
        assertTrue("timer done lamp shorter than stage (${v.stage.lamp.height} < ${v.stage.height})", v.stage.lamp.height < v.stage.height)
        println("TIMER_LAMP_SIZE[dark 1440x720]: ${v.stage.lamp.width}x${v.stage.lamp.height} (stage ${v.stage.width}x${v.stage.height})")

        val looper = shadowOf(Looper.getMainLooper())
        draws = 0
        assertEquals("nothing scheduled while Timer Done stands", Duration.ZERO, looper.nextScheduledTaskTime)
        idle(10_000)
        assertEquals("zero draws while Timer Done stands", 0, draws)

        // Close and verify zero draws and zero scheduled tasks after closing.
        TimerBoard.dismissFinished()
        v.refresh()
        idle(250) // finish 180 ms fade-out
        idle(100) // drain final draw
        assertEquals(View.GONE, v.visibility)
        draws = 0
        assertEquals("nothing scheduled after Timer Done closes", Duration.ZERO, looper.nextScheduledTaskTime)
        idle(10_000)
        assertEquals("zero draws after Timer Done closes", 0, draws)
    }
}
