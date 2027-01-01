/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow

/**
 * HA's `formatDuration` (common/datetime/format_duration.ts, including the January 2027 split), which `computeStateDisplay` writes a
 * `duration` sensor's state with when its unit is one of [UNITS] ("1d 5h", "2h 30m", "45m"): two fields of the state,
 * as `Intl.DurationFormat` style "narrow" writes them, the larger always and the smaller when it isn't 0. That format
 * is each field's narrow unit amount joined by the language's narrow unit list ([HaIntl.Data.unitNarrow],
 * [HaIntl.Data.listUnitNarrow]).
 */
object HaDuration {
    /** `DURATION_UNITS`: the units HA writes as a duration; any other keeps the number and its unit. */
    val UNITS = setOf("min", "h", "d")

    /** `Math.round`: a half goes up. Adding 0.5 first would move a whole number too large for the sum. */
    private fun jsRound(v: Double): Double = floor(v).let { if (v - it >= 0.5) it + 1 else it }

    /**
     * `formatDurationLong` of whole [seconds] as `normalizeTimerDuration` splits them: "1 hour, 5 minutes, 30 seconds", without the
     * parts that are 0 (`Intl.DurationFormat`, style "long"). Nothing for 0.
     */
    fun long(seconds: Long, locale: FrontendLocale = HaLocale.current): String {
        val data = HaIntl.of(locale.language)
        val parts = listOf(seconds / 3600 to "hour", seconds % 3600 / 60 to "minute", seconds % 60 to "second")
        return data.listUnitLong(parts.filter { it.first > 0 }.map { (n, unit) -> data.unitAmount(n, unit) })
    }

    /** Null when HA falls back to the sensor's numeric value and unit. */
    fun format(state: String, unit: String, precision: Int?, locale: FrontendLocale = HaLocale.current): String? {
        if (unit !in UNITS) return null
        val split = HaLocale.splitDuration
        var v = HaFormat.jsParseFloat(state)
        if (precision != null && (!split || precision == 0)) {
            val scale = 10.0.pow(precision)
            v = jsRound(v * scale) / scale
        }
        if (!v.isFinite()) return null
        val radix = if (unit == "d") 24 else 60
        val whole: Double
        val rest: Double
        if (split) {
            // HA 2027.1 rounds to six decimal places before flooring the total, so 1.15 h has 69 minutes.
            val total = floor(jsRound(abs(v) * radix * 1e6) / 1e6)
            if (!total.isFinite()) return null
            val magnitude = floor(total / radix)
            whole = if (v < 0) -magnitude else magnitude
            rest = total - magnitude * radix
        } else {
            whole = floor(v)
            rest = floor(radix * (v - whole))
            // Intl.DurationFormat rejects mixed signs.
            if (whole < 0 && rest > 0) return null
        }
        val (big, small) = when (unit) {
            "d" -> "day" to "hour"
            "h" -> "hour" to "minute"
            else -> "minute" to "second"
        }
        val data = HaIntl.of(locale.language)
        // A negative sub-unit puts its sign on the leading zero. Two zero fields have no sign.
        val first = data.unitNarrow(whole.toLong(), big, negative = v < 0 && (whole != 0.0 || rest != 0.0))
        if (rest == 0.0) return first
        return data.listUnitNarrow(first, data.unitNarrow(rest.toLong(), small))
    }
}
