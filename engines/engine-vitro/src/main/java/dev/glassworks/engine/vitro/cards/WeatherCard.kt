/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.HaWeatherSvg
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.VitroFonts
import kotlin.math.roundToInt
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.HaGridSize

/** Native HA `weather-forecast` (`hui-weather-forecast-card`) + `custom:clock-weather-card`. */
class WeatherCardView(ctx: VitroCardContext, config: CardConfig) : CardSurface(ctx) {
    /**
     * `.forecast`: a row of `.forecast-item`s (each at least 48 px wide with 8 px either side), spread `space-around`
     * while they fit and scrolling sideways when they don't, 16 px in from the card's edges and faded over its last
     * 16 px (`mask-image`): five days in a narrow card clip the fifth as HA's do (parity case d-masonry-home, #1010).
     */
    private val forecastRow = SpaceAroundRow(ctx.context).apply { setPadding(ctx.px(16f), 0, ctx.px(16f), 0) }
    private val forecastScroll = HorizontalScrollView(ctx.context).apply {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        isHorizontalFadingEdgeEnabled = true
        setFadingEdgeLength(ctx.px(16f))
        addView(forecastRow, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }
    /**
     * `.forecast { overflow-x: auto; overflow-y: hidden }` clips to its own box: a view the card's column lays out with
     * `clipChildren` off (its `.temp span` hangs past the column) doesn't, so the scroller sits in a box that does.
     */
    private val forecastBox = FrameLayout(ctx.context).apply {
        addView(forecastScroll, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private var forecastFromSocket = false

    /**
     * HA's size classes (`_sizeController`): `tall` from 235 px of height (a 64 px icon, a 28 px state and
     * temperature, 40 px forecast icons), else `short` (48, 24 and 32 px). A card the grid gives a height is measured
     * by it; one sized by its content is short, as HA's own resize settles.
     */
    private var tall = false

    /**
     * HA's width class (`_sizeController`, the card's own width): `narrow` under 375 px, `very-narrow` under 300 (the
     * name and the line under the temperature hidden, the state over the temperature), `very-very-narrow` under 180
     * (the icon over them, centered). Each narrower class keeps the wider ones' rules (`[class*="narrow"]`).
     */
    private var widthClass = WidthClass.REGULAR
    private val narrow get() = widthClass != WidthClass.REGULAR
    private val headerIcon = WeatherIconView(ctx.context).apply { themeVars = ctx.theme.vars; fallbackColor = ctx.theme.primaryTextColor }
    // `.name, .state { overflow: hidden; text-overflow: ellipsis; white-space: nowrap }` (hui-weather-forecast-card.ts:854-859).
    private val condition = graphLabel(ctx, 24f, ctx.theme.primaryTextColor, cut = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val temp = graphLabel(ctx, 24f, ctx.theme.primaryTextColor).apply {
        layoutParams = android.view.ViewGroup.LayoutParams(WRAP_CONTENT, (28.8f * ctx.dp).roundToInt())
    }
    private val tempUnit = graphLabel(ctx, 24f, ctx.theme.primaryTextColor).apply { maxLines = 1 }

    /** `.temp`: the number, then its `margin-right`, where `.temp span` (the unit) sits absolutely, 1 px down. */
    private val tempBox = TempWithUnit(ctx.context, temp, tempUnit).apply { marginEnd = ctx.px(24f) }
    private var lastDays: List<ForecastDay> = emptyList()
    private var lastHourly = false
    private var lastUnit = "°C"

    /** The forecast shown (empty without one, or with show_forecast: false), for the line under the temperature. */
    private var forecast: List<ForecastDay> = emptyList()

    /** Fills the line under the temperature from the entity's state and [forecast] (set by the init block). */
    private var updateMetric: () -> Unit = {}

    /** `.content`: the icon, then `.info`; one column of them, centered, when `very-very-narrow`. */
    private val content = WeatherContent(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
    }

    /**
     * `.info`: `.name-state` and `.temp-attribute` side by side, both at its top (a flex row stretches them), or the
     * state over the temperature when `very-narrow`.
     */
    private val info = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.TOP
        clipChildren = false
        clipToPadding = false
    }
    private val nameState = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    private val name = graphLabel(ctx, 14f, ctx.theme.secondaryTextColor, cut = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private lateinit var nameLine: View

    /** `.temp-attribute`: the temperature over the line under it ([metricRow]). */
    private val tempAttribute = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.END
        clipChildren = false
        clipToPadding = false
    }
    private lateinit var metricRow: View

    /** HA's weather-forecast card warns while its entity is unavailable; clock-weather-card (same view) doesn't. */
    private val warnsUnavailable = config.type == "weather-forecast"

    /** The conditions and the forecast; hidden while [unavailable]. */
    private val body = LinearLayout(ctx.context)

    /**
     * HA's `ha-card.unavailable`: "Entity is currently unavailable: <name> (<entity>)" in 16 px, centered in a
     * 100 px card (`height: 100px; padding: 10px 20px`), whatever its grid slot's height ([UnavailableSurface]).
     */
    private val unavailableText = graphLabel(ctx, 16f, ctx.theme.primaryTextColor).apply {
        gravity = Gravity.CENTER
        visibility = GONE
        setPadding(ctx.px(20f), ctx.px(10f), ctx.px(20f), ctx.px(10f))
    }
    private var unavailable = false

    init {
        // hui-weather-forecast-card's ha-card has no `overflow: hidden` (only `.info`, `.name-state` and `.forecast`
        // clip, at their own boxes): a `very-very-narrow` card's condition, centered and wider than the card, shows past
        // both its edges in HA (hui-weather-forecast-card.ts, the ha-card, `.info` and `[class*="very-very-narrow"]`
        // styles). clock-weather-card, drawn by this view too, keeps its clip.
        contentSpills = warnsUnavailable
        // hui-weather-forecast-card: 16 px around; the current conditions centered in the card's height.
        val col = body.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(16f), ctx.px(16f), ctx.px(16f), ctx.px(16f))
            // The forecast reaches into the side padding, to the card's edges.
            clipToPadding = false
        }
        // `.temp span` hangs past `.temp`'s margin by a fraction of a pixel where HA's own metrics round it in (its
        // "°C" ends at the content's edge): the column doesn't cut it, the card's own bounds do.
        col.clipChildren = false
        val top = content
        val icon = headerIcon
        // The state (24 px short, 28 px tall, on a 1.2 line) over the name (14 px / 16.8); the temperature the same
        // size with its unit in 24 px, 1 px down from its top, over the attribute (a 20 px icon and 14 px text); the
        // icon (48 or 64 px) 16 px before them, 12 px between the two columns.
        val metric = graphLabel(ctx, 14f, ctx.theme.secondaryTextColor).apply { gravity = Gravity.END }
        val metricIcon = MdiIconView(ctx.context)
        fun line(view: View, heightDp: Float) = FrameLayout(ctx.context).apply {
            addView(view, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
            minimumHeight = ctx.px(heightDp)
        }
        top.addView(icon, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)).apply { marginEnd = ctx.px(16f) })
        nameLine = line(name, 16.8f)
        nameState.addView(condition, LinearLayout.LayoutParams(WRAP_CONTENT, (28.8f * ctx.dp).roundToInt()))
        nameState.addView(nameLine)
        info.addView(nameState, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        condition.gravity = Gravity.CENTER_VERTICAL
        temp.gravity = Gravity.CENTER_VERTICAL
        // `.attribute`: the 20 px icon (`vertical-align: middle`, which on a 14 px line puts its top at the line's)
        // then a space, then the value; the icon makes the line 20 px tall, the text alone keeps it at 16.8.
        metricRow = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP or Gravity.END
            addView(metricIcon, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)).apply {
                marginEnd = metric.paint.measureText(" ").roundToInt()
            })
            addView(metric, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        // `.temp span { position: absolute; top: 1px }` after the number, in its 24 px `margin-right`.
        tempAttribute.addView(tempBox, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.END })
        tempAttribute.addView(metricRow, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.END })
        info.addView(tempAttribute, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ctx.px(12f) })
        top.addView(info, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        col.addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val showForecast = config.raw.optBoolean("show_forecast", true)
        // HA's weather-forecast card (getForecast, data/weather.ts, frontend 20261125.1): without a `forecast_type` (or
        // with `legacy`) it asks for no forecast and shows the entity's legacy `forecast` attribute when it has more than
        // 2 entries; with one, only what `weather/subscribe_forecast` sends. clock-weather-card asks for a daily one.
        val haForecast = config.type == "weather-forecast"
        val forecastType = config.raw.text("forecast_type")
        val legacyOnly = haForecast && (forecastType == null || forecastType == "legacy")
        if (showForecast) {
            // `.forecast` spans the card's width (its 16 px are its own padding), past the column's.
            col.addView(forecastBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = ctx.px(12f)
                leftMargin = -ctx.px(16f)
                rightMargin = -ctx.px(16f)
            })
            if (legacyOnly) forecastBox.visibility = GONE
        }
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
        // The 100 px box is the card's border box: the text centers in what's inside the border.
        addView(unavailableText, LayoutParams(MATCH_PARENT, ctx.px(UNAVAILABLE_DP) - 2 * borderPx(ctx.theme.cardBorderWidthDp, ctx.dp), Gravity.TOP))

        val eid = config.entity
        if (eid != null) {
            isClickable = true
            setGuardedClickListener { ctx.performAction(ActionConfig.parse(config.raw.optJSONObject("tap_action"), "more-info"), eid) }
            bindHoldAction(holdFor(config.raw, eid), eid)
            bindDoubleTapAction(ActionConfig.doubleTap(config.raw), eid)
            observe(eid) { s ->
                // hui-weather-forecast-card: hui-warning instead of the card while the entity doesn't exist.
                if (showEntityNotFound(eid, s)) return@observe
                val state = s?.state.orEmpty()
                setUnavailable(warnsUnavailable && state == "unavailable")
                if (unavailable) {
                    unavailableText.text = HaText.ui(
                        "ui.panel.lovelace.warning.entity_unavailable",
                        "entity" to "${config.name(s) ?: s?.displayName ?: eid} ($eid)",
                    )
                    // The page's `--ha-line-height-normal` (1.6): `.unavailable` sets none of its own.
                    lineBox(ctx, unavailableText, 16f, 1.6f)
                }
                icon.setCondition(state)
                // HA's formatEntityState: the weather domain's own words, in the user's language.
                condition.text = s?.let { HaDisplay.stateLabel(it) }?.takeIf { it.isNotEmpty() && it != state } ?: conditionLabel(state)
                // HA's weather-forecast card: formatEntityName (device and entity names) when no `name` is set.
                name.text = config.name(s) ?: s?.displayName ?: eid
                val t = s?.attributes?.get("temperature")
                val u = (s?.attributes?.get("temperature_unit") as? String) ?: "°C"
                temp.text = if (t != null) "${(t as? Number)?.let { HaDisplay.formatValue(it.toDouble(), 1) } ?: t} " else "–"
                tempUnit.text = if (t != null) u else ""
                lineBox(ctx, tempUnit, unitSize(), 1.2f)
                updateMetric = { showMetric(s, u, metric, metricIcon, metricRow) }
                updateMetric()
                // Older integrations still carry `forecast` as an attribute: HA's card shows it when it asks for no type;
                // clock-weather-card until the socket answers.
                if (showForecast && !forecastFromSocket && (legacyOnly || !haForecast)) {
                    val legacy = ForecastDay.parseAttribute(s?.attributes?.get("forecast")).orEmpty()
                    val shows = legacy.size > (if (haForecast) 2 else 0)
                    // HA's card has no `.forecast` without one: the current conditions alone are centered in the card.
                    if (legacyOnly) forecastBox.visibility = if (shows) VISIBLE else GONE
                    if (shows) renderForecast(legacy, u)
                    // One that drops to 2 entries or fewer is no forecast: the line under the temperature goes back to
                    // the humidity, not the high and low of a forecast HA no longer has.
                    else if (legacyOnly && lastDays.isNotEmpty()) {
                        // Its days go too, so a later size change doesn't draw them back (applySize, measureCard).
                        forecast = emptyList(); lastDays = emptyList(); forecastRow.removeAllViews(); updateMetric()
                    }
                }
            }
            if (showForecast && !legacyOnly) {
                val type = forecastType ?: "daily"
                // Held open while the card shows, as HA's card holds `subscribeForecast`: each list the integration
                // pushes (most do every half hour or hour) is drawn, so the first column follows the clock. Ended on
                // detach, asked for again on attach, and sent again by the client on a new connection.
                renewing {
                    ctx.subscribeForecast(eid, type) { days ->
                        ctx.main.post {
                            // An empty push keeps what shows: the last list the integration sent, or clock-weather-card's
                            // legacy attribute before the first one.
                            if (days.isEmpty()) return@post
                            forecastFromSocket = true
                            val u = (ctx.store[eid]?.attributes?.get("temperature_unit") as? String) ?: "°C"
                            renderForecast(days, u, hourly = type == "hourly")
                        }
                    }
                }
            }
        }
    }

    /**
     * The line under the temperature, as HA's weather card builds it (no secondary_info_attribute): today's high and
     * low from the forecast ("15.2 °C / 8.1 °C"), else the first forecast entry's precipitation, else the humidity,
     * these two with their icon.
     */
    private fun showMetric(s: EntityState?, unit: String, metric: TextView, icon: MdiIconView, row: View) {
        val (high, low) = extrema(forecast, ctx.now(), HaRelease.has(HaChange.WEATHER_EXTREMA, ctx.haConfig()))
        val text: String
        var iconName: String? = null
        // A humidity an integration reports as text ("55", or a word) is a number only if it reads as one: no cast
        // that throws on the main thread for a template or custom weather entity.
        val humidity = when (val h = s?.attributes?.get("humidity")) {
            is Number -> h.toDouble()
            is String -> h.trim().toDoubleOrNull()
            else -> null
        }?.takeIf { it.isFinite() }
        when {
            high != null || low != null -> text = listOfNotNull(high, low).joinToString(" / ") { "${formatNumber(it)} $unit" }
            forecast.firstOrNull()?.precipitation != null -> {
                val precipUnit = (s?.attributes?.get("precipitation_unit") as? String).orEmpty()
                text = "${formatNumber(forecast.first().precipitation!!)} $precipUnit".trim()
                iconName = "mdi:weather-rainy"
            }
            humidity != null -> {
                text = "${formatNumber(humidity)}%"
                iconName = "mdi:water-percent"
            }
            else -> text = ""
        }
        metric.text = text
        icon.visibility = if (iconName != null) VISIBLE else GONE
        iconName?.let { icon.setIcon(it, ctx.theme.secondaryTextColor) }
        row.visibility = if (text.isEmpty() || widthClass >= WidthClass.VERY_NARROW) GONE else VISIBLE
    }

    /** [hourly] comes from the `forecast_type` asked for, as HA decides; only the legacy attribute has to guess. */
    private fun renderForecast(days: List<ForecastDay>, unit: String, hourly: Boolean = days.size >= 2 && sameDay(days[0].datetime, days[1].datetime)) {
        forecast = days
        lastDays = days
        lastHourly = hourly
        lastUnit = unit
        updateMetric()
        forecastRow.removeAllViews()
        // `.forecast-item`: a 4 px-gap column of the day (12 px), the icon (40 px with 6 px around when tall, 32 with
        // 4 short), the high (16 px) and the low (14 px on a 22.4 px line), each as HA formats the number.
        val iconDp = if (tall) 40f else 32f
        val iconPad = if (tall) 6f else 4f
        for (day in days.take(5)) {
            val cell = LinearLayout(ctx.context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(ctx.px(8f), 0, ctx.px(8f), 0)
                minimumWidth = ctx.px(48f + 16f)
            }
            cell.addView(graphLabel(ctx, 12f, ctx.theme.secondaryTextColor).apply { text = forecastLabel(day.datetime, hourly); gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(WRAP_CONTENT, ctx.px(12f)))
            cell.addView(WeatherIconView(ctx.context).apply { themeVars = ctx.theme.vars; fallbackColor = ctx.theme.primaryTextColor; setCondition(day.condition.orEmpty()) },
                LinearLayout.LayoutParams(ctx.px(iconDp), ctx.px(iconDp)).apply { topMargin = ctx.px(4f + iconPad); bottomMargin = ctx.px(iconPad) })
            cell.addView(graphLabel(ctx, 16f, ctx.theme.primaryTextColor).apply {
                text = day.temperature?.let { forecastNumber(it) + "°" } ?: "–"
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(WRAP_CONTENT, ctx.px(16f)).apply { topMargin = ctx.px(4f) })
            day.templow?.let { low ->
                cell.addView(graphLabel(ctx, 14f, ctx.theme.secondaryTextColor).apply { text = forecastNumber(low) + "°"; gravity = Gravity.CENTER },
                    LinearLayout.LayoutParams(WRAP_CONTENT, (22.4f * ctx.dp).roundToInt()).apply { topMargin = ctx.px(4f) })
            }
            forecastRow.addView(cell, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        forecastRow.contentDescription = "Forecast in $unit"
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val t = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY && MeasureSpec.getSize(heightMeasureSpec) / ctx.dp >= 235f
        val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) null else MeasureSpec.getSize(widthMeasureSpec) / ctx.dp
        val n = WidthClass.of(w)
        if (t != tall || n != widthClass) {
            tall = t
            widthClass = n
            applySize()
        }
        if (unavailable) fitUnavailableWidth(widthMeasureSpec)
        if (unavailable && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY) {
            // Sized by its content (masonry): the 100 px card, as HA's.
            super.measureCard(widthMeasureSpec, MeasureSpec.makeMeasureSpec(ctx.px(UNAVAILABLE_DP), MeasureSpec.EXACTLY))
            return
        }
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
        // `ha-card` centers its content in a column and lets it overflow both ways when the grid gives it less height
        // than the conditions need (a `very-very-narrow` card two rows tall). Only `.content` holds its height: a
        // forecast below it shrinks first (its `overflow` drops its minimum height), as the column already measures.
        if (!unavailable && (body.childCount == 1 || forecastRow.childCount == 0) && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            body.measure(MeasureSpec.makeMeasureSpec(body.measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        }
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        fitSurface()
    }

    /**
     * `.unavailable` centers its text as a flex item, which is never narrower than its longest word: a word wider than
     * the card ("(weather.unavailable)" in 150 px) widens the text and spills past both sides, where Android would
     * break it inside the word.
     */
    private fun fitUnavailableWidth(widthMeasureSpec: Int) {
        val lp = unavailableText.layoutParams as LayoutParams
        val inner = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE
        else MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val pad = unavailableText.paddingLeft + unavailableText.paddingRight
        val longest = unavailableText.text.split(' ').maxOfOrNull { kotlin.math.ceil(unavailableText.paint.measureText(it)).toInt() } ?: 0
        val width = if (longest + pad > inner) longest + pad else MATCH_PARENT
        if (lp.width != width) {
            lp.width = width
            lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        }
    }

    private fun setUnavailable(on: Boolean) {
        if (on == unavailable) return
        unavailable = on
        body.visibility = if (on) GONE else VISIBLE
        unavailableText.visibility = if (on) VISIBLE else GONE
        requestLayout()
    }

    /**
     * A grid slot taller than 100 px keeps its height (HA's `hui-card` fills it), but the card's surface, border and
     * outline end 100 px down, as `ha-card.unavailable`'s `height: 100px` does: the theme's (or card-mod's) surface
     * drawn inset from the bottom. Back to the whole slot once the entity is available.
     */
    private fun fitSurface() {
        val bg = background
        val base = (bg as? UnavailableSurface)?.surface ?: bg
        val inset = if (unavailable) height - ctx.px(UNAVAILABLE_DP) else 0
        if (inset <= 0 || base == null) {
            if (bg is UnavailableSurface) background = base
            return
        }
        if (bg is UnavailableSurface && bg.inset == inset) return
        background = UnavailableSurface(base, inset)
    }

    /** [surface] drawn [inset] px short of the bottom; adds no padding to the card (an [InsetDrawable] would). */
    private class UnavailableSurface(val surface: Drawable, val inset: Int) : InsetDrawable(surface, 0, 0, 0, inset) {
        override fun getPadding(padding: Rect): Boolean {
            padding.set(0, 0, 0, 0)
            return false
        }
    }

    private fun applySize() {
        val stacked = widthClass == WidthClass.VERY_VERY_NARROW
        val column = widthClass >= WidthClass.VERY_NARROW
        // `.icon-image > *`: 64 px, 48 when `short` or `very-very-narrow`; 16 px before `.info`, none when stacked.
        val iconDp = if (tall && !stacked) 64f else 48f
        headerIcon.layoutParams = (headerIcon.layoutParams as LinearLayout.LayoutParams).apply {
            width = ctx.px(iconDp)
            height = ctx.px(iconDp)
            marginEnd = if (stacked) 0 else ctx.px(16f)
        }
        content.stacked = stacked
        // `very-narrow`: `.info` a column (the state over the temperature) at its start, `very-very-narrow` centered,
        // 4 px down; `.name-state` as wide as `.info` (its text at the start), without its 12 px before the temperature.
        info.orientation = if (column) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        info.gravity = when {
            stacked -> Gravity.CENTER_HORIZONTAL
            column -> Gravity.START
            else -> Gravity.TOP
        }
        info.setPadding(0, if (stacked) ctx.px(4f) else 0, 0, 0)
        info.layoutParams = (info.layoutParams as LinearLayout.LayoutParams).apply {
            width = if (stacked) WRAP_CONTENT else 0
            weight = if (stacked) 0f else 1f
        }
        // Stacked, `.info` is as wide as its widest child, which a MATCH_PARENT child of an unbounded LinearLayout
        // doesn't count toward: `.name-state` wraps its state there and sits at the start, where its text would.
        nameState.layoutParams = (nameState.layoutParams as LinearLayout.LayoutParams).apply {
            width = if (stacked) WRAP_CONTENT else if (column) MATCH_PARENT else 0
            weight = if (column) 0f else 1f
            gravity = if (stacked) Gravity.START else Gravity.NO_GRAVITY
        }
        tempAttribute.layoutParams = (tempAttribute.layoutParams as LinearLayout.LayoutParams).apply {
            marginStart = if (column) 0 else ctx.px(12f)
            gravity = if (stacked) Gravity.CENTER_HORIZONTAL else if (column) Gravity.START else Gravity.NO_GRAVITY
        }
        // `very-narrow` hides `.name` and `.attribute`.
        nameLine.visibility = if (column) GONE else VISIBLE
        updateMetric()
        // `.state, .temp`: 3xl, `narrow` xl, and 24 px whenever `short` (its rule comes last).
        val big = if (!tall) 24f else if (narrow) 20f else 28f
        for (v in listOf(condition, temp)) {
            v.textSize = ctx.scaledSp(big)
            v.cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, ctx.scaledSp(big))
            v.layoutParams = v.layoutParams.apply { height = (big * 1.2f * ctx.dp).roundToInt() }
        }
        // `.temp span`: 2xl, `narrow` l; the `.temp`'s margin-right that holds it: 24 px, `narrow` 16.
        val unit = unitSize()
        tempUnit.textSize = ctx.scaledSp(unit)
        tempUnit.typeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, ctx.scaledSp(unit))
        lineBox(ctx, tempUnit, unit, 1.2f)
        tempBox.marginEnd = ctx.px(if (narrow) 16f else 24f)
        // `.content + .forecast`: 16 px, 8 `very-very-narrow`, 12 `short` (its rule comes last).
        (forecastBox.layoutParams as? LinearLayout.LayoutParams)?.topMargin = ctx.px(if (!tall) 12f else if (stacked) 8f else 16f)
        if (lastDays.isNotEmpty()) renderForecast(lastDays, lastUnit, lastHourly)
    }

    private fun unitSize(): Float = if (narrow) 16f else 24f

    /** `.temp` with its `span`: as wide as the number and [marginEnd], the unit drawn from the number's end, 1 px down. */
    private class TempWithUnit(context: android.content.Context, private val number: View, private val unit: View) : ViewGroup(context) {
        var marginEnd = 0
            set(value) { if (field != value) { field = value; requestLayout() } }

        init {
            // The unit may hang a fraction of a pixel past the margin that holds it: neither its bounds nor its (empty)
            // padding box cut it.
            clipChildren = false
            clipToPadding = false
            addView(number, number.layoutParams ?: LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(unit, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            val h = number.layoutParams.height
            number.measure(any, if (h >= 0) MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY) else any)
            unit.measure(any, any)
            setMeasuredDimension(number.measuredWidth + marginEnd, number.measuredHeight)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            number.layout(0, 0, number.measuredWidth, number.measuredHeight)
            val top = Math.round(resources.displayMetrics.density)
            unit.layout(number.measuredWidth, top, number.measuredWidth + unit.measuredWidth, top + unit.measuredHeight)
        }
    }

    /**
     * A `justify-content: space-around` flex row of items at their own widths: the free room split evenly around each
     * item while they fit, and from the start (`safe`) when they don't, the row then as wide as its items.
     */
    private class SpaceAroundRow(context: android.content.Context) : ViewGroup(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            var w = paddingLeft + paddingRight
            var h = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                c.measure(any, any)
                w += c.measuredWidth
                h = maxOf(h, c.measuredHeight)
            }
            val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) w else maxOf(w, MeasureSpec.getSize(widthMeasureSpec))
            setMeasuredDimension(width, h + paddingTop + paddingBottom)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            var used = 0
            for (i in 0 until childCount) used += getChildAt(i).measuredWidth
            val free = (r - l - paddingLeft - paddingRight - used).coerceAtLeast(0).toFloat()
            val around = if (childCount > 0) free / childCount else 0f
            var x = paddingLeft + around / 2f
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                val left = Math.round(x)
                c.layout(left, paddingTop, left + c.measuredWidth, paddingTop + c.measuredHeight)
                x += c.measuredWidth + around
            }
        }
    }

    /** HA's width classes, by the card's width in CSS px (`_sizeController`). */
    internal enum class WidthClass {
        REGULAR, NARROW, VERY_NARROW, VERY_VERY_NARROW;

        companion object {
            fun of(widthDp: Float?): WidthClass = when {
                widthDp == null -> REGULAR
                widthDp < 180f -> VERY_VERY_NARROW
                widthDp < 300f -> VERY_NARROW
                widthDp < 375f -> NARROW
                else -> REGULAR
            }
        }
    }

    /**
     * `.content`: a row while [stacked] is off. Stacked (`very-very-narrow`: `flex-direction: column; flex-wrap: wrap`,
     * items centered) it's one flex line as wide as the content box or its widest item, whichever is wider, starting
     * at the content's start: each item centered in that line, so a state wider than the card ("Partly cloudy" in 150
     * px) runs past the end, not past both sides.
     */
    internal class WeatherContent(context: android.content.Context) : LinearLayout(context) {
        var stacked = false
            set(value) { if (field != value) { field = value; requestLayout() } }

        private fun spec(size: Int) = if (size >= 0) MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (!stacked) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            var w = 0
            var h = paddingTop + paddingBottom
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c.visibility == GONE) continue
                val lp = c.layoutParams as LayoutParams
                c.measure(spec(lp.width), spec(lp.height))
                w = maxOf(w, c.measuredWidth)
                h += c.measuredHeight + lp.topMargin + lp.bottomMargin
            }
            val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) w + paddingLeft + paddingRight else MeasureSpec.getSize(widthMeasureSpec)
            setMeasuredDimension(width, resolveSize(h, heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            if (!stacked) return super.onLayout(changed, l, t, r, b)
            val box = r - l - paddingLeft - paddingRight
            var line = box
            for (i in 0 until childCount) getChildAt(i).takeIf { it.visibility != GONE }?.let { line = maxOf(line, it.measuredWidth) }
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            // The line starts at the content's start edge.
            val lineLeft = if (rtl) r - l - paddingRight - line else paddingLeft
            var y = paddingTop
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c.visibility == GONE) continue
                val lp = c.layoutParams as LayoutParams
                y += lp.topMargin
                val x = lineLeft + (line - c.measuredWidth) / 2
                c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
                y += c.measuredHeight + lp.bottomMargin
            }
        }
    }

    companion object {
        /** `ha-card.unavailable`'s height. */
        private const val UNAVAILABLE_DP = 100f

        /**
         * HA's `getWeatherExtrema` (`data/weather.ts`): today's high and low over the forecast's first entries that
         * fall on today ([nowMs]'s day of the month, in the device's time zone as the browser's `getDate()`), stopping at
         * the first that doesn't. JavaScript's falsy checks are kept: a 0 °C high or low counts as none, as in HA, and
         * an entry without a `templow` (or with 0) offers its temperature as the low.
         */
        internal fun extrema(forecast: List<ForecastDay>, nowMs: Long, since202612: Boolean = true): Pair<Double?, Double?> {
            val cal = java.util.Calendar.getInstance()
            cal.timeInMillis = nowMs
            val today = cal.get(java.util.Calendar.DAY_OF_MONTH)
            var high: Double? = null
            var low: Double? = null
            // HA 2026.12's getWeatherExtrema: a 0° high or low counts, and an hour without a temperature is skipped.
            if (since202612) {
                for (day in forecast) {
                    val date = parseIso(day.datetime) ?: break
                    cal.time = date
                    if (cal.get(java.util.Calendar.DAY_OF_MONTH) != today) break
                    val t = day.temperature?.takeIf { !it.isNaN() } ?: continue
                    if (high == null || t > high) high = t
                    val tl = day.templow?.takeIf { !it.isNaN() }
                    if (tl != null && (low == null || tl < low)) low = tl
                    if (tl == null && (low == null || t < low)) low = t
                }
                return high to low
            }
            // Before: JavaScript's truthiness, so a 0° high or low read as none.
            fun unset(v: Double?) = v == null || v == 0.0 || v.isNaN()
            for (day in forecast) {
                val date = parseIso(day.datetime) ?: break
                cal.time = date
                if (cal.get(java.util.Calendar.DAY_OF_MONTH) != today) break
                val t = day.temperature
                if (t != null && (unset(high) || t > high!!)) high = t
                val tl = day.templow
                if (tl != null && (unset(low) || tl < low!!)) low = tl
                if (unset(tl) && t != null && (unset(low) || t < low!!)) low = t
            }
            return high.takeUnless { unset(it) } to low.takeUnless { unset(it) }
        }

        /** HA's English condition names, until the weather domain's translations are in. */
        fun conditionLabel(state: String): String = when (state) {
            "clear-night" -> "Clear, night"
            "partlycloudy" -> "Partly cloudy"
            "snowy-rainy" -> "Snowy, rainy"
            "lightning-rainy" -> "Lightning, rainy"
            "windy-variant" -> "Windy"
            "exceptional" -> "Exceptional"
            "" -> "Weather"
            else -> state.replace('-', ' ').replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }
        }

        /** HA's `formatNumber` of a forecast value: as given, up to three decimals, grouped ("16.7", "1,012"). */
        internal fun forecastNumber(v: Double): String = HaDisplay.formatValue(v, 3)

        /** A number as HA's formatNumber shows it: no trailing ".0", one decimal kept ("76", "12.2"). */
        private fun formatNumber(v: Double): String = HaDisplay.formatValue(v, 1)

        private fun parseIso(iso: String): Date? = runCatching {
            val clean = iso.replace(Regex("\\.\\d+"), "").replace("Z", "+00:00")
            val fixed = if (clean.length > 19 && (clean[19] == '+' || clean[19] == '-')) clean.substring(0, 22) + clean.substring(23) else clean
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).parse(fixed)
        }.getOrNull()

        private fun sameDay(a: String, b: String): Boolean = a.length >= 10 && b.length >= 10 && a.substring(0, 10) == b.substring(0, 10)

        /** HA's forecast label: `formatDateWeekdayShort` ("Wed") for a day, `formatTime` ("2:00 PM") for an hour. */
        fun forecastLabel(iso: String, hourly: Boolean): String {
            val date = parseIso(iso) ?: return iso.take(10)
            return if (hourly) HaFormat.formatTime(date.time) else HaFormat.formatDateWeekdayShort(date.time)
        }
    }
}

/**
 * HA's weather picture for a condition ([HaWeatherSvg], from the frontend's `getWeatherStateSVG`), or for a condition
 * HA has no picture for ("exceptional"), its MDI glyph in [fallbackColor], as HA's `getWeatherStateIcon` does.
 */
class WeatherIconView(context: Context) : View(context) {
    private var condition = ""
    private var night = false
    internal val currentCondition: String get() = condition
    internal val isNight: Boolean get() = night

    /** Theme variables (no `--`), for HA's `--weather-icon-*-color` overrides. */
    var themeVars: Map<String, String> = emptyMap()
    var fallbackColor: Int = 0xFFE1E1E1.toInt()
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyphPath = Path()
    private val glyphMatrix = Matrix()

    fun setCondition(value: String, nightTime: Boolean = false) {
        if (value == condition && nightTime == night) return
        condition = value
        night = nightTime
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return
        canvas.save()
        canvas.translate((width - size) / 2f, (height - size) / 2f)
        val svg = HaWeatherSvg.forCondition(condition, night, themeVars)
        if (svg != null) {
            svg.draw(canvas, size, size, context)
        } else if (condition.isNotEmpty()) {
            glyphMatrix.setScale(size / 24f, size / 24f)
            glyphPath.set(MdiIcons.pathFor(MdiIcons.weatherIcon(condition).removePrefix("mdi:")))
            glyphPath.transform(glyphMatrix)
            glyph.color = fallbackColor
            canvas.drawPath(glyphPath, glyph)
        }
        canvas.restore()
    }
}

internal object ClockWeatherCardSpec : CardSpec(
    type = "custom:clock-weather-card",
    build = { WeatherCardView(ctx, card) },
)

internal object WeatherForecastCardSpec : CardSpec(
    type = "weather-forecast",
    build = { WeatherCardView(ctx, card) },
    masonry = MasonrySize.Static {
        1 + (if (raw.opt("show_current") != false) 1 else 0) + (if (raw.opt("show_forecast") != false) 1 else 0) +
            (if (raw.optString("forecast_type") == "daily") 1 else 0)
    },
    // hui-weather-forecast-card's getGridOptions: one row, one for the current conditions, one for the
    // forecast and one more for a daily one.
    gridDefaults = {
        val current = raw.optBoolean("show_current", true)
        val forecast = raw.optBoolean("show_forecast", true)
        HaGridSize(12, 1 + (if (current) 1 else 0) + (if (forecast) 1 + (if (raw.optString("forecast_type") == "daily") 1 else 0) else 0))
    },
    fullHeight = true,
    heavy = { true },
    configError = { entityCard() },
)
