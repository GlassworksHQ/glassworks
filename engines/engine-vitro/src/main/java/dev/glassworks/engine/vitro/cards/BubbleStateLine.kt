/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaEntityName
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import kotlin.math.abs
import kotlin.math.floor
import dev.glassworks.engine.vitro.model.text
import org.json.JSONArray
import org.json.JSONObject

/**
 * Bubble's state line (`resolveStateContent` and `renderStateLine` with `capitalizeTimes`): an explicit list, the legacy keys
 * (`show_state`, `show_attribute` with `attribute`, `show_last_changed`, `show_last_updated`), or a `state` button's
 * domain default, each part as HA formats it, joined by " • ".
 */
internal object BubbleStateLine {
    private val DEFAULT_CONTENT = mapOf(
        "climate" to listOf("state", "current_temperature"),
        "cover" to listOf("state", "current_position"),
        "fan" to listOf("percentage"),
        "humidifier" to listOf("state", "current_humidity"),
        "light" to listOf("brightness"),
        "timer" to listOf("remaining_time"),
        "update" to listOf("install_status"),
        "valve" to listOf("state", "current_position"),
    )
    private val HIDDEN_ZERO = mapOf(
        "valve" to setOf("current_position"), "cover" to setOf("current_position"),
        "fan" to setOf("percentage"), "light" to setOf("brightness"),
    )
    /** `TIMESTAMP_DOMAIN_CONTENTS`: attributes that are a moment, and read as a time ago or ahead. */
    private val TIMESTAMP_DOMAIN_CONTENTS = mapOf(
        "calendar" to setOf("start_time", "end_time"), "input_datetime" to setOf("timestamp"),
        "sun" to setOf("next_dawn", "next_dusk", "next_midnight", "next_noon", "next_rising", "next_setting"),
    )

    /**
     * Whether a line of [content] changes by itself: a time that ages, or a running timer. By what was asked for, as
     * Bubble's own beat goes (`showsTimer`): a countdown that only stands in for content that gave nothing stands still.
     */
    fun ages(s: EntityState, content: List<String>): Boolean = content.any { item ->
        // stateContentTimestamps skips missing dates. The store uses zero for an absent entity timestamp.
        when (item) {
            "last_changed" -> s.lastChanged > 0
            "last_updated" -> s.lastUpdated > 0
            "last_triggered" -> !missing(s.attributes[item])
            "state", "remaining_time" -> s.domain == "timer" && s.state == "active"
            else -> TIMESTAMP_DOMAIN_CONTENTS[s.domain]?.contains(item) == true && !missing(s.attributes[item])
        }
    }

    private val LEGACY_KEYS = listOf("show_state", "show_attribute", "attribute", "show_last_changed", "show_last_updated")
    private val ALIASES = mapOf("last-changed" to "last_changed", "last-updated" to "last_updated", "last-triggered" to "last_triggered")
    const val SEPARATOR = " • "

    /** normalizeStateContent: an absent or null value leaves the old keys in charge. An empty list hides the line. */
    private fun explicit(raw: JSONObject): List<String>? {
        if (raw.isNull("state_content")) return null
        val given = raw.opt("state_content")
        val items = if (given is JSONArray) (0 until given.length()).map { given.opt(it) } else listOf(given)
        return items.filterIsInstance<String>().map { it.trim() }.filter { it.isNotEmpty() }.map { ALIASES[it] ?: it }
    }

    fun content(raw: JSONObject, buttonType: String, eid: String?): List<String>? {
        explicit(raw)?.let { return it }
        val stateButton = buttonType == "state"
        // A blank one is none (`??`), though it's there for [LEGACY_KEYS].
        fun shows(key: String) = if (raw.isNull(key)) stateButton else raw.optBoolean(key)
        if (LEGACY_KEYS.any { raw.has(it) }) {
            val showState = shows("show_state")
            val showAttribute = shows("show_attribute")
            val showLastChanged = raw.optBoolean("show_last_changed", false)
            val showLastUpdated = raw.optBoolean("show_last_updated", false)
            if (!showState && !showAttribute && !showLastChanged && !showLastUpdated) return null
            val out = ArrayList<String>()
            if (showState) out += "state"
            val attribute = raw.text("attribute")?.trim().orEmpty()
            if (showAttribute && attribute.isNotEmpty()) out += attribute
            if (showLastChanged) out += "last_changed"
            if (showLastUpdated) out += "last_updated"
            return out
        }
        if (!stateButton) return null
        return DEFAULT_CONTENT[eid?.substringBefore('.', "")] ?: listOf("state")
    }

    /**
     * A sub-button's (`resolveStateContent(subButton, 'sub_button')`): its `state_content`, else the older keys, whose
     * times come before the attribute here; null shows no state.
     */
    fun subContent(raw: JSONObject): List<String>? {
        explicit(raw)?.let { return it }
        val out = ArrayList<String>()
        if (raw.optBoolean("show_state", false)) out += "state"
        if (raw.optBoolean("show_last_changed", false)) out += "last_changed"
        if (raw.optBoolean("show_last_updated", false)) out += "last_updated"
        val attribute = raw.text("attribute")?.trim().orEmpty()
        if (raw.optBoolean("show_attribute", false)) { if (attribute.isNotEmpty()) out += attribute } else if (out.isEmpty()) return null
        return out
    }

    fun render(
        s: EntityState?, content: List<String>, now: Long, haConfig: JSONObject,
        entityId: String? = s?.entityId, answers: Map<String, String> = emptyMap(),
    ): String = parts(s, content, now, haConfig, entityId = entityId, answers = answers).joinToString(SEPARATOR)

    /** renderStateLine: only a sub-button supplies a name. The ID is available even before its state arrives. */
    fun parts(
        s: EntityState?, content: List<String>, now: Long, haConfig: JSONObject,
        capitalTimes: Boolean = true, name: String = "", entityId: String? = s?.entityId,
        answers: Map<String, String> = emptyMap(),
    ): List<String> {
        if (content.isEmpty()) return emptyList()
        val parts = content.mapNotNull {
            when {
                it == "name" -> name
                it == "entity-id" -> entityId
                it in answers -> answers[it]
                s == null -> null
                else -> item(s, it, now, haConfig, capitalTimes)
            }?.takeIf(String::isNotEmpty)
        }
        return if (parts.isEmpty() && s != null) listOf(item(s, "state", now, haConfig, capitalTimes)) else parts
    }

    private fun missing(v: Any?): Boolean = v == null || v == JSONObject.NULL || v == "" || v == "unknown" || v == "unavailable"

    private fun item(s: EntityState, item: String, now: Long, haConfig: JSONObject, capitalTimes: Boolean): String {
        fun time(ms: Long) = relativeTime(ms, now).let { if (capitalTimes) HaFormat.capitalize(it) else it }
        if (item == "state") return if (s.domain == "timer") timer(s, now) else HaStateDisplay.formatEntityState(s)
        if (item == "device_name" || item == "area_name" || item == "floor_name") {
            val type = item.removeSuffix("_name")
            return HaEntityName.format(JSONObject().put("type", type), s.entityId, s.friendlyName).orEmpty()
        }
        if (item == "remaining_time" && s.domain == "timer") return timer(s, now)
        if (item == "install_status") return HaStateDisplay.formatEntityState(s)
        if (item == "last_changed" || item == "last_updated") {
            val sec = if (item == "last_changed") s.lastChanged else s.lastUpdated
            return if (sec > 0.0) time((sec * 1000).toLong()) else ""
        }
        if (item == "last_triggered") {
            val v = s.attributes["last_triggered"]
            if (missing(v)) return ""
            val ms = dev.glassworks.engine.vitro.data.jsDateMs(v.toString()) ?: return ""
            return time(ms)
        }
        val v = s.attributes[item]
        if (missing(v)) return ""
        if (TIMESTAMP_DOMAIN_CONTENTS[s.domain]?.contains(item) == true) {
            // Midnight in an input_datetime without a date, which `formatDateTime` takes for none.
            if ((v as? Number)?.toDouble() == 0.0) return ""
            // An input_datetime's is in seconds.
            val ms = (v as? Number)?.let { if (item == "timestamp") (it.toDouble() * 1000).toLong() else it.toLong() } ?: dev.glassworks.engine.vitro.data.jsDateMs(v.toString()) ?: return ""
            return time(ms)
        }
        if (HIDDEN_ZERO[s.domain]?.contains(item) == true && (v as? Number)?.toDouble() == 0.0) return ""
        return HaStateDisplay.attributeValue(s, item, v!!, haConfig)
    }

    /** `computeDisplayTimer`: "1:02:03", "4:05" or "0:32", the state's word while idle and at 0, both while paused. */
    private fun timer(s: EntityState, now: Long): String {
        val left = timeRemaining(s, now)
        if (s.state == "idle" || left == 0.0) return HaStateDisplay.formatEntityState(s)
        val total = floor(left?.takeUnless { it.isNaN() } ?: 0.0).toLong()
        fun two(n: Long) = n.toString().padStart(2, '0')
        val (h, m, sec) = Triple(total / 3600, total % 3600 / 60, total % 60)
        val text = if (h > 0) "$h:${two(m)}:${two(sec)}" else "$m:${two(sec)}"
        return if (s.state == "paused") "$text (${HaStateDisplay.formatEntityState(s)})" else text
    }

    /** `timerTimeRemaining`, s: to `finishes_at` while it runs, else its `remaining`; null without one. */
    private fun timeRemaining(s: EntityState, now: Long): Double? {
        val remaining = s.attributes["remaining"]?.takeUnless { it == "" || it == 0 || it == JSONObject.NULL } ?: return null
        val finishes = s.attributes["finishes_at"]?.toString()?.takeIf { s.state == "active" && it.isNotEmpty() }
        if (finishes != null) return dev.glassworks.engine.vitro.data.jsDateMs(finishes)?.let { maxOf((it - now) / 1000.0, 0.0) } ?: Double.NaN
        if (remaining is Number) return remaining.toDouble()
        val text = remaining.toString()
        ISO_DURATION.find(text)?.let { m -> return m.groupValues.drop(1).map { it.toDoubleOrNull() ?: 0.0 }.let { (h, min, sec) -> h * 3600 + min * 60 + sec } }
        val parts = text.split(':').map { it.trim().takeWhile(Char::isDigit).toDoubleOrNull() ?: Double.NaN }
        return when (parts.size) { 3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]; 2 -> parts[0] * 60 + parts[1]; else -> 0.0 }
    }
    private val ISO_DURATION = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""")

    /**
     * Bubble's `formatDateTime`: seconds up to a minute (one more than elapsed), then minutes, hours, days, weeks,
     * 30-day months and 365-day years, each rounded, through `Intl.RelativeTimeFormat` with `numeric: "auto"`.
     */
    fun relativeTime(ms: Long, now: Long): String {
        val diff = floor((now - ms) / 1000.0).toLong()
        val future = diff < 0
        val age = abs(diff)
        val (unit, value) = when {
            age < 60 -> "second" to age + 1
            age < 3_600 -> "minute" to jsRound(age / 60.0)
            age < 86_400 -> "hour" to jsRound(age / 3_600.0)
            age < 7 * 86_400 -> "day" to jsRound(age / 86_400.0)
            age < 30 * 86_400 -> "week" to jsRound(age / (7 * 86_400.0))
            age < 365 * 86_400 -> "month" to jsRound(age / (30 * 86_400.0))
            else -> "year" to jsRound(age / (365 * 86_400.0))
        }
        val signed = if (future) -value else value
        return HaIntl.of(HaLocale.current.language).relativeTime(-signed, unit)
    }

    private fun jsRound(v: Double): Long = floor(v + 0.5).toLong()
}
