/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.TimerBoard
import dev.glassworks.TimerBoard.Entry
import dev.glassworks.TimerOverlay
import dev.glassworks.ui.LightInPlace
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import java.time.Duration

/**
 * Quiet timer pills, last-10-seconds sizing (no amber, no continuous animation frames), Timer Done on the shared stage,
 * dock bounds, Hide timers chip, dragging, and voice-deferred arrival.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TimerOverlayTest {
    @get:Rule val light = LightInPlace()

    @Before fun setUp() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        setAnimatorScale(0f)
    }

    @After fun tearDown() {
        TimerBoard.reset()
        setAnimatorScale(1f)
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

    @Test fun lastTenSecondsGrowsPillInThemeInkWithoutAmberOrEdgeGlow() {
        val t = overlay()
        assertEquals("nothing is made without a timer", 0, t.childCount)

        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 480, true)))
        t.refresh(); idle()
        assertEquals("only 5 child layers (no TimerEdgeGlow)", 5, t.childCount)
        val pill = find(t, EdgePillView::class.java).single()
        val normalH = pill.measuredHeight

        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 6, true)))
        t.refresh(); idle()
        t.rootView.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        t.rootView.layout(0, 0, 1440, 720)
        assertTrue("last 10 s pill grows taller ($normalH -> ${pill.measuredHeight})", pill.measuredHeight > normalH)

        // Draw and inspect the text color used for digits: must stay in theme glassInk, never amber.
        val colors = ArrayList<Int>()
        val bmp = Bitmap.createBitmap(pill.width.coerceAtLeast(1), pill.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        pill.draw(object : Canvas(bmp) {
            override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
                if (text.contains(":")) colors += paint.color
                super.drawText(text, x, y, paint)
            }
        })
        assertTrue("digits drawn in theme glassInk", colors.single() == pill.look.glassInk)
    }

    private fun tap(v: View, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        v.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP, x, y, 0))
    }

    private fun relayout(t: TimerOverlay) {
        t.rootView.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        t.rootView.layout(0, 0, 1440, 720)
        idle()
    }

    /** Taps the only pill and gives back the control that comes up. */
    private fun chipOf(t: TimerOverlay, e: Entry): View {
        TimerBoard.update(listOf(e))
        t.refresh(); relayout(t)
        val dock = t.getChildAt(1)
        tap(dock, dock.width / 2f, dock.height / 2f)
        relayout(t)
        return t.getChildAt(2).also { assertEquals(View.VISIBLE, it.visibility) }
    }

    @Test fun aPausedTimerCanBeTakenOffThePanelAndARunningOneOnlyHidden() {
        val removed = ArrayList<String>()
        val t = overlay()
        TimerBoard.onRemove = { removed += it }
        val dp = t.resources.displayMetrics.density
        val low = (38 + 8 + 19) * dp // the middle of a second pill, below the first
        val running = chipOf(t, Entry("p", "Pasta", 600, 480, true))
        assertTrue("one pill and the tag", running.height < 2 * 38 * dp)
        t.refresh(); idle(5_000)

        val chip = chipOf(t, Entry("p", "Pasta", 600, 480, false))
        assertTrue("two pills", chip.height > 2 * 38 * dp)
        tap(chip, chip.width / 2f, low)
        idle()
        assertEquals(listOf("p"), removed)
        assertEquals("the control closes", View.GONE, chip.visibility)

        val again = chipOf(t, Entry("p", "Pasta", 600, 480, false))
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 480, true)))
        t.refresh()
        assertEquals("resumed meanwhile: it can't be taken off", View.GONE, again.visibility)

        tap(chipOf(t, Entry("p", "Pasta", 600, 480, false)), 30 * dp, 19 * dp)
        idle()
        assertEquals("Hide timers still only hides", listOf("p"), removed)
        assertEquals(View.VISIBLE, t.getChildAt(3).visibility)
    }

    @Test fun finishedTimerHidesRunningDockAndRestoresAfterDismiss() {
        val t = overlay()
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 480, true), Entry("e", "Eggs", 420, 0, true)))
        TimerBoard.finished("Eggs")
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 480, true)))
        t.refresh(); idle()

        assertTrue(doneView(t).showing)
        assertEquals("dock hides while Done is on screen", View.GONE, t.getChildAt(1).visibility)

        TimerBoard.dismissFinished()
        t.refresh(); idle()
        assertFalse(doneView(t).showing)
        assertEquals(View.VISIBLE, t.getChildAt(1).visibility)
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

    @Test fun voiceDeferredTimerAppearsAtFullAlphaOnceVoiceCloses() {
        val t = overlay()
        t.voiceShowing(true)
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 480, true)))
        t.refresh(); idle()
        assertEquals(0f, find(t, EdgePillView::class.java).single().alpha, 0.01f)

        t.voiceShowing(false)
        idle(900)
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
