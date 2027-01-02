/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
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
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.followPageParagraph
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.PageHorizontalScrollView
import dev.glassworks.engine.vitro.ui.PausableTimer
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.WaitingRoom
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.bindHaActions
import dev.glassworks.engine.vitro.ui.cssRow
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.whileShown
import dev.glassworks.ui.Inter
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/** Native HA `weather-forecast` (`hui-weather-forecast-card`, 20261125.1). */
class WeatherCardView(ctx: VitroCardContext, config: CardConfig) : CardSurface(ctx) {
    /**
     * `.forecast`: a row of `.forecast-item`s (or `.forecast-day` groups for tall `twice_daily`), spread
     * `space-around` while they fit and scrolling sideways when they don't, 16 px in from the card's edges and faded
     * over its last 16 px (`mask-image`).
     */
    private val forecastRow = SpaceAroundRow(ctx.context).apply {
        setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
        clipChildren = false
        clipToPadding = false
    }
    // `overflow-x: auto`: in a right-to-left page it opens at its right end, where the first day is, and keeps its
    // place from there across layouts ([PageHorizontalScrollView], #3104).
    private val forecastScroll = PageHorizontalScrollView(ctx.context).apply {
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

    private val isHaWeatherCard = config.type == "weather-forecast"
    private val januaryForecast = isHaWeatherCard && HaRelease.has(HaChange.WEATHER_FORECAST_HEADER, ctx.haConfig())
    private val showCurrent = config.raw.optBoolean("show_current", true)
    private val showForecast = config.raw.optBoolean("show_forecast", true)
    // HA `getForecast` (`data/weather.ts:693`) checks `forecast_type === undefined`: JSON `null` is defined-but-null
    // (no subscription and no legacy fallback), whereas omitting the key allows legacy `attributes.forecast`.
    private val hasConfiguredType = config.raw.has("forecast_type")
    private val configuredType: String? =
        if (hasConfiguredType && !config.raw.isNull("forecast_type")) config.raw.optString("forecast_type", "") else null
    private val forecastSlots = WeatherForecastHelpers.parseForecastSlots(config.raw)
    private val roundTemperature = config.raw.optBoolean("round_temperature", false)
    // Matches HA's hui-weather-forecast-card.ts:414 (`this._config.secondary_info_attribute !== undefined`): both an
    // empty string and JSON `null` still take the attribute branch and render "Unknown" (compute_attribute_display.ts:61-62).
    private val secondaryInfoAttribute: String? =
        if (config.raw.has("secondary_info_attribute")) {
            if (config.raw.isNull("secondary_info_attribute")) "" else config.raw.optString("secondary_info_attribute", "")
        } else {
            null
        }

    private var currentState: EntityState? = null
    private var socketForecast: List<ForecastDay>? = null
    private var socketForecastType: WeatherForecastHelpers.ForecastType? = null
    private var forecastFromSocket = false
    private var lastUnit = "°C"

    /**
     * `_isForecastLoading`, from January: the first forecast of the configured type is on its way, and hidden days have its room
     * in the row meanwhile. An empty answer or a refusal ends it too, where earlier releases keep waiting.
     */
    private var firstRead = false
    private var request: ForecastRequest? = null
    private var renderedDayKey: String? = null
    private val midnight = PausableTimer(ctx.main) { if (failure == null) guarded("midnight") { refreshForecast(); scheduleMidnight() } }
    internal val standIn: View get() = forecastScroll
    internal override val room = WaitingRoom(this) { forecastScroll }

    /** The sliced forecast currently shown (empty without one, or with `show_forecast: false`). */
    private var forecast: List<ForecastDay> = emptyList()

    /** The days in [forecastRow]: [forecast]'s, or the ones that stand in for it. */
    private var row: List<ForecastDay> = emptyList()
    private var forecastType: WeatherForecastHelpers.ForecastType = WeatherForecastHelpers.ForecastType.DAILY

    /**
     * HA's size classes (`_sizeController`): `tall` from 235 px of height (a 64 px icon, a 28 px state and
     * temperature, 40 px forecast icons, `showDayHeader` for `twice_daily`), else `short` (48, 24 and 32 px,
     * `showInlineDayLabel` for `twice_daily`).
     */
    private var tall = false

    /**
     * HA's width class (`_sizeController`, the card's own width): `narrow` under 375 px, `very-narrow` under 300 (the
     * name and the line under the temperature hidden, the state over the temperature), `very-very-narrow` under 180
     * (the icon over them, centered).
     */
    private var widthClass = WidthClass.REGULAR
    private val narrow get() = widthClass != WidthClass.REGULAR

    private val headerIcon = WeatherIconView(ctx.context).apply { followColors(ctx) }
    /** `.name` and `.attribute`; `.state` and `.temp`, regular and narrow; and `.short`'s own 24 px, no variable. */
    private val bodyCss = ctx.pageSize(PageSize.M)
    private val stateCss = ctx.pageSize(PageSize.XXXL)
    private val narrowStateCss = ctx.pageSize(PageSize.XL)
    private val shortStateCss = ctx.fixedTextSize(24f)

    /** `.temp span`: the unit, in a card that isn't narrow. */
    private val unitCss = ctx.pageSize(PageSize.XXL)

    private val condition = cssText(ctx, shortStateCss, ctx.cardInk).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val temp = cssText(ctx, shortStateCss, ctx.cardInk).apply {
        layoutParams = ViewGroup.LayoutParams(WRAP_CONTENT, (shortStateCss * 1.2f * ctx.dp * ctx.theme.fontScale).roundToInt())
    }
    private val tempUnit = cssText(ctx, unitCss, ctx.cardInk).apply { maxLines = 1 }

    /** January puts the unit in the line. Earlier versions position it over a fixed right margin. */
    private val tempBox = TempWithUnit(ctx.context, temp, tempUnit).apply {
        if (!januaryForecast) marginEnd = ctx.px(24f)
    }

    /** Fills the line under the temperature from the entity's state and [forecast] (set by the init block). */
    private var updateMetric: () -> Unit = {}

    /** `.content`: the icon, then `.info`; one column of them, centered, when `very-very-narrow`. */
    private val content = WeatherContent(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
    }

    /** `.info`: `.name-state` and `.temp-attribute` side by side, or stacked when `very-narrow`. */
    private val info = PageLinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.TOP
        clipChildren = false
        clipToPadding = false
    }
    private val nameState = PageLinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    private val name = cssText(ctx, bodyCss, ctx.secondaryInk).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val nameLine: View

    /** `.temp-attribute`: the temperature over the line under it ([metricRow]). */
    private val tempAttribute = PageLinearLayout(ctx.context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.END
        clipChildren = false
        clipToPadding = false
    }
    private val metricRow: View
    private val metric = cssText(ctx, bodyCss, ctx.secondaryInk).apply { gravity = Gravity.END; maxLines = 1 }
    private val metricIcon = MdiIconView(ctx.context)
    private val lines = WeatherCardLines(ctx, this, headerIcon, condition, name, temp, tempUnit, metric)

    /** The conditions and the forecast; hidden while [unavailable]. */
    private val body = CssColumn(ctx.context)

    /** `--ha-font-size-l`: a narrow card's unit and the unavailable card's words. */
    private val largeCss = ctx.pageSize(PageSize.L)

    /**
     * HA's `ha-card.unavailable`: "Entity is currently unavailable: <name> (<entity>)" in 16 px, centered in a
     * 100 px card ([UnavailableSurface]). From January this is a minimum and the warning fills its slot.
     */
    private val unavailableText = graphLabel(ctx, ctx.pageCssPx(PageSize.L), ctx.cardInk).apply {
        gravity = Gravity.CENTER
        visibility = GONE
    }
    private var unavailable = false

    init {
        contentSpills = isHaWeatherCard
        onCardModApplied(activeCardMod)
        val col = body.apply {
            orientation = LinearLayout.VERTICAL
            clipToPadding = false
            clipChildren = false
        }
        fun line(view: View, heightDp: Float) = MirrorFrameLayout(ctx.context).apply {
            addView(view, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
            minimumHeight = ctx.px(heightDp)
        }
        content.addView(headerIcon, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)).apply { marginEnd = ctx.px(16f) })
        nameLine = line(name, bodyCss * 1.2f * ctx.theme.fontScale)
        nameState.addView(condition, LinearLayout.LayoutParams(WRAP_CONTENT, (shortStateCss * 1.2f * ctx.dp * ctx.theme.fontScale).roundToInt()))
        nameState.addView(nameLine)
        info.addView(nameState, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        // .name-state inherits the page direction. The temperature and its attribute explicitly use ltr.
        condition.followPageParagraph()
        name.followPageParagraph()
        condition.gravity = Gravity.CENTER_VERTICAL
        temp.gravity = Gravity.CENTER_VERTICAL
        metricRow = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP or Gravity.END
            // HA `.attribute { direction: ltr }` (`hui-weather-forecast-card.ts:861-864`).
            layoutDirection = LAYOUT_DIRECTION_LTR
            addView(metricIcon, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)).apply {
                marginEnd = metric.paint.measureText(" ").roundToInt()
            })
            addView(metric, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        tempAttribute.addView(tempBox, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.END })
        tempAttribute.addView(metricRow, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.END })
        info.addView(tempAttribute, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ctx.px(12f) })
        content.addView(info, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        col.addView(content, ctx.cssRow(MATCH_PARENT, ICON, least = true))
        // `.forecast` spans the card's width (its 16 px are its own padding), past the column's; hidden when absent.
        forecastBox.visibility = GONE
        col.addView(forecastBox, forecastRowParams(12f))
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
        addView(unavailableText, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))

        ctx.onColors(this) {
            val ink = ctx.cardInk
            val secondary = ctx.secondaryInk
            condition.setTextColor(ink)
            temp.setTextColor(ink)
            tempUnit.setTextColor(ink)
            unavailableText.setTextColor(ink)
            name.setTextColor(secondary)
            metric.setTextColor(secondary)
            metricIcon.tintColor = secondary
        }
        updateMetric = { showMetric(currentState, metric, metricIcon, metricRow) }

        val eid = config.entity
        if (eid != null) {
            val subTypeWire = when {
                !showForecast -> null
                !isHaWeatherCard -> configuredType?.ifEmpty { null } ?: "daily"
                configuredType != null && configuredType.isNotEmpty() && configuredType != "legacy" -> configuredType
                else -> null
            }
            // Core without the weather integration takes no subscription.
            val awaitsForecast = isHaWeatherCard && subTypeWire != null && HaRelease.hasReported(HaChange.CARD_READ_SPACE, ctx.haConfig()) &&
                ctx.haConfig().optJSONArray("components")?.let { c -> (0 until c.length()).any { c.opt(it) == "weather" } } != false
            firstRead = awaitsForecast
            isClickable = true
            bindHaActions(ctx, config.raw, eid, defaultTap = "more-info", defaultHold = "none")
            observe(eid) { s ->
                if (showEntityNotFound(eid, s)) {
                    if (firstRead) currentState = null
                    return@observe room.end()
                }
                currentState = s
                val state = s?.state.orEmpty()
                setUnavailable(isHaWeatherCard && state == "unavailable")
                if (unavailable) {
                    unavailableText.text = HaText.ui(
                        "ui.panel.lovelace.warning.entity_unavailable",
                        "entity" to "${config.name(s) ?: s?.displayName ?: eid} ($eid)",
                    )
                    lineBox(ctx, unavailableText, largeCss, 1.6f)
                    room.end()
                }
                headerIcon.setCondition(state)
                condition.text = s?.let { HaDisplay.stateLabel(it) }?.takeIf { it.isNotEmpty() && it != state } ?: conditionLabel(state)
                name.text = config.name(s) ?: s?.displayName ?: eid
                val t = s?.attributes?.get("temperature")
                val u = s?.let { WeatherForecastHelpers.weatherUnit(ctx.haConfig(), it, "temperature") }?.ifEmpty { null } ?: "°C"
                lastUnit = u
                temp.text = if (t != null) {
                    val num = when (t) {
                        is Number -> t.toDouble()
                        is String -> t.trim().toDoubleOrNull()
                        else -> null
                    }?.takeIf { it.isFinite() }
                    val formatted = num?.let { WeatherForecastHelpers.formatTemperatureNumber(it, roundTemperature) } ?: t.toString()
                    "$formatted "
                } else {
                    "–"
                }
                tempUnit.text = if (t != null) u else ""
                lineBox(ctx, tempUnit, unitSize(), 1.2f)
                refreshForecast()
                room.count()
                if (s != null) request?.entityCame()
            }
            if (subTypeWire != null) {
                val parsedSubType = WeatherForecastHelpers.ForecastType.fromWire(subTypeWire)
                if (awaitsForecast) renewing { followForecast(eid, subTypeWire, parsedSubType) }
                else renewing {
                    val active = java.util.concurrent.atomic.AtomicBoolean(true)
                    val unsub = ctx.whileShown.subscribeForecast(eid, subTypeWire) { days ->
                        ctx.main.post {
                            if (!active.get()) return@post
                            guarded("forecast") {
                                if (days.isEmpty()) return@guarded
                                forecastFromSocket = true
                                socketForecast = days
                                socketForecastType = parsedSubType ?: WeatherForecastHelpers.ForecastType.DAILY
                                refreshForecast()
                            }
                        }
                    }
                    return@renewing {
                        active.set(false)
                        unsub()
                    }
                }
            }
        }
    }

    /** The room comes back with every request until the first answer. */
    private fun followForecast(eid: String, wire: String, type: WeatherForecastHelpers.ForecastType?): () -> Unit {
        var answered = false
        val asks = ForecastRequest(ctx, eid, wire, asking = {
            if (!firstRead && !answered) guarded("forecast") {
                firstRead = true
                refreshForecast()
                room.count()
            }
        }) { days ->
            guarded("forecast") {
                firstRead = false
                if (days != null) {
                    answered = true
                    socketForecast = days
                    socketForecastType = type ?: WeatherForecastHelpers.ForecastType.DAILY
                }
                refreshForecast()
                room.end()
            }
        }
        request = asks
        val holds = room.follow { firstRead && currentState != null && !unavailable }
        val follows = asks.follow()
        return {
            holds()
            follows()
        }
    }

    private fun scheduleMidnight() { if (isAttachedToWindow && failure == null) midnight.schedule(WeatherForecastHelpers.msUntilMidnight(ctx.now())) else midnight.cancel() }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); midnight.setPaused(paused); scheduleMidnight() }
    override fun onDetachedFromWindow() { midnight.cancel(); super.onDetachedFromWindow() }
    override fun onCardFailed() { midnight.cancel(); super.onCardFailed() }
    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        if (!paused && renderedDayKey != null && WeatherForecastHelpers.dayKey(ctx.now()) != renderedDayKey) {
            midnight.cancel(); midnight.setPaused(false); guarded("midnight") { refreshForecast(); scheduleMidnight() }
        } else midnight.setPaused(paused)
    }

    /** Re-resolves the displayed forecast from socket/legacy data, toggles `.content` / `.forecast`, and re-renders. */
    private fun refreshForecast() {
        renderedDayKey = WeatherForecastHelpers.dayKey(ctx.now())
        val resolved = when {
            !showForecast -> null
            isHaWeatherCard -> WeatherForecastHelpers.resolveForecast(
                currentState?.attributes,
                socketForecast,
                socketForecastType,
                configuredType,
                hasConfiguredType,
            )
            forecastFromSocket && socketForecast != null ->
                WeatherForecastHelpers.ResolvedForecast(socketForecast!!, socketForecastType ?: WeatherForecastHelpers.ForecastType.DAILY)
            else -> WeatherForecastHelpers.parseLegacyList(currentState?.attributes).takeIf { it.isNotEmpty() }?.let {
                WeatherForecastHelpers.ResolvedForecast(it, WeatherForecastHelpers.ForecastType.DAILY)
            }
        }
        // Matches HA's hui-weather-forecast-card.ts:315-319: `forecast` is defined (truthy even if empty `[]`) whenever
        // `show_forecast !== false && forecastData?.forecast?.length`, sliced via JS `slice(0, forecast_slots ?? 5)`.
        val sliced = resolved?.items?.let { WeatherForecastHelpers.sliceForecast(it, forecastSlots) }
        val standsIn = firstRead && resolved?.items.isNullOrEmpty()
        val hasForecast = standsIn || resolved != null && resolved.items.isNotEmpty()
        forecast = sliced.orEmpty()
        forecastType = resolved?.type ?: WeatherForecastHelpers.ForecastType.DAILY
        row = if (standsIn) {
            forecastType = WeatherForecastHelpers.ForecastType.fromWire(configuredType) ?: forecastType
            WeatherForecastHelpers.standInForecast(forecastType, currentState?.state.orEmpty(), forecastSlots, ctx.now())
        } else forecast
        forecastScroll.visibility = if (standsIn) INVISIBLE else VISIBLE

        val hasCurrent = !isHaWeatherCard || !hasForecast || showCurrent
        content.visibility = if (hasCurrent) VISIBLE else GONE
        forecastBox.visibility = if (hasForecast) VISIBLE else GONE
        updateForecastTopMargin()
        updateMetric()
        // Stand-ins only once the card is measured: an answer that comes before needs none.
        if (hasForecast && row.isNotEmpty() && (!standsIn || forecastRow.childCount > 0)) renderForecast() else forecastRow.removeAllViews()
    }

    private fun renderForecast() {
        WeatherForecastHelpers.renderForecastRow(ctx, forecastRow, row, forecastType, tall, roundTemperature, lastUnit)
    }

    private fun forecastRowParams(topCss: Float) = ctx.cssRow(MATCH_PARENT, top = topCss).apply {
        leftMargin = -ctx.px(16f)
        rightMargin = -ctx.px(16f)
    }

    private fun updateForecastTopMargin() {
        val lp = forecastBox.layoutParams as? LinearLayout.LayoutParams ?: return
        val css = if (content.visibility != VISIBLE) 0f else if (!tall) 12f else if (widthClass == WidthClass.VERY_VERY_NARROW) 8f else 16f
        if (lp.topMargin != ctx.px(css)) forecastBox.layoutParams = forecastRowParams(css)
    }

    private fun showMetric(s: EntityState?, metric: TextView, icon: MdiIconView, row: View) {
        val info = when {
            s == null -> WeatherForecastHelpers.SecondaryInfo(null, "")
            secondaryInfoAttribute != null -> WeatherForecastHelpers.secondaryInfoForAttribute(ctx.haConfig(), s, secondaryInfoAttribute, roundTemperature)
            else -> {
                val now = ctx.now()
                val first = forecast.firstOrNull()
                // Which line it is, if any, goes by the forecast: none until then, rather than one that's replaced.
                if (firstRead) WeatherForecastHelpers.SecondaryInfo(null, "")
                else if (januaryForecast && forecastType == WeatherForecastHelpers.ForecastType.DAILY && first?.temperature != null &&
                    WeatherForecastHelpers.parseIsoMs(first.datetime)?.let { WeatherForecastHelpers.dayKey(it) } == WeatherForecastHelpers.dayKey(now)
                ) WeatherForecastHelpers.SecondaryInfo(null, "")
                else WeatherForecastHelpers.defaultSecondaryInfo(ctx.haConfig(), s, forecast, now, roundTemperature)
            }
        }
        metric.text = info.text
        icon.visibility = if (info.icon != null) VISIBLE else GONE
        info.icon?.let { icon.setIcon(it, ctx.secondaryInk) }
        row.visibility = if (info.text.isEmpty() || widthClass >= WidthClass.VERY_NARROW) GONE else VISIBLE
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val t = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightMeasureSpec) / ctx.dp >= 235f
            // A panel view asks for the card's own height before it gives it one (PanelScrollView): the size it has stays, or each
            // change would build the forecast and set every text for the small size and then for the tall one again (#3904).
            MeasureSpec.AT_MOST -> tall
            else -> false
        }
        val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) null else MeasureSpec.getSize(widthMeasureSpec) / ctx.dp
        val n = WidthClass.of(w)
        if (t != tall || n != widthClass) {
            tall = t
            widthClass = n
            applySize()
        }
        if (firstRead && !unavailable && forecastRow.childCount == 0 && row.isNotEmpty()) renderForecast()
        if (unavailable) fitUnavailableWidth(widthMeasureSpec)
        if (unavailable && !januaryForecast && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY) {
            super.measureCard(widthMeasureSpec, MeasureSpec.makeMeasureSpec(ctx.px(UNAVAILABLE_DP), MeasureSpec.EXACTLY))
            return
        }
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
        if (!unavailable && forecastBox.visibility != VISIBLE && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            body.measure(MeasureSpec.makeMeasureSpec(body.measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        }
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        fitSurface()
        if (unavailable) return
        // Alone in a card taller than it, `.content` is centered (`justify-content: center`).
        val alone = forecastBox.visibility != VISIBLE && height - paddingTop - paddingBottom > body.measuredHeight
        lines.place(content, alone, metricIcon.takeIf { it.visibility == VISIBLE }, metricRow.visibility == VISIBLE,
            column = widthClass >= WidthClass.VERY_NARROW, stacked = widthClass == WidthClass.VERY_VERY_NARROW)
    }

    private fun fitUnavailableWidth(widthMeasureSpec: Int) {
        val lp = unavailableText.layoutParams as LayoutParams
        val inner = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE
        else MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val warningHeight = (ctx.px(UNAVAILABLE_DP) - paddingTop - paddingBottom).coerceAtLeast(0)
        if (januaryForecast) {
            lp.height = MATCH_PARENT
            if (unavailableText.minimumHeight != warningHeight) unavailableText.minimumHeight = warningHeight
        } else lp.height = warningHeight
        val pad = unavailableText.paddingLeft + unavailableText.paddingRight
        val longest = unavailableText.text.split(' ').maxOfOrNull { kotlin.math.ceil(unavailableText.paint.measureText(it)).toInt() } ?: 0
        val width = if (longest + pad > inner) longest + pad else MATCH_PARENT
        if (lp.width != width) {
            lp.width = width
            lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        }
    }

    // The column and warning carry ha-card's defaults until card-mod replaces them. .content keeps its 16 px sides.
    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
        fun defaultPad(dp: Float) = if (mod.paddingInsets == null) ctx.px(dp) else 0
        val ends = if (mod.paddingInsets == null) 16f else 0f
        body.cssPadding(ctx, ctx.px(16f), ends, ctx.px(16f), ends)
        unavailableText.setPadding(defaultPad(20f), defaultPad(10f), defaultPad(20f), defaultPad(10f))
    }

    private fun setUnavailable(on: Boolean) {
        if (on == unavailable) return
        unavailable = on
        body.visibility = if (on) GONE else VISIBLE
        unavailableText.visibility = if (on) VISIBLE else GONE
        requestLayout()
    }

    private fun fitSurface() {
        val bg = background
        val base = (bg as? UnavailableSurface)?.surface ?: bg
        val inset = if (unavailable && !januaryForecast) height - ctx.px(UNAVAILABLE_DP) else 0
        if (inset <= 0 || base == null) {
            if (bg is UnavailableSurface) background = base
            return
        }
        if (bg is UnavailableSurface && bg.inset == inset) return
        background = UnavailableSurface(base, inset)
    }

    private class UnavailableSurface(val surface: Drawable, val inset: Int) : InsetDrawable(surface, 0, 0, 0, inset) {
        override fun getPadding(padding: Rect): Boolean {
            padding.set(0, 0, 0, 0)
            return false
        }
    }

    private fun applySize() {
        val stacked = widthClass == WidthClass.VERY_VERY_NARROW
        val column = widthClass >= WidthClass.VERY_NARROW
        val iconDp = if (tall && !stacked) 64f else ICON
        headerIcon.layoutParams = (headerIcon.layoutParams as LinearLayout.LayoutParams).apply {
            width = ctx.px(iconDp)
            height = ctx.px(iconDp)
            marginEnd = if (stacked) 0 else ctx.px(16f)
        }
        content.stacked = stacked
        content.layoutParams = ctx.cssRow(MATCH_PARENT, iconDp, least = true)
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
        nameState.layoutParams = (nameState.layoutParams as LinearLayout.LayoutParams).apply {
            width = if (stacked) WRAP_CONTENT else if (column) MATCH_PARENT else 0
            weight = if (column) 0f else 1f
            gravity = if (stacked) Gravity.START else Gravity.NO_GRAVITY
        }
        tempAttribute.layoutParams = (tempAttribute.layoutParams as LinearLayout.LayoutParams).apply {
            marginStart = if (column) 0 else ctx.px(12f)
            gravity = if (stacked) Gravity.CENTER_HORIZONTAL else if (column) Gravity.START else Gravity.NO_GRAVITY
        }
        nameLine.visibility = if (column) GONE else VISIBLE
        updateMetric()
        val big = if (!tall) shortStateCss else if (narrow) narrowStateCss else stateCss
        for (v in listOf(condition, temp)) {
            v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, big * ctx.theme.fontScale)
            v.cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, big * ctx.theme.fontScale)
            v.layoutParams = v.layoutParams.apply { height = (big * 1.2f * ctx.dp * ctx.theme.fontScale).roundToInt() }
        }
        val unit = unitSize()
        tempUnit.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, unit * ctx.theme.fontScale)
        tempUnit.typeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, unit * ctx.theme.fontScale)
        lineBox(ctx, tempUnit, unit, 1.2f)
        if (!januaryForecast) tempBox.marginEnd = ctx.px(if (narrow) 16f else 24f)
        updateForecastTopMargin()
        if (forecast.isNotEmpty() || forecastRow.childCount > 0) renderForecast()
    }

    private fun unitSize(): Float = if (narrow) largeCss else unitCss

    /** Both versions top-align the unit 1 px down. Only an absolutely positioned unit needs [marginEnd]. */
    private class TempWithUnit(context: Context, private val number: View, private val unit: View) : ViewGroup(context) {
        var marginEnd: Int? = null
            set(value) { if (field != value) { field = value; requestLayout() } }

        init {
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
            setMeasuredDimension(number.measuredWidth + (marginEnd ?: unit.measuredWidth), number.measuredHeight)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            number.layout(0, 0, number.measuredWidth, number.measuredHeight)
            val top = Math.round(resources.displayMetrics.density)
            unit.layout(number.measuredWidth, top, number.measuredWidth + unit.measuredWidth, top + unit.measuredHeight)
        }
    }

    /** `justify-content: space-around` flex row: spreads extra width around children while they fit, starts at padding when overflowing. */
    private class SpaceAroundRow(context: Context) : ViewGroup(context), ExactHeight {
        /** Its tallest item's, before that's rounded. */
        override var exactHeightPx = Float.NaN
            private set

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            var w = paddingLeft + paddingRight
            var h = 0
            var exact = 0.0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                c.measure(any, any)
                w += c.measuredWidth
                h = maxOf(h, c.measuredHeight)
                exact = maxOf(exact, ExactHeight.of(c, c.measuredHeight).let { if (it.isNaN()) c.measuredHeight.toDouble() else it })
            }
            exactHeightPx = (exact + paddingTop + paddingBottom).toFloat()
            val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) w else maxOf(w, MeasureSpec.getSize(widthMeasureSpec))
            setMeasuredDimension(width, h + paddingTop + paddingBottom)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            var used = 0
            for (i in 0 until childCount) used += getChildAt(i).measuredWidth
            val free = (r - l - paddingLeft - paddingRight - used).coerceAtLeast(0).toFloat()
            val around = if (childCount > 0) free / childCount else 0f
            val rtl = pageRtl(this)
            var x = if (rtl) (r - l - paddingRight) - around / 2f else paddingLeft + around / 2f
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                val left = Math.round(if (rtl) x - c.measuredWidth else x)
                c.layout(left, paddingTop, left + c.measuredWidth, paddingTop + c.measuredHeight)
                x += if (rtl) -(c.measuredWidth + around) else (c.measuredWidth + around)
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

    /** `.content`: a row while [stacked] is off; centered column starting at content start when `very-very-narrow`. */
    internal class WeatherContent(context: Context) : LinearLayout(context) {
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
            if (!stacked) {
                super.onLayout(changed, l, t, r, b)
                // A flex row: the icon on the right in a right-to-left page (#3104).
                mirrorChildren(this)
                return
            }
            val box = r - l - paddingLeft - paddingRight
            var line = box
            for (i in 0 until childCount) getChildAt(i).takeIf { it.visibility != GONE }?.let { line = maxOf(line, it.measuredWidth) }
            val rtl = pageRtl(this)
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

    /**
     * `.info`, `.name-state` and `.temp-attribute`: flex boxes whose items start at the inline start, row or column, so
     * a right-to-left page has them on the right, and `.temp-attribute`'s `align-items: flex-end` on the left (#3104).
     * Each child moves across the box's width ([mirrorChildren]); what's inside it stays as it is (`.temp` and
     * `.attribute` are `direction: ltr`).
     */
    private class PageLinearLayout(context: Context) : LinearLayout(context) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            mirrorChildren(this)
        }
    }

    companion object {
        private const val UNAVAILABLE_DP = 100f

        /** `.icon-image`: 48 px, and what `.content` is at least as high as. 64 px in a tall card. */
        private const val ICON = 48f

        internal fun extrema(forecast: List<ForecastDay>, nowMs: Long): Pair<Double?, Double?> =
            WeatherForecastHelpers.extrema(forecast, nowMs)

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

        internal fun forecastNumber(v: Double): String = HaDisplay.formatValue(v, 3)

        /** HA's forecast label: `formatDateWeekdayShort` ("Wed") for a day, `formatTime` ("2:00 PM") for an hour. */
        fun forecastLabel(iso: String, hourly: Boolean): String {
            val ms = WeatherForecastHelpers.parseIsoMs(iso) ?: return iso.take(10)
            return if (hourly) WeatherForecastHelpers.forecastTimeLabel(ms) else WeatherForecastHelpers.forecastDayLabel(ms)
        }
    }
}

internal object WeatherForecastCardSpec : CardSpec(
    type = "weather-forecast",
    build = { WeatherCardView(ctx, card) },
    masonry = MasonrySize.Static {
        1 + (if (raw.opt("show_current") != false) 1 else 0) + (if (raw.opt("show_forecast") != false) 1 else 0) +
            (if (raw.optString("forecast_type") == "daily") 1 else 0)
    },
    gridMinimums = {
        val current = raw.optBoolean("show_current", true)
        val forecast = raw.optBoolean("show_forecast", true)
        HaGridSize(if (current && forecast) 5 else 4, 1 + (if (current) 1 else 0) + (if (forecast) 1 else 0))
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
