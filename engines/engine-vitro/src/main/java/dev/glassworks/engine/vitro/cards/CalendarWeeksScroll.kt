/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Drags and flings a month whose weeks need more height than there is, as FullCalendar's own scroller does. The weeks
 * keep the exact place GeckoView gives them until the first drag ([MonthScroll]). [top] and [max] are how far they are
 * scrolled and can be, device px, and [moveTo] scrolls them. What the month can't use of a drag goes to the page
 * around it, which leaves a drag that starts here alone (Android's nested scrolling, as in [CalendarListView]).
 */
internal class CalendarWeeksScroll(
    private val view: View, private val top: () -> Float, private val max: () -> Float, private val moveTo: (Float) -> Unit,
) {
    private val config = ViewConfiguration.get(view.context)
    private val scroller = OverScroller(view.context)
    private val speed = FingerSpeed()
    private var following = false
    private var downX = 0f
    private var downY = 0f
    private var lastY = Float.NaN
    private var dragging = false
    private var finger = false
    private var waiting: (() -> Unit)? = null

    /** A fling's next step, before the frame is drawn: the lines between the weeks are drawn before the weeks' own view is. */
    private val step = Runnable(::tick)
    private val moved = IntArray(2)

    init { view.isNestedScrollingEnabled = true }

    fun can(direction: Int): Boolean = if (direction < 0) top() > 0.5f else top() < max() - 0.5f
    val scrolls: Boolean get() = max() > 0.5f

    /** An event on its way to an event or a "+N" link: true once it's a drag of the weeks. */
    fun intercept(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> end()
            else -> follow(e)
        }
        return dragging
    }

    /** The same for one that is the weeks' own. True while it's a drag, not a tap. */
    fun touch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            // [intercept] had it. Android has ended the nested scroll since (View.dispatchTouchEvent), and without one the
            // page around takes the drag.
            MotionEvent.ACTION_DOWN -> if (scrolls) view.startNestedScroll(View.SCROLL_AXIS_VERTICAL)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val was = dragging
                if (was && e.actionMasked == MotionEvent.ACTION_UP) fling(-speed.at(e.eventTime))
                end()
                return was
            }
            else -> follow(e)
        }
        return dragging
    }

    private fun begin(e: MotionEvent) {
        end()
        // A finger on moving weeks holds them. It opens nothing.
        dragging = !scroller.isFinished
        scroller.abortAnimation()
        if (!scrolls) return
        downX = e.rawX
        downY = e.rawY
        lastY = e.rawY
        following = true
        speed.add(e)
        view.startNestedScroll(View.SCROLL_AXIS_VERTICAL)
    }

    private fun follow(e: MotionEvent) {
        if (!following) return
        // Another finger came or went: the drag goes on from where the first one is now.
        if (e.actionMasked != MotionEvent.ACTION_MOVE || lastY.isNaN()) {
            speed.clear()
            lastY = if (e.actionMasked == MotionEvent.ACTION_MOVE) e.rawY else Float.NaN
            return
        }
        speed.add(e)
        if (!dragging) {
            val dy = abs(e.rawY - downY)
            if (dy <= config.scaledTouchSlop || dy < abs(e.rawX - downX)) return
            dragging = true
            view.parent?.requestDisallowInterceptTouchEvent(true)
        }
        val dy = lastY - e.rawY
        lastY = e.rawY
        val used = by(dy)
        view.dispatchNestedScroll(0, used.roundToInt(), 0, (dy - used).roundToInt(), moved)
    }

    private fun fling(wanted: Float) {
        val most = config.scaledMaximumFlingVelocity.toFloat()
        val speed = wanted.coerceIn(-most, most)
        if (abs(speed) < config.scaledMinimumFlingVelocity) return
        if (!can(if (speed < 0) -1 else 1)) {
            view.dispatchNestedFling(0f, speed, false)
            return
        }
        scroller.fling(0, top().roundToInt(), 0, speed.roundToInt(), 0, 0, 0, floor(max()).toInt())
        view.postOnAnimation(step)
    }

    private fun end() {
        following = false
        speed.clear()
        lastY = Float.NaN
        dragging = false
        view.stopNestedScroll()
    }

    private fun tick() {
        if (!scroller.computeScrollOffset()) return
        val end = floor(max()).toInt()
        moveTo(if (scroller.currY >= end) max() else scroller.currY.toFloat())
        if (scroller.isFinished) settle() else view.postOnAnimation(step)
    }

    /** Whether a finger is on the weeks or they still move: then [draw] waits for them to stand, the last one asked for. */
    fun hold(draw: () -> Unit): Boolean {
        if (!finger && scroller.isFinished) return false
        waiting = draw
        return true
    }

    /** Every touch of the weeks or what's in them, once it has been handled. */
    fun touched(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> finger = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { finger = false; settle() }
        }
    }

    /** After the click the lifted finger may have made, which is posted too. */
    private fun settle() {
        if (waiting != null) view.post { if (!finger && scroller.isFinished) waiting?.also { waiting = null }?.invoke() }
    }

    /** Scrolls [px] further, as far as it goes. Returns how far that was. */
    fun by(px: Float): Float {
        val from = top()
        val to = (from + px).coerceIn(0f, max().coerceAtLeast(0f))
        if (to != from) moveTo(to)
        return to - from
    }

    /** Stops a fling: something else moves the weeks. */
    fun stop() {
        scroller.abortAnimation()
        settle()
    }

    /** These weeks are gone, and with them what waited. */
    fun drop() {
        waiting = null
        scroller.abortAnimation()
        view.removeCallbacks(step)
    }
}

/**
 * How fast a finger goes down the screen as it lifts, px/s: from where it was over its last [WINDOW_MS], or between its
 * last two places at least [APART_MS] apart when frames came late and fewer are in there. Android's VelocityTracker fits
 * a curve to the same points, and with few of them that curve can end in the other direction: a month flung back to its
 * first week slid on again (seen once on an emulator). In the screen's coordinates: the page can move the view under the
 * finger.
 *
 * A finger that stands still goes on telling its place on most panels, and then this is 0 by itself. One that tells
 * nothing for [GONE_MS] stood still too; less than that can be a late frame.
 */
internal class FingerSpeed {
    private val times = LongArray(SIZE)
    private val places = FloatArray(SIZE)
    private var count = 0

    fun clear() { count = 0 }

    fun add(e: MotionEvent) {
        val offset = e.rawY - e.y
        for (i in 0 until e.historySize) add(e.getHistoricalEventTime(i), e.getHistoricalY(i) + offset)
        add(e.eventTime, e.rawY)
    }

    fun add(time: Long, y: Float) {
        times[count % SIZE] = time
        places[count % SIZE] = y
        count++
    }

    /** At [now], when it lifts. */
    fun at(now: Long): Float {
        if (count < 2) return 0f
        val last = (count - 1) % SIZE
        if (now - times[last] > GONE_MS) return 0f
        var first = last
        for (back in 2..minOf(count, SIZE)) {
            val i = (count - back) % SIZE
            // Past the window only for a second place to measure from.
            if (times[last] - times[i] > WINDOW_MS && times[last] - times[first] >= APART_MS) break
            first = i
        }
        val ms = times[last] - times[first]
        return if (ms < APART_MS) 0f else (places[last] - places[first]) * 1000f / ms
    }

    private companion object {
        /** At 240 a second, the most a panel's touch reports, more than the window. */
        const val SIZE = 32
        const val WINDOW_MS = 50L
        const val APART_MS = 5L
        const val GONE_MS = 100L
    }
}
