/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.jsDateMs
import java.util.Locale

/**
 * modern-circular-gauge 0.15.0's countdowns (files under its `src/`): the seconds until a timestamp sensor's time, a button's
 * or a scene's (their last press, so 0), or left on a timer. It redraws every second (`_startInterval`,
 * card/modern-circular-gauge.ts l. 131-137).
 */
internal object McgCountdown {
    /** `isTimerOrTimestampEntity` (utils/entity-state-processor.ts l. 77-87). */
    fun counts(s: EntityState): Boolean = s.attributes["device_class"] == "timestamp" || s.domain in STAMPED || s.domain == "timer"

    /** Whether the time shown changes by itself: not a timer's that's idle or paused. */
    fun ticks(s: EntityState): Boolean = counts(s) && (s.domain != "timer" || s.state == "active")

    /** `getTimerRemainingSeconds` or `getTimestampRemainingSeconds` (utils/timer_timestamp_utils.ts); NaN is its "NaN" warning. */
    fun remaining(s: EntityState, now: Long): Double {
        if (s.domain != "timer") return remainingSeconds(s.state, now)
        return when (s.state) {
            "active" -> jsDateMs(s.attributes["finishes_at"]?.toString().orEmpty())?.let { Math.round(Math.abs(it - now) / 1000.0).toDouble() } ?: Double.NaN
            "paused" -> durationToSeconds(s.attributes["remaining"]?.toString() ?: "00:00")
            else -> 0.0
        }
    }

    /** A timer's `duration`, its gauge's end without a `max` (`calculatedMax`, l. 309); null for anything else. */
    fun duration(s: EntityState): Double? =
        if (s.domain == "timer") durationToSeconds(s.attributes["duration"]?.toString() ?: "00:00") else null

    /** `durationToSeconds` (ha/common/datetime): NaN without all three of its parts, as JavaScript has it. */
    fun durationToSeconds(text: String): Double {
        val parts = text.split(":").map { it.trim().toDoubleOrNull() ?: Double.NaN }
        return if (parts.size < 3) Double.NaN else parts[0] * 3600 + parts[1] * 60 + parts[2]
    }

    /** `processEntityState` for a countdown (l. 197-216): HA's words for an idle timer, and behind a paused one's time. */
    fun text(s: EntityState, seconds: Double, showSeconds: Boolean, format: String): String {
        fun word(state: String) = HaDisplay.stateLabel(s.copy(state = state)) ?: state.replaceFirstChar { it.titlecase(Locale.ROOT) }
        if (s.domain == "timer" && s.state == "idle") return word("idle")
        val left = format(seconds, showSeconds, format)
        return if (s.state == "paused") "$left (${word("paused")})" else left
    }

    /**
     * `getTimestampRemainingSeconds` (utils/timer_timestamp_utils.ts l. 18-21): whole seconds until the state's time, 0
     * once it's past, NaN when the state isn't a date (`new Date(state)` is Invalid Date), which the card shows as its
     * "NaN" warning.
     */
    fun remainingSeconds(state: String, now: Long): Double {
        val at = jsDateMs(state) ?: return Double.NaN
        return Math.round(maxOf(0L, at - now) / 1000.0).toDouble()
    }

    /** `formatDuration` (utils/entity-state-processor.ts l. 111-142): `time_format`'s `compact`, `minutes`, or `digital`. */
    fun format(seconds: Double, showSeconds: Boolean, format: String): String {
        if (seconds <= 0) return if (format == "compact" || format == "minutes") "0s" else "00:00"
        val d = seconds.toLong()
        val h = d / 3600
        val m = d % 3600 / 60
        val sec = d % 60
        return when (format) {
            "compact" -> when {
                h > 0 -> "${h}h ${m}m" + if (showSeconds) " ${sec}s" else ""
                m > 0 -> "${m}m" + if (showSeconds) " ${sec}s" else ""
                else -> if (showSeconds) "${sec}s" else "0m"
            }
            "minutes" -> "${d / 60}m"
            else -> digital(d, showSeconds)
        }
    }

    /**
     * `secondsToDuration(d, showSeconds)` (utils/seconds_to_duration.ts): `h:mm:ss`, `m:ss` or `s`; without the seconds `h:mm`
     * or `00:mm`; and `00:00` for what it leaves empty.
     */
    private fun digital(d: Long, showSeconds: Boolean): String {
        val h = d / 3600
        val m = d % 3600 / 60
        val sec = d % 60
        fun pad(n: Long) = if (n < 10) "0$n" else "$n"
        return when {
            showSeconds && h > 0 -> "$h:${pad(m)}:${pad(sec)}"
            showSeconds && m > 0 -> "$m:${pad(sec)}"
            showSeconds && sec > 0 -> "$sec"
            h > 0 -> "$h:${pad(m)}"
            m > 0 -> "00:${pad(m)}"
            else -> "00:00"
        }
    }

    /** `TIMESTAMP_STATE_DOMAINS` (const.ts). */
    private val STAMPED = setOf("button", "input_button", "scene")
}
