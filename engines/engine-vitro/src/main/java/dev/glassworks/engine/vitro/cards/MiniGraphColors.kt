/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaIntl
import java.math.BigDecimal
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * mini-graph-card 0.13.0's colors and numbers: `computeColor` (`src/main.js:670-693`), `computeGradient`
 * (`src/graph.js:156-185`), d3's `interpolateRgb` that both use, and `computeState` (`src/main.js:726-763`).
 * [resolve] turns a CSS color the card leaves to the page (`var(--accent-color)`, `blue`, `#3498db`) into a color.
 */
internal class MiniGraphColors(
    private val config: MiniGraphConfig,
    /** A CSS color as the page resolves it: theme variables, CSS's named colors, `#hex`, `rgb()`. */
    private val resolve: (String) -> Int?,
) {
    /**
     * `computeColor(state, i)` (`main.js:670-693`): the entity's own `color`, else its threshold color for [state] (the
     * threshold below it, blended toward the one above), else its `line_color`.
     * One the page can't make out, a variable no theme sets say, fills black there, as an SVG does without a `fill`.
     */
    fun of(state: Any?, i: Int): Int = of(when (state) {
        is Number -> state.toDouble()
        true -> 1.0
        else -> jsNumber(state as? String ?: miniGraphArrayText(state))
    }, i)

    /** [of] for a value on the graph. */
    fun of(value: Double, i: Int): Int = (if (byThresholds(i)) thresholdColor(value) else fixed.getOrNull(i)) ?: BLACK

    /** Whether the page can make out entity [i]'s color: a text of one it can't keeps its own, and a point has no outline. */
    fun known(i: Int): Boolean = byThresholds(i) || fixed.getOrNull(i) != null

    private fun byThresholds(i: Int) = config.thresholds.isNotEmpty() && config.entities.getOrNull(i)?.color == null

    /** `entities[i].color || line_color[i] || line_color[0]`, resolved once, on whichever thread asks first: a graph asks for one a point. */
    private val fixed: List<Int?> by lazy {
        config.entities.indices.map { paint(it)?.let(resolve) }
    }

    private fun paint(i: Int) = config.entities.getOrNull(i)?.color ?: config.lineColors.getOrNull(i)?.ifEmpty { null } ?: config.lineColors.firstOrNull()

    fun invalidPaint(i: Int) = paint(i)?.let { !MiniGraphCompat.drawableColor(it) } ?: true
    private val stops: List<Int?> by lazy { config.thresholds.map { resolve(it.color) } }
    private val stopRgba: List<DoubleArray> by lazy { stops.map(::rgba) }

    /** The threshold part of `computeColor` for a numeric state (`Number(inState) || 0`). */
    fun thresholdColor(value: Double): Int? {
        val th = config.thresholds
        if (th.isEmpty()) return null
        val state = if (value.isNaN()) 0.0 else value
        val index = th.indexOfFirst { it.value < state }
        val c1 = th.getOrNull(index)
        val c2 = if (index >= 1) th[index - 1] else null
        return if (c1 != null && c2 != null) {
            val factor = (c2.value - state) / (c2.value - c1.value)
            interpolateRgb(stopRgba[index - 1], stopRgba[index], factor)
        } else {
            // `index ? last : first`: -1 (no threshold below the state) is truthy too.
            if (index != 0) stops.last() else stops[0]
        }
    }

    /** One `computeGradient` stop: its color and its offset in the SVG's height, 0 at the top. */
    class GradientStop(val color: Int, val offset: Double)

    /**
     * `computeGradient(thresholds)` (`graph.js:156-185`) for an axis from [min] to [max]: each threshold's offset from
     * the top, and a threshold past either end takes the color the line has at that end.
     */
    fun gradient(min: Double, max: Double): List<GradientStop> {
        val th = config.thresholds
        val scale = max - min
        return th.mapIndexed { index, stop ->
            var color: Int? = null
            val next = th.getOrNull(index + 1)
            val prev = th.getOrNull(index - 1)
            if (stop.value > max && next != null) {
                val factor = (max - next.value) / (stop.value - next.value)
                color = interpolateRgb(stopRgba[index + 1], stopRgba[index], factor)
            } else if (stop.value < min && prev != null) {
                val factor = (prev.value - min) / (prev.value - stop.value)
                color = interpolateRgb(stopRgba[index - 1], stopRgba[index], factor)
            }
            val offset = if (scale <= 0) 0.0 else (max - stop.value) * (100 / scale)
            GradientStop(color ?: stops[index] ?: BLACK, offset)
        }
    }

    /** d3-color's parse of a threshold color as its four channels (0–255, opacity 0–1); NaN where d3 has none. */
    private fun rgba(color: Int?): DoubleArray {
        val c = color ?: return doubleArrayOf(Double.NaN, Double.NaN, Double.NaN, Double.NaN)
        return doubleArrayOf(((c shr 16) and 0xFF).toDouble(), ((c shr 8) and 0xFF).toDouble(), (c and 0xFF).toDouble(), ((c ushr 24) and 0xFF) / 255.0)
    }

    companion object {
        private const val BLACK = 0xFF000000.toInt()

        /**
         * d3-interpolate's `interpolateRgb(a, b)(t)` (gamma 1), formatted as d3-color's `rgb()` formats it: each
         * channel rounded and clamped, the opacity clamped (NaN is 1).
         */
        fun interpolateRgb(a: DoubleArray, b: DoubleArray, t: Double): Int {
            fun lerp(x: Double, y: Double): Double {
                val d = y - x
                // d3's nogamma: a constant when the difference is 0 or NaN.
                return if (d == 0.0 || d.isNaN()) (if (x.isNaN()) y else x) else x + t * d
            }
            fun ch(v: Double): Int = if (v.isNaN()) 0 else max(0.0, min(255.0, floor(v + 0.5))).toInt()
            val op = lerp(a[3], b[3]).let { if (it.isNaN()) 1.0 else max(0.0, min(1.0, it)) }
            return (floor(op * 255 + 0.5).toInt() shl 24) or (ch(lerp(a[0], b[0])) shl 16) or (ch(lerp(a[1], b[1])) shl 8) or ch(lerp(a[2], b[2]))
        }

        /** `Number(x)` of a state string (an empty or non-numeric one is NaN; `Number("")` is 0). */
        fun jsNumber(s: String?): Double {
            if (s == null) return Double.NaN
            val t = s.trim()
            if (t.isEmpty()) return 0.0
            return t.toDoubleOrNull()?.takeIf { !t.endsWith("d") && !t.endsWith("f") && !t.endsWith("D") && !t.endsWith("F") } ?: Double.NaN
        }

        /** `parseFloat(s.replace(/,/g, '.'))`: the longest numeric prefix (`computeState`'s parse, `main.js:740-744`). */
        fun parseFloatJs(s: String): Double {
            return parsePrefix(s.replace(',', '.'))
        }

        /** History uses parseFloat directly, without the live label's comma substitution. */
        fun parsePrefix(s: String): Double {
            val m = PREFIX.find(s.trimStart()) ?: return Double.NaN
            return when (m.value) {
                "Infinity", "+Infinity" -> Double.POSITIVE_INFINITY
                "-Infinity" -> Double.NEGATIVE_INFINITY
                else -> m.value.toDoubleOrNull() ?: Double.NaN
            }
        }

        private val PREFIX = Regex("""^[+-]?(Infinity|(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?)""")

        /**
         * `computeState(inState)` (`main.js:726-763`) of a number no `state_map` names, without a `value_factor`: the value rounded to
         * [decimals] (or to 2 places, shown with up to 3), as `Intl.NumberFormat(language)` writes it. A state that
         * isn't a number comes out as "NaN", as the card shows it.
         */
        fun formatState(value: Double, decimals: Int?, language: String): String {
            if (value.isNaN()) return "NaN"
            val data = HaIntl.of(language)
            if (decimals == null || decimals < 0) {
                val r = floor(value * 100 + 0.5) / 100
                if (!r.isFinite()) return if (r > 0) "∞" else "-∞"
                return data.formatNumber(BigDecimal(r.toString()), 0, 3)
            }
            val x = 10.0.pow(decimals)
            val r = floor(value * x + 0.5) / x
            if (!r.isFinite()) return if (r > 0) "∞" else "-∞"
            // `(…).toFixed(dec)` then Number() again: the string's own digits, at least [decimals] of them.
            val fixed = BigDecimal(r.toString()).setScale(decimals, java.math.RoundingMode.HALF_UP)
            return data.formatNumber(fixed, decimals, max(decimals, 3))
        }
    }
}
