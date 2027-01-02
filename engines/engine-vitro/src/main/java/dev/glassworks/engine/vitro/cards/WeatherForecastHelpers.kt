/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssRow
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

private val T = Catalog("vitro")

/**
 * Helpers ported from HA frontend 20261125.1 `src/data/weather.ts`, `src/common/entity/compute_attribute_display.ts`,
 * and `src/panels/lovelace/cards/hui-weather-forecast-card.ts`.
 */
internal object WeatherForecastHelpers {
    private const val EIGHT_HOURS_MS = 28_800_000L
    private const val DAY_MS = 86_400_000L
    private val UNSET = Any()

    enum class ForecastType(val wire: String) {
        DAILY("daily"),
        HOURLY("hourly"),
        TWICE_DAILY("twice_daily");

        companion object {
            fun fromWire(wire: String?): ForecastType? = when (wire) {
                "daily" -> DAILY
                "hourly" -> HOURLY
                "twice_daily" -> TWICE_DAILY
                else -> null
            }
        }
    }

    data class ResolvedForecast(val items: List<ForecastDay>, val type: ForecastType)
    data class SecondaryInfo(val icon: String?, val text: String)

    /** `WEATHER_TEMPERATURE_ATTRIBUTES` (`data/weather.ts:115-119`). */
    val TEMPERATURE_ATTRIBUTES: Set<String> = setOf("temperature", "apparent_temperature", "dew_point")

    /** `weatherAttrIcons` (`data/weather.ts:156-169`). */
    val ATTR_ICONS: Map<String, String> = mapOf(
        "apparent_temperature" to "mdi:thermometer",
        "cloud_coverage" to "mdi:weather-cloudy",
        "dew_point" to "mdi:thermometer-water",
        "humidity" to "mdi:water-percent",
        "wind_bearing" to "mdi:weather-windy",
        "wind_speed" to "mdi:weather-windy",
        "wind_gust_speed" to "mdi:weather-windy",
        "pressure" to "mdi:gauge",
        "temperature" to "mdi:thermometer",
        "uv_index" to "mdi:sun-wireless",
        "visibility" to "mdi:weather-fog",
        "precipitation" to "mdi:weather-rainy",
    )

    /** Literal UI keys so `locale-data.mjs` picks up every cardinal direction translation. */
    private val CARDINAL_DIRECTIONS: List<Pair<String, String>> = listOf(
        "N" to "ui.card.weather.cardinal_direction.n",
        "NNE" to "ui.card.weather.cardinal_direction.nne",
        "NE" to "ui.card.weather.cardinal_direction.ne",
        "ENE" to "ui.card.weather.cardinal_direction.ene",
        "E" to "ui.card.weather.cardinal_direction.e",
        "ESE" to "ui.card.weather.cardinal_direction.ese",
        "SE" to "ui.card.weather.cardinal_direction.se",
        "SSE" to "ui.card.weather.cardinal_direction.sse",
        "S" to "ui.card.weather.cardinal_direction.s",
        "SSW" to "ui.card.weather.cardinal_direction.ssw",
        "SW" to "ui.card.weather.cardinal_direction.sw",
        "WSW" to "ui.card.weather.cardinal_direction.wsw",
        "W" to "ui.card.weather.cardinal_direction.w",
        "WNW" to "ui.card.weather.cardinal_direction.wnw",
        "NW" to "ui.card.weather.cardinal_direction.nw",
        "NNW" to "ui.card.weather.cardinal_direction.nnw",
    )

    private val ATTRIBUTE_KEYS: Map<String, String> = mapOf(
        "air_pressure" to "ui.card.weather.attributes.air_pressure",
        "dew_point" to "ui.card.weather.attributes.dew_point",
        "humidity" to "ui.card.weather.attributes.humidity",
        "precipitation" to "ui.card.weather.attributes.precipitation",
        "temperature" to "ui.card.weather.attributes.temperature",
        "visibility" to "ui.card.weather.attributes.visibility",
        "wind_gust_speed" to "ui.card.weather.attributes.wind_gust_speed",
        "wind_speed" to "ui.card.weather.attributes.wind_speed",
    )

    /** `this._config?.forecast_slots ?? 5` (`hui-weather-forecast-card.ts:313`), as JS `slice(0, end)`'s `ToIntegerOrInfinity`. */
    fun parseForecastSlots(raw: JSONObject): Int {
        if (!raw.has("forecast_slots") || raw.isNull("forecast_slots")) return 5
        val n = when (val v = raw.opt("forecast_slots")) {
            is Number -> v.toDouble()
            is String -> HaFormat.jsNumber(v) ?: Double.NaN
            is Boolean -> if (v) 1.0 else 0.0
            null -> Double.NaN
            else -> Double.NaN
        }
        return when {
            n.isNaN() -> 0
            n == Double.POSITIVE_INFINITY -> Int.MAX_VALUE
            n == Double.NEGATIVE_INFINITY -> Int.MIN_VALUE
            else -> n.toInt()
        }
    }

    /**
     * `_placeholderForecast`: the days that stand in for a [type] forecast until its first answer, drawn hidden. HA makes up
     * to 72. More than [MAX_STAND_INS] only add to a row that's as high with one.
     */
    fun standInForecast(type: ForecastType, condition: String, slots: Int, now: Long): List<ForecastDay> {
        val step = when (type) {
            ForecastType.HOURLY -> 3_600_000L
            ForecastType.TWICE_DAILY -> 12 * 3_600_000L
            ForecastType.DAILY -> 24 * 3_600_000L
        }
        return (0 until slots.coerceIn(0, MAX_STAND_INS)).map { i ->
            ForecastDay(HaGraph.isoString(now + i * step), condition, 0.0, null, null, null,
                isDaytime = if (type == ForecastType.TWICE_DAILY) i % 2 == 0 else null)
        }
    }

    private const val MAX_STAND_INS = 8

    /** JavaScript `items.slice(0, slots)`: negative [slots] drops the last `|slots|` entries. */
    fun sliceForecast(items: List<ForecastDay>, slots: Int): List<ForecastDay> {
        val end = when {
            slots < 0 -> if (slots <= -items.size) 0 else items.size + slots
            else -> slots.coerceAtMost(items.size)
        }
        return items.subList(0, end)
    }

    /** JavaScript `round(value, precision)` (`common/number/round.ts`). */
    fun jsRound(value: Double, precision: Int = 2): Double {
        val factor = 10.0.pow(precision)
        return floor(value * factor + 0.5) / factor
    }

    /** Formats a temperature number with HA's `formatNumber(..., { maximumFractionDigits })` (Intl default: 3). */
    fun formatTemperatureNumber(value: Double, roundTemperature: Boolean): String =
        HaFormat.formatNumber(
            value,
            HaLocale.current,
            HaFormat.NumberOptions(maximumFractionDigits = if (roundTemperature) 0 else 3),
        )

    /** Parses an ISO-8601 timestamp to epoch millis, falling back to `SimpleDateFormat` for offset variants. */
    fun parseIsoMs(iso: String): Long? {
        EntityStore.parseIsoEpochSeconds(iso)?.let { return (it * 1000.0).toLong() }
        return runCatching {
            val clean = iso.trim().replace(Regex("\\.\\d+"), "").replace("Z", "+00:00")
            val fixed = if (clean.length > 19 && (clean[19] == '+' || clean[19] == '-')) {
                clean.substring(0, 22) + clean.substring(23)
            } else {
                clean
            }
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).parse(fixed)?.time
        }.getOrNull()
    }

    /** `_dayKeyFromDate` (`hui-weather-forecast-card.ts:723-725`): browser-local calendar day key. */
    fun dayKey(ms: Long, tz: TimeZone = HaLocale.deviceTimeZone()): String {
        val cal = Calendar.getInstance(tz).apply { timeInMillis = ms }
        return "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.MONTH)}-${cal.get(Calendar.DAY_OF_MONTH)}"
    }

    /** Milliseconds until the next local midnight in [tz], handling 23 h and 25 h DST days. */
    fun msUntilMidnight(nowMs: Long, tz: TimeZone = HaLocale.deviceTimeZone()): Long {
        val cal = Calendar.getInstance(tz).apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, 1)
        }
        return (cal.timeInMillis - nowMs).coerceAtLeast(1_000L)
    }

    /** `_groupForecastByDay` (`hui-weather-forecast-card.ts:581-596`): preserves insertion order. */
    fun groupForecastByDay(items: List<ForecastDay>, tz: TimeZone = HaLocale.deviceTimeZone()): List<List<ForecastDay>> {
        val grouped = LinkedHashMap<String, MutableList<ForecastDay>>()
        for (item in items) {
            val key = parseIsoMs(item.datetime)?.let { dayKey(it, tz) } ?: item.datetime.take(10)
            grouped.getOrPut(key) { ArrayList() }.add(item)
        }
        return grouped.values.toList()
    }

    /** HA's hourly time label (`formatTime`). */
    fun forecastTimeLabel(ms: Long): String = HaFormat.formatTime(ms)

    /** HA's weekday short label (`formatDateWeekdayShort`). */
    fun forecastDayLabel(ms: Long): String = HaFormat.formatDateWeekdayShort(ms)

    /** `ui.card.weather.day` / `ui.card.weather.night` for twice-daily entries. */
    fun dayNightLabel(isDaytime: Boolean?): String =
        HaText.ui(if (isDaytime != false) "ui.card.weather.day" else "ui.card.weather.night")

    /** Parses a legacy `attributes.forecast` list of maps or JSONArray into [ForecastDay] entries. */
    fun parseLegacyList(attrs: Map<String, Any?>?): List<ForecastDay> =
        ForecastDay.parseAttribute(attrs?.get("forecast")).orEmpty()

    /** `getLegacyForecast` (`data/weather.ts:657-681`): requires > 2 entries and infers type from entry interval. */
    fun resolveLegacyForecast(attrs: Map<String, Any?>?): ResolvedForecast? {
        val items = parseLegacyList(attrs)
        if (items.size <= 2) return null
        val t1 = parseIsoMs(items[1].datetime)
        val t2 = parseIsoMs(items[2].datetime)
        val type = if (t1 != null && t2 != null) {
            val diff = t2 - t1
            when {
                diff < EIGHT_HOURS_MS -> ForecastType.HOURLY
                diff < DAY_MS -> ForecastType.TWICE_DAILY
                else -> ForecastType.DAILY
            }
        } else {
            ForecastType.DAILY
        }
        return ResolvedForecast(items, type)
    }

    /**
     * `getForecast` (`data/weather.ts:683-717`):
     * - Unset `forecast_type`: uses socket event if > 2 entries, else legacy attribute (> 2 entries).
     * - `"legacy"`: legacy attribute only (> 2 entries).
     * - `"daily" | "hourly" | "twice_daily"`: socket event matching that type with > 2 entries only.
     * - Any other string (including `""`): `null` (no forecast).
     */
    fun resolveForecast(
        attrs: Map<String, Any?>?,
        socketItems: List<ForecastDay>?,
        socketType: ForecastType?,
        configuredType: String?,
        hasConfiguredType: Boolean,
    ): ResolvedForecast? {
        if (!hasConfiguredType) {
            if (socketType != null && socketItems != null && socketItems.size > 2) {
                return ResolvedForecast(socketItems, socketType)
            }
            return resolveLegacyForecast(attrs)
        }
        if (configuredType == "legacy") return resolveLegacyForecast(attrs)
        if (socketType != null && configuredType == socketType.wire && socketItems != null && socketItems.size > 2) {
            return ResolvedForecast(socketItems, socketType)
        }
        return null
    }

    /** `getDefaultForecastType` (`data/weather.ts:747-758`): daily, else twice daily, else hourly, of those the entity has. */
    fun defaultForecastType(state: EntityState?): ForecastType? {
        val features = (state?.attributes?.get("supported_features") as? Number)?.toInt() ?: return null
        return when {
            features and 1 != 0 -> ForecastType.DAILY
            features and 4 != 0 -> ForecastType.TWICE_DAILY
            features and 2 != 0 -> ForecastType.HOURLY
            else -> null
        }
    }

    /** `getWeatherUnit` (`data/weather.ts:257-293`). */
    fun weatherUnit(haConfig: JSONObject, state: EntityState, measure: String): String {
        val unitSystem = haConfig.optJSONObject("unit_system")
        val lengthUnit = unitSystem?.optString("length").orEmpty()
        fun attr(key: String) = (state.attributes[key] as? String)?.takeIf { it.isNotEmpty() }
        return when (measure) {
            "visibility" -> attr("visibility_unit") ?: lengthUnit
            "precipitation" -> attr("precipitation_unit") ?: if (lengthUnit == "km") "mm" else "in"
            "pressure" -> attr("pressure_unit") ?: if (lengthUnit == "km") "hPa" else "inHg"
            "apparent_temperature", "dew_point", "temperature", "templow" ->
                attr("temperature_unit") ?: unitSystem?.optString("temperature").orEmpty()
            "wind_gust_speed", "wind_speed" ->
                attr("wind_speed_unit") ?: if (lengthUnit.isNotEmpty()) "$lengthUnit/h" else ""
            "cloud_coverage", "humidity", "precipitation_probability" -> "%"
            else -> unitSystem?.optString(measure).orEmpty()
        }
    }

    /** `computeAttributeValueDisplay` (`compute_attribute_display.ts:48-202`) for a `weather` entity. */
    fun formatWeatherAttributeValue(
        haConfig: JSONObject,
        state: EntityState,
        attribute: String,
        overrideValue: Any? = UNSET,
    ): String {
        val raw = if (overrideValue === UNSET) state.attributes[attribute] else overrideValue
        if (raw == null) return HaText.ui("state.default.unknown").ifEmpty { "Unknown" }
        if (raw is Number && !raw.toDouble().isFinite()) return raw.toString()
        if (raw is JSONObject || raw is JSONArray) return raw.toString()
        return HaStateDisplay.attributeValue(state, attribute, raw, haConfig)
    }

    /** `getWind` (`data/weather.ts:235-255`) and `getWindBearingText` (`data/weather.ts:199-226`). */
    fun formatWind(haConfig: JSONObject, state: EntityState, speed: Any?, bearing: Any?): String {
        val speedText = if (speed != null) formatWeatherAttributeValue(haConfig, state, "wind_speed", speed) else "-"
        if (bearing == null) return speedText
        val deg = when (bearing) {
            is Number -> bearing.toDouble()
            is String -> parseLeadingInt(bearing)?.toDouble()
            else -> null
        }?.takeIf { it.isFinite() }
        val cardinal = if (deg != null) {
            val rawIdx = ((deg + 11.25) / 22.5).toInt()
            val idx = ((rawIdx % 16) + 16) % 16
            CARDINAL_DIRECTIONS[idx].first
        } else {
            bearing.toString()
        }
        val key = "ui.card.weather.cardinal_direction.${cardinal.lowercase(Locale.ROOT)}"
        val localized = HaText.ui(key).ifEmpty { cardinal }
        return "$speedText ($localized)"
    }

    /** JavaScript `parseInt(str, 10)` for bearing strings like `"210"` or `"210.5"`. */
    private fun parseLeadingInt(s: String): Int? =
        Regex("""^\s*([+-]?\d+)""").find(s)?.groupValues?.get(1)?.toIntOrNull()

    /**
     * `hui-weather-forecast-card.ts:414-463`: formats `secondary_info_attribute`, with its icon (or localized
     * attribute label when not in [ATTR_ICONS]), `getWind` for `wind_speed`, and `round_temperature` for
     * [TEMPERATURE_ATTRIBUTES].
     */
    fun secondaryInfoForAttribute(
        haConfig: JSONObject,
        state: EntityState,
        attribute: String,
        roundTemperature: Boolean,
    ): SecondaryInfo {
        val icon = ATTR_ICONS[attribute]
        val label = if (icon == null) {
            val key = ATTRIBUTE_KEYS[attribute] ?: "ui.card.weather.attributes.$attribute"
            HaText.ui(key)
        } else {
            ""
        }
        val valueText = if (attribute == "wind_speed") {
            formatWind(haConfig, state, state.attributes["wind_speed"], state.attributes["wind_bearing"])
        } else {
            val rawVal = state.attributes[attribute]
            val numeric = when (rawVal) {
                is Number -> rawVal.toDouble()
                is String -> rawVal.trim().toDoubleOrNull()
                else -> null
            }?.takeIf { it.isFinite() }
            val override = if (roundTemperature && numeric != null && attribute in TEMPERATURE_ATTRIBUTES) {
                jsRound(numeric, 0)
            } else {
                UNSET
            }
            formatWeatherAttributeValue(haConfig, state, attribute, override)
        }
        val text = if (label.isNotEmpty()) "$label $valueText" else valueText
        return SecondaryInfo(icon, text)
    }

    /**
     * `getWeatherExtrema` (`data/weather.ts:349-395`): today's high and low over the forecast's leading entries
     * falling on today (`nowMs`'s day of month), rounding each chosen value when [roundTemperature] is true. A 0° high
     * or low is a value and an hour without a temperature is skipped, on every HA release: HA's own code took a 0° as
     * "none" (`!tempHigh`) until 20261125.x and 20261028.8 (HA 2026.11.3) fixed it, and Vitro follows HA's fixes on
     * every release it supports (#2949).
     */
    fun extrema(
        forecast: List<ForecastDay>,
        nowMs: Long,
        roundTemperature: Boolean = false,
    ): Pair<Double?, Double?> {
        val cal = Calendar.getInstance(HaLocale.deviceTimeZone())
        cal.timeInMillis = nowMs
        val today = cal.get(Calendar.DAY_OF_MONTH)
        var high: Double? = null
        var low: Double? = null
        for (day in forecast) {
            val ms = parseIsoMs(day.datetime) ?: break
            cal.timeInMillis = ms
            if (cal.get(Calendar.DAY_OF_MONTH) != today) break
            val t = day.temperature?.takeIf { !it.isNaN() } ?: continue
            if (high == null || t > high) high = if (roundTemperature) jsRound(t, 0) else t
            val tl = day.templow?.takeIf { !it.isNaN() }
            if (tl != null && (low == null || tl < low)) low = if (roundTemperature) jsRound(tl, 0) else tl
            if (tl == null && (low == null || t < low)) low = if (roundTemperature) jsRound(t, 0) else t
        }
        return high to low
    }

    /**
     * `getSecondaryWeatherAttribute` (`data/weather.ts:295-347`): today's high/low extrema from [forecast], else the
     * first entry's precipitation, else the entity's humidity.
     */
    fun defaultSecondaryInfo(
        haConfig: JSONObject,
        state: EntityState?,
        forecast: List<ForecastDay>,
        nowMs: Long,
        roundTemperature: Boolean,
    ): SecondaryInfo {
        if (state == null) return SecondaryInfo(null, "")
        val (high, low) = extrema(forecast, nowMs, roundTemperature)
        if (high != null || low != null) {
            val text = listOfNotNull(high, low).joinToString(" / ") { v ->
                formatWeatherAttributeValue(haConfig, state, "temperature", v)
            }
            return SecondaryInfo(null, text)
        }
        val precip = forecast.firstOrNull()?.precipitation?.takeIf { it.isFinite() }
        if (precip != null) {
            val rounded = jsRound(precip, 1)
            return SecondaryInfo(ATTR_ICONS["precipitation"], formatWeatherAttributeValue(haConfig, state, "precipitation", rounded))
        }
        val humidity = when (val h = state.attributes["humidity"]) {
            is Number -> h.toDouble()
            is String -> h.trim().toDoubleOrNull()
            else -> null
        }?.takeIf { it.isFinite() }
        if (humidity != null) {
            val rounded = jsRound(humidity, 1)
            return SecondaryInfo(ATTR_ICONS["humidity"], formatWeatherAttributeValue(haConfig, state, "humidity", rounded))
        }
        return SecondaryInfo(null, "")
    }

    /** Populates [forecastRow] with HA's `.forecast` children (grouped `.forecast-day` for tall `twice_daily`, flat otherwise). */
    fun renderForecastRow(
        ctx: VitroCardContext,
        forecastRow: ViewGroup,
        items: List<ForecastDay>,
        type: ForecastType,
        tall: Boolean,
        roundTemperature: Boolean,
        unit: String,
    ) {
        forecastRow.removeAllViews()
        val hourly = type == ForecastType.HOURLY
        val dayNight = type == ForecastType.TWICE_DAILY
        val compactForecast = !tall
        val showInlineDayLabel = compactForecast && dayNight
        val showDayHeader = !compactForecast && dayNight
        val todayKey = dayKey(ctx.now())
        val iconDp = if (tall) 40f else 32f
        val iconPad = if (tall) 6f else 4f
        val boldWeight = ctx.pageWeight(PageWeight.BOLD)

        if (showDayHeader) {
            for (dayGroup in groupForecastByDay(items)) {
                val dayHeader = dayGroup.firstOrNull()?.datetime?.let(::parseIsoMs)?.let(::forecastDayLabel)
                val firstRenderable = dayGroup.indexOfFirst { it.templow != null || it.temperature != null }
                val dayBox = LinearLayout(ctx.context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    minimumWidth = ctx.px(48f)
                    clipChildren = false
                    clipToPadding = false
                }
                dayGroup.forEachIndexed { idx, day ->
                    val header = if (idx == firstRenderable) dayHeader else null
                    buildForecastItem(ctx, day, hourly, dayNight, true, header, iconDp, iconPad, boldWeight, roundTemperature)
                        ?.let { dayBox.addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)) }
                }
                if (dayBox.childCount > 0) forecastRow.addView(dayBox, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }
        } else {
            items.forEachIndexed { idx, day ->
                if (showInlineDayLabel) {
                    val ms = parseIsoMs(day.datetime)
                    val itemKey = ms?.let { dayKey(it) }
                    val prevKey = if (idx > 0) parseIsoMs(items[idx - 1].datetime)?.let { dayKey(it) } else null
                    if (ms != null && itemKey != null && (idx == 0 || itemKey != prevKey) && itemKey != todayKey) {
                        forecastRow.addView(buildInlineDayLabel(ctx, forecastDayLabel(ms), boldWeight), ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                    }
                }
                buildForecastItem(ctx, day, hourly, dayNight, false, null, iconDp, iconPad, boldWeight, roundTemperature)
                    ?.let { forecastRow.addView(it, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)) }
            }
        }
        forecastRow.contentDescription = T("vitro.weather.forecast", "unit" to unit)
    }

    /** Only the high temperature inherits ha-card's color. Labels and lows use secondary text. */
    private fun forecastText(ctx: VitroCardContext, size: Float, weight: Int = Inter.REGULAR, high: Boolean = false) =
        cssText(ctx, size, if (high) ctx.cardInk else ctx.secondaryInk, weight).apply {
            ctx.onColors(this) { setTextColor(if (high) ctx.cardInk else ctx.secondaryInk) }
        }

    private fun buildInlineDayLabel(ctx: VitroCardContext, label: String, boldWeight: Int): View = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
        setPadding(ctx.px(8f), 0, ctx.px(8f), 0)
        minimumWidth = ctx.px(48f + 16f)
        clipChildren = false
        clipToPadding = false
        addView(
            forecastText(ctx, ctx.pageSize(PageSize.S), boldWeight).apply {
                text = label
                maxLines = 1
                gravity = Gravity.CENTER
                openLineBox(ctx, this, ctx.pageSize(PageSize.S), 1f)
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT),
        )
    }

    private fun buildForecastItem(
        ctx: VitroCardContext,
        day: ForecastDay,
        hourly: Boolean,
        dayNight: Boolean,
        showDayHeader: Boolean,
        dayHeader: String?,
        iconDp: Float,
        iconPad: Float,
        boldWeight: Int,
        roundTemperature: Boolean,
    ): View? {
        if (day.templow == null && day.temperature == null) return null
        val large = ctx.pageSize(PageSize.L)
        val cell = CssColumn(ctx.context).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ctx.px(8f), 0, ctx.px(8f), 0)
            minimumWidth = ctx.px(48f + 16f)
            clipChildren = false
            clipToPadding = false
        }
        fun row(top: Float = 4f) = ctx.cssRow(WRAP_CONTENT, top = top)
        if (showDayHeader) {
            // HA `.forecast-day-header-slot`: `min-height: calc(var(--ha-font-size-s) + var(--ha-space-1))`.
            val slot = FrameLayout(ctx.context).apply {
                minimumHeight = (ctx.pageSize(PageSize.S) * ctx.theme.fontScale * ctx.dp + ctx.px(4f)).roundToInt()
                clipChildren = false
                clipToPadding = false
            }
            if (dayHeader != null) {
                slot.addView(
                    forecastText(ctx, ctx.pageSize(PageSize.S), boldWeight).apply {
                        text = dayHeader
                        maxLines = 1
                        gravity = Gravity.CENTER
                        openLineBox(ctx, this, ctx.pageSize(PageSize.S), 1f)
                    },
                    FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply {
                        bottomMargin = ctx.px(4f)
                    },
                )
            }
            cell.addView(slot, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        val labelText = when {
            dayNight -> dayNightLabel(day.isDaytime)
            else -> parseIsoMs(day.datetime)?.let { ms -> if (hourly) forecastTimeLabel(ms) else forecastDayLabel(ms) }
                ?: day.datetime.take(10)
        }
        cell.addView(
            forecastText(ctx, ctx.pageSize(PageSize.S)).apply {
                text = labelText
                maxLines = 1
                gravity = Gravity.CENTER
                openLineBox(ctx, this, ctx.pageSize(PageSize.S), 1f)
            },
            row(if (showDayHeader) 4f else 0f),
        )
        if (day.condition != null) {
            cell.addView(
                WeatherIconView(ctx.context).apply {
                    followColors(ctx)
                    // hui-weather-forecast-card.ts:681 `!(item.is_daytime || item.is_daytime === undefined)`:
                    // explicit JSON null is night (moon), absent (undefined) is day (sun).
                    setCondition(day.condition, nightTime = day.isDaytime == false || day.isDaytimeNull)
                },
                ctx.cssRow(ctx.px(iconDp), iconDp, top = 4f + iconPad, bottom = iconPad),
            )
        }
        cell.addView(
            forecastText(ctx, large, high = true).apply {
                text = day.temperature?.let { formatTemperatureNumber(it, roundTemperature) + "°" } ?: "—"
                maxLines = 1
                gravity = Gravity.CENTER
                openLineBox(ctx, this, large, 1f)
            },
            row(),
        )
        when {
            day.templow != null -> cell.addView(
                forecastText(ctx, ctx.pageSize(PageSize.M)).apply {
                    text = formatTemperatureNumber(day.templow, roundTemperature) + "°"
                    maxLines = 1
                    gravity = Gravity.CENTER
                    lineBox(ctx, this, ctx.pageSize(PageSize.M), 1.6f)
                },
                row(),
            )
            !hourly -> cell.addView(
                forecastText(ctx, ctx.pageSize(PageSize.M)).apply {
                    text = "—"
                    maxLines = 1
                    gravity = Gravity.CENTER
                    lineBox(ctx, this, ctx.pageSize(PageSize.M), 1.6f)
                },
                row(),
            )
            else -> cell.addView(View(ctx.context), ctx.cssRow(0, 0f, top = 4f))
        }
        return cell
    }
}
