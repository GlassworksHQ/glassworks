/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaEntityName
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaTimestamp
import dev.glassworks.engine.vitro.model.jsTruthy
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

/**
 * January's ha-entity-content. A null result from a reader hides the line. A configured line
 * with no values stays present, since an attribute or registry name may appear on the next bind.
 */
internal class EntityContent private constructor(private val parts: List<Part>, private val timeFormat: String?) {
    private sealed interface Part
    private data class Name(val type: String? = null) : Part
    private data class Text(val raw: String) : Part {
        val first = raw.codePointAtOrNull()
        val last = raw.replace(invisibleEnding, "").codePointAtOrNull(last = true)
    }
    private data class Literal(val raw: String) : Part
    private data class Attribute(val key: String) : Part
    private object EntityId : Part
    private data class State(val variant: String = "state") : Part {
        val timestamp get() = variant == "last_changed" || variant == "last_updated"

        fun supported(domain: String) = when (variant) {
            "remaining_time" -> domain == "timer"
            "install_status" -> domain == "update"
            else -> true
        }
    }

    companion object {
        /**
         * tile-card-helpers.ts: an empty `primary` gives way to a `name`. Without one, ha-entity-content shows the entity's name
         * only for a missing `primary`: an explicit null hides the line. An empty `secondary` is the old options' or the
         * default line ([tileSecondary]), and an empty one of a row shows nothing ([rowSecondary]).
         */
        fun tilePrimary(raw: JSONObject): EntityContent? = when {
            !raw.isNull("primary") -> read(raw.opt("primary"), raw)
            raw.has("primary") && raw.isNull("name") -> null
            else -> legacyName(raw.opt("name"), raw)
        }

        fun tileSecondary(raw: JSONObject, domain: String): EntityContent? {
            if (!raw.isNull("secondary")) return read(raw.opt("secondary"), raw)
            if (jsTruthy(raw.opt("hide_state"))) return null
            val keys = HaStateDisplay.contentOf(raw.opt("state_content")) ?: HaStateDisplay.defaults(domain)
            return line(keys.ifEmpty { listOf("state") }.map(::legacyPart), raw)
        }

        /** entity-secondary-info-config.ts substitutes aliases only for a single legacy string. */
        fun rowSecondary(raw: JSONObject): EntityContent? {
            // entity-time-format-config.ts: `format` is the old name of `time_format`, which wins, empty too.
            val format = if (raw.has("time_format")) raw.opt("time_format") else raw.opt("format")
            if (raw.has("secondary")) return read(raw.opt("secondary"), raw, format)
            val info = when (val value = raw.opt("secondary_info")) {
                "", "none" -> return null
                "area" -> "area_name"
                "position" -> "current_position"
                "tilt-position" -> "current_tilt_position"
                "last-triggered" -> "last_triggered"
                else -> value
            }
            val keys = HaStateDisplay.contentOf(info) ?: return null
            val parts = keys.ifEmpty { listOf("state") }.flatMap {
                if (it != "name") listOf(legacyPart(it))
                else if (raw.isNull("name")) listOf(Name("device"), Name("entity"))
                else nameParts(raw.opt("name"))
            }
            return line(parts, raw, format)
        }

        private fun legacyPart(key: String): Part = when (key) {
            "state", "remaining_time", "install_status", "last_updated", "last_changed" -> State(key)
            "entity-id" -> EntityId
            "name" -> Name("entity")
            "device_name", "parent_device_name", "floor_name", "area_name" -> Name(key.removeSuffix("_name"))
            else -> Attribute(key)
        }

        private fun legacyName(value: Any?, raw: JSONObject): EntityContent? = when (value) {
            null, JSONObject.NULL -> line(listOf(Name()), raw)
            is String -> read(value, raw)
            else -> line(nameParts(value), raw)
        }

        private fun nameParts(value: Any?): List<Part> = when (value) {
            is JSONObject -> listOfNotNull(part(value, legacy = true))
            is JSONArray -> items(value, legacy = true)
            else -> listOf(Text(value.toString()))
        }

        private fun read(value: Any?, raw: JSONObject, format: Any? = raw.opt("time_format")): EntityContent? = when (value) {
            is String -> if (value.isEmpty()) null else line(listOf(Literal(value)), raw, format)
            is JSONArray -> line(items(value, legacy = false), raw, format)
            else -> null
        }

        private fun items(array: JSONArray, legacy: Boolean) =
            (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let { obj -> part(obj, legacy) } }

        private fun part(obj: JSONObject, legacy: Boolean): Part? {
            val type = obj.opt("type") as? String ?: return null
            if (type == "text") return (obj.opt("text") as? String)?.let(::Text)
            if (legacy) return Name(type)
            return when (type) {
                "name" -> (obj.opt("name") as? String)?.let(::Name)
                "attribute" -> (obj.opt("attribute") as? String)?.let(::Attribute)
                "state" -> State(obj.opt("state") as? String ?: "state")
                "entity_id" -> EntityId
                else -> null
            }
        }

        private fun line(parts: List<Part>, raw: JSONObject, format: Any? = raw.opt("time_format")): EntityContent? =
            if (parts.isEmpty()) null else EntityContent(parts, HaTimestamp.format(format))
    }

    private val hasDevice = parts.any { it is Name && it.type == "device" }

    fun display(s: EntityState, nowMs: Long, config: JSONObject): HaStateDisplay.Display {
        var tick: Long? = null
        fun ticks(ms: Long) { tick = tick?.let { minOf(it, ms) } ?: ms }
        fun name(type: String) = HaEntityName.format(JSONObject().put("type", type), s.entityId, s.friendlyName)
        fun value(part: Part): String? = when (part) {
            is Literal -> part.raw
            is Text -> part.raw.trim().ifEmpty { null }
            is Name -> if (part.type == null) HaDisplay.deviceEntityName(s.entityId) ?: s.friendlyName
                else name(part.type)?.takeUnless { it.isEmpty() || (hasDevice && part.type == "entity" && it == name("device")) }
            EntityId -> s.entityId
            is Attribute -> HaStateDisplay.attribute(s, part.key, nowMs, config, timeFormat, ::ticks)?.ifEmpty { null }
            is State -> when {
                !part.supported(s.domain) -> null
                part.variant == "last_changed" && s.lastChanged <= 0 -> null
                part.variant == "last_updated" && s.lastUpdated <= 0 -> null
                part.variant == "state" && timeFormat != null && s.isCalendarDate() ->
                    dateValue(s.state, timeFormat, nowMs, ::ticks) ?: s.plainState()
                part.variant == "state" || part.timestamp || part.variant == "remaining_time" || part.variant == "install_status" ->
                    HaStateDisplay.part(s, part.variant, nowMs, config, timeFormat, ::ticks)
                else -> null
            }
        }

        // resolveEntityContentParts inserts the state at the first missing attribute only when
        // every attribute is absent. A domain-specific state on the wrong domain counts as missing.
        val values = parts.map(::value)
        var firstMissing = -1
        for ((i, part) in parts.withIndex()) {
            if (part is State && part.timestamp) continue
            if (part !is Attribute && part !is State) continue
            if (values[i] != null || part is State && part.supported(s.domain)) {
                firstMissing = -1
                break
            }
            if (firstMissing < 0) firstMissing = i
        }
        val text = buildString {
            var previous: Part? = null
            for ((i, part) in parts.withIndex()) {
                val current = if (i == firstMissing) State() else part
                val shown = (if (i == firstMissing) value(current) else values[i]) ?: continue
                previous?.let { append(separator(it, current)) }
                append(shown)
                previous = current
            }
        }
        return HaStateDisplay.Display(text, tick)
    }

    private fun EntityState.isCalendarDate(): Boolean = when (domain) {
        "date" -> true
        "sensor" -> deviceClass == "date"
        "input_datetime" -> attributes["has_date"] == true && attributes["has_time"] == false
        else -> false
    }

    /** January's hui-timestamp-display uses the profile's calendar day, not an elapsed duration. */
    private fun dateValue(text: String, format: String, now: Long, ticks: (Long) -> Unit): String? {
        if (text.length != 10) return null
        val date = HaStateDisplay.jsDate(text) ?: return null
        val type = format.substringBefore('\n')
        val style = format.substringAfter('\n', "long")
        if (type != "relative") return HaFormat.calendarDate(date, type != "date" || style == "short")
        val zone = HaLocale.timeZone()
        val today = (now + zone.getOffset(now)).floorDiv(86_400_000L) * 86_400_000L
        val midnight = Calendar.getInstance(zone).apply {
            timeInMillis = now
            add(Calendar.DATE, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        ticks(midnight.timeInMillis - now)
        val locale = HaLocale.current
        val (count, unit) = if (date == today) 0L to "day" else HaFormat.selectUnit(date, today, locale, TimeZone.getTimeZone("UTC"))
        return HaFormat.capitalize(HaIntl.of(locale.language).relativeTime(count, unit, style))
    }

    /** format_entity_content.ts examines the untrimmed edges, including supplementary symbols. */
    private fun separator(left: Part, right: Part): String {
        val before = (left as? Text)?.last.orEmpty()
        val after = (right as? Text)?.first.orEmpty()
        if ((before.isNotEmpty() && before in "([{«“‘") || (after.isNotEmpty() && after in ",.:;!?%)]}»”’")) return ""
        if (signOrSpace.matches(before) || signOrSpace.matches(after)) return " "
        if ((left is Name || left is Text) && (right is Name || right is Text)) return " "
        return HaStateDisplay.SEPARATOR
    }
}

private val invisibleEnding = Regex("[\\p{M}\\u200D]+$")
private val signOrSpace = Regex("[\\p{P}\\p{S}\\s\\p{Z}\\uFEFF]")

private fun String.codePointAtOrNull(last: Boolean = false): String? = when {
    isEmpty() -> null
    last -> substring(Character.offsetByCodePoints(this, length, -1))
    else -> substring(0, Character.offsetByCodePoints(this, 0, 1))
}
