/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.TimerBoard
import dev.glassworks.TimerBoard.Entry
import dev.glassworks.TimerOverlay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** With three or more timers the group becomes one quiet opaque glass board; fewer stay pills. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TimerBoardViewTest {

    @After fun tearDown() = TimerBoard.reset()

    private fun idle(ms: Long = 600) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun overlay(touch: Boolean = true): TimerOverlay {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        a.getSharedPreferences("timers", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        val root = FrameLayout(a)
        val t = TimerOverlay(a).apply { this.touch = { touch } }
        root.addView(t, t.layoutParams())
        a.setContentView(root, ViewGroup.LayoutParams(-1, -1))
        layout(root)
        idle()
        return t
    }

    private fun layout(v: View, w: Int = 1440, h: Int = 720) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
    }

    private fun <T : View> find(v: View, type: Class<T>): List<T> {
        val out = ArrayList<T>()
        fun walk(x: View) { if (type.isInstance(x)) out += type.cast(x)!!; if (x is ViewGroup) for (i in 0 until x.childCount) walk(x.getChildAt(i)) }
        walk(v)
        return out
    }

    private fun board(t: TimerOverlay) = find(t, BoardView::class.java).single()
    private fun shownPills(t: TimerOverlay) = find(t, EdgePillView::class.java).filter { it.visibility == View.VISIBLE }

    private fun timers(n: Int) = (1..n).map { Entry("t$it", "Timer $it", 600 * it, 500 * it, true) }

    @Test fun twoTimersArePillsThreeAreABoardAndBack() {
        val t = overlay()
        TimerBoard.update(timers(2)); t.refresh(); layout(t.rootView); idle()
        assertEquals(View.GONE, board(t).visibility)
        assertEquals(2, shownPills(t).size)

        TimerBoard.update(timers(3)); t.refresh(); layout(t.rootView); idle()
        assertEquals(View.VISIBLE, board(t).visibility)
        assertEquals(0, shownPills(t).size)
        assertEquals(3, board(t).timers.size)
        val dp = t.resources.displayMetrics.density
        assertEquals((BoardView.heightDp(3) * dp).toInt(), board(t).height)

        TimerBoard.update(timers(2)); t.refresh(); layout(t.rootView); idle()
        assertEquals(View.GONE, board(t).visibility)
        assertEquals(2, shownPills(t).size)
    }

    @Test fun manyTimersListFiveAndSayHowManyMore() {
        assertEquals(5, BoardView.rowsFor(7))
        assertTrue(BoardView.heightDp(7) > BoardView.heightDp(5))
        assertEquals(BoardView.heightDp(5) + BoardView.MORE_DP, BoardView.heightDp(7))
        assertEquals("+2 more", TimerTexts.boardMore(7, 5))
        assertEquals("", TimerTexts.boardMore(4, 4))
    }

    @Test fun aPausedRowOnTheBoardCanBeTakenOffThePanel() {
        val removed = ArrayList<String>()
        val t = overlay()
        TimerBoard.onRemove = { removed += it }
        TimerBoard.update(timers(3) + Entry("p", "Pasta", 900, 700, false))
        t.refresh(); layout(t.rootView); idle()
        val dp = t.resources.displayMetrics.density
        fun tap(v: View, x: Float, y: Float) {
            val now = SystemClock.uptimeMillis()
            v.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0))
            v.dispatchTouchEvent(MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP, x, y, 0))
        }
        val b = board(t)
        // Soonest first: 500 s, Pasta, 1000 s, 1500 s.
        fun row(n: Int) = b.top + (BoardView.PAD_DP + BoardView.HEAD_DP + (n + 0.5f) * BoardView.ROW_DP) * dp
        val chip = t.getChildAt(2)
        tap(b.parent as View, b.left + 40 * dp, row(1)); layout(t.rootView); idle()
        assertTrue("two pills", chip.height > 2 * 38 * dp)
        tap(chip, chip.width / 2f, (38 + 8 + 19) * dp)
        assertEquals(listOf("p"), removed)
        tap(b.parent as View, b.left + 40 * dp, row(0)); layout(t.rootView); idle()
        assertTrue("a running one is only hidden", chip.height < 2 * 38 * dp)
    }

    /** A landscape phone has no room for five rows: fewer show, and the count says so, at every spot and after a turn. */
    @Test @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun aShortScreenListsFewerAndKeepsTheCount() {
        val t = overlay()
        val root = t.parent as View
        for ((w, h, listed) in listOf(Triple(640, 320, 3), Triple(780, 360, 4), Triple(360, 780, 5), Triple(360, 640, 5), Triple(480, 480, 5), Triple(640, 320, 3))) {
            TimerBoard.update(timers(7)); t.refresh(); layout(root, w, h); idle(); layout(root, w, h)
            val b = board(t)
            val dock = b.parent as View
            val top = dock.y + b.top
            assertTrue("${w}x$h: the board spans $top..${top + b.height}", top >= 0 && top + b.height <= h)
            val drawn = ArrayList<Pair<String, Float>>()
            b.draw(object : Canvas(Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)) {
                override fun drawText(text: String, x: Float, y: Float, paint: android.graphics.Paint) { drawn += text to y }
            })
            assertEquals("${w}x$h", listed, drawn.count { it.first.startsWith("Timer ") })
            val more = drawn.single { it.first == TimerTexts.boardMore(7, listed) }
            assertTrue("${w}x$h: the count at ${more.second} of ${b.height}", more.second < b.height - 8)
        }
        assertEquals("all five fit where they just do", 5, BoardView.rowsFor(5, 324f))
        assertEquals("no room at all still lists one", 1, BoardView.rowsFor(7, 50f))
    }

    /** A board would lie over a call's Answer on a small screen. It waits in the chip at the edge until somebody taps that. */
    @Test @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun aBoardMakesRoomForACall() {
        val t = overlay()
        val root = t.parent as View
        fun settle() { t.refresh(); repeat(2) { layout(root, 640, 320); idle() } }
        TimerBoard.update(timers(2))
        settle() // its views are made with the first timer
        val dock = board(t).parent as View
        val chip = t.getChildAt(3)
        fun out() = (dock.visibility == View.VISIBLE) to (chip.visibility == View.VISIBLE)
        TimerBoard.setCall(true)
        settle()
        assertEquals("two pills stay", true to false, out())
        TimerBoard.finished("Pasta", id = "p", totalSeconds = 600)
        settle()
        assertEquals("three are a board", false to true, out())
        assertTrue("the chip is at the edge: ${chip.y}..${chip.y + chip.height}", chip.y + chip.height <= 48)
        chip.performClick()
        settle()
        assertEquals("tapped", true to false, out())
        TimerBoard.setCall(false)
        TimerBoard.dismissFinished()
        TimerBoard.update(timers(3))
        settle()
        assertEquals("no call", true to false, out())
        TimerBoard.setCall(true)
        settle()
        assertEquals("the next call starts afresh", false to true, out())
    }

    @Test fun hideOnTheBoardTucksTheTimersIntoTheEdge() {
        val t = overlay()
        TimerBoard.update(timers(4)); t.refresh(); layout(t.rootView); idle()
        val b = board(t)
        b.draw(Canvas(Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)))
        assertFalse("a touch screen offers Hide", b.hideBox.isEmpty)
        val dock = b.parent as View
        val x = b.left + b.hideBox.centerX(); val y = b.top + b.hideBox.centerY()
        val now = SystemClock.uptimeMillis()
        dock.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0))
        dock.dispatchTouchEvent(MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP, x, y, 0))
        idle()
        assertEquals("hidden: the compact edge chip shows", View.VISIBLE, t.getChildAt(3).visibility)
    }

    @Test fun withoutTouchTheBoardOffersNoHide() {
        val t = overlay(touch = false)
        TimerBoard.update(timers(3)); t.refresh(); layout(t.rootView); idle()
        val b = board(t)
        b.draw(Canvas(Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)))
        assertTrue(b.hideBox.isEmpty)
    }

    @Test fun aRunningTimerThatPassesPausedOnesMovesUpAsItDraws() {
        val b = BoardView(org.robolectric.RuntimeEnvironment.getApplication())
        val now = SystemClock.elapsedRealtime()
        val paused = (1..5).map { TimerBoard.Shown("p$it", "Paused $it", 0, active = false, pausedLeft = 60, totalSeconds = 600) }
        val running = TimerBoard.Shown("r", "Running", now - 61_000 + 120_000, active = true, pausedLeft = 120, totalSeconds = 600)
        b.timers = paused + running
        b.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        b.layout(0, 0, b.measuredWidth, b.measuredHeight)
        val drawn = ArrayList<String>()
        val canvas = object : Canvas(Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)) {
            override fun drawText(text: String, x: Float, y: Float, paint: android.graphics.Paint) { drawn += text; super.drawText(text, x, y, paint) }
        }
        b.draw(canvas)
        assertTrue("the running timer is listed, not under +1 more: $drawn", "Running" in drawn)
        assertEquals("it comes first: soonest", "Running", drawn.first { it == "Running" || it.startsWith("Paused ") })
    }

    @Test fun theBoardsWords() {
        assertEquals("10 min", TimerTexts.short(600))
        assertEquals("1 h 30 min", TimerTexts.short(5400))
        assertEquals("45 s", TimerTexts.short(45))
        assertEquals("2 min 30 s", TimerTexts.short(150))
        assertEquals("", TimerTexts.short(0))
        assertEquals("Timers · 4", TimerTexts.boardTitle(4))
        val now = 1_000_000L
        val running = TimerBoard.Shown("p", "Pasta", now + 491_000, active = true, pausedLeft = 491, totalSeconds = 600)
        val paused = TimerBoard.Shown("o", "Oven", 0, active = false, pausedLeft = 1470, totalSeconds = 2700)
        assertEquals("10 min", TimerTexts.boardLine(running, now))
        assertEquals("8:11", TimerTexts.boardTime(running, now))
        assertEquals("45 min · 24:30 left", TimerTexts.boardLine(paused, now))
        assertEquals("Paused", TimerTexts.boardTime(paused, now))
        val unknown = paused.copy(totalSeconds = 0)
        assertEquals("24:30 left", TimerTexts.boardLine(unknown, now))
    }
}
