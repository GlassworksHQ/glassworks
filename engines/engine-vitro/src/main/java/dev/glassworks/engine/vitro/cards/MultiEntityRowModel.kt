/* Ported from multiple-entity-row v4.13.1 (src/entity.js, src/util.js, src/index.js, src/lib/), MIT.
 * Copyright (c) 2019 Ben Tomlin. https://github.com/benct/lovelace-multiple-entity-row
 * This file stays under the MIT license (LICENSES/MIT.txt); the parts it doesn't share are Glassworks' own. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.actionOf
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.pow

/** What a `custom:multiple-entity-row` shows: the values beside its name, each with its header, and its second line. */
internal class MultiEntityRowModel(raw: JSONObject, val entityId: String) {
    /** One value: of [entity], the row's own where it names none. */
    class Value(private val o: JSONObject, rowEntity: String) {
        val named: String? = o.string("entity")
        val entity: String = named ?: rowEntity
        val attribute: String? = o.string("attribute")
        val format: String? = o.string("format")
        /** `icon: true` is the entity's own; null shows the value. */
        val icon: Any? = o.opt("icon").takeIf { it == true || it is String && it.isNotEmpty() }
        val toggle = icon == null && o.opt("toggle") == true
        val ownName: String? = o.string("name")?.ifBlank { null }
        val stateColor: Boolean? = o.opt("state_color") as? Boolean
        val hidesUnavailable = o.opt("hide_unavailable") == true
        val styles: Map<String, String> = o.optJSONObject("styles")?.let { s -> s.keys().asSequence().associateWith { s.opt(it).toString() } }.orEmpty()
        val tap: ActionConfig? = ActionConfig.parse(o.actionOf("tap_action"), "more-info")
        val hold: ActionConfig? = o.actionOf("hold_action")?.let { ActionConfig.parse(it, "none") }
        val doubleTap: ActionConfig? = ActionConfig.doubleTap(o)

        /** `unit`: false hides it, a text replaces the entity's; [hasUnit] when it's written at all, as null too. */
        val hasUnit = o.has("unit")
        private val unit: Any? = o.opt("unit").takeUnless { it == JSONObject.NULL }

        /** `attribute:` with nothing in it: the state shows, but without the entity's unit (`config.attribute !== undefined`). */
        val blankAttribute = attribute == null && o.has("attribute")

        fun unitOf(s: EntityState): String? = when {
            unit == false -> null
            attribute != null || blankAttribute -> unit?.toString()?.ifEmpty { null }
            else -> unit?.toString()?.ifEmpty { null } ?: s.unit
        }

        /** The header over it, null for none: `false` and a blank name are none, and an entity's own name stands in for no name. */
        fun header(s: EntityState?): String? {
            val name = o.opt("name")
            if (name is String && name.isNotEmpty()) return name.takeIf { it.isNotBlank() }
            if (name == false || named == null || s == null) return null
            return s.displayName?.ifBlank { null } ?: named.substringAfter('.')
        }

        /** Whether it has a header whatever its state, for the line the others keep free. */
        val hasHeader: Boolean get() = when (val name = o.opt("name")) {
            false -> false
            is String -> if (name.isEmpty()) named != null else name.isNotBlank()
            else -> named != null
        }

        /** A switch or an icon: it has no baseline to keep level with the others. */
        val isControl: Boolean get() = toggle || icon != null

        /** `hideUnavailable`: for an attribute, also when the entity has none. */
        fun hides(s: EntityState?): Boolean = hidesUnavailable &&
            (s == null || s.isUnavailable || attribute != null && attribute !in CHANGES && s.attributes[attribute] == null)
    }

    /** The row's own state, the last value; null with `show_state: false`. */
    val main: Value? = if (raw.opt("show_state") == false) null else Value(
        JSONObject(raw.toString()).apply {
            remove("icon")
            remove("name")
            // Home Assistant's row editor saves a row's `format` as `time_format`.
            if (isNull("format")) (opt("time_format") as? String)?.let { put("format", it) }
        },
        entityId,
    )
    val stateHeader: String? = raw.string("state_header")?.takeIf { it.isNotBlank() }
    val values: List<Value> = raw.optJSONArray("entities")?.let { a ->
        (0 until a.length()).mapNotNull { i ->
            when (val e = a.opt(i)) {
                is String -> Value(JSONObject().put("entity", e), entityId)
                is JSONObject -> Value(e, entityId)
                else -> null
            }
        }
    }.orEmpty()

    /** Without a name and a second line the name's place goes to the values. */
    val hidesName: Boolean = raw.opt("name") == false && raw.opt("secondary_info").let { it == null || it == JSONObject.NULL || it == "" }

    private val info: Any? = raw.opt("secondary_info")
    private val infoValue: Value? = (info as? JSONObject)?.let { Value(it, entityId) }

    /** The second line is the card's own: a text or a value. Home Assistant's words for one are the row's. */
    val ownInfo: Boolean = infoValue != null || info is String && info.isNotEmpty() && info !in HA_INFO

    /** Every entity it reads besides the row's. */
    val entities: Set<String> = (values + listOfNotNull(infoValue)).mapTo(LinkedHashSet()) { it.entity } - entityId

    /** A line over a value that has no header, while another has one: the values stay level. */
    val keepsHeaderLine: Boolean = stateHeader != null || values.any { it.hasHeader }

    fun secondLine(state: (String) -> EntityState?, nowMs: Long, haConfig: JSONObject): HaStateDisplay.Display {
        val v = infoValue ?: return HaStateDisplay.Display(info as? String ?: "", null)
        val s = state(v.entity)
        if (v.hides(s)) return HaStateDisplay.Display("", null)
        // The card puts its mark for a missing entity here, an icon; in a line of text it's said.
        if (s == null) return HaStateDisplay.Display(listOfNotNull(v.ownName, HaText.ui("ui.card.common.entity_not_found")).joinToString(" "), null)
        val shown = display(v, s, nowMs, haConfig)
        return HaStateDisplay.Display(listOfNotNull(v.header(s), shown.text).joinToString(" "), shown.tickMs)
    }

    companion object {
        private val CHANGES = setOf("last-changed", "last-updated")
        private val TIMES = setOf("relative", "total", "date", "time", "datetime")
        private val HA_INFO = setOf("entity-id", "last-changed", "last-updated", "last-triggered", "position", "tilt-position", "brightness")

        /** `renderValue`, but for a switch: the text of [v] for [s], and how soon it changes by itself. */
        fun display(v: Value, s: EntityState, nowMs: Long, haConfig: JSONObject): HaStateDisplay.Display {
            var tick: Long? = null
            val onTick: (Long) -> Unit = { ms -> tick = tick?.let { minOf(it, ms) } ?: ms }
            if (v.attribute == null && s.domain == "timer") return HaStateDisplay.Display(HaStateDisplay.timerDisplay(s, nowMs, onTick), tick)
            val changed = when (v.attribute) { "last-changed" -> s.lastChanged; "last-updated" -> s.lastUpdated; else -> null }?.let { (it * 1000).toLong() }
            if (v.format in TIMES || changed != null) {
                val value = if (v.attribute != null) s.attributes[v.attribute] else s.state
                val ms = changed ?: when (value) { is String -> HaStateDisplay.jsDate(value); is Number -> value.toLong(); else -> null }
                if (ms != null) return HaStateDisplay.Display(HaStateDisplay.formatTimestamp(ms, v.format?.takeIf { it in TIMES } ?: "relative", nowMs, onTick), tick)
                return HaStateDisplay.Display(if (v.attribute != null) value?.let(::js).orEmpty() else s.plainState(), null)
            }
            return HaStateDisplay.Display(text(v, s, haConfig), null)
        }

        /** `entityStateDisplay`. */
        private fun text(v: Value, s: EntityState, haConfig: JSONObject): String {
            if (s.isUnavailable) return s.plainState()
            val value: Any? = if (v.attribute != null) s.attributes[v.attribute] else s.state
            val unit = v.unitOf(s)
            val end = if (unit != null) " $unit" else ""
            v.format?.let { return MultiEntityRowFormat.of(it, value, unit) ?: unformatted(v, s, value, unit, end, haConfig) }
            return unformatted(v, s, value, unit, end, haConfig)
        }

        private fun unformatted(v: Value, s: EntityState, value: Any?, unit: String?, end: String, haConfig: JSONObject): String = when {
            v.attribute != null && v.hasUnit -> when {
                value == null || js(value).isBlank() -> ""
                value is Boolean -> if (value) "1" else "0"
                HaFormat.jsNumber(js(value)) == null -> js(value)
                else -> MultiEntityRowFormat.number(value)
            } + end
            v.attribute != null -> if (value == null) HaText.ui("state.default.unknown") else breakable(HaStateDisplay.attributeValue(s, v.attribute, value, haConfig, translateOptionsList = true))
            v.hasUnit && value != null && MultiEntityRowFormat.finite(value) != null -> {
                val digits = HaDisplay.displayPrecision(s.entityId)
                MultiEntityRowFormat.number(value, digits, digits) + end
            }
            v.hasUnit -> s.plainState() + end
            v.blankAttribute -> breakable(s.copy(attributes = s.attributes - "unit_of_measurement").plainState())
            else -> breakable(s.plainState())
        }

        /** `breakablePercent`: a line may break between a number and its %, as it may at another unit's space. */
        private fun breakable(shown: String): String = shown.replaceFirst(PERCENT, "$1\u200b%")
        private val PERCENT = Regex("([0-9])%")

        internal fun js(v: Any): String = if (v is Number) EntityRowControls.jsNumberText(v.toDouble()) else v.toString()
    }
}

/** The card's own formats (`formatPipeline`, `formatNumber`, `secondsToDuration`): not Home Assistant's, so the unit stands after a space. */
internal object MultiEntityRowFormat {
    private val STEP = Regex("(precision|kilo|mega|milli)([0-9]+)?")
    private val PLAIN = setOf("brightness", "percent", "invert", "position", "celsius_to_fahrenheit", "fahrenheit_to_celsius")
    private val WORDS = setOf("upper", "lower", "capitalize", "title")
    private val DURATIONS = mapOf("duration" to 1.0, "duration-m" to 0.001, "duration-h" to 3600.0)

    /** `!isNaN(parseFloat(v)) && isFinite(v)`: [v] as a number, or null. */
    fun finite(v: Any?): Double? {
        val text = MultiEntityRowModel.js(v ?: return null)
        val whole = HaFormat.jsNumber(text)?.takeIf { it.isFinite() } ?: return null
        return if (AutoEntitiesFilter.jsParseFloat(text).isNaN()) null else whole
    }

    /** [value] in [format], with [unit] after it; null for a format the card has no rule for, which leaves the value to Home Assistant. */
    fun of(format: String, value: Any?, unit: String?): String? {
        val steps = format.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        fun end(u: String?) = if (u != null) " $u" else ""
        if (steps.isNotEmpty() && steps.all { it in PLAIN || STEP.matchEntire(it).let { m -> m != null && (m.groupValues[1] != "precision" || m.groupValues[2].isNotEmpty()) } }) {
            val raw = value ?: 0
            return finite(raw)?.let { piped(steps, raw, it, unit) } ?: (MultiEntityRowModel.js(raw) + end(unit))
        }
        if (listOf("precision", "kilo", "mega", "milli").any(format::startsWith)) return null
        if (format in WORDS) return words(format, value?.let(MultiEntityRowModel::js).orEmpty()) + end(unit)
        val raw = value ?: 0
        val n = finite(raw) ?: return MultiEntityRowModel.js(raw) + end(unit)
        DURATIONS[format]?.let { return HaStateDisplay.secondsToDuration(if (format == "duration-m") n / 1000 else n * it) ?: "0" }
        return MultiEntityRowModel.js(raw) + end(unit)
    }

    private fun piped(steps: List<String>, raw: Any, start: Double, unit: String?): String {
        var n = start
        var u = unit
        // The decimals a text carries stay through a step that doesn't scale it.
        var digits: Int? = (raw as? String)?.takeIf { '.' in it }?.substringAfter('.')?.substringBefore('.')?.length
        var most: Int? = null
        var asked = false
        fun cap(at: Int) { if (!asked) { digits = null; most = at } }
        for (step in steps) {
            val m = STEP.matchEntire(step)
            val given = m?.groupValues?.get(2)?.toIntOrNull()
            when (m?.groupValues?.get(1) ?: step) {
                "kilo" -> n /= 1_000.0
                "mega" -> n /= 1_000_000.0
                "milli" -> n /= 1.0 / 1_000
                "brightness" -> { n = floor(n / 255 * 100 + 0.5).let { if (it == 0.0 && n < 0) -0.0 else it }; u = "%"; cap(0) }
                "percent" -> { n *= 100; u = "%"; cap(2) }
                "invert" -> n = 0 - n
                "position" -> n = 100 - n
                "celsius_to_fahrenheit" -> { n = n * 1.8 + 32; cap(0) }
                "fahrenheit_to_celsius" -> { n = (n - 32) * 5 / 9; cap(1) }
            }
            if (m != null) if (given != null) { digits = given; most = null; asked = true } else cap(2)
        }
        return number(n, digits, digits ?: most) + if (u != null) " $u" else ""
    }

    /** `formatNumber`: a text keeps the decimals it has unless [least] and [most] say others; a number has two at most. */
    fun number(v: Any, least: Int? = null, most: Int? = null): String {
        val text = v as? String
        val locale = HaLocale.current
        if (locale.numberFormat == "none") return text ?: MultiEntityRowModel.js(rounded((v as Number).toDouble(), most ?: 2))
        val own = if (text != null && least == null && most == null) text.substringAfter('.', "").substringBefore('.').length else null
        // The card doesn't know the newest of Home Assistant's number formats, and takes the language's.
        val as4 = if (locale.numberFormat == "quote_decimal") locale.copy(numberFormat = "language") else locale
        return HaFormat.formatNumber(v, as4, HaFormat.NumberOptions(least ?: own, most ?: own ?: 2))
    }

    private fun rounded(n: Double, digits: Int): Double = 10.0.pow(digits).let { floor(n * it + 0.5) / it }

    private fun words(format: String, s: String): String {
        fun cap(w: String) = w.take(1).uppercase() + w.drop(1)
        return when (format) {
            "upper" -> s.uppercase()
            "lower" -> s.lowercase()
            "capitalize" -> cap(s)
            else -> Regex("\\S+").replace(s) { cap(it.value) }
        }
    }
}

private fun JSONObject.string(key: String): String? = (opt(key) as? String)?.ifEmpty { null }
