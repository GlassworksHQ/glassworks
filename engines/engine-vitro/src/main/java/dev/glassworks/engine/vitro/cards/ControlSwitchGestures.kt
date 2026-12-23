/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.jsTruthy
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.abs
import kotlin.math.hypot

/** HA's `ha-state-control-toggle` / `hui-toggle-card-feature` rule: explicit Off/On buttons when uncertain. */
internal fun isExplicitToggle(state: EntityState): Boolean =
    state.state == "unknown" || jsTruthy(state.attributes["assumed_state"])

/**
 * HA's `ha-control-switch` Hammer.js gestures (`src/components/ha-control-switch.ts`, identical across
 * HA 2026.10, 2026.11, and 2026.12):
 * - A fast swipe along the switch axis (`abs(primary) > abs(cross)`, `hypot(dx, dy) > 10 dp`,
 *   `abs(primary) > 0.3 dp/ms * elapsed`) invokes [onSwipe] with the target checked state, even when
 *   already in that state.
 *   - Vertical (`vertical = true`): `reversed = true` maps swipe up (`dy < 0`) to `true` and swipe
 *     down (`dy > 0`) to `false`; `reversed = false` maps swipe down to `true` and swipe up to `false`.
 *   - Horizontal (`vertical = false`): in LTR, swipe right (`dx > 0`) maps to `!reversed` and swipe
 *     left to `reversed`; in RTL (`pageRtl(view)`), left/right are mirrored.
 * - A tap (`hypot(dx, dy) < 9 dp`) invokes `view.performClick()` (toggles).
 * - A slow drag (`>= 9 dp` below swipe velocity), a cross-axis drag (such as a vertical page scroll
 *   starting on a horizontal tile switch), `ACTION_CANCEL`, a second finger (`ACTION_POINTER_DOWN`),
 *   or a disabled view sends nothing.
 *
 * Returns a callback that cancels any in-flight gesture (call when the switch becomes disabled
 * mid-press so releasing later cannot fire a tap or swipe).
 */
@SuppressLint("ClickableViewAccessibility")
internal fun installControlSwitchGestures(
    view: View,
    dp: Float,
    vertical: Boolean,
    reversed: Boolean = false,
    tapToken: (() -> Any?)? = null,
    onSwipe: (Boolean) -> Unit,
): () -> Unit {
    var downX = 0f
    var downY = 0f
    var downTimeMs = 0L
    var downToken: Any? = null
    var single = false
    var movedPastTap = false
    var claimedHorizontal = false
    fun reset() {
        single = false
        movedPastTap = false
        claimedHorizontal = false
    }
    view.setOnTouchListener { v, event ->
        if (!v.isEnabled) {
            reset()
            return@setOnTouchListener false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (vertical) v.parent?.requestDisallowInterceptTouchEvent(true)
                single = true
                movedPastTap = false
                claimedHorizontal = false
                downX = event.x
                downY = event.y
                downTimeMs = event.eventTime
                downToken = tapToken?.invoke()
            }
            MotionEvent.ACTION_MOVE -> {
                if (single) {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    val adx = abs(dx)
                    val ady = abs(dy)
                    val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    if (dist >= 9f * dp) movedPastTap = true
                    if (!vertical && !claimedHorizontal && dist > 9f * dp && adx > ady) {
                        claimedHorizontal = true
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> reset()
            MotionEvent.ACTION_UP -> {
                val wasSingle = single
                val dragged = movedPastTap
                reset()
                if (!wasSingle) return@setOnTouchListener true
                val dx = event.x - downX
                val dy = event.y - downY
                val adx = abs(dx)
                val ady = abs(dy)
                val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                val elapsed = (event.eventTime - downTimeMs).coerceAtLeast(0L)
                val primary = if (vertical) ady else adx
                val cross = if (vertical) adx else ady
                if (primary > cross && dist > 10f * dp && primary > 0.3f * elapsed * dp) {
                    val wantOn = if (vertical) {
                        if (reversed) dy < 0f else dy > 0f
                    } else {
                        val rtl = pageRtl(v)
                        val towardEnd = if (rtl) dx < 0f else dx > 0f
                        if (reversed) !towardEnd else towardEnd
                    }
                    onSwipe(wantOn)
                } else if (!dragged && dist < 9f * dp) {
                    if (tapToken == null || tapToken.invoke() == downToken) {
                        v.performClick()
                    }
                }
            }
        }
        true
    }
    return ::reset
}

/**
 * Keyboard handling for `ha-control-switch`:
 * - `Enter` / `Space` toggles via `performClick()` once per press (`repeatCount == 0`) while still
 *   consuming repeats so holding a key never toggles repeatedly.
 * - Directional arrow keys are opted in only when [arrows] is true; on Android D-pad navigation,
 *   arrow keys move focus (especially on locks and tile switches where Down must never unlock).
 */
internal fun installControlSwitchKeys(
    view: View,
    vertical: Boolean,
    reversed: Boolean = false,
    arrows: Boolean = false,
    isChecked: () -> Boolean,
    onDirectional: (Boolean) -> Unit,
) {
    view.setOnKeyListener { v, key, event ->
        if (!v.isEnabled) return@setOnKeyListener false
        if (key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_SPACE) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) v.performClick()
            return@setOnKeyListener true
        }
        if (!arrows) return@setOnKeyListener false
        val rtl = !vertical && pageRtl(v)
        val flip = reversed != rtl
        val forward = if (vertical) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_RIGHT
        val backward = if (vertical) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_LEFT
        val onKey = if (flip) backward else forward
        val offKey = if (flip) forward else backward
        if (key != onKey && key != offKey) return@setOnKeyListener false
        val wantOn = key == onKey
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && wantOn != isChecked()) {
            onDirectional(wantOn)
        }
        true
    }
}
