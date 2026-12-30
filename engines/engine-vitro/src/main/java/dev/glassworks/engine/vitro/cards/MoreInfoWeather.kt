/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Paint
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
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.HaWeatherSvg
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.directionMark
import dev.glassworks.engine.vitro.ui.hebrewLine
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter
import kotlin.math.max
import kotlin.math.roundToInt

/** A weather entity's More Info: HA's `more-info-weather` ([MoreInfoWeatherView]), inside HA's 24 px `.content`. */
internal object MoreInfoWeatherPresenter : MoreInfoPresenter {
    override val domains = setOf("weather")
    override val padding = MoreInfoPadding.CONTENT

    override fun handOff(entityId: String, state: EntityState?): String? =
        MoreInfoRoute.entityGap(state)

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
        val view = MoreInfoWeatherView(host.ctx, entityId)
        host.body.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return object : MoreInfoBinding {
            override fun bind(state: EntityState?) = view.update(state)
            override fun release() = view.release()
        }
    }
}

/**
 * `more-info-weather` (HA 20261125.1): the condition's picture (64 px), the state and when it changed, the temperature
 * with its unit and under it today's high and low (`getSecondaryWeatherAttribute`); a 32 px row each for the air
 * pressure, humidity, wind (with its bearing's cardinal direction) and visibility the entity reports; "Forecast:",
 * the tabs for the forecast types it supports (more than one), the forecast it subscribes to
 * (`weather/subscribe_forecast`), grouped by day (a day's header over hourly and twice-daily entries), in a row that
 * scrolls sideways and fades at its ends; and the attribution.
 *
 * In a right-to-left language HA's flex rows run from the right (#3086): the picture at the right, the state beside it
 * and the temperature at the left, each attribute row's icon and name at the right and its value at the left, the
 * first tab at the right, and the forecast from the right, scrolled to its right end. The temperature, the line under
 * it and the values keep HA's `direction: ltr`. Android lays every view out left to right on a panel, so these read
 * the page's direction ([pageRtl]), never the view's.
 */
internal class MoreInfoWeatherView(private val ctx: VitroCardContext, private val entityId: String) : LinearLayout(ctx.context) {
    private val theme = ctx.theme
    private val icon = WeatherIconView(ctx.context).apply { themeVars = theme.vars }

    /** `ha-state-icon` (64 px, in the text color) where HA has no picture for the state (unavailable, unknown). */
    private val stateIcon = MdiIconView(ctx.context)
    private val stateText = text(ctx.pageSize(PageSize.XXXL), theme.primaryTextColor, ellipsize = true)
    private val timeAgo = text(ctx.pageSize(PageSize.M), theme.secondaryTextColor, ellipsize = true)
    private val times = StateTimesTip(ctx, timeAgo)
    private val temp = text(ctx.pageSize(PageSize.XXXL), theme.primaryTextColor)
    private val tempUnit = text(ctx.pageSize(PageSize.XXL), theme.primaryTextColor)
    private val attrIcon = MdiIconView(ctx.context)
    private val attrText = text(ctx.pageSize(PageSize.M), theme.secondaryTextColor, ellipsize = true)
    private val header = WeatherHeader()
    private val rows = LinearLayout(ctx.context).apply { orientation = VERTICAL }
    private val section = text(16.8f * (ctx.pageSize(PageSize.M) / 14f), theme.primaryTextColor).apply { text = "${HaText.ui("ui.card.weather.forecast")}:" }
    private val tabs = WeatherTabs()
    private val forecastRow = ForecastRow()
    private val forecastBox = ForecastFadeBox(ctx.context).apply(SliderAccess::lockSheet)
    private val attribution = text(ctx.pageSize(PageSize.M), theme.secondaryTextColor).apply { gravity = Gravity.CENTER }

    private var state: EntityState? = null
    private var forecastType: String? = null
    private var forecast: List<ForecastDay>? = null
    private var subscribedTo: String? = null
    private var subscriptionGen = 0L
    private var unsubscribe: (() -> Unit)? = null
    private val tick = Runnable { bindTime() }

    init {
        orientation = VERTICAL
        // .content: 16 px under the picture and the info.
        addView(header, LayoutParams(MATCH_PARENT, ctx.px(64f)).apply { bottomMargin = ctx.px(16f) })
        addView(rows, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // .section: 16 px over, 8 under, 1.2 em.
        addView(section, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            topMargin = ctx.px(16f)
            bottomMargin = ctx.px(8f)
            gravity = if (pageRtl(this@MoreInfoWeatherView)) Gravity.RIGHT else Gravity.LEFT
        })
        addView(tabs, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        forecastBox.addView(forecastRow)
        addView(forecastBox, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // .attribution: centred, 16 px under the forecast.
        addView(attribution, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(16f) })
        normalLine(attribution)
        normalLineBox(section)
        normalLineBox(timeAgo)
    }

    /**
     * A text of the dialog. Android grows a line for a fallback font's glyphs by its own rounding: here a line keeps its
     * own font's height (#3033), and a `line-height: normal` one with Hebrew in it takes GeckoView's box ([normalLineBox]).
     */
    private fun text(size: Float, color: Int, ellipsize: Boolean = false, weight: Int = Inter.REGULAR): TextView =
        cssText(ctx, size, color, weight).apply {
            ownFontLineHeight()
            if (ellipsize) {
                maxLines = 1
                this.ellipsize = TextUtils.TruncateAt.END
            }
        }

    /** GeckoView's `line-height: normal` ([CssLineBoxSpan.normalLine]) as the view's least height, centred in it. */
    private fun normalLine(tv: TextView) {
        val fm = tv.paint.fontMetrics
        tv.minHeight = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, tv.textSize)[0].toInt()
        tv.gravity = tv.gravity or Gravity.CENTER_VERTICAL
    }

    /**
     * GeckoView's `line-height: normal` ([CssLineBoxSpan.normalLine]) on every line of [tv]'s text (set before). A line
     * with Hebrew in it is as tall as GeckoView makes it, the taller of its faces' ascents and descents ([hebrewLine]):
     * a Hebrew tab, "תחזית:" or day 1 to 1.5 px taller than Roboto's (#3086).
     */
    private fun normalLineBox(tv: TextView) {
        val fm = tv.paint.fontMetrics
        val (roboto, robotoAbove) = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, tv.textSize)
        if (tv.text.isEmpty()) {
            tv.minHeight = roboto.toInt()
            tv.gravity = tv.gravity or Gravity.CENTER_VERTICAL
            return
        }
        normalLines(tv, roboto, robotoAbove)
    }

    /**
     * [text] as a left-to-right paragraph in [tv], for HA's `direction: ltr` (the values, `.attribute` and
     * `.attribution`): behind a left-to-right mark (U+200E) when its first strong letter is right to left, as in
     * "1,013 הקטופסקל", which Android would otherwise order from the right.
     */
    private fun ltr(tv: TextView, text: String): String = directionMark(tv, rtl = false, text = text)?.let { "$it$text" } ?: text

    /** The state's and the temperature's line, 1.2 times `--ha-font-size-3xl`: 33.6 px by default. */
    private val bigLine get() = 33.6f * (ctx.pageCssPx(PageSize.XXXL) / 28f)

    private fun lineHeight(tv: TextView, css: Float) {
        tv.minHeight = (css * ctx.dp).roundToInt()
        tv.gravity = tv.gravity or Gravity.CENTER_VERTICAL
    }

    private fun unsubscribeForecast() {
        subscriptionGen++
        unsubscribe?.invoke()
        unsubscribe = null
        subscribedTo = null
        forecast = null
    }

    fun release() {
        unsubscribeForecast()
        ctx.main.removeCallbacks(tick)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (state != null) {
            subscribe()
            bind()
        }
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    fun update(s: EntityState?) {
        state = s
        val supported = supportedForecasts(s)
        // `_selectedForecastType`: the one shown if still supported, else the first.
        forecastType = supported.firstOrNull { it == forecastType } ?: supported.firstOrNull()
        subscribe()
        bind()
    }

    private fun subscribe() {
        val type = forecastType
        if (!isAttachedToWindow || type == null) {
            unsubscribeForecast()
            return
        }
        val target = "$entityId-$type"
        if (target == subscribedTo) return
        unsubscribeForecast()
        val gen = subscriptionGen
        subscribedTo = target
        unsubscribe = ctx.subscribeForecast(entityId, type) { days ->
            ctx.main.post {
                if (subscriptionGen == gen && subscribedTo == target) {
                    forecast = days
                    bind()
                }
            }
        }
    }

    /** `getForecast`: the subscription's list, else the legacy `forecast` attribute for daily or legacy-only entities. */
    private fun forecastNow(): List<ForecastDay>? = forecast ?: if (forecastType == null || forecastType == "daily") {
        ForecastDay.parseAttribute(state?.attributes?.get("forecast"))
    } else {
        null
    }

    private fun bind() {
        val s = state
        val cond = s?.state.orEmpty()
        val picture = HaWeatherSvg.forCondition(cond, false, theme.vars) != null
        icon.setCondition(if (picture) cond else "")
        icon.visibility = if (picture) VISIBLE else GONE
        stateIcon.visibility = if (picture) GONE else VISIBLE
        if (!picture) stateIcon.setIcon(dev.glassworks.engine.vitro.ui.MdiIcons.resolveIconName(null, s), theme.primaryTextColor)
        stateText.text = s?.formattedState() ?: HaText.ui("state.default.unknown")
        bindTime()
        val config = ctx.haConfig()
        val t = number(s, "temperature")
        if (t != null && s != null) {
            temp.text = "${HaFormat.formatNumber(t, HaLocale.current)} "
            tempUnit.text = weatherUnit(s, "temperature")
            temp.visibility = VISIBLE
            tempUnit.visibility = VISIBLE
        } else {
            temp.visibility = GONE
            tempUnit.visibility = GONE
        }
        bindSecondary(s, config)
        bindRows(s, config)
        val supported = supportedForecasts(s)
        section.visibility = if (supported.isEmpty()) GONE else VISIBLE
        // `.content`'s 16 px under it and `.section`'s 16 px over it collapse into one when no row is between them.
        (section.layoutParams as LayoutParams).let { lp ->
            val top = if (rows.childCount == 0) 0 else ctx.px(16f)
            if (lp.topMargin != top) {
                lp.topMargin = top
                section.layoutParams = lp
            }
        }
        tabs.bind(supported, forecastType)
        tabs.visibility = if (supported.size > 1) VISIBLE else GONE
        forecastBox.visibility = if (supported.isEmpty()) GONE else VISIBLE
        val type = forecastType
        forecastRow.bind(forecastNow(), hourly = type == "hourly", dayNight = type == "twice_daily")
        val credit = s?.attributes?.get("attribution")?.toString()?.takeIf { it.isNotEmpty() }
        attribution.text = ltr(attribution, credit.orEmpty())
        attribution.visibility = if (credit == null) GONE else VISIBLE
        header.requestLayout()
    }

    private fun bindTime() {
        // On the card's guarded handler, not the view's (#1826): a tick that throws is contained, not the app's.
        ctx.main.removeCallbacks(tick)
        val s = state
        val ago = s?.takeIf { it.lastChanged > 0.0 }?.let { HaFormat.capitalize(HaFormat.relativeTime((it.lastChanged * 1000).toLong(), ctx.now())) }.orEmpty()
        if (timeAgo.text.toString() != ago) {
            timeAgo.text = ago
            // `.time-ago`'s `line-height: normal`: a Hebrew one is taller, and centres `.info` higher (#3086).
            normalLineBox(timeAgo)
        }
        times.bind(s)
        if (isAttachedToWindow) ctx.main.postDelayed(tick, 60_000L)
    }

    /**
     * `getSecondaryWeatherAttribute`: today's high and low from the forecast, else the first entry's precipitation,
     * else the humidity, these two after their icon.
     */
    private fun bindSecondary(s: EntityState?, config: org.json.JSONObject) {
        attrIcon.visibility = GONE
        if (s == null) {
            attrText.text = ""
            return
        }
        val fc = forecastNow().orEmpty()
        val (high, low) = WeatherCardView.extrema(fc, ctx.now())
        if (high != null || low != null) {
            attrText.text = ltr(attrText, listOfNotNull(high, low).joinToString(" / ") { HaStateDisplay.attributeValue(s, "temperature", it, config) })
            return
        }
        val precipitation = fc.firstOrNull()?.precipitation
        val humidity = number(s, "humidity")
        val (attribute, value) = when {
            precipitation != null -> "precipitation" to precipitation
            s.attributes.containsKey("humidity") && humidity != null -> "humidity" to humidity
            else -> {
                attrText.text = ""
                return
            }
        }
        attrIcon.setIcon(if (attribute == "precipitation") "mdi:weather-rainy" else "mdi:water-percent", theme.stateIconColor)
        attrIcon.visibility = VISIBLE
        attrText.text = ltr(attrText, HaStateDisplay.attributeValue(s, attribute, Math.round(value * 10) / 10.0, config))
    }

    /** The air pressure, humidity, wind and visibility rows the entity has values for. */
    private fun bindRows(s: EntityState?, config: org.json.JSONObject) {
        rows.removeAllViews()
        if (s == null) return
        // `.flex`: the icon 8 px in from the start (`margin-inline-start`), the name 24 px past it, the value at the end.
        val rtl = pageRtl(rows)
        val start = if (rtl) Gravity.RIGHT else Gravity.LEFT
        val end = if (rtl) Gravity.LEFT else Gravity.RIGHT
        fun inset(px: Int) = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL or start).apply {
            if (rtl) rightMargin = px else leftMargin = px
        }
        fun row(iconName: String, labelKey: String, value: String) {
            val r = FrameLayout(ctx.context)
            val i = MdiIconView(ctx.context).apply { setIcon(iconName, theme.stateIconColor) }
            r.addView(i, inset(ctx.px(8f)).apply { width = ctx.px(24f); height = ctx.px(24f) })
            val name = text(ctx.pageSize(PageSize.M), theme.primaryTextColor, ellipsize = true).apply { text = HaText.ui(labelKey) }
            r.addView(name, inset(ctx.px(56f)))
            val v = text(ctx.pageSize(PageSize.M), theme.primaryTextColor).apply { text = ltr(this, value); maxLines = 1 }
            r.addView(v, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL or end))
            rows.addView(r, LayoutParams(MATCH_PARENT, ctx.px(32f)))
        }
        fun present(key: String) = s.attributes[key].let { it != null && it != org.json.JSONObject.NULL }
        if (present("pressure")) row("mdi:gauge", "ui.card.weather.attributes.air_pressure", HaStateDisplay.attributeValue(s, "pressure", s.attributes["pressure"]!!, config))
        if (present("humidity")) row("mdi:water-percent", "ui.card.weather.attributes.humidity", HaStateDisplay.attributeValue(s, "humidity", s.attributes["humidity"]!!, config))
        if (present("wind_speed")) row("mdi:weather-windy", "ui.card.weather.attributes.wind_speed", wind(s, config))
        if (present("visibility")) row("mdi:eye", "ui.card.weather.attributes.visibility", HaStateDisplay.attributeValue(s, "visibility", s.attributes["visibility"]!!, config))
    }

    /** `getWind`: the speed, and the bearing's cardinal direction in brackets. */
    private fun wind(s: EntityState, config: org.json.JSONObject): String {
        val speed = HaStateDisplay.attributeValue(s, "wind_speed", s.attributes["wind_speed"]!!, config)
        val bearing = s.attributes["wind_bearing"]?.takeIf { it != org.json.JSONObject.NULL } ?: return speed
        val cardinal = cardinal(bearing)
        val word = HaText.ui("ui.card.weather.cardinal_direction.${cardinal.lowercase()}").ifEmpty { cardinal }
        return "$speed ($word)"
    }

    private fun weatherUnit(s: EntityState, measure: String): String =
        (s.attributes["${measure}_unit"] as? String)?.takeIf { it.isNotEmpty() }
            ?: ctx.haConfig().optJSONObject("unit_system")?.optString(measure, "").orEmpty()

    // ---- the picture, the state and the temperature: `.content`, 64 px ----

    private inner class WeatherHeader : ViewGroup(ctx.context) {
        init {
            addView(icon)
            addView(stateIcon)
            listOf(stateText, timeAgo, temp, tempUnit, attrIcon, attrText).forEach { addView(it) }
            lineHeight(stateText, bigLine)
            lineHeight(temp, bigLine)
            lineHeight(attrText, ctx.pageCssPx(PageSize.M))
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            for (v in listOf(icon, stateIcon)) v.measure(MeasureSpec.makeMeasureSpec(ctx.px(64f), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ctx.px(64f), MeasureSpec.EXACTLY))
            attrIcon.measure(MeasureSpec.makeMeasureSpec(ctx.px(24f), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ctx.px(24f), MeasureSpec.EXACTLY))
            listOf(temp, tempUnit, attrText).forEach { it.measure(unspecified, unspecified) }
            // .temp-attribute: as wide as the temperature (and its 24 px margin) or the line under it.
            val right = max(if (temp.visibility == VISIBLE) temp.measuredWidth + ctx.px(24f) else 0,
                attrText.measuredWidth + if (attrIcon.visibility == VISIBLE) ctx.px(32f) else 0)
            val info = w - ctx.px(80f)
            // .name-state: the rest, less its 12 px end padding.
            val left = (info - right - ctx.px(12f)).coerceAtLeast(0)
            val leftSpec = MeasureSpec.makeMeasureSpec(left, MeasureSpec.AT_MOST)
            stateText.measure(leftSpec, unspecified)
            timeAgo.measure(leftSpec, unspecified)
            setMeasuredDimension(w, MeasureSpec.getSize(heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val h = b - t
            // `.content` runs from the right in RTL: the picture at the right edge, `.info` from 80 px in on its left.
            val rtl = pageRtl(this)
            val px = if (rtl) w - icon.measuredWidth else 0
            icon.layout(px, 0, px + icon.measuredWidth, icon.measuredHeight)
            val sx = if (rtl) w - stateIcon.measuredWidth else 0
            stateIcon.layout(sx, 0, sx + stateIcon.measuredWidth, stateIcon.measuredHeight)
            // .info, centred on the picture: the taller of its two columns.
            val leftH = stateText.measuredHeight + timeAgo.measuredHeight
            val attributeH = if (attrIcon.visibility == VISIBLE) attrText.measuredHeight else attrText.textSize.roundToInt()
            val rightH = (if (temp.visibility == VISIBLE) temp.measuredHeight else 0) + attributeH
            val top = (h - max(leftH, rightH)) / 2
            // .name-state: its texts start 80 px in, so in RTL they end 80 px from the right.
            fun info(v: View, y: Int) {
                val x = if (rtl) w - ctx.px(80f) - v.measuredWidth else ctx.px(80f)
                v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
            }
            info(stateText, top)
            info(timeAgo, top + stateText.measuredHeight)
            var y = top
            if (temp.visibility == VISIBLE) {
                // The number and its no-break space end 24 px in; the unit (24 px, 1 px down) hangs past them. In RTL
                // `.temp-attribute` is at the left and `text-align: var(--float-end)` is left: the number starts at the
                // left edge (`.temp` keeps `direction: ltr` and its physical `margin-right`), the unit after it.
                val end = if (rtl) temp.measuredWidth else w - ctx.px(24f)
                temp.layout(end - temp.measuredWidth, y, end, y + temp.measuredHeight)
                val uTop = y + ctx.px(1f)
                tempUnit.layout(end, uTop, end + tempUnit.measuredWidth, uTop + tempUnit.measuredHeight)
                y += temp.measuredHeight
            }
            // `.attribute` (`direction: ltr`): its icon (8 px `margin-inline-start`) and text, against the right edge, or
            // in RTL the left one.
            val iconSlot = if (attrIcon.visibility == VISIBLE) ctx.px(32f) else 0
            val ax = if (rtl) iconSlot else w - attrText.measuredWidth
            val ty = if (attrIcon.visibility == VISIBLE) y else attributeTop(h, max(leftH, rightH))
            attrText.layout(ax, ty, ax + attrText.measuredWidth, ty + attrText.measuredHeight)
            if (attrIcon.visibility == VISIBLE) {
                val ix = ax - ctx.px(24f)
                val iy = y + (attrText.measuredHeight - attrIcon.measuredHeight) / 2
                attrIcon.layout(ix, iy, ix + attrIcon.measuredWidth, iy + attrIcon.measuredHeight)
            }
        }
    }

    /**
     * Where `.attribute` starts in a header of [h] px. Its line is as tall as its font (`line-height: 1`), less than its
     * letters are: they stand past it at both ends, half each, and don't push it down. Placed from the exact lines above
     * it, as GeckoView does, so [tallest], the taller column in whole px, only tells how much the state's line was rounded. A
     * larger font (the theme's font scale) makes a line above it taller than its 33.6 px, and this one follows it.
     */
    private fun attributeTop(h: Int, tallest: Int): Int {
        fun line(v: View) = max(bigLine * ctx.dp, v.measuredHeight.toFloat())
        val column = tallest + line(stateText) - stateText.measuredHeight
        val above = if (temp.visibility == VISIBLE) line(temp) else 0f
        return ((h - column) / 2 + above - (attrText.measuredHeight - attrText.textSize) / 2).roundToInt()
    }

    // ---- ha-tab-group: one tab per forecast type, the shown one under its indicator ----

    private inner class WeatherTabs : LinearLayout(ctx.context) {
        private val track = Paint().apply { color = theme.dividerColor }
        private val indicator = Paint().apply { color = theme.primaryColor }
        private var shown: List<String> = emptyList()
        private var selected: String? = null

        init {
            orientation = HORIZONTAL
            // ha-tab-group's nav is a flex row: in RTL the first tab is at the right. Android's row stays left to right.
            layoutDirection = LAYOUT_DIRECTION_LTR
            setWillNotDraw(false)
        }

        /** The tab for [type], wherever the row put it. */
        fun tab(type: String): View? = (0 until childCount).map(::getChildAt).firstOrNull { it.tag == type }

        fun bind(types: List<String>, current: String?) {
            selected = current
            if (types != shown) {
                shown = types
                removeAllViews()
                for (t in if (pageRtl(this)) types.asReversed() else types) {
                    val tab = cssText(ctx, ctx.pageSize(PageSize.M), theme.primaryTextColor, Inter.MEDIUM).apply {
                        text = HaText.ui(
                            when (t) {
                                "hourly" -> "ui.card.weather.hourly"
                                "twice_daily" -> "ui.card.weather.twice_daily"
                                else -> "ui.card.weather.daily"
                            },
                        )
                        gravity = Gravity.CENTER
                        // wa-tab `.tab`: `padding: 1em 1.5em` at 14 px (`--ha-font-size-m`) around a `line-height: normal` line.
                        setPadding(ctx.px(21f), ctx.px(14f), ctx.px(21f), ctx.px(14f))
                        normalLineBox(this)
                        isClickable = true
                        isFocusable = true
                        applyHaRipple(this, 0f, theme.dark)
                        tag = t
                        VitroAccess.role(this, A11yRole.TOGGLE_BUTTON) { tag == selected }
                        setOnGuardedClick {
                            if (forecastType != t) {
                                forecastType = t
                                subscribe()
                                bind()
                            }
                        }
                    }
                    addView(tab, LayoutParams(0, WRAP_CONTENT, 1f).apply { bottomMargin = ctx.px(2f) })
                }
            }
            for (i in 0 until childCount) {
                val tab = getChildAt(i) as TextView
                val active = tab.tag == current
                // ha-tab-group-tab: 80 % opaque, the active one whole and in the primary color.
                tab.setTextColor(if (active) theme.primaryColor else theme.primaryTextColor)
                tab.alpha = if (active) 1f else 0.8f
                tab.isSelected = active
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val line = ctx.px(2f).toFloat()
            canvas.drawRect(0f, height - line, width.toFloat(), height.toFloat(), track)
            for (i in 0 until childCount) {
                val tab = getChildAt(i)
                if (tab.tag == selected) canvas.drawRect(tab.left.toFloat(), height - line, tab.right.toFloat(), height.toFloat(), indicator)
            }
        }
    }

    // ---- the forecast: day groups in a flex row, each its items ----

    private inner class ForecastRow : ViewGroup(ctx.context) {
        private inner class Item(val day: ForecastDay, header: Boolean, val hourly: Boolean, val dayNight: Boolean) {
            val label = text(ctx.pageSize(PageSize.M), if (header) theme.secondaryTextColor else theme.primaryTextColor).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                cssWrap()
            }
            val picture = day.condition?.let { cond ->
                WeatherIconView(ctx.context).apply {
                    themeVars = theme.vars
                    fallbackColor = theme.stateIconColor
                    if (cond.isNotEmpty()) contentDescription = conditionLabel(cond)
                }
            }
            val temp = text(ctx.pageSize(PageSize.L), theme.primaryTextColor).apply { gravity = Gravity.CENTER_HORIZONTAL }
            val low = day.templow?.let { text(ctx.pageSize(PageSize.M), theme.secondaryTextColor).apply { gravity = Gravity.CENTER_HORIZONTAL } }

            init {
                val ms = EntityStore.parseIsoEpochSeconds(day.datetime)?.let { (it * 1000).toLong() }
                label.text = when {
                    ms == null -> ""
                    hourly -> HaFormat.formatTime(ms)
                    dayNight -> HaText.ui(if (day.isDaytime != false) "ui.card.weather.day" else "ui.card.weather.night")
                    else -> HaFormat.formatDateWeekdayShort(ms)
                }
                picture?.setCondition(day.condition.orEmpty(), !(day.isDaytime ?: true))
                temp.text = day.temperature?.let { "${HaFormat.formatNumber(it, HaLocale.current)}°" } ?: "—"
                low?.text = "${HaFormat.formatNumber(day.templow!!, HaLocale.current)}°"
                // [normalLine] would leave the temperatures at their line's top: centered across, they already have a vertical
                // gravity, and TOP with CENTER_VERTICAL is TOP (#4455).
                listOfNotNull(label, temp, low).forEach(::normalLineBox)
                listOfNotNull(label, picture, temp, low).forEach { addView(it) }
            }

            /** The widest unbreakable part (min-content) and the whole (max-content), px, without the 12 px sides. */
            fun minContent(): Int = maxOf(longestWord(label), if (picture != null) ctx.px(40f) else 0, textWidth(temp), low?.let { textWidth(it) } ?: 0)
            fun maxContent(): Int = maxOf(textWidth(label), if (picture != null) ctx.px(40f) else 0, textWidth(temp), low?.let { textWidth(it) } ?: 0)
            var width = 0
        }

        private inner class Group(val header: TextView?, val items: List<Item>) {
            var width = 0
            val headerMin get() = if (header != null) ctx.px(64f) else 0
            fun minContent() = max(headerMin, items.sumOf { it.minContent() + ctx.px(24f) })
            fun maxContent() = max(headerMin, items.sumOf { it.maxContent() + ctx.px(24f) })
        }

        private var groups: List<Group> = emptyList()
        private var loading: HaSpinner? = null

        private fun textWidth(tv: TextView): Int = kotlin.math.ceil(tv.paint.measureText(tv.text.toString())).toInt()
        private fun longestWord(tv: TextView): Int =
            tv.text.toString().split(' ', ' ', ' ').maxOfOrNull { kotlin.math.ceil(tv.paint.measureText(it)).toInt() } ?: 0

        fun bind(list: List<ForecastDay>?, hourly: Boolean, dayNight: Boolean) {
            removeAllViews()
            groups = emptyList()
            loading = null
            if (list.isNullOrEmpty()) {
                // .loading: a 120 px box with a spinner (HA 20261125.1 checks `forecast?.length`, showing the spinner on both pending and empty).
                loading = HaSpinner(ctx, 32f).also { addView(it) }
                requestLayout()
                return
            }
            val showHeader = hourly || dayNight
            val byDay = LinkedHashMap<String, MutableList<ForecastDay>>()
            val zone = HaLocale.deviceTimeZone()
            for (d in list) {
                val ms = EntityStore.parseIsoEpochSeconds(d.datetime)?.let { (it * 1000).toLong() } ?: 0L
                val cal = java.util.Calendar.getInstance(zone).apply { timeInMillis = ms }
                val key = "${cal.get(java.util.Calendar.YEAR)}-${cal.get(java.util.Calendar.MONTH)}-${cal.get(java.util.Calendar.DAY_OF_MONTH)}"
                byDay.getOrPut(key) { ArrayList() } += d
            }
            // `.forecast-day-header` asks for `var(--ha-font-weight-semi-bold)`, which HA 20261125.1 never defines, so the browser falls back to regular (400).
            val headerWeight = theme.vars["ha-font-weight-semi-bold"]?.trim()?.toIntOrNull() ?: Inter.REGULAR
            groups = byDay.values.map { days ->
                val header = if (!showHeader) null else text(ctx.pageSize(PageSize.M), theme.primaryTextColor, weight = headerWeight).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    text = EntityStore.parseIsoEpochSeconds(days[0].datetime)?.let { HaFormat.formatDateWeekdayShort((it * 1000).toLong()) }.orEmpty()
                    normalLineBox(this)
                    addView(this)
                }
                Group(header, days.filter { it.temperature != null || it.templow != null }.map { Item(it, showHeader, hourly, dayNight) })
            }
            requestLayout()
        }

        /** CSS flex shrinking: each width from [basis] toward [floor], in proportion to its basis, to fit [space]. */
        private fun shrink(basis: List<Int>, floor: List<Int>, space: Int): List<Int> {
            val out = basis.toMutableList()
            val frozen = BooleanArray(basis.size)
            repeat(basis.size + 1) {
                val over = out.sum() - space
                if (over <= 0) return out
                val weight = basis.indices.filter { !frozen[it] }.sumOf { basis[it].toDouble() }
                if (weight <= 0.0) return out
                var anyFrozen = false
                for (i in basis.indices) {
                    if (frozen[i]) continue
                    val next = out[i] - (over * basis[i] / weight).roundToInt()
                    if (next <= floor[i]) {
                        out[i] = floor[i]
                        frozen[i] = true
                        anyFrozen = true
                    } else out[i] = next
                }
                if (!anyFrozen) return out
            }
            return out
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val box = MeasureSpec.getSize(widthMeasureSpec)
            val pad = ctx.px(16f)
            if (loading != null) {
                loading!!.measure(MeasureSpec.makeMeasureSpec(ctx.px(32f), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ctx.px(32f), MeasureSpec.EXACTLY))
                setMeasuredDimension(box, ctx.px(120f) + pad)
                return
            }
            // Measure every text once to read its widths.
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            for (g in groups) for (it in g.items) listOfNotNull(it.label, it.temp, it.low).forEach { tv -> tv.measure(unspecified, unspecified) }
            val avail = (box - 2 * pad).coerceAtLeast(0)
            val widths = shrink(groups.map { it.maxContent() }, groups.map { it.minContent() }, avail)
            groups.forEachIndexed { i, g ->
                g.width = widths[i]
                val itemW = shrink(g.items.map { it.maxContent() + ctx.px(24f) }, g.items.map { it.minContent() + ctx.px(24f) }, g.width)
                g.items.forEachIndexed { k, item -> item.width = itemW[k] }
            }
            var height = 0
            for (g in groups) {
                var gh = 0
                g.header?.let { h ->
                    h.measure(MeasureSpec.makeMeasureSpec(ctx.px(40f), MeasureSpec.EXACTLY), unspecified)
                    gh += h.measuredHeight + ctx.px(4f)
                }
                var ih = 0
                for (item in g.items) {
                    val content = MeasureSpec.makeMeasureSpec(item.width - ctx.px(24f), MeasureSpec.EXACTLY)
                    item.label.measure(content, unspecified)
                    item.temp.measure(content, unspecified)
                    item.low?.measure(content, unspecified)
                    item.picture?.measure(MeasureSpec.makeMeasureSpec(ctx.px(40f), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ctx.px(40f), MeasureSpec.EXACTLY))
                    val h = item.label.measuredHeight +
                        (if (item.picture != null) ctx.px(48f) else 0) +
                        item.temp.measuredHeight + ctx.px(8f) +
                        (item.low?.measuredHeight ?: 0)
                    ih = max(ih, h)
                }
                height = max(height, gh + ih)
            }
            val total = groups.sumOf { it.width } + 2 * pad
            setMeasuredDimension(max(box, total), height + pad)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val pad = ctx.px(16f)
            loading?.let {
                val x = (r - l - it.measuredWidth) / 2
                val y = pad + (ctx.px(120f) - it.measuredHeight) / 2
                it.layout(x, y, x + it.measuredWidth, y + it.measuredHeight)
                return
            }
            // In RTL `.forecast` and each day's `.forecast-day-content` run from the right, and a day's header sits at
            // its column's start: the left-to-right layout, mirrored across the row.
            val rtl = pageRtl(this)
            val rowW = r - l
            fun View.place(x: Int, y: Int, w: Int, h: Int) {
                val left = if (rtl) rowW - x - w else x
                layout(left, y, left + w, y + h)
            }
            val box = (parent as? View)?.width ?: (r - l)
            val avail = box - 2 * pad
            // justify-content: space-around while the days fit; they start at the edge once they overflow.
            val free = (avail - groups.sumOf { it.width }).coerceAtLeast(0)
            val gap = if (groups.isEmpty()) 0f else free.toFloat() / groups.size
            var x = pad + gap / 2
            for (g in groups) {
                var y = pad
                g.header?.let { h ->
                    // .forecast-day-header: 40 px, 12 px in.
                    h.place(x.roundToInt() + ctx.px(12f), y, h.measuredWidth, h.measuredHeight)
                    y += h.measuredHeight + ctx.px(4f)
                }
                var ix = x.roundToInt()
                for (item in g.items) {
                    val cx = ix + ctx.px(12f)
                    val cw = item.width - ctx.px(24f)
                    var iy = y
                    item.label.place(cx, iy, cw, item.label.measuredHeight)
                    iy += item.label.measuredHeight
                    item.picture?.let { p ->
                        iy += ctx.px(4f)
                        p.place(cx + (cw - p.measuredWidth) / 2, iy, p.measuredWidth, p.measuredHeight)
                        iy += p.measuredHeight + ctx.px(4f)
                    }
                    iy += ctx.px(4f)
                    item.temp.place(cx, iy, cw, item.temp.measuredHeight)
                    iy += item.temp.measuredHeight + ctx.px(4f)
                    item.low?.let { lo -> lo.place(cx, iy, cw, lo.measuredHeight) }
                    ix += item.width
                }
                x += g.width + gap
            }
        }
    }

    /** HA's translated label for a weather condition (`partlycloudy` → "Partly cloudy"), else title-cased. */
    private fun conditionLabel(condition: String): String =
        state?.let { HaDisplay.stateLabel(it.copy(state = condition)) }
            ?: HaDisplay.domainStateLabel("weather", condition)
            ?: condition.replace('_', ' ').replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }

    internal fun rowsText(): List<String> = (0 until rows.childCount).map { i ->
        val r = rows.getChildAt(i) as ViewGroup
        (r.getChildAt(1) as TextView).text.toString() + " = " + (r.getChildAt(2) as TextView).text
    }
    internal val secondaryText: String get() = attrText.text.toString()
    internal val temperatureText: String get() = temp.text.toString().trim() + " " + tempUnit.text
    internal val tabCount: Int get() = if (tabs.visibility == VISIBLE) tabs.childCount else 0
    /** Taps the tab of the [index]th forecast type (HA's order), wherever the row put it. */
    internal fun selectTab(index: Int) = tabs.tab(supportedForecasts(state)[index])!!.performClick()
    internal val shownType: String? get() = forecastType

    companion object {
        /** HA's `WeatherEntityFeature`: daily, then twice daily, then hourly (`getSupportedForecastTypes`). */
        fun supportedForecasts(s: EntityState?): List<String> = listOfNotNull(
            "daily".takeIf { s.supports(1) },
            "twice_daily".takeIf { s.supports(4) },
            "hourly".takeIf { s.supports(2) },
        )

        /**
         * `getWindBearingText`: degrees (a number, or text read with `parseInt`) as one of 16 points of the compass,
         * `((deg + 11.25) / 22.5) | 0` of them; text that isn't a number as it is.
         */
        fun cardinal(bearing: Any): String {
            val deg = (bearing as? Number)?.toDouble() ?: Regex("""^\s*([+-]?\d+)""").find(bearing.toString())?.groupValues?.get(1)?.toDouble()
                ?: return bearing.toString()
            if (!deg.isFinite()) return bearing.toString()
            val index = ((deg + 11.25) / 22.5).toInt()
            return POINTS.getOrElse(index % 16) { bearing.toString() }
        }

        private val POINTS = listOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW", "N")

        private fun number(s: EntityState?, key: String): Double? = when (val v = s?.attributes?.get(key)) {
            is Number -> v.toDouble()
            is String -> v.trim().toDoubleOrNull()
            else -> null
        }?.takeIf { it.isFinite() }
    }
}
