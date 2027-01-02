/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.ceil
import kotlin.math.floor

/**
 * The values of a Bubble Card slider button (3.4.3, components/slider/helpers.js and changes.js): how full it is for an
 * entity's state, what it says while a finger moves it, and the service call a release makes. Percentages run from 0 to
 * 100 along the entity's range, whatever way the slider fills.
 */
internal class BubbleSlider(private val raw: JSONObject, private val entity: String, private val isCelsius: () -> Boolean) {
    constructor(raw: JSONObject, entity: String, celsius: Boolean) : this(raw, entity, { celsius })

    /** The temperature unit currently used for a climate slider (`°C` or `°F`). */
    val temperatureUnit: String get() = if (isCelsius()) "°C" else "°F"
    private val domain = entity.substringBefore('.')
    private val kind = if (domain == "light") raw.text("light_slider_type") ?: "brightness" else ""

    /** A light's hue, saturation or white temperature: a gradient with a cursor instead of a fill. */
    val color: String? = kind.takeIf { it in COLORS }

    /** `isReadOnlyEntity` and `read_only_slider`: it shows a value and takes no finger. */
    val readOnly = raw.optBoolean("read_only_slider", false) || domain !in SETTABLE

    /** `invert_slider_value`, which a color slider doesn't have. */
    private val inverted = color == null && raw.optBoolean("invert_slider_value", false)
    private val tilt = raw.text("cover_slider_type") == "tilt_position"

    /** Where the fill ends or the cursor stands, along its own direction; its own inverse. */
    fun visual(percentage: Double): Double = clamp(percentage).let { if (inverted) 100 - it else it }

    private fun option(key: String): Double? = raw.opt(key)?.takeUnless { it == JSONObject.NULL }?.toString()?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }
    private val ranged = listOf("min_value", "max_value").any { option(it) != null }
    private val volumeRanged = domain == "media_player" && listOf("min_volume", "max_volume").any { option(it) != null }

    private fun min(s: EntityState): Double = option("min_value") ?: option("min_volume").takeIf { domain == "media_player" }
        ?: s.number(if (domain == "climate") "min_temp" else "min") ?: 0.0
    private fun max(s: EntityState): Double = option("max_value") ?: option("max_volume").takeIf { domain == "media_player" }
        ?: s.number(if (domain == "climate") "max_temp" else "max") ?: 100.0
    private fun step(s: EntityState): Double = option("step") ?: when (domain) {
        "input_number", "number" -> s.number("step") ?: 1.0
        "fan" -> s.number("percentage_step") ?: 1.0
        "climate" -> s.number("target_temp_step") ?: if (isCelsius()) 0.5 else 1.0
        "media_player" -> 0.01
        else -> 1.0
    }

    /** `getCurrentPercentage`; [on]: Bubble counts the state as on. */
    fun percentage(s: EntityState?, on: Boolean): Double {
        if (s == null) return 0.0
        if (domain == "sensor" && s.unit == "%") return clamp(leading(s.state) ?: 0.0)
        fun along(v: Double) = range(v, min(s), max(s))
        return when (domain) {
            "light" -> when (color) {
                "hue" -> clamp((((s.pair("hs_color")?.first ?: 0.0) % 360 + 360) % 360) / 360 * 100)
                "saturation" -> clamp(s.pair("hs_color")?.second ?: 0.0)
                "white_temp" -> {
                    val (low, high) = kelvins(s)
                    val k = s.number("color_temp_kelvin")
                    if (k == null || high <= low) 0.0 else clamp((high - k.coerceIn(low, high)) / (high - low) * 100)
                }
                else -> (100 * (s.number("brightness") ?: 0.0) / 255).let { if (ranged) along(it) else clamp(it) }
            }
            "media_player" -> (100 * (s.number("volume_level") ?: 0.0)).let { if (ranged || volumeRanged) along(it) else clamp(it) }
            "cover" -> (s.number(position) ?: 0.0).let { if (ranged) along(it) else clamp(it) }
            "input_number", "number" -> leading(s.state)?.let(::along) ?: 0.0
            "fan" -> if (!on) 0.0 else (s.number("percentage") ?: 0.0).let { if (ranged) along(it) else clamp(it) }
            "climate" -> if (!on) 0.0 else s.number("temperature")?.let(::along) ?: 0.0
            else -> if (option("min_value") != null && option("max_value") != null) leading(s.state)?.let(::along) ?: 0.0 else 0.0
        }
    }
    private val position = if (tilt) "current_tilt_position" else "current_position"

    /** A finger's [percentage] as a light keeps it: at least 1%, so that sliding never turns it off, unless a tap slides too. */
    fun kept(percentage: Double): Double {
        val keeps = domain == "light" && !raw.optBoolean("tap_to_slide", false) && !raw.optBoolean("allow_light_slider_to_0", false)
        return if (keeps && percentage < 1) 1.0 else clamp(percentage)
    }

    /** `formatDisplayValue`: the number shown at [percentage] (its decimals, its unit), or null for the word "Off". */
    fun shown(s: EntityState, percentage: Double, on: Boolean): Pair<BigDecimal, String>? {
        if (domain == "climate" && !on) return null
        val low = min(s)
        val high = max(s).let { if (it <= low) low + (if (domain == "climate") 1 else 100) else it }
        val v = stepped(low + clamp(percentage) / 100 * (high - low), step(s).takeIf { it > 0 } ?: 1.0).coerceIn(low, high)
        return formatted(s, v)
    }

    /** components/slider/helpers.js: formatDisplayValueFromEntity reads the actual value without clamping or stepping. */
    fun actual(s: EntityState, on: Boolean): Pair<BigDecimal, String>? {
        val v = when (domain) {
            "climate" -> if (on) s.number("temperature") else return null
            "light" -> s.number("brightness")?.let { it * 100 / 255 }
            "media_player" -> return volume(s)
            "cover" -> s.number(position)
            "fan" -> if (on) s.number("percentage") else null
            else -> leading(s.state)
        }
        return formatted(s, v?.takeIf { it.isFinite() } ?: 0.0)
    }

    private fun formatted(s: EntityState, v: Double): Pair<BigDecimal, String> {
        val unit = when (domain) {
            "climate" -> temperatureUnit
            "light", "media_player", "cover", "fan" -> "%"
            else -> s.unit.orEmpty()
        }
        // formatValue rounds these four domains and the unitless fallback, even with a precision attribute.
        val whole = when (domain) {
            "light", "media_player", "cover", "fan" -> true
            "number", "input_number" -> false
            else -> unit.isEmpty()
        }
        val decimals = if (whole || v == floor(v)) 0 else 1
        val given = if (whole || domain == "climate") null else s.number("precision")?.toInt()
        return BigDecimal(v.toString()).setScale(given ?: decimals, RoundingMode.HALF_UP) to unit.ifEmpty { if (whole) "%" else "" }
    }

    /** A media player's volume as it is (`formatDisplayValueFromEntity`), whatever the slider's range. */
    fun volume(s: EntityState): Pair<BigDecimal, String> = BigDecimal(rounded(100 * (s.number("volume_level") ?: 0.0)).toLong()) to "%"

    /** One service call: what it sends beside the entity. */
    class Call(val domain: String, val service: String, val data: JSONObject)

    /** A mode change can narrow the thermostat's range while turn_on is pending. */
    fun acceptsTemperature(s: EntityState, target: Call): Boolean {
        val temperature = target.data.getDouble("temperature")
        return temperature in min(s)..max(s) &&
            temperature >= (s.number("min_temp") ?: Double.NEGATIVE_INFINITY) &&
            temperature <= (s.number("max_temp") ?: Double.POSITIVE_INFINITY)
    }

    /** A delayed number must still fit the entity, even when the card overrides its limits or step. */
    fun acceptsNumber(chosen: EntityState, current: EntityState, target: Call): Boolean {
        if (chosen === current || (chosen.number("min") == current.number("min") &&
            chosen.number("max") == current.number("max") && chosen.number("step") == current.number("step"))) return true
        val value = target.data.getDouble("value")
        val increment = current.number("step") ?: 1.0
        if (value !in (current.number("min") ?: 0.0)..(current.number("max") ?: 100.0) ||
            !increment.isFinite() || increment <= 0.0) return false
        // Bubble's getAdjustedValue counts from zero. Compare decimals so 0.3 is on a 0.1 step.
        return BigDecimal.valueOf(value).remainder(BigDecimal.valueOf(increment)).signum() == 0
    }

    /** The value after Bubble applies the device step. Several finger positions can give the same request. */
    fun adjusted(s: EntityState, percentage: Double, low: Double = min(s), high: Double = max(s)): Double =
        maxOf(low, minOf(high, stepped(low + if (high > low) percentage / 100 * (high - low) else -low, step(s))))

    /** `updateEntity`: the calls that take the entity to [percentage]. A climate that is off is turned on first. */
    fun calls(s: EntityState, percentage: Double, on: Boolean): List<Call> {
        val low = min(s); val high = max(s)
        val value = adjusted(s, percentage, low, high)
        val at = if (high > low) clamp((value - low) / (high - low) * 100) else 0.0
        val within = if (ranged) value else at
        fun call(service: String, vararg data: Pair<String, Any>) = Call(domain, service, JSONObject().apply { data.forEach { (k, v) -> put(k, v) } })
        return when (domain) {
            "light" -> listOf(when (color) {
                "hue", "saturation" -> {
                    val (hue, sat) = s.pair("hs_color") ?: (0.0 to 0.0)
                    val forced = if (raw.optBoolean("hue_force_saturation", false)) (option("hue_force_saturation_value") ?: 100.0).coerceIn(0.0, 100.0) else null
                    val hs = if (color == "hue") rounded(at / 100 * 360) to (forced ?: if (sat < 10) 100.0 else sat) else hue to rounded(at)
                    call("turn_on", "hs_color" to JSONArray().put(tidy(hs.first)).put(tidy(hs.second)))
                }
                "white_temp" -> kelvins(s).let { (cold, warm) -> call("turn_on", "color_temp_kelvin" to rounded(if (warm > cold) warm - at / 100 * (warm - cold) else cold).coerceIn(cold, warm).toInt()) }
                else -> {
                    val brightness = "brightness" to rounded(255 * within / 100).toInt()
                    if (!raw.optBoolean("light_transition", false)) call("turn_on", brightness)
                    else call("turn_on", brightness, "transition" to tidy((option("light_transition_time") ?: 500.0) / 1000))
                }
            })
            "media_player" -> listOf(call("volume_set", "volume_level" to BigDecimal((if (ranged || volumeRanged) value else at) / 100).setScale(2, RoundingMode.HALF_UP).toDouble().coerceIn(0.0, 1.0)))
            "cover" -> listOf(if (tilt) call("set_cover_tilt_position", "tilt_position" to rounded(within).toInt()) else call("set_cover_position", "position" to rounded(within).toInt()))
            "fan" -> listOf(call("set_percentage", "percentage" to rounded(within).toInt()))
            "climate" -> listOfNotNull(if (on) null else call("turn_on"), call("set_temperature", "temperature" to BigDecimal(value).setScale(1, RoundingMode.HALF_UP).toDouble()))
            "number", "input_number" -> listOf(call("set_value", "value" to tidy(value, step(s))))
            else -> emptyList()
        }
    }

    /** A light's hue (degrees) and saturation (percent) as its gradient reads them: the middle of the wheel, full, without one. */
    fun hs(s: EntityState?): Pair<Double, Double> = s?.pair("hs_color") ?: ((if (color == "hue") 0.0 else 180.0) to 100.0)

    /** How many steps of the entity, or of its card's `step`, make the whole slider: what keys count in. A volume goes out in whole percents. */
    fun keySteps(s: EntityState?): Int {
        if (s == null || color != null) return 100
        val range = max(s) - min(s)
        val step = step(s).let { if (domain == "media_player") maxOf(it, 1.0) else it }
        return if (range > 0 && step > 0) ceil(range / step - 1e-6).coerceIn(1.0, MOST_STEPS).toInt() else 100
    }

    private fun kelvins(s: EntityState): Pair<Double, Double> {
        val a = s.number("min_color_temp_kelvin") ?: 2000.0; val b = s.number("max_color_temp_kelvin") ?: 6500.0
        return minOf(a, b) to maxOf(a, b)
    }

    private companion object {
        val COLORS = setOf("hue", "saturation", "white_temp")
        val SETTABLE = setOf("light", "media_player", "cover", "input_number", "number", "fan", "climate")
        val LEADING = Regex("""^\s*[-+]?(\d+\.?\d*|\.\d+)([eE][-+]?\d+)?""")

        fun clamp(v: Double) = v.coerceIn(0.0, 100.0)
        fun range(v: Double, low: Double, high: Double) = if (high <= low) 0.0 else 100 * (v.coerceIn(low, high) - low) / (high - low)

        /** `Math.round`, and to a multiple of [step] (`getAdjustedValue`). */
        fun rounded(v: Double) = floor(v + 0.5)
        fun stepped(v: Double, step: Double) = if (step > 0) rounded(v / step) * step else v

        /** `parseFloat`. */
        fun leading(text: String): Double? = LEADING.find(text)?.value?.trim()?.toDoubleOrNull()

        /** A whole number goes out as one, as JSON writes it. A step's rounding noise (0.30000000000000004) goes too, not the digits a tiny [step] has. */
        fun tidy(v: Double, step: Double = 1.0): Any = if (v == floor(v)) v.toLong()
            else BigDecimal(v).setScale(maxOf(6, BigDecimal(step.toString()).stripTrailingZeros().scale()), RoundingMode.HALF_UP).stripTrailingZeros().toDouble()

        /** More than anyone presses a key for, and still a whole number of the slider. */
        const val MOST_STEPS = 1_000_000.0

        fun EntityState.number(key: String): Double? = when (val v = attributes[key]) { is Number -> v.toDouble(); is String -> leading(v); else -> null }
        fun EntityState.pair(key: String): Pair<Double, Double>? {
            val v = attributes[key]
            val l = when (v) { is JSONArray -> (0 until v.length()).map { v.opt(it) }; is List<*> -> v; else -> return null }
            return if (l.size < 2) null else ((l[0] as? Number)?.toDouble() ?: 0.0) to ((l[1] as? Number)?.toDouble() ?: 0.0)
        }
    }
}
