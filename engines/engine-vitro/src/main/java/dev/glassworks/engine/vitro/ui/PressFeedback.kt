/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

private const val PRESS_SCALE = 0.975f

/**
 * Subtle tactile press feedback: scales to 0.975 over 70 ms on touch-down and springs back to 1.0
 * over 120 ms on release/cancel. The touch listener returns false, so clicks still fire normally.
 */
@android.annotation.SuppressLint("ClickableViewAccessibility")
fun CardSurface.enablePressFeedback() {
    // Beside the card's hold and double tap (one touch listener per view: theirs).
    ActionGestures.observe(this, "press") { v, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.animate().cancel()
                v.animate().scaleX(PRESS_SCALE).scaleY(PRESS_SCALE).setDuration(70L)
                    .setInterpolator(DecelerateInterpolator()).start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.animate().cancel()
                v.animate().scaleX(1f).scaleY(1f).setDuration(120L)
                    .setInterpolator(OvershootInterpolator(2f)).start()
            }
        }
        false
    }
}
