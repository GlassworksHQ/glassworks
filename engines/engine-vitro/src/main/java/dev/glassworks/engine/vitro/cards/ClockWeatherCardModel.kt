/* SPDX-License-Identifier: MIT
 *
 * Ported from clock-weather-card: pkissling/clock-weather-card, tag v3.1.0. Copyright (c) 2026 Patrick Kissling.
 * The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: rewritten in Kotlin for Vitro's native views; its resolved config and what its sections compute, for the options Vitro draws. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import org.json.JSONObject
import java.math.BigDecimal
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.ceil
import kotlin.math.floor

/**
 * clock-weather-card 3.1.0's resolved config and what its sections compute, ported from its source (`src/utils/config.ts`,
 * the components, its utils at the v3.1.0 tag). Only the options the compat rule lets through are read (the
 * default header rows, the default time and date patterns, the default strip attribute and the list's temperature
 * bars); everything else sends the card to its island first.
 */
internal class ClockWeatherCardModel(raw: JSONObject, locale: FrontendLocale, private val haConfig: () -> JSONObject) {
    constructor(raw: JSONObject, locale: FrontendLocale, haConfig: JSONObject) : this(raw, locale, { haConfig })
    private val sections = raw.optJSONObject("sections") ?: JSONObject()
    private val headerRaw = sections.optJSONObject("header") ?: JSONObject()
    private val stripRaw = sections.optJSONObject("forecast_strip") ?: JSONObject()
    private val listRaw = sections.optJSONObject("forecast_list") ?: JSONObject()

    val entity: String = raw.text("entity").orEmpty()
    val title: String? = raw.opt("title")?.takeIf { it != JSONObject.NULL }?.toString()?.takeIf { it.isNotEmpty() }
    val sunEntity: String = raw.str("sun_entity") ?: "sun.sun"
    /** `sun_entity` set in the config (the card's error when it doesn't exist), not the default. */
    val sunEntityConfigured: Boolean = raw.str("sun_entity") != null
    val timeZone: TimeZone = raw.str("time_zone")?.let { TimeZone.getTimeZone(zoneId(it) ?: it) } ?: HaLocale.timeZone(locale)

    /** `config.locale || hass.language`, without the `-u-hc-…` the card adds (the hour cycle is [use12h]). */
    val localeTag: String = raw.str("locale") ?: locale.language

    /**
     * `withHourCycle`: the user's 12 / 24 h choice, else the locale's own. The card adds the choice only to a tag with
     * no `-u-` extension: one with it keeps its own `hc` (`en-US-u-hc-h23`), or its language's cycle without one.
     */
    val use12h: Boolean = when {
        "-u-" in localeTag -> Regex("-u(?:-[a-z0-9]+)*?-hc-(h11|h12|h23|h24)(?:-|$)", RegexOption.IGNORE_CASE).find(localeTag)
            ?.groupValues?.get(1)?.lowercase()?.let { it == "h11" || it == "h12" } ?: HaIntl.of(localeTag.substringBefore("-u-")).amPm
        locale.timeFormat == "12" -> true
        locale.timeFormat == "24" -> false
        locale.timeFormat == "system" -> HaIntl.of(HaLocale.browserTag(HaLocale.deviceLocale())).amPm
        else -> HaIntl.of(localeTag).amPm
    }
    val numberFormat: String = locale.numberFormat
    private val configuredTemperatureUnit: String? = when (raw.str("temperature_unit")) {
        "celsius" -> "°C"
        "fahrenheit" -> "°F"
        else -> null
    }
    val temperatureUnit: String
        get() = configuredTemperatureUnit
            ?: haConfig().optJSONObject("unit_system")?.optString("temperature")?.takeIf { it == "°C" || it == "°F" }
            ?: "°C"
    private val iconType = raw.str("weather_icon_type") ?: "line"
    private val round = raw.bool("round_temperatures") ?: true

    val headerHide = (headerRaw.bool("hide") ?: false)
    val headerIconType = (headerRaw.str("weather_icon_type") ?: iconType)
    val headerAnimated = headerRaw.bool("animated_icons") ?: true
    val headerRound = headerRaw.bool("round_temperatures") ?: round

    val stripHide = (stripRaw.bool("hide") ?: false)
    val stripType = (stripRaw.str("forecast_type") ?: "hourly")
    val stripCount = ((stripRaw.opt("count") as? Number)?.toInt() ?: 24)
    val stripIconType = (stripRaw.str("weather_icon_type") ?: iconType)
    val stripAnimated = stripRaw.bool("animated_icons") ?: false
    val stripRound = stripRaw.bool("round_temperatures") ?: round
    val stripHideSun = (stripRaw.bool("hide_sunrise_sunset") ?: false)
    val stripHideAttribute = (stripRaw.bool("hide_attribute") ?: false)
    /** `defaultAttributeColor`: the precipitation row's blue, or the text's for monochrome icons. */
    val stripAttributeColor: Int? = if (stripIconType == "monochrome") null else 0xFF3988EF.toInt()

    val listHide = (listRaw.bool("hide") ?: false)
    val listType = (listRaw.str("forecast_type") ?: "daily")
    val listCount = ((listRaw.opt("count") as? Number)?.toInt() ?: 5)
    val listIconType = (listRaw.str("weather_icon_type") ?: iconType)
    val listAnimated = listRaw.bool("animated_icons") ?: false
    val listRound = listRaw.bool("round_temperatures") ?: round
    val listHideIndicator = (listRaw.bool("hide_current_temp_indicator") ?: false)
    val gradient: List<Pair<Double, Int>> = (listRaw.opt("gradient") as? JSONObject ?: DEFAULT_GRADIENT).let { g ->
        g.keys().asSequence().mapNotNull { k ->
            val t = gradientKey(k) ?: return@mapNotNull null
            val c = rgb(g.optString(k)) ?: return@mapNotNull null
            t to c
        }.sortedBy { it.first }.toList()
    }

    /** `estimateCardSize` (`src/utils/card-size.ts`), for the default rows. */
    fun cardSize(): Int {
        val px = 36 + (if (title != null) 24 else 0) + (if (headerHide) 0 else maxOf(126, 17 * 3)) +
            (if (stripHide) 0 else 88) + (if (listHide) 0 else listCount * 28)
        return Math.round(px / 50.0).toInt()
    }

    // --- Text ------------------------------------------------------------------------------------------------

    fun t(key: String): String = CwcTranslations.t(localeTag, key)

    /** `formatNumber(value, config)`: Intl's default 0–3 fraction digits, in the user's number format. */
    fun formatNumber(value: Double): String {
        // A value that rounds to zero keeps no sign; Intl rounds the exact value half away from zero, to 3 digits.
        val signed = if (BigDecimal(value).setScale(3, java.math.RoundingMode.HALF_UP).signum() == 0) 0.0 else value
        if (numberFormat == "none") return dev.glassworks.engine.vitro.model.VisibilityCondition.jsNumber(value)
        val tag = when (numberFormat) {
            "comma_decimal" -> "en"
            "decimal_comma" -> "de"
            "space_comma" -> "fr"
            "quote_decimal" -> "de-CH"
            "system" -> HaLocale.browserTag(HaLocale.deviceLocale())
            else -> localeTag
        }
        val rounded = BigDecimal(signed).setScale(3, java.math.RoundingMode.HALF_UP).stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }
        return HaIntl.of(tag).formatNumber(rounded, 0, 3, negative = signed < 0)
    }

    fun formatTemperature(t: Double, rounded: Boolean): String = formatNumber(if (rounded) jsRound(t) else t)

    fun time(ms: Long): String = format(if (use12h) "time.h12" else "time.h23", ms)
    fun date(ms: Long): String = format("date", ms)
    fun weekdayShort(ms: Long): String = format("weekdayShort", ms)

    private fun format(name: String, ms: Long): String {
        val t = HaIntl.of(localeTag).dateFormat(name) ?: HaIntl.of("en").dateFormat(name) ?: return ""
        return t.format(ms, timeZone)
    }

    // --- Weather -------------------------------------------------------------------------------------------

    /** `hassService.isNight`: the sun below the horizon now, or, at [at], whether its last setting came after its last rising. */
    fun isNight(sun: EntityState?, at: Long? = null): Boolean {
        if (sun == null) return false
        if (at == null) return sun.state == "below_horizon"
        val rising = (sun.attributes["next_rising"] as? String)?.let { EntityStore.parseIsoEpochSeconds(it) } ?: return false
        val setting = (sun.attributes["next_setting"] as? String)?.let { EntityStore.parseIsoEpochSeconds(it) } ?: return false
        // luxon's `e.minus({ days: Math.ceil(e.diff(n, "days").days) })`, in the card's zone.
        fun lastBefore(eventSec: Double): Long {
            val e = Math.round(eventSec * 1000)
            return plusDays(e, -ceil(dayDiff(e, at)).toInt())
        }
        return lastBefore(setting) > lastBefore(rising)
    }

    /** luxon's `DateTime.plus({ days })`: calendar days in [timeZone], the wall time kept (23 or 25 h across a DST change). */
    private fun plusDays(ms: Long, days: Int): Long =
        Calendar.getInstance(timeZone).apply { timeInMillis = ms; add(Calendar.DAY_OF_MONTH, days) }.timeInMillis

    /**
     * luxon's `a.diff(b, "days").days`: the whole calendar days in [timeZone] from the earlier to the later, then the
     * rest as a fraction of the next calendar day's own length; negative when [b] is the later one.
     */
    private fun dayDiff(a: Long, b: Long): Double {
        if (b > a) return -dayDiff(b, a)
        val earlier = b
        val later = a
        fun localDay(ms: Long) = floor((ms + timeZone.getOffset(ms)) / DAY_MS).toLong()
        var days = (localDay(later) - localDay(earlier)).toInt()
        var high = plusDays(earlier, days)
        val cursor: Long
        if (high > later) {
            days--
            var c = plusDays(earlier, days)
            if (c > later) { high = c; days--; c = plusDays(earlier, days) }
            cursor = c
        } else cursor = high
        if (high < later) high = plusDays(cursor, 1)
        return days + if (high != cursor) (later - cursor).toDouble() / (high - cursor) else 0.0
    }

    /** The weather entity's own temperature, in [temperatureUnit]. */
    fun currentTemperature(weather: EntityState?): Double? {
        val v = (weather?.attributes?.get("temperature") as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: return null
        return convert(v, weather.attributes["temperature_unit"] as? String)
    }

    /** `convertTemperature`: between °C and °F, kept to the value's own decimals; another unit unconverted. */
    fun convert(value: Double, from: String?): Double {
        if (from != "°C" && from != "°F") return value
        if (from == temperatureUnit) return value
        val decimals = dev.glassworks.engine.vitro.model.VisibilityCondition.jsNumber(value).substringAfter('.', "").length
        val c = if (from == "°F") (value - 32) * 5 / 9 else value
        val out = if (temperatureUnit == "°F") c * 9 / 5 + 32 else c
        return BigDecimal(out).setScale(decimals, java.math.RoundingMode.HALF_UP).toDouble()
    }

    fun toCelsius(v: Double): Double = if (temperatureUnit == "°F") (v - 32) * 5 / 9 else v

    /** The header's condition text: `sunny` and `clear-night` by the sun, translated (the key itself when there's none). */
    fun conditionText(weather: EntityState?, sun: EntityState?): String? {
        val state = weather?.state ?: return null
        val condition = if (state == "sunny" || state == "clear-night") (if (isNight(sun)) "clear-night" else "sunny") else state
        return t("weather.$condition")
    }

    /** One forecast entry's time and its local day. */
    class Timed(val forecast: ForecastDay, val ms: Long)

    data class Row(val forecast: ForecastDay, val ms: Long, val isCurrent: Boolean, val label: String, val isNight: Boolean)

    private fun dayKey(ms: Long): Int = java.util.GregorianCalendar(timeZone).run { timeInMillis = ms; get(Calendar.YEAR) * 1000 + get(Calendar.DAY_OF_YEAR) }

    /** `visibleRows`: hourly from the entry at or before now ("Now"), daily from today ("Today"). */
    fun visibleRows(forecasts: List<ForecastDay>, hourly: Boolean, count: Int, now: Long, sun: EntityState?, source: String?): List<Row> {
        val timed = forecasts.mapNotNull { f ->
            val sec = EntityStore.parseIsoEpochSeconds(f.datetime) ?: return@mapNotNull null
            Timed(convertForecast(f, source), (sec * 1000).toLong())
        }
        if (hourly) {
            val first = timed.indexOfFirst { it.ms > now }
            if (first == -1) return emptyList()
            val start = maxOf(0, first - 1)
            return timed.drop(start).take(count).map { e ->
                val current = e.ms <= now
                Row(e.forecast, e.ms, current, if (current) t("misc.now") else time(e.ms), isNight(sun, if (current) null else e.ms))
            }
        }
        val today = dayKey(now)
        return timed.filter { dayKey(it.ms) >= today }.take(count).map { e ->
            val current = dayKey(e.ms) == today
            Row(e.forecast, e.ms, current, if (current) t("misc.today") else weekdayShort(e.ms), current && isNight(sun))
        }
    }

    private fun convertForecast(f: ForecastDay, source: String?): ForecastDay =
        f.copy(temperature = f.temperature?.let { convert(it, source) }, templow = f.templow?.let { convert(it, source) })

    /** One row of the list: its labels, the bar's span in °C and the current temperature's dot, or null. */
    data class ListBar(val row: Row, val low: String?, val high: String?, val span: Pair<Double, Double>?, val current: Double?)

    fun listBars(rows: List<Row>, hourly: Boolean, currentRaw: Double?): List<ListBar> = rows.mapIndexed { i, row ->
        val values = (if (hourly) listOf(row.forecast.temperature, if (i == 0) currentRaw ?: row.forecast.temperature else rows[i - 1].forecast.temperature)
        else listOf(row.forecast.templow ?: row.forecast.temperature, row.forecast.temperature)).filterNotNull().toMutableList()
        if (!hourly && row.isCurrent && currentRaw != null) values += currentRaw
        if (values.isEmpty()) return@mapIndexed ListBar(row, MISSING, MISSING, null, null)
        val lo = values.min()
        val hi = values.max()
        fun label(t: Double) = formatTemperature(t, listRound) + temperatureUnit
        ListBar(row, label(lo), label(hi), toCelsius(lo) to toCelsius(hi),
            if (row.isCurrent && !listHideIndicator && currentRaw != null) toCelsius(currentRaw) else null)
    }

    /** `interpolateColor`. */
    fun colorAt(temp: Double): Int {
        val s = gradient
        if (s.isEmpty()) return 0xFF888888.toInt()
        if (!(temp > s.first().first)) return s.first().second
        if (temp >= s.last().first) return s.last().second
        val i = s.indexOfFirst { temp <= it.first }
        val (ta, a) = s[i - 1]
        val (tb, b) = s[i]
        val f = (temp - ta) / (tb - ta)
        fun ch(shift: Int) = Math.round(((a shr shift) and 0xFF) + (((b shr shift) and 0xFF) - ((a shr shift) and 0xFF)) * f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** `gradientStopsForRange`: (fraction, color) stops across [lo]..[hi] °C. */
    fun stops(lo: Double, hi: Double): List<Pair<Float, Int>> {
        val out = ArrayList<Pair<Float, Int>>()
        out += 0f to colorAt(lo)
        for ((t, c) in gradient) if (t > lo && t < hi) out += ((t - lo) / (hi - lo)).toFloat() to c
        out += 1f to colorAt(hi)
        return out
    }

    /** One item of the strip: a forecast hour (or day), or the sun rising or setting. */
    data class StripItem(
        val ms: Long,
        val label: String,
        val condition: String,
        val isNight: Boolean,
        val temperature: String?,
        val temperatureLow: String?,
        val sunrise: Boolean?,
        /** The attribute's value, or null when there's nothing to show (its row stays while [hasAttribute]). */
        val attribute: String?,
        /** The attribute row is drawn (not `hide_attribute`). */
        val hasAttribute: Boolean,
    )

    fun stripItems(rows: List<Row>, daily: Boolean, sun: EntityState?, now: Long): List<StripItem> {
        if (rows.isEmpty()) return emptyList()
        fun rounded(t: Double?) = t?.let { formatTemperature(it, stripRound) }
        val items = rows.map { r ->
            val low = if (daily) r.forecast.templow else null
            val temp = r.forecast.temperature
            val p = r.forecast.precipitationProbability?.takeIf { it.isFinite() }?.let { jsRound(it / 10) * 10.0 }?.takeIf { it != 0.0 }
            StripItem(
                r.ms, r.label, r.forecast.condition.orEmpty(), r.isNight,
                temperature = rounded(if (low == null || temp == null) temp else maxOf(temp, low)),
                temperatureLow = if (low == null) null else rounded(if (temp == null) low else minOf(temp, low)),
                sunrise = null,
                attribute = p?.let { formatNumber(it) + "%" },
                hasAttribute = !stripHideAttribute,
            )
        }
        val last = rows.last().ms
        val sunItems = if (stripHideSun || daily || sun == null) emptyList() else listOf("next_rising" to true, "next_setting" to false).mapNotNull { (attr, rise) ->
            val ms = (sun.attributes[attr] as? String)?.let { EntityStore.parseIsoEpochSeconds(it) }?.let { (it * 1000).toLong() } ?: return@mapNotNull null
            if (ms / 60_000 < now / 60_000 || ms > last) return@mapNotNull null
            StripItem(ms, time(ms), if (rise) "sunrise" else "sunset", false, null, null, rise, null, !stripHideAttribute)
        }
        return (items + sunItems).sortedBy { it.ms }.take(stripCount)
    }

    companion object {
        const val MISSING = "–"
        private const val DAY_MS = 86_400_000.0

        /** `Math.round`: halves up, toward +∞. */
        fun jsRound(v: Double): Double = floor(v + 0.5)

        private val DEFAULT_GRADIENT = JSONObject()
            .put("-10", "#78A2CC").put("0", "#A4C3D2").put("10", "#79D2B3").put("20", "#FCF570").put("30", "#FF964F").put("40", "#FFC09F")

        /**
         * `toRgb`: `#rgb`, `#rrggbb` or `rgb(…)` only, as the card's own check admits, with an `rgba()` color's alpha
         * (`, 0.25` or `, 25%`): the bar's stops between its ends are the colors as written, which CSS draws
         * translucent. [colorAt]'s interpolation reads three channels, as `toRgb` does: opaque.
         */
        fun rgb(color: String): Int? {
            val c = color.trim()
            Regex("^#([0-9a-fA-F]{3}|[0-9a-fA-F]{6})$").find(c)?.let { m ->
                val h = m.groupValues[1].let { if (it.length == 3) it.map { ch -> "$ch$ch" }.joinToString("") else it }
                return (0xFF shl 24) or h.toInt(16)
            }
            Regex("^rgba?\\s*\\(\\s*([\\d.]+)\\s*,\\s*([\\d.]+)\\s*,\\s*([\\d.]+)", RegexOption.IGNORE_CASE).find(c)?.let { m ->
                val (r, g, b) = m.destructured
                // `[\d.]+` matches "." and "1.2.3" too, which aren't numbers: not a color, never a throw (this runs in
                // the compat check, outside every card guard).
                fun v(s: String) = s.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { Math.round(it).toInt().coerceIn(0, 255) }
                val alpha = Regex("""^\s*,\s*(\d+\.?\d*|\.\d+)(%?)\s*\)""").find(c.substring(m.range.last + 1))?.let { a ->
                    val n = a.groupValues[1].toDouble().let { if (a.groupValues[2] == "%") it / 100 else it }
                    Math.round(n.coerceIn(0.0, 1.0) * 255).toInt()
                } ?: 0xFF
                return (alpha shl 24) or ((v(r) ?: return null) shl 16) or ((v(g) ?: return null) shl 8) or (v(b) ?: return null)
            }
            return null
        }

        /**
         * What the compat rule's option lists can't say: the values `validateConfig` refuses (a count that isn't a whole
         * number, sunrise and sunset hidden on a daily strip, a gradient that isn't numbers to `#hex` or `rgb()` colors, a
         * time zone Android doesn't know) show the card's error, which its island draws.
         */
        fun optionReasons(raw: JSONObject): List<String> {
            val out = ArrayList<String>()
            val sections = raw.optJSONObject("sections") ?: JSONObject()
            // `assertBoolean` refuses a null (`value === undefined` only skips a missing key): the card's error.
            val booleans = listOf(raw to listOf("round_temperatures")) + listOf("header", "forecast_strip", "forecast_list").mapNotNull { n ->
                sections.optJSONObject(n)?.let { it to listOf("hide", "animated_icons", "round_temperatures", "hide_sunrise_sunset", "hide_attribute", "hide_current_temp_indicator") }
            }
            if (booleans.any { (o, keys) -> keys.any { o.has(it) && o.isNull(it) } }) out += "clock-weather-card's on/off option is null (the card shows an error)"
            for (name in listOf("forecast_strip", "forecast_list")) {
                val c = sections.optJSONObject(name)?.opt("count") ?: continue
                if (c !is Number || c.toDouble() != floor(c.toDouble()) || c.toDouble() <= 0) out += "clock-weather-card's `count` isn't a positive whole number (the card shows an error)"
            }
            val strip = sections.optJSONObject("forecast_strip")
            if (strip?.opt("hide_sunrise_sunset") == true && (strip.str("forecast_type") ?: "hourly") != "hourly") out += "clock-weather-card's `hide_sunrise_sunset` needs an hourly strip (the card shows an error)"
            sections.optJSONObject("forecast_list")?.opt("gradient")?.let { g ->
                val ok = g is JSONObject && g.keys().asSequence().all { k -> gradientKey(k) != null && (g.opt(k) as? String)?.let(::rgb) != null }
                if (!ok) out += "clock-weather-card's `gradient` isn't numbers to hex or rgb() colors (the card shows an error)"
            }
            // validateConfig: a `tap_action` that's set (null too) is an object whose `action` is one of the card's.
            if (raw.has("tap_action")) {
                val action = (raw.opt("tap_action") as? JSONObject)?.opt("action")
                if (action !is String || action !in TAP_ACTIONS) out += "clock-weather-card's `tap_action` isn't an object with one of its actions (the card shows an error)"
            }
            raw.str("time_zone")?.let { z ->
                if (zoneId(z) == null) out += "clock-weather-card's `time_zone` isn't a time zone Vitro knows"
            }
            return out
        }

        /** Whether a card of this config has an icon that moves: the header's unless told not to, and with [all] the strip's and the list's if told to. */
        fun moves(raw: JSONObject, all: Boolean): Boolean {
            val sections = raw.optJSONObject("sections") ?: JSONObject()
            fun shown(name: String, moves: Boolean): Boolean = (sections.optJSONObject(name) ?: JSONObject()).let { it.bool("hide") != true && (it.bool("animated_icons") ?: moves) }
            return shown("header", true) || all && (shown("forecast_strip", false) || shown("forecast_list", false))
        }

        /** validateConfig's `tap_action.action` values. */
        private val TAP_ACTIONS = setOf("more-info", "toggle", "navigate", "url", "perform-action", "call-service", "assist", "fire-dom-event", "none")

        /** The card's gradient key, `Number(key)` (hex and exponents read; NaN and infinities refused), not an empty key. */
        internal fun gradientKey(k: String): Double? =
            HaFormat.jsTrim(k).takeIf { it.isNotEmpty() }?.let { HaFormat.jsNumber(it) }?.takeIf { it.isFinite() }

        /** The IANA zone `time_zone` names, in any case (luxon's zones go through Intl, which matches names so). */
        internal fun zoneId(z: String): String? = TimeZone.getAvailableIDs().let { ids -> ids.firstOrNull { it == z } ?: ids.firstOrNull { it.equals(z, ignoreCase = true) } }

        /** `mapWeatherStateToIconFileName`. */
        fun iconFile(state: String, isNight: Boolean): String {
            val dn = if (isNight) "night" else "day"
            return when (state.lowercase()) {
                "clear-night", "clear", "sunny" -> "clear-$dn"
                "partlycloudy" -> "partly-cloudy-$dn"
                "cloudy" -> "cloudy"
                "fog" -> "fog-$dn"
                "hail" -> "hail"
                "lightning" -> "thunderstorms-$dn"
                "lightning-rainy" -> "thunderstorms-$dn-rain"
                "pouring" -> "extreme-rain"
                "rainy" -> "rain"
                "snowy" -> "snow"
                "snowy-rainy" -> "sleet"
                "windy", "windy-variant" -> "wind"
                "windy-exceptional" -> "wind-alert"
                "exceptional" -> "weather-alert"
                "sunrise", "sunset" -> state.lowercase()
                else -> "not-available"
            }
        }
    }
}

/** A string option, or null for a missing, JSON `null` or empty one (`optString` reads a null as "null"). */
internal fun JSONObject.str(key: String): String? = (opt(key) as? String)?.takeIf { it.isNotEmpty() }

/** A boolean option, or null when it's missing or JSON `null` (`optBoolean` reads a null as false). */
internal fun JSONObject.bool(key: String): Boolean? = opt(key) as? Boolean

/** clock-weather-card's own words (its locale files, MIT), by language, with its fallbacks: the base language, then English. */
internal object CwcTranslations {
    private const val RESOURCE = "/dev/glassworks/engine/vitro/cwc/locales.json"

    private val table: Map<String, Map<String, String>> by lazy {
        val json = CwcTranslations::class.java.getResourceAsStream(RESOURCE)?.use { JSONObject(it.readBytes().toString(Charsets.UTF_8)) } ?: JSONObject()
        json.keys().asSequence().associateWith { lang ->
            val o = json.getJSONObject(lang)
            o.keys().asSequence().associateWith { o.getString(it) }
        }
    }

    fun t(language: String, key: String): String {
        val lang = language.lowercase().substringBefore("-u-").replace('_', '-')
        table[lang]?.get(key)?.let { return it }
        val base = lang.substringBefore('-')
        if (base != lang) table[base]?.get(key)?.let { return it }
        return table["en"]?.get(key) ?: key
    }
}
