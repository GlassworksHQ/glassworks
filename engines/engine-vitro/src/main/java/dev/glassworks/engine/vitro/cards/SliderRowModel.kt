/* Ported from slider-entity-row v17.5.0 (src/controllers/, src/main.ts), MIT.
 * Copyright (c) 2019 Thomas Lovén. https://github.com/thomasloven/lovelace-slider-entity-row
 * This file stays under the MIT license (LICENSES/MIT.txt); the parts it doesn't share are Glassworks' own. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.text
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.floor

/** What one `custom:slider-entity-row` slides, says and sends: the card's controller for its entity's domain. */
internal class SliderRowModel(private val raw: JSONObject, entityId: String) {
    private val domain = entityId.substringBefore('.')
    private val attribute = raw.text("attribute") ?: if (domain == "cover") "position" else "brightness_pct"
    private fun flag(key: String) = raw.optBoolean(key, false)
    private fun number(key: String): Double? = ((raw.opt(key) as? Number)?.toDouble() ?: raw.text(key)?.toDoubleOrNull())?.takeIf { it.isFinite() }

    val fullRow = flag("full_row")
    val showsIcon = flag("show_icon")
    /** It takes all the row leaves it (`.full`), not 200 px at most. */
    val wide = fullRow || flag("grow")
    val hidesWhenOff = flag("hide_when_off")
    /** Null leaves it to the row's width. */
    private val hidesState: Boolean? = raw.opt("hide_state") as? Boolean
    /** Its toggle, its cover's buttons or its player's mute button stand at its end in place of its state. */
    val toggles = flag("toggle") && domain !in setOf("input_number", "input_select", "number")

    /** `showValue`, in a row [width] CSS px wide. */
    fun saysState(off: Boolean, width: Int): Boolean =
        !toggles && (hidesState == false || hidesState == null && width > (if (fullRow) 180 else 335) && !(off && hidesWhenOff))

    /** [text] is null where the entity has no value to write: Home Assistant's own word for its state stands there. */
    class Reading(val value: Double, val min: Double, val max: Double, val step: Double, val text: String?, val off: Boolean, val slides: Boolean)

    fun read(s: EntityState, now: Long, degrees: String): Reading {
        val step = (number("step") ?: ownStep(s))?.takeIf { it > 0 } ?: 5.0
        val given = given(s, now)
        val value = if (given == null || given == 0.0) 0.0 else floor(given / step + 0.5) * step
        val gone = s.state == "unavailable"
        return Reading(
            value, number("min") ?: ownMin(s), number("max") ?: ownMax(s), step,
            text = if (gone) null else words(s, value, degrees), off = isOff(s, value), slides = !gone && slides(s),
        )
    }

    private fun EntityState.number(key: String): Double? =
        ((attributes[key] as? Number)?.toDouble() ?: (attributes[key] as? String)?.toDoubleOrNull())?.takeIf { it.isFinite() }
    private fun EntityState.list(key: String): List<*> = attributes[key] as? List<*> ?: emptyList<Any>()
    private fun EntityState.supports(feature: Int): Boolean = ((attributes["supported_features"] as? Number)?.toInt() ?: 0) and feature != 0
    private fun round(v: Double) = floor(v + 0.5)
    private fun muted(s: EntityState) = s.attributes["is_volume_muted"] == true

    private fun given(s: EntityState, now: Long): Double? = when (domain) {
        "light" -> if (s.state == "on") light(s) else 0.0
        "cover" -> if (attribute == "tilt") s.number("current_tilt_position") else if (attribute != "position" || s.state == "closed") 0.0 else s.number("current_position")
        "fan" -> if (s.state == "off") 0.0 else s.number("percentage")
        "media_player" -> if (muted(s)) 0.0 else s.number("volume_level")?.let { round(it * 100) }
        "climate", "water_heater" -> s.number("temperature")
        "humidifier" -> s.number("humidity")
        "input_select" -> s.list("options").indexOf(s.state).toDouble()
        "timer" -> remaining(s, now)
        else -> s.state.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    // ---- lights

    /** `_rgbww`: red, green, blue and the two whites, by the light's color mode. */
    private fun rgbww(s: EntityState): MutableList<Double> {
        val from = when (s.attributes["color_mode"]) { "rgb", "hs", "xy" -> "rgb_color"; "rgbw" -> "rgbw_color"; "rgbww" -> "rgbww_color"; else -> null }
        val given = from?.let { s.list(it).map { v -> (v as? Number)?.toDouble() ?: 0.0 } }.orEmpty()
        return MutableList(5) { given.getOrElse(it) { 0.0 } }
    }

    private fun light(s: EntityState): Double? = when (attribute) {
        "color_temp" -> s.number("color_temp_kelvin")?.let(::round)
        "brightness" -> s.number("brightness")?.let(::round)
        "brightness_pct" -> s.number("brightness")?.let { round(it * 100 / 255) }
        "red", "green", "blue" -> if (s.attributes["rgb_color"] == null) 0.0 else round(rgbww(s)[CHANNELS.getValue(attribute)])
        "white" -> if (s.attributes["rgbw_color"] == null) 0.0 else round(rgbww(s)[3] * 100 / 255)
        "cold_white", "warm_white" -> if (s.attributes["rgbww_color"] == null) 0.0 else round(rgbww(s)[CHANNELS.getValue(attribute)] * 100 / 255)
        "hue", "saturation" -> (s.list("hs_color").getOrNull(if (attribute == "hue") 0 else 1) as? Number)?.toDouble()?.let(::round) ?: 0.0
        "effect" -> s.list("effect_list").indexOf(s.attributes["effect"]).toDouble()
        else -> 0.0
    }

    private fun lightSlides(s: EntityState): Boolean {
        val modes = s.list("supported_color_modes")
        val has = s.attributes::containsKey
        val temp = s.supports(2) || "color_temp" in modes
        val color = s.supports(16) || modes.any { it in setOf("rgb", "rgbw", "rgbww", "hs") }
        return when (attribute) {
            "brightness", "brightness_pct" -> has("brightness") || s.supports(1) || temp || color || modes.any { it in setOf("xy", "brightness") }
            "color_temp" -> has("color_temp") || has("color_temp_kelvin") || temp
            "white" -> "rgbw" in modes
            "cold_white", "warm_white" -> "rgbww" in modes
            "red", "green", "blue" -> has("rgb_color") || color
            "hue", "saturation" -> has("hs_color") || color
            "effect" -> has("effect") || has("effect_list")
            else -> false
        }
    }

    // ---- the slider

    private fun slides(s: EntityState): Boolean {
        val has = s.attributes::containsKey
        return when (domain) {
            "light" -> lightSlides(s)
            // A cover without a position still slides by its tilt's (the card's `case` falls through).
            "cover" -> attribute == "position" && (has("current_position") || s.supports(4)) || attribute in setOf("position", "tilt") && (has("current_tilt_position") || s.supports(128))
            "fan" -> has("percentage")
            "input_number" -> s.attributes["mode"] == "slider"
            "input_select" -> s.list("options").isNotEmpty()
            else -> true
        }
    }

    private fun ownMin(s: EntityState): Double = when (domain) {
        "light" -> if (attribute == "color_temp") s.number("min_color_temp_kelvin") else null
        "climate", "water_heater" -> s.number("min_temp")
        "humidifier" -> s.number("min_humidity")
        "input_number", "number" -> s.number("min")
        else -> null
    } ?: 0.0

    private fun ownMax(s: EntityState): Double = when (domain) {
        "light" -> when (attribute) {
            "color_temp" -> s.number("max_color_temp_kelvin")
            "red", "green", "blue", "brightness" -> 255.0
            "hue" -> 360.0
            "effect" -> maxOf(0, s.list("effect_list").size - 1).toDouble()
            else -> null
        }
        "climate", "water_heater" -> s.number("max_temp")
        "humidifier" -> s.number("max_humidity")
        "input_number", "number" -> s.number("max")
        "input_select" -> s.list("options").size - 1.0
        "timer" -> 300.0
        else -> null
    } ?: 100.0

    private fun ownStep(s: EntityState): Double? = when (domain) {
        "light" -> if (attribute == "effect") 1.0 else null
        "cover" -> 10.0
        "fan" -> s.number("percentage_step")
        "input_number", "number" -> s.number("step")
        "media_player" -> null
        else -> 1.0
    }

    private fun isOff(s: EntityState, value: Double): Boolean = when (domain) {
        "light" -> s.state != "on"
        "input_number", "input_select", "number" -> false
        "timer" -> s.state != "active"
        "cover", "fan" -> s.state == "off" || s.state == "unavailable" || value == 0.0
        else -> s.state == "off"
    }

    // ---- what it says

    private fun words(s: EntityState, value: Double, degrees: String): String? {
        val n = EntityRowControls.jsNumberText(value)
        return when (domain) {
            "light" -> if (s.state == "off") word("light", "off") else if (attribute == "effect") s.attributes["effect"]?.toString().orEmpty() else said(s, value, degrees)
            "cover" -> when {
                !slides(s) -> ""
                attribute == "position" && s.state == "closed" -> word("cover", "closed")
                attribute == "position" && value == 100.0 -> word("cover", "open")
                else -> "$n %"
            }
            "fan" -> if (s.state == "off") word("light", "off") else s.number("percentage")?.let { "${EntityRowControls.jsNumberText(it)} %" }
            "media_player" -> if (muted(s)) "-" else if ((s.number("volume_level") ?: 0.0) == 0.0) word("media_player", "off") else "$n %"
            "input_number", "number" -> s.state.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { "${EntityRowControls.jsNumberText(it)} ${s.unit.orEmpty()}".trim() }
            "input_select" -> s.state
            "timer" -> if (s.state == "active") clock(value) else word("timer", "idle")
            else -> said(s, value, degrees)
        }
    }

    /** [value] of the entity [s] in words: its state's, and what TalkBack reads as the slider moves. */
    fun said(s: EntityState, value: Double, degrees: String): String {
        val n = EntityRowControls.jsNumberText(value)
        return when (domain) {
            "light" -> when (attribute) {
                "color_temp" -> "$n K"
                "brightness_pct", "saturation" -> "$n %"
                "hue" -> "$n °"
                "effect" -> s.list("effect_list").getOrNull(value.toInt())?.toString().orEmpty()
                else -> n
            }
            "climate", "water_heater" -> "$n $degrees"
            "input_number", "number" -> "$n ${s.unit.orEmpty()}".trim()
            "input_select" -> s.list("options").getOrNull(value.toInt())?.toString().orEmpty()
            "timer" -> clock(value)
            else -> "$n %"
        }
    }

    private fun word(domain: String, state: String) = EntityState("$domain.x", state, emptyMap()).formattedState()

    private fun clock(seconds: Double): String {
        fun two(n: Long) = n.toString().padStart(2, '0')
        val t = seconds.toLong()
        val (h, m, s) = Triple(t / 3600, t % 3600 / 60, t % 60)
        return if (h > 0) "$h:${two(m)}:${two(s)}" else if (m > 0) "$m:${two(s)}" else "$s"
    }

    private fun remaining(s: EntityState, now: Long): Double {
        val parts = (s.attributes["remaining"] as? String)?.split(':')?.map { it.toDoubleOrNull() ?: 0.0 }?.takeIf { it.size == 3 } ?: return 0.0
        val left = parts[0] * 3600 + parts[1] * 60 + parts[2]
        return if (s.state == "active") maxOf(left - (now / 1000.0 - s.lastChanged), 0.0) else left
    }

    /** Whether what it says changes by itself. */
    fun ticks(s: EntityState): Boolean = domain == "timer" && s.state == "active"

    /** `colorize`: the track's colors, from its left on every page (`linear-gradient(to right, …)`). */
    val gradient: IntArray? = if (domain != "light" || !flag("colorize")) null else when (attribute) {
        "hue" -> intArrayOf(0xFFFF0000.toInt(), 0xFFFFFF00.toInt(), 0xFF008000.toInt(), 0xFF00FFFF.toInt(), 0xFF0000FF.toInt(), 0xFFFF00FF.toInt(), 0xFFFF0000.toInt())
        "color_temp" -> intArrayOf(0xFFFFA000.toInt(), 0xFFFFFFFF.toInt(), 0xFFA6D1FF.toInt())
        "red" -> intArrayOf(BLACK, 0xFFFF0000.toInt())
        "green" -> intArrayOf(BLACK, 0xFF00FF00.toInt())
        "blue" -> intArrayOf(BLACK, 0xFF0000FF.toInt())
        "brightness" -> intArrayOf(BLACK, 0xFFFFFFFF.toInt())
        else -> null
    }

    // ---- what it sends

    class Call(val domain: String, val service: String, val data: JSONObject)

    /** The calls that set [s] to [v]. */
    fun calls(s: EntityState, v: Double): List<Call> {
        fun call(service: String, vararg data: Pair<String, Any>) =
            Call(domain, service, JSONObject().put("entity_id", s.entityId).apply { data.forEach { (k, x) -> put(k, x) } })
        return when (domain) {
            "light" -> listOfNotNull(lightData(s, v)?.let { call("turn_on", it) } ?: if (attribute.startsWith("brightness")) call("turn_off") else null)
            "cover" -> when (attribute) {
                "position" -> listOf(call("set_cover_position", "position" to json(v)))
                "tilt" -> listOf(call("set_cover_tilt_position", "tilt_position" to json(v)))
                else -> emptyList()
            }
            "fan" -> listOf(if (v > 0) call("set_percentage", "percentage" to json(v)) else call("turn_off"))
            "media_player" -> listOfNotNull(
                call("volume_set", "volume_level" to v / 100),
                if (v != 0.0 && muted(s)) call("volume_mute", "is_volume_muted" to false) else null,
            )
            "climate", "water_heater" -> listOf(call("set_temperature", "temperature" to json(v)))
            "humidifier" -> listOf(call("set_humidity", "humidity" to json(v)))
            "input_select" -> listOfNotNull(s.list("options").getOrNull(v.toInt())?.let { call("select_option", "option" to it) })
            "timer" -> listOf(if (v == 0.0) call("finish") else call("start", "duration" to json(v)))
            else -> listOf(call("set_value", "value" to json(v)))
        }
    }

    /** What `light.turn_on` gets for [v]; null turns the light off (no brightness), or sends nothing. */
    private fun lightData(s: EntityState, v: Double): Pair<String, Any>? {
        fun array(of: List<Double>) = JSONArray(of.map(::json))
        fun colors(at: Int, to: Double) = rgbww(s).also { it[at] = to }
        return when (attribute) {
            "brightness", "brightness_pct" -> round(if (attribute == "brightness") v else v / 100 * 255).takeIf { it != 0.0 }?.let { "brightness" to json(it) }
            "red", "green", "blue" -> colors(CHANNELS.getValue(attribute), v).let { c ->
                when (s.attributes["color_mode"]) { "rgbww" -> "rgbww_color" to array(c); "rgbw" -> "rgbw_color" to array(c.take(4)); else -> "rgb_color" to array(c.take(3)) }
            }
            "white" -> "rgbw_color" to array(colors(3, round(v / 100 * 255)).take(4))
            "cold_white", "warm_white" -> "rgbww_color" to array(colors(CHANNELS.getValue(attribute), round(v / 100 * 255)))
            "hue", "saturation" -> "hs_color" to array(MutableList(2) { (s.list("hs_color").getOrNull(it) as? Number)?.toDouble() ?: 0.0 }.also { it[if (attribute == "hue") 0 else 1] = v })
            "effect" -> s.list("effect_list").getOrNull(v.toInt())?.let { "effect" to it }
            "color_temp" -> "color_temp_kelvin" to json(v)
            else -> null
        }
    }

    private fun json(v: Double): Any = if (v == floor(v)) v.toLong() else v

    private companion object {
        val CHANNELS = mapOf("red" to 0, "green" to 1, "blue" to 2, "white" to 3, "cold_white" to 3, "warm_white" to 4)
        const val BLACK = 0xFF000000.toInt()
    }
}
