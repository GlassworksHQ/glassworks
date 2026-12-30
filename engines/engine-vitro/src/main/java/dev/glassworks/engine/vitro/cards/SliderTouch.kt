/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.MotionEvent
import android.view.View
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The finger on a horizontal slider that lets the page scroll (`touch-action: pan-y`): Home Assistant's
 * `ha-control-slider` and `ha-control-scrubber`, and `mushroom-slider`, which all listen with Hammer.
 *
 * - Up or down first, it's the page's: nothing moves, nothing is sent, and what holds the slider gets the touch back.
 * - Across, it slides from [threshold] on (Hammer's `Pan`, 10 px) and stays the slider's however it goes on.
 * - Lifted before that, it's a tap where it lifted, unless it strayed [TAP] px (Hammer's `Tap` and `Press`).
 * - A second finger on the slider ends it, and sends nothing: both listen for one pointer.
 *
 * Until it goes one way or the other the slider holds the touch, so a fast first move across neither turns a swipe
 * card's page nor scrolls the dashboard. Distances are CSS px, [dp] of them to one of the view's.
 */
internal class SliderTouch(
    private val view: View,
    private val dp: Float,
    /** The finger slides, now at this x. */
    private val slide: SliderTouch.(Float) -> Unit,
    /** It lifted here: the value to keep and send. */
    private val drop: (Float) -> Unit,
    /** A slide ended with nothing to send. */
    private val cancel: () -> Unit,
    private val threshold: () -> Float = { PAN },
    /** How long a finger may rest and still tap, ms: `mushroom-slider` has no `Press`, so past Hammer's 250 it's nothing. */
    private val tapMs: () -> Long = { Long.MAX_VALUE },
) {
    /** The finger's pointer id; -1 with none, or one that's the page's. */
    private var finger = -1
    var downX = 0f
        private set
    private var downY = 0f
    private var downAt = 0L
    private var strayed = false

    /** The finger is moving the slider. */
    var sliding = false
        private set

    var bubble: SliderBubble? = null
        private set

    /** HA's horizontal tooltip follows the physical pointer, even on inverted and right-to-left tracks. */
    fun showValue(ctx: VitroCardContext, x: Float, text: String, track: SliderBubble.Track) {
        val tip = bubble ?: SliderBubble(ctx, view, horizontal = true).also {
            bubble = it
            view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    stop()
                    bubble?.remove()
                }
            })
        }
        tip.show(text, (x / view.width.coerceAtLeast(1)).coerceIn(0f, 1f), track)
    }

    /** Takes one event of the view's touch. */
    fun on(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stop()
                finger = event.getPointerId(0)
                downX = event.x
                downY = event.y
                // Not `downTime`: that's the first finger's, which may be on another card.
                downAt = event.eventTime
                strayed = false
                view.parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val i = event.actionIndex
                if (event.getX(i) in 0f..view.width.toFloat() && event.getY(i) in 0f..view.height.toFloat()) stop()
            }
            MotionEvent.ACTION_MOVE -> {
                val i = event.findPointerIndex(finger)
                if (finger >= 0 && i >= 0) move(event.getX(i), event.getY(i))
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val i = event.actionIndex
                if (event.getPointerId(i) == finger) lift(event.getX(i), event.getY(i), event.eventTime - downAt)
            }
            MotionEvent.ACTION_CANCEL -> stop()
        }
    }

    private fun move(x: Float, y: Float) {
        if (!sliding) {
            val across = abs(x - downX) / dp
            val along = abs(y - downY) / dp
            val far = hypot(across, along)
            if (far >= TAP) strayed = true
            if (along > SCROLL && along >= across) return stop()
            if (far <= threshold() || along >= across) return
            sliding = true
        }
        slide(x)
    }

    private fun lift(x: Float, y: Float, after: Long) {
        // A finger too fast to have moved in between is judged where it lifts.
        if (!sliding) move(x, y)
        val drops = finger >= 0 && (sliding || !strayed && after < tapMs())
        if (!drops) return stop()
        release()
        drop(x)
    }

    /** The touch is over, or the page's, and what's left of it does nothing. */
    fun stop() {
        val slid = sliding
        if (finger >= 0) release()
        if (slid) cancel()
    }

    private fun release() {
        bubble?.hide()
        finger = -1
        sliding = false
        view.parent?.requestDisallowInterceptTouchEvent(false)
    }

    companion object {
        /** Hammer's `Pan` threshold, and `mushroom-slider`'s `DEFAULT_SLIDER_THRESHOLD`. */
        const val PAN = 10f
        /** Hammer's `Tap` and `Press` threshold. */
        private const val TAP = 9f
        /** Hammer's `Tap` time. */
        const val TAP_MS = 250L
        /** How far up or down a finger goes before it scrolls the page. */
        private const val SCROLL = 8f
    }
}
