/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.app.Activity
import android.app.Application
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.KioskPrefs
import dev.glassworks.TimerBoard
import dev.glassworks.TimerBoard.Entry
import dev.glassworks.TimerOverlay
import dev.glassworks.ui.Bakery
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import java.time.Duration

/** Direction B (Single-Edge Glow Beam) behavior: beam, paused dim, last-10s amber, Done, Spark yield, Assist look live switch, and dock bounds. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TimerEdgeGlowTest {

    @Before fun setUp() {
        // An earlier test's bake (an orb, on a real thread every test shares) can finish during this one and lay out
        // that test's views, which holds this one's posts back a frame per step: wait for those bakes, drop them.
        Bakery.forget()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        setAnimatorScale(0f)
    }

    @After fun tearDown() {
        TimerBoard.reset()
        setAnimatorScale(1f)
        ShadowChoreographer.setPaused(false)
    }

    private fun setAnimatorScale(scale: Float) {
        Settings.Global.putFloat(
            RuntimeEnvironment.getApplication().contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            scale,
        )
        android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, scale)
    }

    private fun idle(ms: Long = 600) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun overlay(): TimerOverlay {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        a.getSharedPreferences("timers", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        val root = FrameLayout(a)
        val t = TimerOverlay(a)
        root.addView(t, t.layoutParams())
        a.setContentView(root, ViewGroup.LayoutParams(-1, -1))
        root.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1440, 720)
        idle()
        return t
    }

    private fun edgeGlow(t: TimerOverlay): TimerEdgeGlow = t.getChildAt(5) as TimerEdgeGlow
    private fun doneView(t: TimerOverlay): TimerDoneView = t.getChildAt(4) as TimerDoneView

    private fun <T : View> find(v: View, type: Class<T>): List<T> {
        val out = ArrayList<T>()
        fun walk(x: View) {
            if (type.isInstance(x)) out += type.cast(x)!!
            if (x is ViewGroup) for (i in 0 until x.childCount) walk(x.getChildAt(i))
        }
        walk(v)
        return out
    }

    @Test fun runningTimerShowsBeamAndEscalatesAtLastTenSecondsAndDone() {
        val t = overlay()
        val glow = edgeGlow(t)
        assertEquals(TimerEdgeGlow.Mode.OFF, glow.mode)
        assertEquals(View.GONE, glow.visibility)

        // Running: single-edge BEAM mode.
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 480, true)))
        t.refresh(); idle()
        assertEquals(TimerEdgeGlow.Mode.BEAM, glow.mode)
        assertEquals(View.VISIBLE, glow.visibility)

        // Last 10 seconds: escalates to full-perimeter amber HOT mode.
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 7, true)))
        t.refresh(); idle()
        assertEquals(TimerEdgeGlow.Mode.HOT, glow.mode)

        // Finished: enters DONE mode, shows floating caption, and hides the running dock behind it.
        TimerBoard.finished("Pasta")
        TimerBoard.update(listOf(Entry("r", "Rice", 900, 700, true)))
        t.refresh(); idle()
        assertEquals(TimerEdgeGlow.Mode.DONE, glow.mode)
        assertTrue(doneView(t).edgeGlow)
        assertTrue(doneView(t).showing)
        assertEquals("dock hides while Done is on screen", View.GONE, t.getChildAt(1).visibility)

        // Dismissed: returns to BEAM mode for the remaining timer.
        TimerBoard.dismissFinished()
        t.refresh(); idle()
        assertEquals(TimerEdgeGlow.Mode.BEAM, glow.mode)
        assertEquals(View.VISIBLE, t.getChildAt(1).visibility)

        // No timers left: turns OFF.
        TimerBoard.update(emptyList())
        t.refresh(); idle()
        assertEquals(TimerEdgeGlow.Mode.OFF, glow.mode)
        assertEquals(View.GONE, glow.visibility)
    }

    @Test fun pausedTimersDimTheBeamToPausedAlpha() {
        val t = overlay()
        val glow = edgeGlow(t)
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 300, false)))
        t.refresh(); idle()
        assertEquals(TimerEdgeGlow.Mode.BEAM, glow.mode)
        val beamLayer = glow.getChildAt(1)
        assertEquals(TimerEdgeGlow.PAUSED_ALPHA, beamLayer.alpha, 0.01f)

        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 300, true)))
        t.refresh(); idle()
        assertEquals(TimerEdgeGlow.AMBIENT_ALPHA, beamLayer.alpha, 0.01f)
    }

    @Test fun voiceShowingYieldsEdgeLightToSparkAndRestoresAfter() {
        val t = overlay()
        val glow = edgeGlow(t)
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 480, true)))
        t.refresh(); idle()
        assertFalse(glow.yielded)
        assertEquals(1f, glow.alpha, 0.01f)

        t.voiceShowing(true); idle()
        assertTrue(glow.yielded)
        assertEquals(0f, glow.alpha, 0.01f)

        t.voiceShowing(false); idle()
        assertFalse(glow.yielded)
        assertEquals(1f, glow.alpha, 0.01f)
    }

    @Test fun switchingAssistLookLiveBetweenEdgeGlowAndOrbUpdatesTimers() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        prefs.assistLook = KioskPrefs.ASSIST_GLOW
        val t = overlay()
        val glow = edgeGlow(t)
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 480, true)))
        t.refresh(); idle()
        assertEquals(TimerEdgeGlow.Mode.BEAM, glow.mode)
        assertEquals(1, find(t, EdgePillView::class.java).count { it.visibility == View.VISIBLE })
        assertEquals(0, find(t, RingView::class.java).count { it.visibility == View.VISIBLE })

        // Switch Appearance -> Assist to Orb: edge glow turns off, rings show, Done switches to orb stage.
        prefs.assistLook = KioskPrefs.ASSIST_ORB
        idle()
        assertEquals(TimerEdgeGlow.Mode.OFF, glow.mode)
        assertFalse(doneView(t).edgeGlow)
        assertEquals(0, find(t, EdgePillView::class.java).count { it.visibility == View.VISIBLE })
        assertEquals(1, find(t, RingView::class.java).count { it.visibility == View.VISIBLE })

        // Switch back to Edge glow: beam and pills return.
        prefs.assistLook = KioskPrefs.ASSIST_GLOW
        idle()
        assertEquals(TimerEdgeGlow.Mode.BEAM, glow.mode)
        assertTrue(doneView(t).edgeGlow)
        assertEquals(1, find(t, EdgePillView::class.java).count { it.visibility == View.VISIBLE })
    }

    @Test fun dockBoundsArePublishedWhenShownAndClearedWhenGone() {
        val t = overlay()
        var last: RectF? = RectF()
        t.onDockBounds = { last = it }

        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 480, true)))
        t.refresh(); idle()
        t.rootView.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        t.rootView.layout(0, 0, 1440, 720)
        t.refresh(); idle()
        val shown = last
        assertNotNull("visible dock publishes bounds", shown)
        assertTrue("bounds have positive size: $shown", shown!!.width() > 0f && shown.height() > 0f)

        TimerBoard.update(emptyList())
        t.refresh(); idle()
        assertNull("no timers clears bounds", last)
    }

    @Test fun theBoundsTakeInHideTimersWhileItIsUp() {
        val t = overlay()
        var last: RectF? = null
        t.onDockBounds = { last = it?.let(::RectF) }
        fun layout() {
            t.rootView.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
            t.rootView.layout(0, 0, 1440, 720)
        }
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 480, true)))
        t.refresh(); idle(); layout(); t.refresh(); idle()
        val dock = t.getChildAt(1)
        val chip = t.getChildAt(2)
        val alone = last!!
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 0, action, dock.width / 2f, dock.height / 2f, 0)
            dock.dispatchTouchEvent(e)
            e.recycle()
            layout()
        }
        idle(300)
        assertEquals(View.VISIBLE, chip.visibility)
        assertTrue("$last reaches past ${chip.y} + ${chip.height}", chip.height > 0 && last!!.bottom >= chip.y + chip.height && chip.y > alone.bottom)
        idle(5_000)
        assertEquals("and the timers alone once it is gone", alone, last)
    }

    @Test fun edgeGlowLayerDrawsFirstUnderneathOtherChildren() {
        val t = overlay()
        val m = TimerOverlay::class.java.getDeclaredMethod("getChildDrawingOrder", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
        fun order(pos: Int) = m.invoke(t, 6, pos) as Int
        assertEquals("edgeGlow is drawn first (index 5)", 5, order(0))
        assertEquals("guide next", 0, order(1))
        assertEquals("dock next", 1, order(2))
        assertEquals("done last", 4, order(5))
    }

    @Test fun hotModeIgnitesSmoothlyOverIgniteMsInsteadOfJumpingToPulseAlpha() {
        setAnimatorScale(1f)
        val t = overlay()
        val glow = edgeGlow(t)
        val hotLayer = glow.getChildAt(2)
        val endsAt = SystemClock.elapsedRealtime() + 7_000L

        glow.update(TimerEdgeGlow.Mode.HOT, Anchor.TOP, 0.07f, paused = false, hotEndsAt = endsAt)
        idle(16)
        assertTrue("first frame ramps smoothly from 0 instead of jumping to pulse floor: ${hotLayer.alpha}", hotLayer.alpha < 0.25f)

        idle(700)
        assertTrue("reaches full pulse band after IGNITE_MS: ${hotLayer.alpha}", hotLayer.alpha >= 0.78f)
    }

    @Test fun voiceDeferredTimerAppearsInBothLooksIfAssistLookSwitchesMidVoice() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        prefs.assistLook = KioskPrefs.ASSIST_GLOW
        val t = overlay()

        t.voiceShowing(true)
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 480, true)))
        t.refresh(); idle()
        // Switch Assist look while voice is still showing so both pill and ring were created while deferred.
        prefs.assistLook = KioskPrefs.ASSIST_ORB
        idle()

        t.voiceShowing(false)
        idle(900)
        assertEquals(1f, find(t, RingView::class.java).single().alpha, 0.01f)

        // Switching back to Edge glow must reveal the pill at full alpha, never stranded at 0.
        prefs.assistLook = KioskPrefs.ASSIST_GLOW
        idle()
        assertEquals(1f, find(t, EdgePillView::class.java).single().alpha, 0.01f)
    }

    @Test fun draggingDockPublishesUpdatedBoundsDuringMove() {
        val t = overlay()
        val bounds = ArrayList<RectF?>()
        t.onDockBounds = { bounds += it?.let(::RectF) }

        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 480, true)))
        t.refresh(); idle()
        t.rootView.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        t.rootView.layout(0, 0, 1440, 720)
        t.refresh(); idle()

        val dock = t.getChildAt(1)
        val start = bounds.last()!!
        val beforeDragCount = bounds.size
        val cx = dock.width / 2f
        val cy = dock.height / 2f
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, cx, cy, 0)
        assertTrue(dock.dispatchTouchEvent(down))
        val move = MotionEvent.obtain(downTime, downTime + 40, MotionEvent.ACTION_MOVE, cx + 180f, cy + 160f, 0)
        assertTrue(dock.dispatchTouchEvent(move))

        assertTrue("onDockBounds fires during drag move before ACTION_UP", bounds.size > beforeDragCount)
        assertTrue("published bounds moved right/down during drag", bounds.last()!!.left > start.left + 100f)

        val up = MotionEvent.obtain(downTime, downTime + 80, MotionEvent.ACTION_UP, cx + 180f, cy + 160f, 0)
        dock.dispatchTouchEvent(up)
        down.recycle(); move.recycle(); up.recycle()
    }
}
