/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.Handler

/**
 * The targets a dial's − and + set that weren't sent yet. HA's state controls (`_handleButton` in
 * ha-state-control-climate-temperature, its humidity and its water heater twin) show a press at once and call the service
 * once, a second after the last press (`debounce(…, 1000)`), so five quick presses are one call to a heat pump. Until
 * then the state HA reports doesn't replace what was pressed (`PendingValueSync`).
 *
 * A finger on the ring or a held key takes the wait over ([hold]): its release sends these with its own value, and
 * letting go of nothing starts the second again ([restart]). [send] runs on [main] when the second is up.
 */
internal class DialSteps(private val main: Handler, private val waitMs: Long = WAIT_MS, private val send: () -> Unit) {
    /** The single target pressed for; null for none. */
    var target: Double? = null
        private set

    /** The ends of a range pressed for: both when each was within the second. */
    var low: Double? = null
        private set
    var high: Double? = null
        private set

    val waiting: Boolean get() = target != null || low != null || high != null

    private val due = Runnable { send() }

    /** A press moved [end] of the range (null: the single target) to [value]. */
    fun press(end: ClimateHandle?, value: Double) {
        pressedTarget = value.takeIf { end == null }
        when (end) {
            null -> target = value
            ClimateHandle.LOW -> low = value
            ClimateHandle.HIGH -> high = value
        }
        restart()
    }

    // October's timer follows a newer reading. Detaching may only flush an actual press.
    private var pressedTarget: Double? = null

    fun valueToSend(detaching: Boolean) = target?.takeIf { !detaching || it == pressedTarget }

    /** Drop the whole pending change if either edited end would now be clamped. */
    fun discardOutside(min: Double, max: Double): Boolean {
        if (!waiting) return false
        fun outside(v: Double?) = v != null && v !in min..max
        if (!outside(target) && !outside(low) && !outside(high)) return false
        clear()
        return true
    }

    fun followReport(value: Double?) {
        if (target != null) target = value
    }

    fun restart() {
        hold()
        if (waiting) main.postDelayed(due, waitMs)
    }

    fun hold() = main.removeCallbacks(due)

    fun clear() {
        hold()
        target = null
        pressedTarget = null
        low = null
        high = null
    }

    companion object {
        const val WAIT_MS = 1000L
    }
}
