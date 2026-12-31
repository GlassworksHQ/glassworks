/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.model.text

/**
 * mini-graph-card 0.13.0's config as `buildConfig` (`src/buildConfig.js:104-183`) fills it in, for the options Vitro
 * draws natively (`native-options.json` lists them; any other falls back to the card's island). Colors stay CSS
 * strings until [MiniGraphColors] resolves them against the theme, as the card's SVG and styles leave them to the page.
 */
internal class MiniGraphConfig(raw: JSONObject) {
    /** One `entities` entry, a string made `{entity}` (`buildConfig.js:139-141`). */
    class Entity(val raw: JSONObject) {
        val entity: String = raw.optString("entity")
        val attribute = (raw.opt("attribute") as? String)?.takeIf { it.isNotEmpty() }?.let(::MiniGraphAttribute)
        val name: String? = raw.optString("name").takeIf { raw.has("name") && !raw.isNull("name") && it.isNotEmpty() }
        val color: String? = raw.optString("color").takeIf { raw.has("color") && it.isNotEmpty() }
        val unit: String? = if (raw.has("unit") && !raw.isNull("unit")) raw.optString("unit") else null
        val showState: Boolean = raw.optBoolean("show_state", false)
        val showIndicator: Boolean = raw.optBoolean("show_indicator", false)
        val stateAdaptiveColor: Boolean = raw.optBoolean("state_adaptive_color", false)
        val secondary: Boolean = raw.optString("y_axis") == "secondary"

        // `!== false` checks (main.js:646, 659, 807-810): any other value, or none, shows it.
        val showGraph: Boolean = raw.opt("show_graph") != false
        val showLine: Boolean = raw.opt("show_line") != false
        val showFill: Boolean = raw.opt("show_fill") != false
        val showPoints: Boolean = raw.opt("show_points") != false
        val showLegend: Boolean = raw.opt("show_legend") != false
        val showLegendState: Boolean = raw.optBoolean("show_legend_state", false)
        val fixedValue: Boolean = raw.opt("fixed_value") == true
        val aggregate: String? = raw.optString("aggregate_func").takeIf { it.isNotEmpty() }
        val smoothing: Boolean? = (raw.opt("smoothing") as? Boolean)
    }

    /** `color_thresholds` after `computeThresholds` (`buildConfig.js:89-102`): valued, highest first. */
    class Stop(val value: Double, val color: String)

    val entities: List<Entity> = raw.optJSONArray("entities")?.let { arr ->
        (0 until arr.length()).mapNotNull { i ->
            when (val e = arr.opt(i)) {
                is String -> Entity(JSONObject().put("entity", e))
                is JSONObject -> Entity(e)
                else -> null
            }
        }
    }.orEmpty()

    /** One `state_map` entry: a state and the text it shows as, a state given alone being both (`buildConfig.js:143-148`). */
    class Mapped(val value: String, val label: String)

    /** `state_map`: a state's place in it is its number on the graph. */
    val stateMap: List<Mapped> = raw.optJSONArray("state_map")?.let { arr ->
        (0 until arr.length()).mapNotNull { i ->
            when (val m = arr.opt(i)) {
                is String -> Mapped(m, m)
                is JSONObject -> {
                    val value = m.nullishText("value").orEmpty()
                    val label = m.opt("label")
                    // buildConfig.js:147 uses || before Lit prints the label. The string "0" is truthy, the number 0 isn't.
                    Mapped(value, when {
                        !truthy(label, false) -> value
                        label is Number -> VisibilityCondition.jsNumber(label.toDouble())
                        else -> label.toString()
                    })
                }
                else -> null
            }
        }
    }.orEmpty()

    val cache = truthy(raw.opt("cache"), true)
    val group = raw.opt("group") == true
    val name: String? = raw.text("name")
    val icon: String? = raw.text("icon")
    val unit: String? = if (raw.has("unit") && !raw.isNull("unit")) raw.optString("unit") else null
    val decimals: Int? = raw.opt("decimals")?.let { num(it) }?.toInt()

    /** `(config.font_size / 100) * FONT_SIZE || FONT_SIZE` (`buildConfig.js:153`). */
    val fontSize: Double = (num(raw.opt("font_size"))?.let { it / 100 * FONT_SIZE })?.takeIf { it != 0.0 && !it.isNaN() } ?: FONT_SIZE
    val fontSizeHeader: Double = num(raw.opt("font_size_header")) ?: FONT_SIZE_HEADER
    val height: Double = num(raw.opt("height")) ?: 100.0
    val hours: Double = num(raw.opt("hours_to_show")) ?: 24.0

    /** `group_by`: "date" and "hour" end the window at the next midnight or hour ([MiniGraphData.windowEnd]). */
    val groupBy: String = raw.text("group_by").orEmpty()
    val aggregate: String = raw.optString("aggregate_func").ifEmpty { "avg" }
    val lineWidth: Double = num(raw.opt("line_width")) ?: 5.0
    val smoothing: Boolean? = raw.opt("smoothing") as? Boolean
    val hour24: Boolean = raw.optBoolean("hour24", false)

    /** `line_color`: a string goes first, before the default list (`buildConfig.js:150-151`). */
    val lineColors: List<String> = when (val lc = raw.opt("line_color")) {
        is String -> listOf(lc) + DEFAULT_COLORS
        is JSONArray -> (0 until lc.length()).map { if (lc.isNull(it)) "" else lc.optString(it) }
        else -> DEFAULT_COLORS
    }

    val lowerBound: Any? = raw.opt("lower_bound")
    val upperBound: Any? = raw.opt("upper_bound")
    val lowerBoundSecondary: Any? = raw.opt("lower_bound_secondary")
    val upperBoundSecondary: Any? = raw.opt("upper_bound_secondary")
    val minBoundRange: Any? = raw.opt("min_bound_range")
    val minBoundRangeSecondary: Any? = raw.opt("min_bound_range_secondary")

    val thresholds: List<Stop> = computeThresholds(raw.optJSONArray("color_thresholds"), raw.optString("color_thresholds_transition", "smooth"))

    // `show: { ...DEFAULT_SHOW, ...config.show }` (const.js:35-46).
    private val show: JSONObject = raw.optJSONObject("show") ?: JSONObject()

    /** `show.graph: bar`: a bar an interval, `bar_spacing` apart, instead of the line. */
    val bars: Boolean = show.text("graph") == "bar"
    val barSpacing: Double = num(raw.opt("bar_spacing")) ?: 4.0

    /** One interval a day or an hour with a [groupBy], and no more than [MAX_BARS] bars (`buildConfig.js:162-179`). */
    val pointsPerHour: Double = run {
        val points = when (groupBy) { "date" -> 1.0 / 24; "hour" -> 1.0; else -> num(raw.opt("points_per_hour")) ?: 0.5 }
        if (bars && hours * points * entities.size > MAX_BARS) MAX_BARS / (hours * entities.size) else points
    }
    val showName: Boolean = truthy(show.opt("name"), true)
    val showIcon: Boolean = truthy(show.opt("icon"), true)
    val showState: Boolean = truthy(show.opt("state"), true)
    val showLegend: Boolean = truthy(show.opt("legend"), true)
    val showExtrema: Boolean = truthy(show.opt("extrema"), false)
    val showAverage: Boolean = truthy(show.opt("average"), false)
    val nameAdaptiveColor: Boolean = truthy(show.opt("name_adaptive_color"), false)
    val iconAdaptiveColor: Boolean = truthy(show.opt("icon_adaptive_color"), false)

    /** `fill`: true, false or "fade" (`main.js:403`). */
    val fill: Any = show.opt("fill") ?: true
    val showFill: Boolean = truthy(fill, true)
    val fade: Boolean = fill == "fade"

    /** `points` and `labels` are true, false or "hover": those show while the card is touched (`style.js:25-40`). */
    val pointsDrawn: Boolean = truthy(show.opt("points") ?: "hover", true)
    val pointsVisible: Boolean = pointsDrawn && show.opt("points") != "hover" && show.has("points")
    val labelsVisible: Boolean = truthy(show.opt("labels") ?: "hover", true) && show.opt("labels") != "hover" && show.has("labels")
    val labelsSecondaryVisible: Boolean =
        truthy(show.opt("labels_secondary") ?: "hover", true) && show.opt("labels_secondary") != "hover" && show.has("labels_secondary")

    val labelsDrawn: Boolean = truthy(show.opt("labels") ?: "hover", true)
    val labelsSecondaryDrawn: Boolean = truthy(show.opt("labels_secondary") ?: "hover", true)

    /** `tap_action` (default `more-info`, `buildConfig.js:132-134`), which handleClick.js runs. */
    val tapAction: JSONObject = raw.optJSONObject("tap_action") ?: JSONObject().put("action", "more-info")

    /**
     * The entry whose history the extrema are of, -1 for none: the first graphed one of the first entity's id, as `updateEntity`
     * reads no other (`main.js:908`, `996-998`).
     */
    val extremaEntity: Int = if (showExtrema || showAverage) entities.indexOfFirst { it.showGraph && it.entity == entities[0].entity } else -1

    val visibleEntities: List<Int> get() = entities.indices.filter { entities[it].showGraph }

    companion object {
        const val FONT_SIZE = 14.0
        const val FONT_SIZE_HEADER = 14.0
        const val MAX_BARS = 96.0

        /** `DEFAULT_COLORS` (`const.js:19-33`). */
        val DEFAULT_COLORS = listOf(
            "var(--accent-color)", "#3498db", "#e74c3c", "#9b59b6", "#f1c40f", "#2ecc71", "#1abc9c", "#34495e",
            "#e67e22", "#7f8c8d", "#27ae60", "#2980b9", "#8e44ad",
        )

        /** A JS truthiness test of a `show` flag, [absent] when it isn't set. */
        private fun truthy(v: Any?, absent: Boolean): Boolean = when (v) {
            null, JSONObject.NULL -> absent
            is Boolean -> v
            is Number -> v.toDouble() != 0.0 && !v.toDouble().isNaN()
            is String -> v.isNotEmpty()
            else -> true
        }

        /** A number or a numeric string, as JS's arithmetic coerces it; null for anything else. */
        fun num(v: Any?): Double? = when (v) {
            is Number -> v.toDouble()
            is String -> v.trim().toDoubleOrNull()
            else -> null
        }

        /** `interpolateStops` then `computeThresholds` (`buildConfig.js:50-102`). Invalid thresholds give none. */
        fun computeThresholds(arr: JSONArray?, type: String): List<Stop> {
            if (arr == null || arr.length() == 0) return emptyList()
            val colors = ArrayList<String>()
            val values = ArrayList<Double?>()
            for (i in 0 until arr.length()) {
                when (val s = arr.opt(i)) {
                    is String -> { colors += s; values += null }
                    is JSONObject -> { colors += s.optString("color"); values += num(s.opt("value")) }
                    else -> return emptyList()
                }
            }
            if (values.first() == null || values.last() == null) return emptyList()
            var left = 0
            var right = -1
            val valued = ArrayList<Stop>()
            for (i in values.indices) {
                val v = values[i]
                if (v != null) {
                    left = i
                    valued += Stop(v, colors[i])
                    continue
                }
                if (right < 0 || i > right) {
                    if (right >= 0) left = right
                    right = (i until values.size).first { values[it] != null }
                }
                val lv = values[left]!!
                val rv = values[right]!!
                val m = (rv - lv) / (right - left)
                valued += Stop(m * i + lv, colors[i])
            }
            // Array.prototype.sort is stable: equal values keep their order.
            val sorted = valued.sortedByDescending { it.value }
            if (type == "smooth") return sorted
            return sorted.flatMapIndexed { i, s ->
                listOf(s, Stop(s.value - 0.0001, sorted.getOrNull(i + 1)?.color ?: s.color))
            }
        }

        /**
         * `getBoundary` (`main.js:825-840`): the series' own min or max (or [fallback] when that's 0 or NaN), a fixed
         * value, or a soft one (`~N`) that the series may pass.
         */
        fun boundary(isMin: Boolean, series: List<Double>, configVal: Any?, fallback: Double): Double {
            fun extreme(vals: List<Double>): Double {
                if (vals.isEmpty()) return if (isMin) Double.POSITIVE_INFINITY else Double.NEGATIVE_INFINITY
                if (vals.any { it.isNaN() }) return Double.NaN
                return if (isMin) vals.min() else vals.max()
            }
            if (configVal == null || configVal == JSONObject.NULL) {
                val v = extreme(series)
                return if (v == 0.0 || v.isNaN()) fallback else v
            }
            if (configVal is String && configVal.startsWith("~")) {
                return extreme(listOf(num(configVal.substring(1)) ?: Double.NaN) + series)
            }
            return num(configVal) ?: Double.NaN
        }

        /** `getBoundaries` (`main.js:842-874`), with `min_bound_range` widening the bounds around the free ends. */
        fun boundaries(series: List<Double>, seriesMax: List<Double>, min: Any?, max: Any?, fallback: DoubleArray, minRange: Any?): DoubleArray {
            var lo = boundary(true, series, min, fallback[0])
            var hi = boundary(false, seriesMax, max, fallback[1])
            val range = num(minRange)
            if (range != null && minRange != JSONObject.NULL) {
                val diff = range - kotlin.math.abs(lo - hi)
                if (diff > 0) {
                    fun fixed(b: Any?) = b != null && b != JSONObject.NULL && !(b is String && b.startsWith("~"))
                    fun absent(b: Any?) = b == null || b == JSONObject.NULL
                    val w0 = if (fixed(min) || absent(max)) 0 else 1
                    val w1 = if (fixed(max) || absent(min)) 0 else 1
                    val sum = w0 + w1
                    if (sum > 0) {
                        lo -= diff * w0 / sum
                        hi += diff * w1 / sum
                    } else {
                        lo -= diff / 2
                        hi += diff / 2
                    }
                }
            }
            return doubleArrayOf(lo, hi)
        }

        /** JS's `Math.round`: half up, toward +∞. */
        fun jsRound(v: Double): Double = floor(v + 0.5)

        /** `Math.max`/`Math.min` as JS's, NaN when either is. */
        fun jsMax(a: Double, b: Double) = if (a.isNaN() || b.isNaN()) Double.NaN else max(a, b)
        fun jsMin(a: Double, b: Double) = if (a.isNaN() || b.isNaN()) Double.NaN else min(a, b)
    }
}
