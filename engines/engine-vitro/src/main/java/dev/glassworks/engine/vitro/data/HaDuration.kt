/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import kotlin.math.floor
import kotlin.math.pow

/**
 * HA's `formatDuration` (common/datetime/format_duration.ts, frontend 20261125.1), which `computeStateDisplay` writes a
 * `duration` sensor's state with when its unit is one of [UNITS] ("1d 5h", "2h 30m", "45m"): two fields of the state,
 * as `Intl.DurationFormat` style "narrow" writes them, the larger always and the smaller when it isn't 0. That format
 * is each field's narrow unit amount joined by the language's narrow unit list ([HaIntl.Data.unitNarrow],
 * [HaIntl.Data.listUnitNarrow]).
 */
object HaDuration {
    /** `DURATION_UNITS`: the units HA writes as a duration; any other keeps the number and its unit. */
    val UNITS = setOf("min", "h", "d")

    /**
     * [state] in [unit] as HA writes it, rounded to [precision] digits first when the registry sets one, or null where
     * HA's throws and it shows the number instead: an unknown unit, no number, or fields of both signs ("-1.5 h").
     */
    fun format(state: String, unit: String, precision: Int?, locale: FrontendLocale = HaLocale.current): String? {
        if (unit !in UNITS) return null
        var v = jsParseFloat(state) ?: return null
        // round(parseFloat(state), precision): Math.round(v * 10^p) / 10^p.
        if (precision != null) {
            val scale = 10.0.pow(precision)
            v = floor(v * scale + 0.5) / scale
        }
        if (!v.isFinite()) return null
        val whole = floor(v)
        val (big, small, rest) = when (unit) {
            "d" -> Triple("day", "hour", floor(24 * (v - whole)))
            "h" -> Triple("hour", "minute", floor(60 * (v - whole)))
            else -> Triple("minute", "second", floor(60 * (v - whole)))
        }
        // DurationFormat's RangeError: a duration's fields share one sign.
        if ((whole < 0 && rest > 0) || (whole > 0 && rest < 0)) return null
        val data = HaIntl.of(locale.language)
        val first = data.unitNarrow(whole.toLong(), big)
        if (rest == 0.0) return first
        // The sign is the first field's: the others are written without it.
        return data.listUnitNarrow(first, data.unitNarrow(kotlin.math.abs(rest.toLong()), small))
    }

    /**
     * JavaScript's `parseFloat`: the longest number at the start of [s] after JS's whitespace (`StrWhiteSpaceChar`: tab,
     * VT, FF, the BOM, every space separator, and LF, CR, U+2028 and U+2029), else null (NaN). Not Kotlin's
     * `trimStart`, which keeps the BOM and drops U+001C..U+001F, which JS reads as junk (#1761).
     */
    private fun jsParseFloat(s: String): Double? {
        val m = NUMBER.find(s.trimStart { it in JS_SPACES || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }) ?: return null
        return when (val t = m.value) {
            "Infinity", "+Infinity" -> Double.POSITIVE_INFINITY
            "-Infinity" -> Double.NEGATIVE_INFINITY
            else -> t.toDoubleOrNull()
        }
    }

    private const val JS_SPACES = "\t\n\u000b\u000c\r\ufeff\u2028\u2029"

    private val NUMBER = Regex("""^[+-]?(Infinity|(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?)""")
}
