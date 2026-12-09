/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaEntityName
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * HA's `stateActive` (frontend 20261125.1, `common/entity/state_active.ts`): whether an entity's state counts as on
 * for its domain, which a tile's color and its features follow.
 */
internal object HaStateActive {
    /** HA's `TIMESTAMP_STATE_DOMAINS` (`common/const.ts`): domains whose state is the time of their last event. */
    val TIMESTAMP_STATE_DOMAINS = setOf(
        "ai_task", "button", "conversation", "event", "image", "infrared", "input_button", "notify", "radio_frequency",
        "scene", "stt", "tag", "tts", "wake_word", "datetime",
    )

    fun of(s: EntityState, state: String = s.state): Boolean {
        val domain = s.domain
        if (domain in TIMESTAMP_STATE_DOMAINS) return state != "unavailable"
        if (state == "unavailable" || state == "unknown") return false
        if (state == "off" && domain != "alert") return false
        return when (domain) {
            "alarm_control_panel" -> state != "disarmed"
            "alert" -> state != "idle"
            "cover", "valve" -> state != "closed"
            "device_tracker", "person" -> state != "not_home"
            "lawn_mower" -> state !in setOf("docked", "paused", "idle")
            "lock" -> state != "locked"
            "media_player" -> state != "standby"
            "vacuum" -> state !in setOf("idle", "docked", "paused")
            "plant" -> state == "problem"
            "group" -> state in setOf("on", "home", "open", "locked", "problem")
            "timer" -> state == "active"
            // HA 2026.12's timer list: its state is the number of timers running.
            "timer_list" -> state != "0"
            "camera" -> state in setOf("streaming", "recording")
            else -> true
        }
    }
}

/**
 * HA's `<state-display>` (frontend 20261125.1, `state-display/state-display.ts`) as a tile draws it: the `state_content`
 * parts (or the domain's default ones), each formatted as HA formats it, joined by " · ". [text] is what it shows at
 * [nowMs]; [tickMs] is how soon it changes on its own (a relative time, a running timer), or null.
 */
internal object HaStateDisplay {
    const val SEPARATOR = " · "

    /** HA's `DEFAULT_STATE_CONTENT_DOMAINS`. */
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

    /** HA's `HIDDEN_ZERO_ATTRIBUTES_DOMAINS`: attributes left out while they're 0. */
    private val HIDDEN_ZERO = mapOf(
        "valve" to setOf("current_position"), "cover" to setOf("current_position"),
        "fan" to setOf("percentage"), "light" to setOf("brightness"),
    )

    /** HA's `NAME_CONTENT_TYPES`: entity/device/area/floor name parts resolved via `formatEntityName`. */
    private val NAME_CONTENT_TYPES = mapOf(
        "device_name" to "device",
        "parent_device_name" to "parent_device",
        "area_name" to "area",
        "floor_name" to "floor",
    )

    private val TIMESTAMP_STATE_PROPS = setOf("last_updated", "last_changed")
    private val TIMESTAMP_CONTENTS = TIMESTAMP_STATE_PROPS + "last_triggered"
    private val TIMESTAMP_DOMAIN_CONTENTS = mapOf(
        "calendar" to setOf("start_time", "end_time"),
        "input_datetime" to setOf("timestamp"),
        "sun" to setOf("next_dawn", "next_dusk", "next_midnight", "next_noon", "next_rising", "next_setting"),
    )

    /** HA's `SENSOR_TIMESTAMP_DEVICE_CLASSES`. */
    private val SENSOR_TIMESTAMP_DEVICE_CLASSES = setOf("timestamp", "uptime")

    class Display(val text: String, val tickMs: Long?)

    /**
     * The contents a `state_content` config value names, as HA normalizes them (`last-changed` is `last_changed`),
     * or null when it names none (the domain's default then).
     */
    fun contentOf(raw: Any?): List<String>? = when (raw) {
        null, JSONObject.NULL -> null
        is JSONArray -> (0 until raw.length()).mapNotNull { raw.opt(it)?.takeUnless { v -> v == JSONObject.NULL }?.toString() }.map(::normalize)
        else -> listOf(normalize(raw.toString()))
    }

    private fun normalize(s: String) = when (s) {
        "last-updated" -> "last_updated"
        "last-changed" -> "last_changed"
        else -> s
    }

    /**
     * What `<state-display .content=[content]>` shows for [s] at [nowMs]; with [dashUnavailable] (a heading badge's
     * `dash-unavailable`) an unavailable or unknown state is "—", and [name] is what the `name` content shows.
     */
    fun of(
        s: EntityState,
        content: List<String>?,
        nowMs: Long,
        config: JSONObject,
        dashUnavailable: Boolean = false,
        name: String? = null,
        timeFormat: String? = null,
    ): Display {
        val contents = content ?: DEFAULT_CONTENT[s.domain] ?: listOf("state")
        var tick: Long? = null
        fun ticks(ms: Long) { tick = tick?.let { minOf(it, ms) } ?: ms }
        val values = contents.mapNotNull { c ->
            when {
                c == "state" && dashUnavailable && (s.state == "unavailable" || s.state == "unknown") -> "—"
                c == "name" && !name.isNullOrEmpty() -> name
                else -> part(s, c, nowMs, config, timeFormat, ::ticks)
            }?.takeIf { v -> v.isNotEmpty() }
        }
        if (values.isEmpty()) return Display(formatEntityState(s), null)
        return Display(values.joinToString(SEPARATOR), tick)
    }

    /** HA's `formatEntityState`: the translated state, numbers in the user's format with their unit. */
    fun formatEntityState(s: EntityState): String = s.plainState()

    private fun part(
        s: EntityState,
        content: String,
        nowMs: Long,
        config: JSONObject,
        timeFormat: String?,
        ticks: (Long) -> Unit,
    ): String? {
        val domain = s.domain
        if (content == "state") {
            val noValue = s.state == "unavailable" || s.state == "unknown"
            if ((s.deviceClass in SENSOR_TIMESTAMP_DEVICE_CLASSES || domain in HaStateActive.TIMESTAMP_STATE_DOMAINS) && !noValue) {
                val fmt = timeFormat ?: if (s.deviceClass == "uptime") "total" else "relative"
                return formatTimestamp(jsDate(s.state), fmt, nowMs, ticks)
            }
            return formatEntityState(s)
        }
        if (content == "entity-id") return s.entityId
        NAME_CONTENT_TYPES[content]?.let { nameType ->
            return HaEntityName.format(JSONObject().put("type", nameType), s.entityId, s.friendlyName)?.takeIf { it.isNotEmpty() }
        }

        var ts: Long? = null
        var hasTs = false
        when {
            content in TIMESTAMP_STATE_PROPS -> {
                val sec = if (content == "last_changed") s.lastChanged else s.lastUpdated
                if (sec > 0.0) { ts = (sec * 1000).roundToLong(); hasTs = true }
            }
            domain == "input_datetime" && content == "timestamp" -> {
                val v = s.attributes["timestamp"]
                // `timestamp * 1000`: NaN (no timestamp) isn't a time, 0 is.
                if (v is Number) { ts = (v.toDouble() * 1000).roundToLong(); hasTs = true }
            }
            content in TIMESTAMP_CONTENTS || TIMESTAMP_DOMAIN_CONTENTS[domain]?.contains(content) == true -> {
                when (val v = s.attributes[content]) {
                    null -> Unit
                    is Number -> { ts = v.toLong(); hasTs = true }
                    is String -> if (v.isNotEmpty()) { ts = jsDate(v); hasTs = true }
                    else -> { ts = null; hasTs = true }
                }
            }
        }
        if (hasTs) return formatTimestamp(ts, timeFormat ?: "relative", nowMs, ticks)
        // HA 2026.12 shows a timer's `finishes_at` as a date and time (`TIMESTAMP_DOMAIN_CONTENTS`' `datetime` format,
        // under the card's `time_format` when it has one: `this.timeFormat || domainContent.format`); before, as any
        // other attribute.
        if (domain == "timer" && content == "finishes_at" && HaRelease.has(HaChange.TIMER_FINISHES_AT, config)) {
            fun shown(ms: Long?) = if (timeFormat != null) formatTimestamp(ms, timeFormat, nowMs, ticks) else dateTime(ms)
            when (val v = s.attributes[content]) {
                null -> Unit
                is String -> if (v.isNotEmpty()) return shown(jsDate(v))
                is Number -> return shown(v.toLong())
                else -> return shown(null)
            }
        }

        if (content == "remaining_time" && domain == "timer") return timerDisplay(s, nowMs, ticks)
        if (content == "install_status" && domain == "update") return updateDisplay(s)

        val attribute = s.attributes[content] ?: return null
        if (HIDDEN_ZERO[domain]?.contains(content) == true && isFalsy(attribute)) return null
        return attributeValue(s, content, attribute, config)
    }

    /** JavaScript truthiness for an attribute value: 0, "" and false hide a zero-hidden attribute. */
    private fun isFalsy(v: Any?): Boolean = when (v) {
        null -> true
        is Number -> v.toDouble() == 0.0 || v.toDouble().isNaN()
        is String -> v.isEmpty()
        is Boolean -> !v
        else -> false
    }

    /**
     * `<hui-timestamp-display capitalize>` with [format] (`relative`, `total`, `date`, `time`, `datetime`):
     * "5 minutes ago", counting on every second for `relative`/`total`; HA's "Invalid date" for a time it can't read.
     */
    internal fun formatTimestamp(ms: Long?, format: String?, nowMs: Long, ticks: (Long) -> Unit): String {
        if (ms == null) return HaText.ui("ui.panel.lovelace.components.timestamp-display.invalid")
        val fmt = format ?: "relative"
        if (fmt == "relative" || fmt == "total") ticks(1_000L)
        return timestampText(ms, fmt, nowMs)
    }

    /**
     * `<hui-timestamp-display capitalize>` for [ms] in [format]: `relative` and `total` counted from [nowMs] and
     * capitalized, `date`, `time` and `datetime` as HA's formatters write them, HA's "Invalid display format" else.
     */
    fun timestampText(ms: Long, format: String, nowMs: Long): String = when (format) {
        "relative" -> HaFormat.capitalize(HaFormat.relativeTime(ms, nowMs))
        "total" -> HaFormat.capitalize(HaFormat.relativeTime(nowMs, ms, includeTense = false))
        "date" -> HaFormat.formatDate(ms)
        "time" -> HaFormat.formatTime(ms)
        "datetime" -> HaFormat.formatDateTime(ms)
        else -> HaText.ui("ui.panel.lovelace.components.timestamp-display.invalid_format").ifEmpty { "Invalid display format" }
    }

    /** `<hui-timestamp-display format="datetime" capitalize>`: the date and time; HA's "Invalid date" for none. */
    private fun dateTime(ms: Long?): String {
        if (ms == null) return HaText.ui("ui.panel.lovelace.components.timestamp-display.invalid")
        return HaFormat.capitalize(HaFormat.formatDateTime(ms))
    }

    /** `new Date(text)` for the ISO forms HA sends, in milliseconds; null when it isn't one. */
    internal fun jsDate(text: String): Long? {
        EntityStore.parseIsoEpochSeconds(text)?.let { return (it * 1000).roundToLong() }
        // A date alone is midnight UTC, as JavaScript reads it.
        if (DATE_ONLY.matches(text)) EntityStore.parseIsoEpochSeconds("${text}T00:00:00Z")?.let { return (it * 1000).roundToLong() }
        return null
    }

    /** HA's `timerTimeRemaining`: `remaining` while idle or paused, the time to `finishes_at` while active. */
    fun timerRemaining(s: EntityState, nowMs: Long): Double? {
        val remaining = s.attributes["remaining"] as? String
        if (remaining.isNullOrEmpty()) return null
        var left = durationToSeconds(remaining)
        if (s.state == "active") {
            val finishes = (s.attributes["finishes_at"] as? String)?.let { EntityStore.parseIsoEpochSeconds(it) }
            left = if (finishes == null) Double.NaN else max((finishes * 1000 - nowMs) / 1000.0, 0.0)
        }
        return left
    }

    /**
     * HA's `computeDisplayTimer` on the live remaining time: "4:32" (h:mm:ss, m:ss, or seconds alone), the state's own
     * word while idle or at 0, "(Paused)" after a paused timer's time. An active timer counts down every second.
     */
    fun timerDisplay(s: EntityState, nowMs: Long, ticks: (Long) -> Unit): String {
        val left = timerRemaining(s, nowMs)
        if (s.state == "active") ticks(1_000L)
        if (s.state == "idle" || left == 0.0) return formatEntityState(s)
        // `secondsToDuration(timeRemaining || 0) || "0"`: NaN and undefined count as 0.
        val d = if (left == null || left.isNaN()) 0.0 else left
        var display = secondsToDuration(d) ?: "0"
        if (s.state == "paused") display = "$display (${formatEntityState(s)})"
        return display
    }

    /** HA's `secondsToDuration`. */
    fun secondsToDuration(d: Double): String? {
        val h = floor(d / 3600).toLong()
        val m = floor((d % 3600) / 60).toLong()
        val s = floor((d % 3600) % 60).toLong()
        fun pad(n: Long) = if (n < 10) "0$n" else "$n"
        return when {
            h > 0 -> "$h:${pad(m)}:${pad(s)}"
            m > 0 -> "$m:${pad(s)}"
            s > 0 -> "$s"
            else -> null
        }
    }

    /** HA's `durationToSeconds` ("0:04:30" -> 270): hours, minutes and seconds, a fraction kept. */
    private fun durationToSeconds(duration: String): Double {
        val parts = duration.split(":").map { it.trim().toDoubleOrNull() ?: Double.NaN }
        if (parts.size < 3) return Double.NaN
        return parts[0] * 3600 + parts[1] * 60 + parts[2]
    }

    /**
     * HA's `computeUpdateStateDisplay`: "Installing (40%)" or "Installing" while an install runs, the skipped version
     * when the latest one was skipped, else the state.
     */
    internal fun updateDisplay(s: EntityState): String {
        val a = s.attributes
        val inProgress = a["in_progress"].let { it != null && !isFalsy(it) }
        val supportsProgress = ((a["supported_features"] as? Number)?.toLong() ?: 0L) and UPDATE_PROGRESS != 0L
        if (inProgress) {
            val pct = a["update_percentage"]
            if (supportsProgress && pct == null) return HaText.ui("ui.card.update.preparing")
            if (supportsProgress) {
                val digits = (a["display_precision"] as? Number)?.toInt()
                return HaText.ui("ui.card.update.installing_with_progress", "progress" to
                    HaFormat.formatNumber(pct, HaLocale.current, HaFormat.NumberOptions(digits, digits)))
            }
            return HaText.ui("ui.card.update.installing")
        }
        if (s.state == "off") {
            val latest = a["latest_version"]
            if (latest != null && !isFalsy(latest) && a["skipped_version"] == latest) return latest.toString()
        }
        return formatEntityState(s)
    }

    /** HA's `computeAttributeValueDisplay` for a value that isn't null. */
    fun attributeValue(
        s: EntityState,
        attribute: String,
        value: Any,
        config: JSONObject,
        hideUnit: Boolean = false,
        translateOptionsList: Boolean = false,
    ): String {
        val (text, unit) = attributeValueParts(s, attribute, value, config, translateOptionsList)
        return if (hideUnit || unit.isEmpty()) text else text + HaFormat.blankBeforeUnit(unit, HaLocale.current) + unit
    }

    /**
     * HA's `computeAttributeValueToParts` for a value that isn't null, as (the value, its unit or ""): a number's unit
     * is a part of its own, which `valueFromParts` leaves out and `unitFromParts` reads.
     */
    fun attributeValueParts(
        s: EntityState,
        attribute: String,
        value: Any,
        config: JSONObject,
        translateOptionsList: Boolean = false,
    ): Pair<String, String> {
        val domain = s.domain
        // A string `device_class`: the integration's translated name for the class
        // (`component.<domain>.entity_component.<class>.name`), when HA has one; else as any other string.
        if (attribute == "device_class" && value is String) HaDisplay.deviceClassName(domain, value)?.let { return it to "" }
        if (value is Number) {
            val v = value.toDouble()
            val formatted = when {
                domain == "light" && attribute == "brightness" -> jsRound(v / 255 * 100).toString()
                domain == "media_player" && attribute == "volume_level" -> jsRound(v * 100).toString()
                domain == "media_player" && attribute == "media_duration" -> durationDigital(v)
                domain == "input_datetime" && attribute == "year" -> jsString(v)
                else -> HaFormat.formatNumber(value, HaLocale.current)
            }
            val unitSystem = config.optJSONObject("unit_system")
            val unit = when {
                domain == "weather" -> weatherUnit(s, attribute, unitSystem)
                attribute in TEMPERATURE_ATTRIBUTES -> unitSystem?.optString("temperature", "")
                else -> DOMAIN_ATTRIBUTES_UNITS[domain]?.get(attribute)
            }?.takeIf { it.isNotEmpty() }
            return formatted to unit.orEmpty()
        }
        if (value is String && DATE_START.containsMatchIn(value)) {
            if (TIMESTAMP.matches(value)) {
                jsDate(value)?.let { return HaFormat.formatDateTimeWithSeconds(it) to "" }
            }
            if (DATE_ONLY.matches(value)) {
                // A date alone is the same calendar day anywhere: midnight on the panel's clock, shown there.
                val parts = value.split('-').map { it.toInt() }
                val cal = Calendar.getInstance(HaLocale.deviceTimeZone()).apply {
                    clear(); set(parts[0], parts[1] - 1, parts[2], 0, 0, 0)
                }
                return HaFormat.formatDate(cal.timeInMillis, HaLocale.current.copy(timeZone = "local")) to ""
            }
            jsDate(value)?.let { return HaFormat.formatDate(it) to "" }
        }
        if (value is Map<*, *> || (value is List<*> && value.any { it is Map<*, *> || it is List<*> })) {
            return jsonStringify(value) to ""
        }
        if (value is List<*>) {
            val valueAttr = if (translateOptionsList) DOMAIN_VALUE_ATTRIBUTES[domain]?.get(attribute) else null
            return value.joinToString(", ") { item ->
                when {
                    item == null -> HaText.ui("state.default.unknown")
                    valueAttr == "_" -> formatEntityState(s.copy(state = item.toString()))
                    valueAttr != null -> attributeValue(s, valueAttr, item, config)
                    else -> attributeValue(s, attribute, item, config)
                }
            } to ""
        }
        val text = jsString(value)
        return (HaDisplay.attributeLabel(s, attribute, text, HaRelease.has(HaChange.GROUP_ATTRIBUTE_VALUES, config)) ?: text) to ""
    }

    /** HA's `formatDurationDigital` for whole hours, minutes and seconds: "1:02:03" or "2:03". */
    private fun durationDigital(v: Double): String {
        val h = floor(v / 3600).toLong()
        val m = floor((v % 3600) / 60).toLong()
        val s = v % 60
        val sec = HaFormat.formatNumber(s, HaLocale.current, HaFormat.NumberOptions(maximumFractionDigits = 0)).padStart(2, '0')
        return if (h > 0) "$h:${m.toString().padStart(2, '0')}:$sec" else "$m:$sec"
    }

    /** HA's `getWeatherUnit`. */
    private fun weatherUnit(s: EntityState, measure: String, unitSystem: JSONObject?): String {
        val length = unitSystem?.optString("length", "").orEmpty()
        fun attr(k: String) = (s.attributes[k] as? String)?.takeIf { it.isNotEmpty() }
        return when (measure) {
            "visibility" -> attr("visibility_unit") ?: length
            "precipitation" -> attr("precipitation_unit") ?: if (length == "km") "mm" else "in"
            "pressure" -> attr("pressure_unit") ?: if (length == "km") "hPa" else "inHg"
            "apparent_temperature", "dew_point", "temperature", "templow" ->
                attr("temperature_unit") ?: unitSystem?.optString("temperature", "").orEmpty()
            "wind_gust_speed", "wind_speed" -> attr("wind_speed_unit") ?: "$length/h"
            "cloud_coverage", "humidity", "precipitation_probability" -> "%"
            else -> unitSystem?.optString(measure, "").orEmpty()
        }
    }

    /** JavaScript's `String(value)` for a scalar. */
    private fun jsString(v: Any): String = when (v) {
        is Double -> if (v == floor(v) && !v.isInfinite() && kotlin.math.abs(v) < 1e21) v.toLong().toString() else v.toString()
        is Float -> jsString(v.toDouble())
        else -> v.toString()
    }

    /** `JSON.stringify` of an attribute's object or list, keys in their order. */
    private fun jsonStringify(v: Any?): String = when (v) {
        null -> "null"
        is Map<*, *> -> v.entries.joinToString(",", "{", "}") { (k, x) -> JSONObject.quote(k.toString()) + ":" + jsonStringify(x) }
        is List<*> -> v.joinToString(",", "[", "]") { jsonStringify(it) }
        is String -> JSONObject.quote(v)
        is Number -> jsString(v)
        else -> v.toString()
    }

    /** JavaScript's `Math.round`: halves go up. */
    private fun jsRound(v: Double): Long = floor(v + 0.5).toLong()

    /** HA's `TEMPERATURE_ATTRIBUTES`. */
    private val TEMPERATURE_ATTRIBUTES = setOf(
        "temperature", "current_temperature", "target_temperature", "target_temp_temp", "target_temp_high",
        "target_temp_low", "target_temp_step", "min_temp", "max_temp",
    )

    /** HA's `DOMAIN_ATTRIBUTES_UNITS`. */
    private val DOMAIN_ATTRIBUTES_UNITS: Map<String, Map<String, String>> = mapOf(
        "climate" to listOf("humidity", "current_humidity", "target_humidity_low", "target_humidity_high", "target_humidity_step",
            "min_humidity", "max_humidity").associateWith { "%" },
        "cover" to mapOf("current_position" to "%", "current_tilt_position" to "%"),
        "fan" to mapOf("percentage" to "%"),
        "humidifier" to listOf("humidity", "current_humidity", "min_humidity", "max_humidity", "target_humidity_step").associateWith { "%" },
        "light" to mapOf("color_temp" to "mired", "max_mireds" to "mired", "min_mireds" to "mired", "color_temp_kelvin" to "K",
            "min_color_temp_kelvin" to "K", "max_color_temp_kelvin" to "K", "brightness" to "%"),
        "sun" to mapOf("azimuth" to "°", "elevation" to "°"),
        "valve" to mapOf("current_position" to "%"),
        "sensor" to mapOf("battery_level" to "%"),
        "media_player" to mapOf("volume_level" to "%"),
    )

    /** HA's `DOMAIN_VALUE_ATTRIBUTES` (`get_states.ts`): options-list attribute -> its value attribute (`_` = main state). */
    private val DOMAIN_VALUE_ATTRIBUTES: Map<String, Map<String, String>> = mapOf(
        "climate" to mapOf("hvac_modes" to "_", "fan_modes" to "fan_mode", "preset_modes" to "preset_mode", "swing_modes" to "swing_mode", "swing_horizontal_modes" to "swing_horizontal_mode"),
        "cover" to mapOf("supported_speeds" to "speed"),
        "event" to mapOf("event_types" to "event_type"),
        "fan" to mapOf("preset_modes" to "preset_mode"),
        "humidifier" to mapOf("available_modes" to "mode"),
        "input_select" to mapOf("options" to "_"),
        "select" to mapOf("options" to "_"),
        "light" to mapOf("effect_list" to "effect", "supported_color_modes" to "color_mode"),
        "media_player" to mapOf("sound_mode_list" to "sound_mode", "source_list" to "source"),
        "remote" to mapOf("activity_list" to "current_activity"),
        "sensor" to mapOf("options" to "_"),
        "vacuum" to mapOf("fan_speed_list" to "fan_speed"),
        "water_heater" to mapOf("operation_list" to "operation_mode"),
    )

    /** `UpdateEntityFeature.PROGRESS`. */
    private const val UPDATE_PROGRESS = 4L

    /** HA's `isDate(…, true)` and `isDate`. */
    private val DATE_START = Regex("""^\d{4}-(0[1-9]|1[0-2])-([12]\d|0[1-9]|3[01])""")
    private val DATE_ONLY = Regex("""^\d{4}-(0[1-9]|1[0-2])-([12]\d|0[1-9]|3[01])$""")

    /** HA's `isTimestamp`. */
    private val TIMESTAMP = Regex(
        """^\d{4}-(0[1-9]|1[0-2])-([12]\d|0[1-9]|3[01])[T| ](((([01]\d|2[0-3])((:?)[0-5]\d)?|24:?00)([.,]\d+(?!:))?)(\8[0-5]\d([.,]\d+)?)?([zZ]|([+-])([01]\d|2[0-3]):?([0-5]\d)?)?)$""",
    )
}
