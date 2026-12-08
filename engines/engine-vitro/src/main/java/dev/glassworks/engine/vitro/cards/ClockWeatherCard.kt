/* SPDX-License-Identifier: MIT
 *
 * Ported from clock-weather-card: pkissling/clock-weather-card, tag v3.1.0. Copyright (c) 2026 Patrick Kissling.
 * The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: rewritten in Kotlin for Vitro's native views; the default header rows, the strip and the list, still icons only. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaErrorSeverity
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.errorCardContent
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Native `custom:clock-weather-card` 3.1.0, drawn from its source (`src/styles.ts` and the components at the v3.1.0
 * tag) with the default header rows: the weather icon beside the temperature and condition, the clock (4rem, at most
 * 24 % of the header's width) and the date, spread evenly across the header grid; then, each under a 1 px divider,
 * the forecast strip (hourly by default, with sunrise and sunset and the precipitation chance) and the forecast list
 * (a shared 28 px grid of day, icon, low, the temperature bar on the card's gradient with today's dot, and high).
 * Icons are the static Meteocons the card bundles ([MeteoconSvg]). The clock ticks on the minute while the card shows
 * ([tick]), stopped on detach, when hidden and while the card waits.
 */
class ClockWeatherCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx) {
    private val model = ClockWeatherCardModel(config.raw, HaLocale.current, ctx.haConfig())
    private val text = ctx.theme.primaryTextColor
    private val rem = 14f

    internal val timeView: TextView
    internal val dateView: TextView
    internal val temperatureView: TextView
    /** The header temperature's unit: `${temperature}${unit}` is two text nodes in HA's segment, read as two runs. */
    internal val temperatureUnitView: TextView
    internal val conditionView: TextView
    private val headerIcon = MeteoconView(ctx.context)
    private val header: HeaderGrid?
    private val stripSection = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    private val listSection = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false }
    private val content: LinearLayout

    /** Forecast lists by type, as the subscriptions last pushed them; absent until the first push. */
    private val forecasts = HashMap<String, List<ForecastDay>>()
    private var running = false
    /** The clock's font size, CSS px: `min(1em, 24cqi)` of the header, as last measured. */
    private var clockSize = 56f
    /** Set while the card is being built: its observers' first draws wait for the one at the end. */
    private var building = true
    /** The forecast subscriptions held while attached, by section type, each ended on detach. */
    private val forecastSubs = HashMap<String, () -> Unit>()
    /** The weather entity's state when a section's subscription was refused: asked again once it changes. */
    private val failedState = HashMap<String, Any?>()
    /** The card's error in place of its content ("Referenced entity … does not exist"), while one is shown. */
    private var entityError: View? = null
    private lateinit var column: LinearLayout

    init {
        val col = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false }
        column = col
        model.title?.let { t ->
            // `h1.card-header { padding-bottom: 0 }`, then the content 8 px up with no top padding.
            col.addView(cssBlockText(ctx, 24f, text).apply {
                this.text = t
                setCssLetterSpacing(-0.012f)
                setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), 0)
                lineBox(ctx, this, 24f, 1.2f)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        content = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            setPadding(ctx.px(16f), if (model.title != null) 0 else ctx.px(16f), ctx.px(16f), ctx.px(16f))
        }
        col.addView(content, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (model.title != null) topMargin = -ctx.px(8f) })
        temperatureView = segment(rem).apply { ellipsize = TextUtils.TruncateAt.END }
        temperatureUnitView = segment(rem).apply { ellipsize = TextUtils.TruncateAt.END }
        conditionView = segment(rem).apply { ellipsize = TextUtils.TruncateAt.END }
        // Every header segment is `white-space: nowrap; overflow: hidden; text-overflow: ellipsis`: "10:…", "Nove…".
        timeView = segment(rem * 4).apply { ellipsize = TextUtils.TruncateAt.END }
        dateView = segment(rem).apply { ellipsize = TextUtils.TruncateAt.END }
        header = if (model.headerHide) null else HeaderGrid().also { content.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        if (!model.stripHide) content.addView(stripSection, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (!model.listHide) content.addView(listSection, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val tap = config.raw.optJSONObject("tap_action")?.let { ActionConfig.parse(it, "none") } ?: ActionConfig("more-info")
        if (tap.action != "none") {
            isClickable = true
            setGuardedClickListener { ctx.performAction(tap, model.entity) }
        }
        // observe() draws at once for each entity: the card is drawn once, after both are watched.
        listOf(model.entity, model.sunEntity).distinct().forEach { e -> observe(e) { if (!building) render() } }
        building = false
        render()
    }

    /** An `em` of the card's 14 px text as px, at the theme's font scale (icons sized `1em`, the `5em` caps). */
    private fun em(css: Float): Int = ctx.px(css * ctx.theme.fontScale)

    private fun segment(size: Float, weight: Int = 400): TextView = cssText(ctx, size, text, weight).apply {
        maxLines = 1
        includeFontPadding = false
    }

    /**
     * A run the card never cuts (`.label`, `.temperature-low`, the list's temperatures: no `overflow` or
     * `text-overflow` of their own): one line, its own width, never ellipsized. [segment]'s text is cut where
     * GeckoView would cut it, which dropped the "C" of a strip's "12°C" on the device (its advances there are wider
     * than Android's by a fraction of a pixel).
     */
    private fun whole(size: Float, weight: Int = 400): TextView = TextView(ctx.context).apply {
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size * ctx.theme.fontScale)
        setTextColor(this@ClockWeatherCardView.text)
        cssTypeface = dev.glassworks.engine.vitro.ui.VitroFonts.typeface(ctx.context, weight, size)
        includeFontPadding = false
        maxLines = 1
        setHorizontallyScrolling(true)
    }

    /** `_sourceForecastType`: the type itself when the entity supports it, else for daily a twice-daily or hourly one. */
    private fun sourceType(type: String): String? {
        val features = (ctx.store[model.entity]?.attributes?.get("supported_features") as? Number)?.toInt() ?: return null
        fun has(t: String) = features and when (t) { "daily" -> 1; "hourly" -> 2; else -> 4 } != 0
        if (has(type)) return type
        if (type != "daily") return null
        return listOf("twice_daily", "hourly").firstOrNull { has(it) }
    }

    /**
     * A section's `weather/subscribe_forecast`, held while the card is attached, as the card's
     * forecast-subscription-service holds it: made on the render that brings the entity's state (its features say which
     * type), ended on detach and made again on the next attach. A refused subscription leaves the section loaded and
     * empty, and is asked for again once the entity's state changes (abstract-forecast-section.ts `failedEntityState`).
     */
    private fun subscribe(type: String, shown: Boolean) {
        if (!shown || !isAttachedToWindow || failure != null) return
        val state = ctx.store[model.entity]
        if (type in failedState && failedState[type] !== state) {
            forecastSubs.remove(type)?.invoke()
            failedState.remove(type)
        }
        if (type in forecastSubs) return
        val source = sourceType(type) ?: return
        lateinit var handle: () -> Unit
        // A push for a subscription already ended (detached, or replaced) is dropped.
        fun loaded(days: List<ForecastDay>, failed: Boolean) = ctx.main.post {
            if (forecastSubs[type] !== handle) return@post
            guardedCallback("forecast") {
                if (failed) failedState[type] = ctx.store[model.entity]
                forecasts[type] = if (source == type) days else ForecastMerge.daily(days, source, model)
                render()
            }
        }
        val msg = org.json.JSONObject().put("type", "weather/subscribe_forecast").put("entity_id", model.entity).put("forecast_type", source)
        handle = ctx.subscribeWs(msg, { ev -> loaded(ForecastDay.parseList(ev.optJSONArray("forecast")).filter { EntityStoreIso.valid(it.datetime) }, false) }, { loaded(emptyList(), true) })
        forecastSubs[type] = handle
    }

    private fun unsubscribeAll() {
        val handles = forecastSubs.values.toList()
        forecastSubs.clear()
        failedState.clear()
        handles.forEach { runCatching { it() } }
    }

    // --- The clock ------------------------------------------------------------------------------------------------

    /**
     * On each minute's start, while attached, shown and not waiting: the default patterns have no seconds. The main
     * looper runs it outside every card guard, so it runs inside the card's ([guardedCallback]): a throw turns the
     * card into HA's error card instead of ending the app, and a card that has failed doesn't tick again.
     */
    private val tick = object : Runnable {
        override fun run() {
            if (!running || !isShown || paused) return
            redraw("tick")
        }
    }

    /** The current time and data drawn, then the next tick, both under the card's guard ([guardedCallback]). */
    private fun redraw(where: String) {
        guardedCallback(where) {
            render()
            schedule()
        }
    }

    private fun schedule() {
        ctx.main.removeCallbacks(tick)
        if (failure == null && running && isShown && !paused) ctx.main.postDelayed(tick, 60_000L - (ctx.now() % 60_000L))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        redraw("attach")
    }

    override fun onDetachedFromWindow() {
        running = false
        ctx.main.removeCallbacks(tick)
        unsubscribeAll()
        super.onDetachedFromWindow()
    }

    /** The card turned into HA's error card: its clock and its subscriptions stop. */
    override fun onCardFailed() {
        running = false
        ctx.main.removeCallbacks(tick)
        unsubscribeAll()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!running) return
        if (isShown) redraw("visibility") else schedule()
    }

    // [paused] (CardSurface's): culled, hidden by its view, HA's frontend in front or the screen off.
    override fun onPausedChanged(paused: Boolean) {
        if (!running) return
        if (!paused) redraw("resume") else schedule()
    }

    /** Whether the minute timer is waiting to fire (tests). */
    internal val ticking: Boolean get() = running && isShown && !paused

    // --- Rendering ------------------------------------------------------------------------------------------------

    private fun render() {
        val now = ctx.now()
        val weather = ctx.store[model.entity]
        val sun = ctx.store[model.sunEntity]
        // validateConfig's `assertEntityExists`: a missing weather entity, or a `sun_entity` set and missing, replaces
        // the card with its error (config.ts l. 56-58, 103-104).
        val missing = when {
            weather == null -> model.entity
            model.sunEntityConfigured && sun == null -> model.sunEntity
            else -> null
        }
        if (missing != null) {
            unsubscribeAll()
            if (entityError == null) {
                entityError = errorCardContent(ctx, HaErrorSeverity.ERROR, "Referenced entity \"$missing\" does not exist")
                    .also { column.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
            }
            for (i in 0 until column.childCount) column.getChildAt(i).let { it.visibility = if (it === entityError) VISIBLE else GONE }
            return
        }
        entityError?.let { e ->
            column.removeView(e)
            entityError = null
            for (i in 0 until column.childCount) column.getChildAt(i).visibility = VISIBLE
        }
        val night = model.isNight(sun)
        if (header != null) {
            headerIcon.set(model.headerIconType, ClockWeatherCardModel.iconFile(weather?.state.orEmpty(), night))
            val temperature = model.currentTemperature(weather)
            temperatureView.text = temperature?.let { model.formatTemperature(it, model.headerRound) }.orEmpty()
            temperatureUnitView.text = if (temperature == null) "" else model.temperatureUnit
            conditionView.text = model.conditionText(weather, sun).orEmpty()
            timeView.text = model.time(now)
            dateView.text = model.date(now)
            listOf(temperatureView, temperatureUnitView, conditionView, dateView).forEach { lineBox(ctx, it, rem, 1f) }
            lineBox(ctx, timeView, clockSize, 1f)
            header.requestLayout()
        }
        subscribe(model.stripType, !model.stripHide)
        subscribe(model.listType, !model.listHide)
        val source = weather?.attributes?.get("temperature_unit") as? String
        if (!model.stripHide) renderStrip(now, sun, source)
        if (!model.listHide) renderList(now, sun, weather, source)
    }

    /** `.card-content > :first-child > clock-weather-card-divider:first-child { display: none }`. */
    private fun divider(section: View): View = View(ctx.context).apply {
        setBackgroundColor(ctx.theme.dividerColor)
        visibility = if (content.indexOfChild(section) == 0) GONE else VISIBLE
    }

    private fun dividerParams() = LinearLayout.LayoutParams(MATCH_PARENT, max(1, ctx.px(1f))).apply { topMargin = ctx.px(2f); bottomMargin = ctx.px(2f) }

    private fun warning(section: LinearLayout, message: String) {
        section.removeAllViews()
        section.addView(divider(section), dividerParams())
        section.addView(errorCardContent(ctx, HaErrorSeverity.WARNING, message), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun renderStrip(now: Long, sun: dev.glassworks.engine.vitro.data.EntityState?, source: String?) {
        if (sourceType(model.stripType) == null) return warning(stripSection, "Entity \"${model.entity}\" does not support ${model.stripType} forecasts")
        val days = forecasts[model.stripType]
        stripSection.removeAllViews()
        val items = if (days == null) null else {
            val rows = model.visibleRows(days, model.stripType == "hourly", model.stripCount, now, sun, source)
            model.stripItems(rows, model.stripType == "daily", sun, now).also { if (it.isEmpty()) return }
        }
        stripSection.addView(divider(stripSection), dividerParams())
        val strip = SpaceBetween()
        if (items == null) repeat(model.stripCount) { strip.addView(skeletonItem()) }
        else items.forEachIndexed { i, item -> strip.addView(stripItem(item, i == 0, i == items.lastIndex)) }
        stripSection.addView(HorizontalScrollView(ctx.context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            addView(strip, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun stripItem(item: ClockWeatherCardModel.StripItem, first: Boolean, last: Boolean): View = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        minimumWidth = ctx.px(40f) + (if (first) 0 else ctx.px(7f)) + (if (last) 0 else ctx.px(7f))
        // `padding: 4px 7px`, none at the inline start of the first and the inline end of the last (logical sides).
        setPaddingRelative(if (first) 0 else ctx.px(7f), ctx.px(4f), if (last) 0 else ctx.px(7f), ctx.px(4f))
        // `.time`: 0.8em at 70 %, at most 5em wide, cut with an ellipsis. Every child is its own width, centered
        // (`align-items: center`): a vertical LinearLayout leaves a match-parent child out of its own width and then
        // fits it to the others', which cut "11:00 AM" to "11:00 …" and the "C" off a daily strip's "14.7°C".
        addView(segment(rem * 0.8f).apply {
            text = item.label
            alpha = 0.7f
            maxWidth = em(rem * 0.8f * 5f)
            ellipsize = TextUtils.TruncateAt.END
            lineBox(ctx, this, rem * 0.8f, 1f)
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        addView(MeteoconView(ctx.context).apply { set(model.stripIconType, ClockWeatherCardModel.iconFile(item.condition, item.isNight)) },
            LinearLayout.LayoutParams(ctx.px(40f), ctx.px(40f)))
        if (item.sunrise != null) {
            // `.label` (inline-flex, 14 px, line-height 1) holds an `ha-icon`, blockified, whose 1em `ha-svg-icon` is an
            // inline box at `vertical-align: middle` in its line: the line is the 14 px strut (half-leading below zero)
            // and the icon's box, its middle half an x-height over the baseline, so it is taller than 14 px.
            val probe = segment(rem, 500)
            val fm = probe.paint.fontMetrics
            val xHeight = android.graphics.Rect().also { probe.paint.getTextBounds("x", 0, 1, it) }.height().toFloat()
            val size = probe.textSize
            val half = (size - (fm.descent - fm.ascent)) / 2f
            val strutTop = fm.ascent - half
            val strutBottom = fm.descent + half
            val iconTop = -xHeight / 2f - size / 2f
            val lineH = max(strutBottom, iconTop + size) - min(strutTop, iconTop)
            val box = android.widget.FrameLayout(ctx.context).apply {
                addView(MdiIconView(ctx.context).apply { setIcon(if (item.sunrise) "mdi:arrow-up" else "mdi:arrow-down", text) },
                    android.widget.FrameLayout.LayoutParams(size.roundToInt(), size.roundToInt()).apply { topMargin = (iconTop - min(strutTop, iconTop)).roundToInt() })
            }
            addView(box, LinearLayout.LayoutParams(size.roundToInt(), lineH.roundToInt()))
        } else {
            addView(whole(rem, 500).apply {
                text = item.temperature?.let { it + model.temperatureUnit } ?: ClockWeatherCardModel.MISSING
                lineBox(ctx, this, rem, 1f)
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        item.temperatureLow?.let { low ->
            // `<span class="temperature-low">${low}${unit}</span>`: two text nodes, read as two runs ("9.1", "°C").
            val pair = LinearLayout(ctx.context).apply {
                orientation = LinearLayout.HORIZONTAL
                alpha = 0.6f
                for (part in listOf(low, model.temperatureUnit)) {
                    addView(whole(rem * 0.8f).apply { text = part; lineBox(ctx, this, rem * 0.8f, 1f) }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                }
            }
            addView(pair, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ctx.px(2f) })
        }
        if (item.hasAttribute) {
            val size = rem * 0.72f
            val color = model.stripAttributeColor ?: text
            val row = LinearLayout(ctx.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                alpha = 0.65f
                minimumHeight = em(size)
            }
            item.attribute?.let { v ->
                row.addView(MdiIconView(ctx.context).apply { setIcon("mdi:water", color) }, LinearLayout.LayoutParams(em(size), em(size)).apply { marginEnd = ctx.px(2f) })
                row.addView(segment(size).apply { text = v; setTextColor(color); lineBox(ctx, this, size, 1f) })
            }
            addView(row, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ctx.px(2f) })
        }
    }

    private fun skeletonItem(): View = View(ctx.context).apply { minimumWidth = ctx.px(54f); minimumHeight = ctx.px(rem * 0.8f + 40f + rem + 4f + 8f) }

    private fun renderList(now: Long, sun: dev.glassworks.engine.vitro.data.EntityState?, weather: dev.glassworks.engine.vitro.data.EntityState?, source: String?) {
        if (sourceType(model.listType) == null) return warning(listSection, "Entity \"${model.entity}\" does not support ${model.listType} forecasts")
        val days = forecasts[model.listType]
        val hourly = model.listType == "hourly"
        val bars = days?.let { model.listBars(model.visibleRows(it, hourly, model.listCount, now, sun, source), hourly, model.currentTemperature(weather)) }
        listSection.removeAllViews()
        if (bars != null && bars.isEmpty()) return
        listSection.addView(divider(listSection), dividerParams())
        listSection.addView(ListGrid(bars), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    // --- The header grid --------------------------------------------------------------------------------------------

    /**
     * `clock-weather-card-header`: a grid of the icon (`auto`) and the details (`minmax(0, max-content)`), 8 px apart,
     * the spare width spread evenly before, between and after them, both centered vertically. The icon's box is
     * `min(35cqi × 98/96, max(rows' height, 9rem)) × 96/98` wide and 98/96 of that tall, and its picture overflows
     * the box by 16/96 of its width left, top and right and 14/96 below. The clock's font is `min(1em, 24cqi)`.
     */
    private inner class HeaderGrid : ViewGroup(ctx.context) {
        private val details = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }

        init {
            clipChildren = false
            addView(headerIcon)
            val gap = ctx.px(2f)
            fun row(gravity: Int) = LinearLayout(ctx.context).apply { orientation = LinearLayout.HORIZONTAL; this.gravity = gravity or Gravity.CENTER_VERTICAL }
            fun icon(name: String) = MdiIconView(ctx.context).apply { setIcon(name, text) }
            val r1 = TemperatureRow(icon("mdi:thermometer"))
            val r2 = row(Gravity.CENTER_HORIZONTAL).apply { addView(timeView) }
            val r3 = row(Gravity.CENTER_HORIZONTAL).apply {
                addView(icon("mdi:calendar"), LinearLayout.LayoutParams(em(rem), em(rem)))
                addView(dateView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ctx.px(4f) })
            }
            details.addView(r1, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            details.addView(r2, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
            details.addView(r3, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
            addView(details)
        }

        private var timeSize = 0f
        private var iconW = 0
        private var detailsX = 0
        private var iconX = 0

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val cqi = w / ctx.dp / 100f
            val size = min(rem * 4, 24 * cqi)
            if (size != timeSize) {
                timeSize = size
                clockSize = size
                timeView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size * ctx.theme.fontScale)
                lineBox(ctx, timeView, size, 1f)
            }
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            details.measure(unspecified, unspecified)
            val rowsH = details.measuredHeight
            val maxContent = details.measuredWidth
            val iconCss = min(35 * cqi * 98f / 96f, max(rowsH / ctx.dp, 9 * rem)) * 96f / 98f
            iconW = (iconCss * ctx.dp).roundToInt()
            val iconH = (iconCss * 98f / 96f * ctx.dp).roundToInt()
            val gap = ctx.px(8f)
            val detailsW = min(maxContent, max(0, w - iconW - gap))
            details.measure(MeasureSpec.makeMeasureSpec(detailsW, MeasureSpec.EXACTLY), unspecified)
            headerIcon.measure(MeasureSpec.makeMeasureSpec(iconW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(iconH, MeasureSpec.EXACTLY))
            val free = max(0, w - iconW - gap - detailsW) / 3f
            iconX = free.roundToInt()
            detailsX = (2 * free + iconW + gap).roundToInt()
            setMeasuredDimension(w, max(iconH, details.measuredHeight))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val h = b - t
            val w = r - l
            // The grid's columns run from inline-start: mirrored under RTL.
            fun x(start: Int, width: Int) = if (layoutDirection == LAYOUT_DIRECTION_RTL) w - start - width else start
            val ix = x(iconX, headerIcon.measuredWidth)
            headerIcon.layout(ix, (h - headerIcon.measuredHeight) / 2, ix + headerIcon.measuredWidth, (h + headerIcon.measuredHeight) / 2)
            val dy = (h - details.measuredHeight) / 2
            val dx = x(detailsX, details.measuredWidth)
            details.layout(dx, dy, dx + details.measuredWidth, dy + details.measuredHeight)
        }
    }

    /**
     * The header's first row, `display: flex; align-items: center`: the thermometer (`1em`, its own width as its least
     * width), the temperature 4 px after it, a `flex: 1` spacer, and the condition 16 px after that. Both texts are
     * `overflow: hidden` segments, so their least width is 0: in a row too narrow for them they shrink in proportion
     * to their widths (`flex-shrink: 1`) and are cut with an ellipsis, rather than the condition running out and
     * being clipped. Mirrored under RTL.
     */
    private inner class TemperatureRow(private val icon: View) : ViewGroup(ctx.context) {
        private val tempGap = ctx.px(4f)
        private val condGap = ctx.px(16f)
        private val value = temperatureView
        private val unit = temperatureUnitView

        init {
            addView(icon)
            addView(value)
            addView(unit)
            addView(conditionView)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            val iconSize = em(rem)
            icon.measure(MeasureSpec.makeMeasureSpec(iconSize, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(iconSize, MeasureSpec.EXACTLY))
            value.measure(unspecified, unspecified)
            unit.measure(unspecified, unspecified)
            conditionView.measure(unspecified, unspecified)
            val temp = value.measuredWidth + unit.measuredWidth
            val cond = conditionView.measuredWidth
            val content = iconSize + tempGap + temp + condGap + cond
            val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) content else MeasureSpec.getSize(widthMeasureSpec)
            val over = content - w
            var tempW = temp
            var condW = cond
            if (over > 0 && temp + cond > 0) {
                // Each text gives up its share of the overflow, weighted by its width; neither goes below 0.
                tempW = (temp - over.toDouble() * temp / (temp + cond)).roundToInt().coerceIn(0, temp)
                condW = (temp + cond - over - tempW).coerceIn(0, cond)
            }
            fun exact(v: View, width: Int) = v.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), unspecified)
            if (tempW != temp) {
                // One line cut at the segment's end: the unit goes first, then the value.
                val valueW = min(value.measuredWidth, tempW)
                exact(value, valueW)
                exact(unit, tempW - valueW)
            }
            if (condW != cond) exact(conditionView, condW)
            setMeasuredDimension(w, maxOf(icon.measuredHeight, value.measuredHeight, conditionView.measuredHeight))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val h = b - t
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            fun place(v: View, x: Int) {
                val left = if (rtl) w - x - v.measuredWidth else x
                val top = (h - v.measuredHeight) / 2
                v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
            }
            place(icon, 0)
            place(value, icon.measuredWidth + tempGap)
            place(unit, icon.measuredWidth + tempGap + value.measuredWidth)
            // The spacer takes what's left: the condition ends at the row's end.
            val tempEnd = icon.measuredWidth + tempGap + value.measuredWidth + unit.measuredWidth
            place(conditionView, max(tempEnd + condGap, w - conditionView.measuredWidth))
        }
    }

    // --- The strip row ----------------------------------------------------------------------------------------------

    /** `.strip { display: flex; justify-content: space-between }`: spread over the width, or side by side to scroll. */
    private inner class SpaceBetween : ViewGroup(ctx.context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            var total = 0
            var h = 0
            for (i in 0 until childCount) getChildAt(i).let { it.measure(unspecified, unspecified); total += it.measuredWidth; h = max(h, it.measuredHeight) }
            // The strip's width as asked (EXACTLY from the scroll view filling its viewport), else its parent's.
            val avail = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(widthMeasureSpec)
            else (parent as? View)?.width?.takeIf { it > 0 } ?: MeasureSpec.getSize(widthMeasureSpec)
            setMeasuredDimension(max(total, avail), h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val total = (0 until childCount).sumOf { getChildAt(it).measuredWidth }
            val spare = max(0, (r - l) - total)
            val step = if (childCount > 1) spare.toFloat() / (childCount - 1) else 0f
            var x = 0f
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                val left = if (rtl) (r - l) - x.roundToInt() - c.measuredWidth else x.roundToInt()
                c.layout(left, 0, left + c.measuredWidth, c.measuredHeight)
                x += c.measuredWidth + step
            }
        }
    }

    // --- The forecast list --------------------------------------------------------------------------------------------

    /**
     * `.rows`: one grid for every row, `max-content 28px max-content 1fr max-content`, 8 px apart, rows at least 28 px,
     * 14 px text at weight 500 on 1-high lines. The label is at most 5em, cut with an ellipsis; the low temperature is
     * right-aligned, the high left. The bar's track is 60 % of the row (16.8 px) and round, in 10 % of the secondary
     * text color; its fill spans the day's low to high over every row's range, on the gradient; today's dot is
     * `max(14px, bar + 8px)` round, the card's background with a 2 px ring in the text color. Null [bars]: the
     * skeleton the card shows until the first forecast.
     */
    private inner class ListGrid(private val bars: List<ClockWeatherCardModel.ListBar>?) : ViewGroup(ctx.context) {
        private val labels = ArrayList<TextView>()
        private val lows = ArrayList<TextView>()
        private val highs = ArrayList<TextView>()
        private val icons = ArrayList<MeteoconView>()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        /** `--cwc-list-row-height` (28 px): the icon column, and every row's least height. */
        private val iconCol = ctx.px(28f)
        /** `grid-auto-rows: minmax(row-height, auto)`: 28 px, or the row's text when a larger font scale needs more. */
        private var rowH = iconCol
        private var col1 = 0
        private var col3 = 0
        private var col5 = 0
        private val extentLow: Double
        private val range: Double

        init {
            setWillNotDraw(false)
            clipChildren = false
            val spans = bars.orEmpty().mapNotNull { it.span }
            extentLow = spans.minOfOrNull { min(it.first, it.second) } ?: 0.0
            range = (spans.maxOfOrNull { max(it.first, it.second) } ?: 0.0) - extentLow
            bars?.forEach { b ->
                labels += segment(rem, 500).apply { text = b.row.label; ellipsize = TextUtils.TruncateAt.END; maxWidth = em(rem * 5); lineBox(ctx, this, rem, 1f) }.also(::addView)
                icons += MeteoconView(ctx.context).apply { set(model.listIconType, ClockWeatherCardModel.iconFile(b.row.forecast.condition.orEmpty(), b.row.isNight)) }.also(::addView)
                lows += whole(rem, 500).apply { text = b.low.orEmpty(); fontFeatureSettings = "tnum"; gravity = Gravity.END; lineBox(ctx, this, rem, 1f) }.also(::addView)
                highs += whole(rem, 500).apply { text = b.high.orEmpty(); fontFeatureSettings = "tnum"; lineBox(ctx, this, rem, 1f) }.also(::addView)
            }
        }

        private fun percent(v: Double): Float = if (range == 0.0) 50f else (((v - extentLow) / range) * 100).coerceIn(0.0, 100.0).toFloat()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            (labels + lows + highs).forEach { it.measure(unspecified, unspecified) }
            col1 = labels.maxOfOrNull { it.measuredWidth } ?: 0
            col3 = lows.maxOfOrNull { it.measuredWidth } ?: 0
            col5 = highs.maxOfOrNull { it.measuredWidth } ?: 0
            rowH = max(iconCol, (labels + lows + highs).maxOfOrNull { it.measuredHeight } ?: 0)
            icons.forEach { it.measure(MeasureSpec.makeMeasureSpec(iconCol, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(iconCol, MeasureSpec.EXACTLY)) }
            val rows = bars?.size ?: model.listCount
            setMeasuredDimension(w, rows * rowH)
        }

        private val gap get() = ctx.px(8f)
        private val barX get() = col1 + gap + iconCol + gap + col3 + gap
        private val barW get() = max(0, width - barX - gap - col5)

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            // The grid's columns run from inline-start: mirrored under RTL.
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            for (i in labels.indices) {
                val top = i * rowH
                fun place(v: View, x: Int, w: Int = v.measuredWidth, h: Int = v.measuredHeight) {
                    val y = top + (rowH - h) / 2
                    val left = if (rtl) width - x - w else x
                    v.layout(left, y, left + w, y + h)
                }
                place(labels[i], 0)
                place(icons[i], col1 + gap, iconCol, iconCol)
                place(lows[i], col1 + gap + iconCol + gap + col3 - lows[i].measuredWidth)
                // `1fr` has no least width but 0: past that the highs run on, out of the grid (`.rows` doesn't clip).
                place(highs[i], barX + barW + gap)
            }
        }

        override fun onDraw(canvas: Canvas) {
            // `.bar-track:dir(rtl) { transform: scaleX(-1) }`: the bars drawn mirrored, the low end on the right.
            val saved = canvas.save()
            if (layoutDirection == LAYOUT_DIRECTION_RTL) canvas.scale(-1f, 1f, width / 2f, 0f)
            drawBars(canvas)
            canvas.restoreToCount(saved)
        }

        private fun drawBars(canvas: Canvas) {
            // `--cwc-list-bar-thickness`: 60 % of the 28 px row height (the configured one, not the grown row).
            val thickness = max(8f * ctx.dp, iconCol * 0.6f)
            val track = withAlpha(ctx.theme.secondaryTextColor, 0.1f)
            val rows = bars?.size ?: model.listCount
            for (i in 0 until rows) {
                val cy = i * rowH + rowH / 2f
                val x0 = barX.toFloat()
                rect.set(x0, cy - thickness / 2f, x0 + barW, cy + thickness / 2f)
                paint.shader = null
                paint.style = Paint.Style.FILL
                paint.color = track
                canvas.drawRoundRect(rect, thickness / 2f, thickness / 2f, paint)
                // The fill's gradient carries its own colors: the paint's alpha (the track's 10 %) must not dim it.
                paint.color = Color.BLACK
                val bar = bars?.getOrNull(i) ?: continue
                val span = bar.span ?: continue
                val from = x0 + barW * percent(span.first) / 100f
                val to = x0 + barW * percent(span.second) / 100f
                if (to > from) {
                    rect.set(from, cy - thickness / 2f, to, cy + thickness / 2f)
                    val stops = model.stops(span.first, span.second)
                    paint.shader = LinearGradient(from, 0f, to, 0f, stops.map { it.second }.toIntArray(), stops.map { it.first }.toFloatArray(), Shader.TileMode.CLAMP)
                    canvas.drawRoundRect(rect, thickness / 2f, thickness / 2f, paint)
                    paint.shader = null
                }
                val current = bar.current ?: continue
                val dot = max(14f * ctx.dp, thickness + 8f * ctx.dp)
                // `clamp(dot / 2, left, 100% - dot / 2)`: CSS's clamp keeps the minimum when the bar is narrower than
                // the dot (a 150 px card), where coerceIn would throw.
                val cx = max(x0 + dot / 2f, min(x0 + barW * percent(current) / 100f, x0 + barW - dot / 2f))
                paint.color = ctx.theme.cardBackgroundColor
                canvas.drawCircle(cx, cy, dot / 2f, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2f * ctx.dp
                paint.color = text
                canvas.drawCircle(cx, cy, dot / 2f - ctx.dp, paint)
            }
        }
    }
}

/** One Meteocon in its box: the picture fills it, or, as the header's does, overflows it by [crop] (left, top, right, bottom fractions). */
internal class MeteoconView(context: Context) : View(context) {
    private var svg: MeteoconSvg? = null
    private var key: String? = null

    /** The icon drawn: `type/name`, for tests. */
    val icon: String? get() = key

    fun set(type: String, name: String) {
        val k = "$type/$name"
        if (k == key) return
        key = k
        svg = MeteoconSvg.icon(type, name)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val s = svg ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        // A box taller than wide by 98:96 is the header's: its picture is 128/96 of the box's width, 16/96 out on top and the sides.
        if (h > w * 1.01f) {
            val m = w * 16f / 96f
            canvas.save()
            canvas.translate(-m, -m)
            s.draw(canvas, w * 128f / 96f, w * 128f / 96f)
            canvas.restore()
        } else {
            s.draw(canvas, w, h)
        }
    }
}

/** `DateTime.fromISO(datetime).isValid`: the service drops entries whose time doesn't parse. */
internal object EntityStoreIso {
    fun valid(iso: String): Boolean = dev.glassworks.engine.vitro.data.EntityStore.parseIsoEpochSeconds(iso) != null
}

/** clock-weather-card's `mergeTwiceDaily` and `mergeHourly` (`src/utils/forecast-aggregation.ts`). */
internal object ForecastMerge {
    fun daily(entries: List<ForecastDay>, source: String, model: ClockWeatherCardModel): List<ForecastDay> {
        val days = LinkedHashMap<String, MutableList<ForecastDay>>()
        for (e in entries) {
            val sec = dev.glassworks.engine.vitro.data.EntityStore.parseIsoEpochSeconds(e.datetime) ?: continue
            val zone = if (source == "twice_daily") offsetZone(e.datetime) else model.timeZone
            // The day's start in its zone (twice-daily: noon in the provider's own offset, so a night stays with its day).
            val c = java.util.Calendar.getInstance(zone).apply {
                timeInMillis = (sec * 1000).toLong()
                set(java.util.Calendar.HOUR_OF_DAY, if (source == "twice_daily") 12 else 0)
                set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
            }
            val key = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(c.timeInMillis))
            days.getOrPut(key) { ArrayList() } += e
        }
        return days.map { (day, list) ->
            val daytime = list.filter { it.isDaytime != false }
            fun mostFrequent(xs: List<String>) = xs.groupingBy { it }.eachCount().let { counts -> xs.distinct().maxByOrNull { counts[it]!! * 10_000 - xs.indexOf(it) } }
            val temps = list.mapNotNull { it.temperature }
            val lows = list.mapNotNull { it.templow ?: it.temperature }
            val first = daytime.firstOrNull() ?: list.first()
            first.copy(
                datetime = day,
                temperature = temps.maxOrNull() ?: first.temperature,
                templow = if (list.size > 1) lows.minOrNull() else null,
                condition = mostFrequent(daytime.mapNotNull { it.condition }) ?: mostFrequent(list.mapNotNull { it.condition }) ?: first.condition,
                precipitationProbability = list.mapNotNull { it.precipitationProbability }.maxOrNull() ?: first.precipitationProbability,
                precipitation = list.mapNotNull { it.precipitation }.takeIf { it.isNotEmpty() }?.sum() ?: first.precipitation,
            )
        }
    }

    private fun offsetZone(iso: String): java.util.TimeZone {
        val m = Regex("([+-]\\d{2}):?(\\d{2})$").find(iso) ?: return java.util.TimeZone.getTimeZone("UTC")
        return java.util.TimeZone.getTimeZone("GMT${m.groupValues[1]}:${m.groupValues[2]}")
    }
}

internal object ClockWeatherCardSpec : CardSpec(
    type = "custom:clock-weather-card",
    build = { ClockWeatherCardView(ctx, card) },
    // getCardSize: estimateCardSize (src/utils/card-size.ts).
    masonry = MasonrySize.Static { ClockWeatherCardModel(raw, HaLocale.current, org.json.JSONObject()).cardSize() },
    // getGridOptions: 12 columns, at least 6.
    gridDefaults = { dev.glassworks.engine.vitro.ui.HaGridSize(12, null) },
    gridMinimums = { dev.glassworks.engine.vitro.ui.HaGridSize(6, null) },
    // setConfig: `Config option "entity" is required`.
    configError = { if (!truthy("entity")) "Config option \"entity\" is required" else null },
    optionCheck = { ClockWeatherCardModel.optionReasons(raw).forEach { reasons += it } },
)

private fun withAlpha(c: Int, a: Float): Int = Color.argb((Color.alpha(c) * a).roundToInt(), Color.red(c), Color.green(c), Color.blue(c))
