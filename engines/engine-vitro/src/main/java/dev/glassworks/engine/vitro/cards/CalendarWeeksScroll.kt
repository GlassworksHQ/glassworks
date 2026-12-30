/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.MotionEvent
import android.view.VelocityTracker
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
    private var tracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var lastY = Float.NaN
    private var dragging = false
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
                if (was && e.actionMasked == MotionEvent.ACTION_UP) fling()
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
        tracker = VelocityTracker.obtain().also { track(it, e) }
        view.startNestedScroll(View.SCROLL_AXIS_VERTICAL)
    }

    private fun follow(e: MotionEvent) {
        val t = tracker ?: return
        track(t, e)
        // Another finger came or went: the drag goes on from where the first one is now.
        if (e.actionMasked != MotionEvent.ACTION_MOVE || lastY.isNaN()) {
            lastY = if (e.actionMasked == MotionEvent.ACTION_MOVE) e.rawY else Float.NaN
            return
        }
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

    /** In the screen's coordinates: the page can move this view under the finger. */
    private fun track(t: VelocityTracker, e: MotionEvent) {
        val own = MotionEvent.obtain(e)
        own.setLocation(e.rawX, e.rawY)
        t.addMovement(own)
        own.recycle()
    }

    private fun fling() {
        val t = tracker ?: return
        t.computeCurrentVelocity(1000, config.scaledMaximumFlingVelocity.toFloat())
        val speed = -t.yVelocity
        if (abs(speed) < config.scaledMinimumFlingVelocity) return
        if (!can(if (speed < 0) -1 else 1)) {
            view.dispatchNestedFling(0f, speed, false)
            return
        }
        scroller.fling(0, top().roundToInt(), 0, speed.roundToInt(), 0, 0, 0, floor(max()).toInt())
        view.postInvalidateOnAnimation()
    }

    private fun end() {
        tracker?.recycle()
        tracker = null
        lastY = Float.NaN
        dragging = false
        view.stopNestedScroll()
    }

    /** The next step of a fling ([View.computeScroll]). */
    fun tick() {
        if (!scroller.computeScrollOffset()) return
        val end = floor(max()).toInt()
        moveTo(if (scroller.currY >= end) max() else scroller.currY.toFloat())
        if (!scroller.isFinished) view.postInvalidateOnAnimation()
    }

    /** Scrolls [px] further, as far as it goes. Returns how far that was. */
    fun by(px: Float): Float {
        val from = top()
        val to = (from + px).coerceIn(0f, max().coerceAtLeast(0f))
        if (to != from) moveTo(to)
        return to - from
    }

    /** Stops a fling: the month has been drawn again or something else moves it. */
    fun stop() = scroller.abortAnimation()
}
