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

    /** The end that a press on the other one only pushed along, and what Home Assistant had there; null for none. */
    private var pushed: ClimateHandle? = null
    private var pushedFrom: Double? = null

    val waiting: Boolean get() = target != null || low != null || high != null

    private val due = Runnable { send() }

    /** A press moved [end] of the range (null: the single target) to [value], and the other end, reported at [pushes], along with it. */
    fun press(end: ClimateHandle?, value: Double, pushes: Double? = null) {
        if (end == null) target = value else set(end, value)
        // Pressed for itself, it's the user's.
        if (pushed == end) pushed = null
        if (end != null && pushes != null) {
            val other = if (end == ClimateHandle.LOW) ClimateHandle.HIGH else ClimateHandle.LOW
            if ((if (other == ClimateHandle.LOW) low else high) == null) {
                pushed = other
                pushedFrom = pushes
            }
            set(other, value)
        }
        restart()
    }

    private fun set(end: ClimateHandle, value: Double?) = if (end == ClimateHandle.LOW) low = value else high = value

    /**
     * The ends to show and send while Home Assistant reports [nowLow] and [nowHigh]; null for one that stays as reported.
     * Another panel's newer value wins over a push, and with [push] (2027.1) an end pressed for pushes one that was moved
     * past it, as a drag does.
     */
    fun ends(nowLow: Double?, nowHigh: Double?, push: Boolean): Pair<Double?, Double?> {
        pushed?.let {
            if ((if (it == ClimateHandle.LOW) nowLow else nowHigh) != pushedFrom) {
                set(it, null)
                pushed = null
            }
        }
        val lo = low
        val hi = high
        return when {
            push && lo != null && hi == null && nowHigh != null && ClimateHandle.LOW.crosses(lo, nowHigh) -> lo to lo
            push && hi != null && lo == null && nowLow != null && ClimateHandle.HIGH.crosses(hi, nowLow) -> hi to hi
            else -> lo to hi
        }
    }

    /** Drop the whole pending change if either edited end would now be clamped. */
    fun discardOutside(min: Double, max: Double): Boolean {
        if (!waiting) return false
        fun outside(v: Double?) = v != null && v !in min..max
        if (!outside(target) && !outside(low) && !outside(high)) return false
        clear()
        return true
    }

    fun restart() {
        hold()
        if (waiting) main.postDelayed(due, waitMs)
    }

    fun hold() = main.removeCallbacks(due)

    fun clear() {
        hold()
        target = null
        low = null
        high = null
        pushed = null
    }

    companion object {
        const val WAIT_MS = 1000L
    }
}
