/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.SystemClock
import android.view.View
import kotlin.math.hypot

/** Hammer's `Pan` threshold: a finger drags once it has gone more than 10 CSS px; until then it's a tap. */
internal class PanStart(view: View) {
    private val slop = 10f * view.resources.displayMetrics.density
    private var downX = 0f
    private var downY = 0f
    private var panning = false

    fun begin(x: Float, y: Float) {
        panning = false
        downX = x
        downY = y
    }

    /** The finger is at [x], [y]: whether it drags yet. */
    fun drags(x: Float, y: Float): Boolean {
        if (!panning) panning = hypot(x - downX, y - downY) > slop
        return panning
    }
}

/**
 * What a light's color pickers send while a finger moves (`throttle(…, 500)` in `light-color-rgb-picker` and
 * `light-color-temp-picker`): [send] at once for the first move, then at most every half second, the last of them with
 * the latest value. [end] drops the one still waiting, so nothing older follows the final value. Home Assistant's
 * frontend can still send that one after a cancelled drag; Vitro doesn't (#3652).
 */
internal class LivePick(private val view: View, private val send: () -> Unit) {
    private var lastSent: Long? = null
    private var queued = false
    private val trailing = Runnable {
        queued = false
        now()
    }

    /** There's a new value to send, now or when the half second since the last one is over. */
    fun changed() {
        val last = lastSent
        val wait = if (last == null) 0L else last + INTERVAL_MS - SystemClock.uptimeMillis()
        if (wait <= 0) {
            view.removeCallbacks(trailing)
            queued = false
            now()
        } else if (!queued) {
            queued = view.postDelayed(trailing, wait)
        }
    }

    private fun now() {
        lastSent = SystemClock.uptimeMillis()
        send()
    }

    /** The drag is over, let go or cancelled: what waited is never sent. */
    fun end() {
        view.removeCallbacks(trailing)
        queued = false
        lastSent = null
    }

    private companion object {
        const val INTERVAL_MS = 500L
    }
}
