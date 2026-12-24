/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.VisibilityCondition
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * bar-card 3.2.0's config and its per-bar values, ported from its source (`src/bar-card.ts`, `src/helpers.ts` at the
 * 3.2.0 tag) with JavaScript's own semantics, since bar-card computes on the raw state string: a value keeps the state's
 * own digits ("21.37", never "21.4") unless `decimal` asks for `toFixed`, the unit follows after a space ("30 %"), the
 * last matching `severity` range wins (each `forEach` overwrites), and a state that isn't a number fills the whole bar
 * (`_computePercent` returns 100) unless it is exactly `unavailable` (0).
 */
internal class BarCardModel(raw: JSONObject) {
    /** `setConfig`: the defaults deep-merged under the config, and `stack: horizontal` as one row of every entity. */
    val card: JSONObject = ButtonCardTemplates.mergeDeep(ButtonCardTemplates.mergeDeep(JSONObject(), defaults()), raw).also { c ->
        if (c.opt("stack") == "horizontal") c.put("columns", (c.opt("entities") as? JSONArray)?.length() ?: 0)
    }

    /** `createConfigArray`: one merged config per bar (the card's keys under each entity's, `severity` lists joined). */
    val bars: List<JSONObject> = run {
        val entities = card.opt("entities")
        if (entities !is JSONArray) return@run listOf(card)
        val base = JSONObject(card, card.keys().asSequence().filter { it != "entities" }.toList().toTypedArray())
        (0 until entities.length()).mapNotNull { i ->
            when (val e = entities.opt(i)) {
                is String -> ButtonCardTemplates.mergeDeep(ButtonCardTemplates.mergeDeep(JSONObject(), base), JSONObject().put("entity", e))
                is JSONObject -> ButtonCardTemplates.mergeDeep(ButtonCardTemplates.mergeDeep(JSONObject(), base), e)
                else -> null
            }
        }
    }

    /** `columns` as bar-card reads it: bars per row. The compat rule only lets whole numbers of 1 or more through. */
    val columns: Int = (Js.num(card.opt("columns")).takeIf { it.isFinite() && it >= 1 } ?: 1.0).toInt()

    /** `_rowAmount`: bars over columns, a fraction when the last row is short. */
    val rowAmount: Double get() = bars.size.toDouble() / columns

    /** `_createBarArray`'s `columnsArray`: the bars in rows of [columns], the last row holding what's left. */
    val rows: List<List<Int>> get() = bars.indices.chunked(columns)

    /** `getCardSize` (`bar-card.ts` l. 559-567). */
    fun cardSize(): Double {
        val h = card.opt("height")
        if (Js.truthy(h)) return kotlin.math.truncate(Js.num(Js.lit(h).replace("px", "")) / 50 * rowAmount) + 1
        return rowAmount + 1
    }

    /** What one bar draws for its entity's [state], [previous] being the value it drew last (`_stateArray`). */
    class Render(
        /** `section.hide` of the last matching severity range: the bar isn't drawn. */
        val hidden: Boolean,
        /** The value as bar-card keeps it: the state (or attribute) after `limit_value` and `decimal`. */
        val value: Any?,
        val name: String,
        /** `${value} ${unit}`, whitespace collapsed as the browser shows it. */
        val valueText: String,
        val icon: String,
        /** `--bar-color`, as CSS (a `var()` the page resolves). */
        val color: String,
        /** `--bar-percent`: not clamped, so past 100 fills the bar and under 0 leaves it empty. */
        val percent: Double,
        /** `▲`, `▼` or nothing: the value against the one drawn before. */
        val indicator: String,
        /** `${config.min}${unit}` for `positions.minmax` (no space before unit, as bar-card 3.2.0 formats it). */
        val minText: String,
        /** `${config.max}${unit}` for `positions.minmax` (no space before unit, as bar-card 3.2.0 formats it). */
        val maxText: String,
        /** +1 when the value rose over [previous], -1 when it fell, 0 when unchanged or on the first render. */
        val changeDirection: Int,
    )

    companion object {
        const val DEFAULT_COLOR = "var(--bar-card-color, var(--primary-color))"

        private fun defaults() = JSONObject()
            .put("animation", JSONObject().put("state", "off").put("speed", 5))
            .put("color", DEFAULT_COLOR)
            .put("columns", 1)
            .put("direction", "right")
            .put("max", 100)
            .put("min", 0)
            .put("positions", JSONObject().put("icon", "outside").put("indicator", "outside").put("name", "inside").put("minmax", "off").put("value", "inside"))

        /** One bar, for [state] (an entity that exists: a missing one draws bar-card's warning instead). */
        fun render(bar: JSONObject, state: EntityState, previous: Any?): Render {
            // `entityState`: the attribute's value when `attribute` names one, else the state string.
            val attribute = bar.opt("attribute")
            var value: Any? = if (Js.truthy(attribute)) state.attributes[Js.lit(attribute)].let { if (state.attributes.containsKey(Js.lit(attribute))) it else Js.Undefined } else state.state
            val hidden = Js.truthy(bar.opt("severity")) && Js.truthy(severityField(bar, value, "hide"))
            if (Js.truthy(bar.opt("limit_value"))) {
                // Math.min then Math.max: a NaN on either side makes NaN.
                value = maxOf(minOf(Js.num(value), Js.num(bar.opt("max"))), Js.num(bar.opt("min")))
            }
            if (!Js.num(value).isNaN()) {
                val decimal = bar.opt("decimal")
                if (Js.looseEqualsZero(decimal)) value = Js.toFixed(Js.num(value), 0)
                else if (Js.truthy(decimal)) value = Js.toFixed(Js.num(value), Js.num(decimal).toInt())
            }
            val icon = Js.truthyOr(if (Js.truthy(bar.opt("severity"))) severityField(bar, value, "icon") else null)
                ?: Js.truthyOr(bar.opt("icon"))
                ?: Js.truthyOr(state.attributes["icon"])
                ?: domainIcon(state.domain, value)
            val name = Js.truthyOr(bar.opt("name")) ?: state.attributes["friendly_name"]
            val unit: Any? = if (Js.num(value).isNaN()) "" else Js.truthyOr(bar.opt("unit_of_measurement")) ?: state.attributes["unit_of_measurement"]
            val shown: Any? = if (Js.truthy(bar.opt("complementary"))) Js.num(bar.opt("max")) - Js.num(value) else value
            val changeDirection = when {
                Js.greater(value, previous) -> 1
                Js.greater(previous, value) -> -1
                else -> 0
            }
            val indicator = when {
                Js.num(value).isNaN() -> ""
                changeDirection > 0 -> "▲"
                changeDirection < 0 -> "▼"
                else -> ""
            }
            val unitLit = Js.lit(unit)
            return Render(
                hidden = hidden,
                value = value,
                name = Js.text(Js.lit(name)),
                valueText = Js.text(Js.lit(shown) + " " + unitLit),
                icon = Js.lit(icon),
                color = barColor(bar, value),
                percent = percent(bar, value),
                indicator = indicator,
                minText = Js.text(Js.lit(bar.opt("min")) + unitLit),
                maxText = Js.text(Js.lit(bar.opt("max")) + unitLit),
                changeDirection = changeDirection,
            )
        }

        /** `_computeBarColor`. */
        fun barColor(bar: JSONObject, value: Any?): String {
            val color = Js.lit(bar.opt("color"))
            // `if (color == undefined) color = config.color`: only a range without a color falls back.
            if (Js.truthy(bar.opt("severity"))) return severityField(bar, value, "color").takeIf { it != null && it != JSONObject.NULL }?.let { Js.lit(it) } ?: color
            if (Js.isUnavailable(value)) return "var(--bar-card-disabled-color, $color)"
            return color
        }

        /** `_computePercent`. */
        fun percent(bar: JSONObject, value: Any?): Double {
            if (Js.isUnavailable(value)) return 0.0
            val n = Js.num(value)
            if (n.isNaN()) return 100.0
            val min = Js.num(bar.opt("min"))
            val max = Js.num(bar.opt("max"))
            val p = (100 * (n - min)) / (max - min)
            return when (bar.opt("direction")) {
                "right-reverse", "left-reverse", "up-reverse", "down-reverse" -> 100 - p
                else -> p
            }
        }

        /**
         * `_computeSeverityColor`, `_computeSeverityVisibility` and `_computeSeverityIcon`: [field] of the last range
         * [value] falls in (`from <= n <= to`), or, for a value that isn't a number, of the last whose `text` it is.
         * A range without the field still overwrites an earlier match's with undefined.
         */
        fun severityField(bar: JSONObject, value: Any?, field: String): Any? {
            val sections = bar.opt("severity") as? JSONArray ?: return null
            val n = Js.num(value)
            var out: Any? = null
            for (i in 0 until sections.length()) {
                val s = sections.opt(i) as? JSONObject ?: continue
                val match = if (n.isNaN()) {
                    val text = s.opt("text")
                    // `value == section.text`, loose: a list (an attribute's `["eco"]`) compares as its joined text, and
                    // an attribute that isn't there (undefined) equals a range with no `text` (undefined, or null), so
                    // the last such range wins: a light that's off has no `brightness`.
                    if (value === Js.Undefined) text == null || text == JSONObject.NULL
                    else text is String && (value is String || value is List<*> || value is JSONArray || value is Map<*, *> || value is JSONObject) && Js.lit(value) == text
                } else {
                    n >= Js.num(s.optOrUndefined("from")) && n <= Js.num(s.optOrUndefined("to"))
                }
                if (match) out = s.opt(field)
            }
            return out
        }

        private fun JSONObject.optOrUndefined(key: String): Any? = if (has(key)) opt(key) else Js.Undefined

        /** custom-card-helpers 1.x `domainIcon(domain, state)`, as bar-card 3.2.0 bundles it. */
        fun domainIcon(domain: String, value: Any?): String {
            FIXED[domain]?.let { return it }
            val s = Js.lit(value)
            return when (domain) {
                "alarm_control_panel" -> when (s) {
                    "armed_home" -> "hass:bell-plus"
                    "armed_night" -> "hass:bell-sleep"
                    "disarmed" -> "hass:bell-outline"
                    "triggered" -> "hass:bell-ring"
                    else -> "hass:bell"
                }
                "binary_sensor" -> if (Js.truthy(value) && s == "off") "hass:radiobox-blank" else "hass:checkbox-marked-circle"
                "cover" -> if (s == "closed") "hass:window-closed" else "hass:window-open"
                "lock" -> if (Js.truthy(value) && s == "unlocked") "hass:lock-open" else "hass:lock"
                "media_player" -> if (Js.truthy(value) && s != "off" && s != "idle") "hass:cast-connected" else "hass:cast"
                "zwave" -> when (s) {
                    "dead" -> "hass:emoticon-dead"
                    "sleeping" -> "hass:sleep"
                    "initializing" -> "hass:timer-sand"
                    else -> "hass:z-wave"
                }
                else -> "hass:bookmark"
            }
        }

        private val FIXED = mapOf(
            "alert" to "hass:alert", "automation" to "hass:playlist-play", "calendar" to "hass:calendar",
            "camera" to "hass:video", "climate" to "hass:thermostat", "configurator" to "hass:settings",
            "conversation" to "hass:text-to-speech", "device_tracker" to "hass:account", "fan" to "hass:fan",
            "group" to "hass:google-circles-communities", "history_graph" to "hass:chart-line",
            "homeassistant" to "hass:home-assistant", "homekit" to "hass:home-automation",
            "image_processing" to "hass:image-filter-frames", "input_boolean" to "hass:drawing",
            "input_datetime" to "hass:calendar-clock", "input_number" to "hass:ray-vertex",
            "input_select" to "hass:format-list-bulleted", "input_text" to "hass:textbox", "light" to "hass:lightbulb",
            "mailbox" to "hass:mailbox", "notify" to "hass:comment-alert", "person" to "hass:account",
            "plant" to "hass:flower", "proximity" to "hass:apple-safari", "remote" to "hass:remote",
            "scene" to "hass:google-pages", "script" to "hass:file-document", "sensor" to "hass:eye",
            "simple_alarm" to "hass:bell", "sun" to "hass:white-balance-sunny", "switch" to "hass:flash",
            "timer" to "hass:timer", "updater" to "hass:cloud-upload", "vacuum" to "hass:robot-vacuum",
            "water_heater" to "hass:thermometer", "weblink" to "hass:open-in-new",
        )
    }

    /** The bits of JavaScript bar-card's arithmetic leans on, for JSON and state values. */
    internal object Js {
        /** `undefined`: a key that isn't there, which `Number()` makes NaN (where `null` makes 0) and a template drops. */
        object Undefined

        /** `Number(v)`. */
        fun num(v: Any?): Double = when (v) {
            Undefined -> Double.NaN
            null, JSONObject.NULL -> 0.0
            // An array is its joined text to `Number()` (`["0b10"]` is 2, `[]` is 0, `[1, 2]` NaN), an object NaN.
            is JSONArray, is List<*> -> dev.glassworks.engine.vitro.data.HaFormat.jsNumber(lit(v)) ?: Double.NaN
            is JSONObject, is Map<*, *> -> Double.NaN
            // A live state is text: `Number(string)` (trimmed, "" is 0, 0x / 0o / 0b, Infinity), as bar-card's
            // `Number(entityState)` reads it.
            is String -> dev.glassworks.engine.vitro.data.HaFormat.jsNumber(v) ?: Double.NaN
            else -> VisibilityCondition.jsToNumber(v) ?: Double.NaN
        }

        /** `v == 'unavailable'`, loose: a string, or an array whose joined text is it (an attribute's `["unavailable"]`). */
        fun isUnavailable(v: Any?): Boolean = (v is String || v is List<*> || v is JSONArray) && lit(v) == "unavailable"

        fun truthy(v: Any?): Boolean = when (v) {
            Undefined, null, JSONObject.NULL, false -> false
            is String -> v.isNotEmpty()
            is Number -> v.toDouble().let { it != 0.0 && !it.isNaN() }
            else -> true
        }

        fun truthyOr(v: Any?): Any? = if (truthy(v)) v else null

        /** `v == 0`. */
        fun looseEqualsZero(v: Any?): Boolean = when (v) {
            Undefined, null, JSONObject.NULL -> false
            is JSONObject -> false
            else -> num(v) == 0.0
        }

        /** What a Lit template writes for [v]: nothing for null or undefined, else `String(v)`. */
        fun lit(v: Any?): String = when (v) {
            Undefined, null, JSONObject.NULL -> ""
            is Double -> VisibilityCondition.jsNumber(v)
            is Float -> VisibilityCondition.jsNumber(v.toDouble())
            is Number -> VisibilityCondition.jsNumber(v.toDouble())
            is JSONArray -> (0 until v.length()).joinToString(",") { lit(v.opt(it)) }
            is List<*> -> v.joinToString(",") { lit(it) }
            is JSONObject, is Map<*, *> -> "[object Object]"
            else -> v.toString()
        }

        /** Text as the page lays it out: runs of whitespace collapsed to one space, none at either end. */
        fun text(s: String): String = s.trim { it == ' ' || it == '\t' || it == '\n' || it == '\r' || it == '\u000c' }
            .replace(Regex("[ \\t\\n\\r\\u000c]+"), " ")

        /** `a > b`: two strings by their UTF-16 units, anything else as numbers (NaN compares false). */
        fun greater(a: Any?, b: Any?): Boolean {
            if (a is String && b is String) return a > b
            val x = num(a)
            val y = num(b)
            return x > y
        }

        /** `Number.prototype.toFixed(digits)`: the double's exact value rounded half up, `-` kept for a negative. */
        fun toFixed(v: Double, digits: Int): String {
            if (v.isNaN()) return "NaN"
            if (kotlin.math.abs(v) >= 1e21 || v.isInfinite()) return lit(v)
            val d = digits.coerceIn(0, 100)
            val s = BigDecimal(kotlin.math.abs(v)).setScale(d, RoundingMode.HALF_UP).toPlainString()
            return if (v < 0) "-$s" else s
        }
    }
}
