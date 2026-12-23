/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * A finger on a round dial's ring, as `ha-control-circular-slider` takes it. On a card ([rests], HA's
 * `prevent-interaction-on-scroll`) it has to rest [REST_MS] on the thumb first, within [STRAY] px, so a scroll that starts
 * there is the page's: nothing moves, nothing is sent, and what holds the dial gets the touch back. In a dialog the ring
 * turns at once. Then it turns however the finger goes, until it lifts; a second finger ends it, with nothing sent. A lift
 * before the rest is over is a tap, which sets the value there.
 *
 * Whether a finger is on the ring at all is the dial's to say ([onThumb]), before [start].
 */
internal class RingTouch(
    private val view: View,
    private val dp: Float,
    private val rests: Boolean,
    /** The ring turns to here. */
    private val turn: (Float, Float) -> Unit,
    /** It lifted here: the value to keep and send. */
    private val drop: (Float, Float) -> Unit,
    /** The ring had turned, and nothing is to be sent. */
    private val cancel: () -> Unit,
) {
    private var down = false
    private var turning = false
    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var x = 0f
    private var y = 0f

    private val rested = Runnable { if (down && !turning) begin() }

    fun start(e: MotionEvent) {
        stop()
        down = true
        downX = e.x
        downY = e.y
        x = e.x
        y = e.y
        downAt = e.eventTime
        view.parent?.requestDisallowInterceptTouchEvent(true)
        if (rests) view.postDelayed(rested, REST_MS) else begin()
    }

    /** The rest of the touch; after its end, or once it's the page's, nothing. */
    fun on(e: MotionEvent) {
        if (!down) return
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                move(e)
                if (turning) turn(x, y)
            }
            MotionEvent.ACTION_UP -> {
                move(e)
                if (down) {
                    release()
                    drop(x, y)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> stop()
        }
    }

    /** By the times the finger was where: a page that was busy gets its moves late, and several at once. */
    private fun move(e: MotionEvent) {
        for (i in 0 until e.historySize) to(e.getHistoricalX(i), e.getHistoricalY(i), e.getHistoricalEventTime(i))
        to(e.x, e.y, e.eventTime)
    }

    private fun to(newX: Float, newY: Float, at: Long) {
        if (!down) return
        if (!turning && at - downAt >= REST_MS) begin()
        if (!turning && hypot(newX - downX, newY - downY) > STRAY * dp) return stop()
        x = newX
        y = newY
    }

    private fun begin() {
        view.removeCallbacks(rested)
        turning = true
        turn(x, y)
    }

    /** The touch is over, or the page's. */
    fun stop() {
        val turned = turning
        if (down) release()
        if (turned) cancel()
    }

    private fun release() {
        view.removeCallbacks(rested)
        down = false
        turning = false
        view.parent?.requestDisallowInterceptTouchEvent(false)
    }

    companion object {
        /** Hammer's `Press` as the slider sets it up. */
        const val REST_MS = 50L
        /** Hammer's `Press` and `Tap` threshold, CSS px. */
        private const val STRAY = 9f
        /** The circle a finger takes the thumb by, of the dial's 320: its 12 and `--control-circular-slider-interaction-margin`. */
        private const val REACH = 24f / 320f
        /** The least of it, dp: HA's is 15 px on a light card. */
        private const val LEAST_REACH = 24f

        /** Whether a finger [away] px from a thumb's middle is on it, on a dial [size] px wide. */
        fun onThumb(away: Float, size: Float, dp: Float): Boolean = away <= maxOf(REACH * size, LEAST_REACH * dp)
    }
}
