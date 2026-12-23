/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.abs

/**
 * HA's `ha-control-switch` Hammer.js gestures (`src/components/ha-control-switch.ts`, identical across
 * HA 2026.10, 2026.11, and 2026.12):
 * - A fast swipe along the switch axis (`abs(primary) > abs(cross)`, `abs(primary) > 10 dp`,
 *   `abs(primary) > 0.3 dp/ms * elapsed`) invokes [onSwipe] with the target checked state, even when
 *   already in that state.
 *   - Vertical (`vertical = true`): `reversed = true` maps swipe up (`dy < 0`) to `true` and swipe
 *     down (`dy > 0`) to `false`; `reversed = false` maps swipe down to `true` and swipe up to `false`.
 *   - Horizontal (`vertical = false`): in LTR, swipe right (`dx > 0`) maps to `!reversed` and swipe
 *     left to `reversed`; in RTL (`pageRtl(view)`), left/right are mirrored.
 * - A tap (`abs(dx) < 9 dp && abs(dy) < 9 dp`) invokes `view.performClick()` (toggles).
 * - A slow drag (`>= 9 dp` below swipe velocity), a cross-axis drag (such as a vertical page scroll
 *   starting on a horizontal tile switch), `ACTION_CANCEL`, a second finger (`ACTION_POINTER_DOWN`),
 *   or a disabled view sends nothing.
 *
 * For vertical switches (inside a More-Info sheet), parent touch interception is disallowed on
 * `ACTION_DOWN` (`touch-action: none` / `pan-x`) so swiping down does not drag the sheet. For
 * horizontal switches (inside a vertically scrolling dashboard), parent interception stays enabled on
 * `ACTION_DOWN` (`touch-action: pan-y`) so vertical scrolls pass to the page (`ACTION_CANCEL`), and
 * is disallowed only once horizontal drag clearly leads.
 */
@SuppressLint("ClickableViewAccessibility")
internal fun installControlSwitchGestures(
    view: View,
    dp: Float,
    vertical: Boolean,
    reversed: Boolean = false,
    onSwipe: (Boolean) -> Unit,
) {
    var downX = 0f
    var downY = 0f
    var single = false
    var claimedHorizontal = false
    view.setOnTouchListener { v, event ->
        if (!v.isEnabled) {
            single = false
            claimedHorizontal = false
            return@setOnTouchListener false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (vertical) v.parent?.requestDisallowInterceptTouchEvent(true)
                single = true
                claimedHorizontal = false
                downX = event.x
                downY = event.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (!vertical && single && !claimedHorizontal) {
                    val adx = abs(event.x - downX)
                    val ady = abs(event.y - downY)
                    if (adx > 9f * dp && adx > ady) {
                        claimedHorizontal = true
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                single = false
                claimedHorizontal = false
            }
            MotionEvent.ACTION_UP -> {
                val wasSingle = single
                single = false
                claimedHorizontal = false
                if (!wasSingle) return@setOnTouchListener true
                val dx = event.x - downX
                val dy = event.y - downY
                val adx = abs(dx)
                val ady = abs(dy)
                val elapsed = (event.eventTime - event.downTime).coerceAtLeast(0L)
                val primary = if (vertical) ady else adx
                val cross = if (vertical) adx else ady
                if (primary > cross && primary > 10f * dp && primary > 0.3f * elapsed * dp) {
                    val wantOn = if (vertical) {
                        if (reversed) dy < 0f else dy > 0f
                    } else {
                        val rtl = pageRtl(v)
                        val towardEnd = if (rtl) dx < 0f else dx > 0f
                        if (reversed) !towardEnd else towardEnd
                    }
                    onSwipe(wantOn)
                } else if (adx < 9f * dp && ady < 9f * dp) {
                    v.performClick()
                }
            }
        }
        true
    }
}

/**
 * HA's `ha-control-switch` keyboard contract (`_keydown` in `ha-control-switch.ts`):
 * - `Enter` / `Space` toggles via `performClick()`.
 * - Arrow keys along the switch axis (mirrored in RTL when horizontal) set the target direction only
 *   when it differs from [isChecked].
 */
internal fun installControlSwitchKeys(
    view: View,
    vertical: Boolean,
    reversed: Boolean = false,
    isChecked: () -> Boolean,
    onDirectional: (Boolean) -> Unit,
) {
    view.setOnKeyListener { v, key, event ->
        if (!v.isEnabled) return@setOnKeyListener false
        if (key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_SPACE) {
            if (event.action == KeyEvent.ACTION_DOWN) v.performClick()
            return@setOnKeyListener true
        }
        val rtl = !vertical && pageRtl(v)
        val flip = reversed != rtl
        val forward = if (vertical) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_RIGHT
        val backward = if (vertical) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_LEFT
        val onKey = if (flip) backward else forward
        val offKey = if (flip) forward else backward
        if (key != onKey && key != offKey) return@setOnKeyListener false
        val wantOn = key == onKey
        if (event.action == KeyEvent.ACTION_DOWN && wantOn != isChecked()) onDirectional(wantOn)
        true
    }
}
