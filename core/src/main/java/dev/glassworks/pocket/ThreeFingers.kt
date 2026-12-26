/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.view.MotionEvent
import android.view.VelocityTracker
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Three fingers that go one way together, as the Home Assistant app has them: sideways to the next home, up to all of them.
 *
 * It only watches until it's sure. One or two fingers are the page's, and so are three that pinch, turn or go down, which many
 * phones take a screenshot with. Once it's sure the touch is its own to the last finger: [onTouch] says so, and the page has
 * to hear that its part is over. [slop]: how far, in px, before it's sure. Main thread.
 */
internal class ThreeFingers(private val slop: Float, private val said: Said) {
    interface Said {
        /** They went [by] px so far, to the right with a plus. The first time it's hardly more than nothing. */
        fun sideways(by: Float)

        /** The first of them let go, [by] px from where they began, at [speed] px a second. */
        fun released(by: Float, speed: Float)

        /** They won't be let go any more: a fourth finger, or something else took the touch. */
        fun lost()

        fun up()
    }

    private enum class State {
        /** Not three fingers, or not yet. */
        OTHER,
        WATCHING,
        SIDEWAYS,

        /** It did what it was for, or was lost. The rest of the touch is still not the page's. */
        OVER,

        /** The page's, however many fingers come and go. */
        PAGES,
    }

    private var state = State.OTHER
    private val from = HashMap<Int, Pair<Float, Float>>()
    private var began = 0f
    private var speed: VelocityTracker? = null

    /** True from the event on that makes it this one's own, until the last finger is up. */
    fun onTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { end(); state = State.OTHER }
            MotionEvent.ACTION_POINTER_DOWN -> when (state) {
                State.SIDEWAYS -> lose()
                State.OTHER, State.WATCHING -> if (e.pointerCount == FINGERS) watch(e) else if (e.pointerCount > FINGERS) state = State.PAGES
                else -> Unit
            }
            MotionEvent.ACTION_MOVE -> if (state == State.WATCHING || state == State.SIDEWAYS) { speed?.addMovement(e); move(e) }
            MotionEvent.ACTION_POINTER_UP -> when (state) {
                State.WATCHING -> state = State.OTHER
                // Android took this one back, as the heel of a hand: nobody let go.
                State.SIDEWAYS -> if (e.flags and CANCELED != 0) lose() else release(e)
                else -> Unit
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val own = own
                if (state == State.SIDEWAYS) lose()
                end()
                state = State.OTHER
                return own
            }
        }
        return own
    }

    private val own get() = state == State.SIDEWAYS || state == State.OVER

    private fun watch(e: MotionEvent) {
        from.clear()
        for (i in 0 until e.pointerCount) from[e.getPointerId(i)] = e.getX(i) to e.getY(i)
        end()
        speed = VelocityTracker.obtain().apply { addMovement(e) }
        state = State.WATCHING
    }

    private fun gone(e: MotionEvent) = (0 until e.pointerCount).mapNotNull { i -> from[e.getPointerId(i)]?.let { (x, y) -> e.getX(i) - x to e.getY(i) - y } }

    private fun move(e: MotionEvent) {
        val gone = gone(e)
        if (gone.size != FINGERS) return
        val x = gone.map { it.first }.average().toFloat()
        val y = gone.map { it.second }.average().toFloat()
        if (state == State.SIDEWAYS) return said.sideways(x - began)
        // Two that went against each other are a pinch or a turn, and stay one, wherever they go next.
        val far = gone.filter { (dx, dy) -> hypot(dx, dy) > slop / 2 }
        if (far.any { (ax, ay) -> far.any { (bx, by) -> ax * bx + ay * by < 0 } }) { state = State.PAGES; return }
        if (maxOf(abs(x), abs(y)) < slop) return
        val sideways = abs(x) > abs(y)
        // Each of them, and that way: a third one that rests isn't meant.
        if (gone.any { (dx, dy) -> if (sideways) dx * x <= 0 || abs(dx) < slop / 2 else dy * y <= 0 || abs(dy) < slop / 2 }) return
        when {
            sideways -> { began = x; state = State.SIDEWAYS; said.sideways(0f) }
            y < 0 -> { state = State.OVER; said.up() }
            else -> state = State.PAGES
        }
    }

    private fun release(e: MotionEvent) {
        val v = speed?.run { addMovement(e); computeCurrentVelocity(1_000); from.keys.map(::getXVelocity).average().toFloat() } ?: 0f
        state = State.OVER
        said.released(gone(e).map { it.first }.average().toFloat() - began, v)
    }

    private fun lose() { state = State.OVER; said.lost() }

    /** Something else happened to the page: whatever the rest of this touch does, it's for nothing. */
    fun drop() { state = if (own) State.OVER else State.PAGES }

    private fun end() { speed?.recycle(); speed = null }

    private companion object {
        const val FINGERS = 3

        /** MotionEvent.FLAG_CANCELED, from Android 13 on. */
        const val CANCELED = 0x20
    }
}
