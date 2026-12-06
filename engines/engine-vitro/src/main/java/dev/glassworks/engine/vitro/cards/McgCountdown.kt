/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.jsDateMs

/**
 * modern-circular-gauge 0.15.0's countdown for a timestamp sensor (files under its `src/`): the gauge shows the seconds
 * until the sensor's time, and redraws every second (`_startInterval`, card/modern-circular-gauge.ts l. 131-137).
 * Timers, buttons and scenes count down too, but native-options.json sends those to the island.
 */
internal object McgCountdown {
    /** `device_class === "timestamp"` (card/modern-circular-gauge.ts l. 297-301). */
    fun isTimestamp(s: EntityState): Boolean = s.attributes["device_class"] == "timestamp"

    /**
     * `getTimestampRemainingSeconds` (utils/timer_timestamp_utils.ts l. 18-21): whole seconds until the state's time, 0
     * once it's past, NaN when the state isn't a date (`new Date(state)` is Invalid Date), which the card shows as its
     * "NaN" warning.
     */
    fun remainingSeconds(state: String, now: Long): Double {
        val at = jsDateMs(state) ?: return Double.NaN
        return Math.round(maxOf(0L, at - now) / 1000.0).toDouble()
    }

    /**
     * `formatDuration(seconds, true, "digital")` (utils/entity-state-processor.ts l. 111-142) through
     * `secondsToDuration(d, true)` (utils/seconds_to_duration.ts): `h:mm:ss`, `m:ss` or `s`, and `00:00` at 0.
     */
    fun digital(seconds: Double): String {
        if (seconds <= 0) return "00:00"
        val d = seconds.toLong()
        val h = d / 3600
        val m = (d % 3600) / 60
        val sec = d % 3600 % 60
        fun pad(n: Long) = if (n < 10) "0$n" else "$n"
        return when {
            h > 0 -> "$h:${pad(m)}:${pad(sec)}"
            m > 0 -> "$m:${pad(sec)}"
            sec > 0 -> "$sec"
            else -> "00:00"
        }
    }
}
