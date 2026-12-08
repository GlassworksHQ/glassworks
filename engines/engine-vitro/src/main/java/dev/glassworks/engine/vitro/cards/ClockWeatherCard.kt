/* SPDX-License-Identifier: MIT
 *
 * Ported from clock-weather-card: pkissling/clock-weather-card, tag v3.1.0. Copyright (c) 2026 Patrick Kissling.
 * The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: rewritten in Kotlin for Vitro's native views; the default header rows, the strip and the list, still icons only. */

package dev.glassworks.engine.vitro.cards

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
    /** The forecast type each section's subscription asked HA for ([sourceType]): a change of it subscribes again. */
    private val subscribedSource = HashMap<String, String>()
    /**
     * The strip's row and its scroller, kept for the card's life as Lit keeps the card's `.strip`: a render whose items
     * are the same (every minute's tick, most state changes) leaves them be, and new items refill the row in place, so
     * a scrolled strip keeps its place and a drag isn't cut off.
     */
    private val stripRow by lazy { SpaceBetween() }
    private val stripScroll by lazy {
        HorizontalScrollView(ctx.context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            addView(stripRow, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
    }
    /** What the strip and the list last drew, to leave them be when a render computes the same again. */
    private var stripDrawn: Any? = Unit
    private var listDrawn: Any? = Unit
    /** The card's error in place of its content ("Referenced entity … does not exist"), while one is shown. */
    private var entityError: View? = null
    /** Each box's height before rounding ([ExactHeights]), for the list's rows. */
    private val exacts = ExactHeights { it is SpaceBetween }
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

    /** [lineBox], its line's exact height recorded. */
    private fun lined(tv: TextView, size: Float, lineHeight: Float) {
        lineBox(ctx, tv, size, lineHeight)
        exacts.set(tv, lineHeight * size * ctx.theme.fontScale * ctx.dp)
    }

    /**
     * An `ha-icon` of [name] at `--mdc-icon-size: 1em` in a 14 px line of [weight]: blockified, its `ha-svg-icon` is an
     * inline box at `vertical-align: middle`, so its line is the 14 px strut (half-leading below zero) and the icon's
     * box, its middle half an x-height over the baseline: taller than 14 px (about 15 at Roboto's metrics). The box is
     * that line, the icon where it sits in it. The header's thermometer and calendar rows are that tall, as the
     * strip's sunrise arrow is; the device run's w150 header was 2 px short with 14 px rows.
     */
    private fun iconLine(name: String, weight: Int, nth: Int = 1): View {
        val probe = segment(rem, weight)
        val fm = probe.paint.fontMetrics
        // The x-height from the glyph's outline, in float px: getTextBounds rounds the ink to whole px, a third of a px
        // off at 21 px, and the line (and the header's height at w150) with it.
        val xHeight = android.graphics.Path().also { probe.paint.getTextPath("x", 0, 1, 0f, 0f, it) }
            .let { path -> android.graphics.RectF().also { r -> @Suppress("DEPRECATION") path.computeBounds(r, true) } }.let { -it.top }
        val size = probe.textSize
        val half = (size - (fm.descent - fm.ascent)) / 2f
        val strutTop = fm.ascent - half
        val strutBottom = fm.descent + half
        val iconTop = -xHeight / 2f - size / 2f
        val lineH = max(strutBottom, iconTop + size) - min(strutTop, iconTop)
        return android.widget.FrameLayout(ctx.context).apply {
            exacts.set(this, lineH)
            addView(MdiIconView(ctx.context).apply { setIcon(name, text) },
                android.widget.FrameLayout.LayoutParams(size.roundToInt(), size.roundToInt()).apply { topMargin = (iconTop - min(strutTop, iconTop)).roundToInt() })
            // The [nth] such line in a column whose other boxes are whole px: rounded where it ends, as Gecko rounds the
            // running sum (two 22.62 px lines are 23 and 22, not 23 and 23: the w150 header a px too tall).
            layoutParams = LinearLayout.LayoutParams(size.roundToInt(), (nth * lineH).roundToInt() - ((nth - 1) * lineH).roundToInt())
        }
    }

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
        // The entity's features changed which type backs the section (hourly support appearing or going): the old
        // subscription ends and one for the new type is made, as the card's service does on a new source type.
        val source = sourceType(type)
        if (type in forecastSubs && subscribedSource[type] != source) {
            forecastSubs.remove(type)?.invoke()
            subscribedSource.remove(type)
            forecasts.remove(type)
        }
        if (type in forecastSubs || source == null) return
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
        subscribedSource[type] = source
    }

    private fun unsubscribeAll() {
        val handles = forecastSubs.values.toList()
        forecastSubs.clear()
        failedState.clear()
        subscribedSource.clear()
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
            listOf(temperatureView, temperatureUnitView, conditionView, dateView).forEach { lined(it, rem, 1f) }
            lined(timeView, clockSize, 1f)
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
        exacts.set(this, ctx.dp)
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
        val supported = sourceType(model.stripType) != null
        val days = forecasts[model.stripType]
        val items = if (!supported || days == null) null else {
            val rows = model.visibleRows(days, model.stripType == "hourly", model.stripCount, now, sun, source)
            model.stripItems(rows, model.stripType == "daily", sun, now)
        }
        val drawn: Any? = if (!supported) "unsupported" else items ?: "skeleton"
        if (drawn == stripDrawn) return
        stripDrawn = drawn
        if (!supported) return warning(stripSection, "Entity \"${model.entity}\" does not support ${model.stripType} forecasts")
        if (items != null && items.isEmpty()) return stripSection.removeAllViews()
        if (stripScroll.parent !== stripSection) {
            stripSection.removeAllViews()
            stripSection.addView(divider(stripSection), dividerParams())
            stripSection.addView(stripScroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        stripRow.removeAllViews()
        if (items == null) repeat(model.stripCount) { stripRow.addView(skeletonItem()) }
        else items.forEachIndexed { i, item -> stripRow.addView(stripItem(item, i == 0, i == items.lastIndex)) }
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
            lined(this, rem * 0.8f, 1f)
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        addView(MeteoconView(ctx.context).apply { set(model.stripIconType, ClockWeatherCardModel.iconFile(item.condition, item.isNight)) },
            LinearLayout.LayoutParams(ctx.px(40f), ctx.px(40f)))
        if (item.sunrise != null) {
            // `.label` (inline-flex, 14 px, line-height 1) holds an `ha-icon`: its line is taller than 14 px ([iconLine]).
            addView(iconLine(if (item.sunrise) "mdi:arrow-up" else "mdi:arrow-down", 500))
        } else {
            addView(whole(rem, 500).apply {
                text = item.temperature?.let { it + model.temperatureUnit } ?: ClockWeatherCardModel.MISSING
                lined(this, rem, 1f)
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        item.temperatureLow?.let { low ->
            // `<span class="temperature-low">${low}${unit}</span>`: two text nodes, read as two runs ("9.1", "°C").
            val pair = LinearLayout(ctx.context).apply {
                orientation = LinearLayout.HORIZONTAL
                alpha = 0.6f
                for (part in listOf(low, model.temperatureUnit)) {
                    addView(whole(rem * 0.8f).apply { text = part; lined(this, rem * 0.8f, 1f) }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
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
                exacts.setMin(this, size * ctx.theme.fontScale * ctx.dp)
            }
            item.attribute?.let { v ->
                row.addView(MdiIconView(ctx.context).apply { setIcon("mdi:water", color); exacts.set(this, size * ctx.theme.fontScale * ctx.dp) }, LinearLayout.LayoutParams(em(size), em(size)).apply { marginEnd = ctx.px(2f) })
                row.addView(segment(size).apply { text = v; setTextColor(color); lined(this, size, 1f) })
            }
            addView(row, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ctx.px(2f) })
        }
    }

    private fun skeletonItem(): View = View(ctx.context).apply { minimumWidth = ctx.px(54f); minimumHeight = ctx.px(rem * 0.8f + 40f + rem + 4f + 8f) }

    private fun renderList(now: Long, sun: dev.glassworks.engine.vitro.data.EntityState?, weather: dev.glassworks.engine.vitro.data.EntityState?, source: String?) {
        if (sourceType(model.listType) == null) {
            if (listDrawn == "unsupported") return
            listDrawn = "unsupported"
            return warning(listSection, "Entity \"${model.entity}\" does not support ${model.listType} forecasts")
        }
        val days = forecasts[model.listType]
        val hourly = model.listType == "hourly"
        val bars = days?.let { model.listBars(model.visibleRows(it, hourly, model.listCount, now, sun, source), hourly, model.currentTemperature(weather)) }
        val drawn: Any? = bars ?: "skeleton"
        if (drawn == listDrawn) return
        listDrawn = drawn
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
            val r1 = TemperatureRow(iconLine("mdi:thermometer", 400))
            val r2 = row(Gravity.CENTER_HORIZONTAL).apply { addView(timeView) }
            val r3 = row(Gravity.CENTER_HORIZONTAL).apply {
                addView(iconLine("mdi:calendar", 400, nth = 2))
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
                lined(timeView, size, 1f)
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
            exacts.set(this, max(iconCss * 98f / 96f * ctx.dp, exacts.of(details)))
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
     * width), the temperature 4 px after it, a `flex: 1` spacer, and the condition 16 px after that. The temperature never
     * shrinks (`clock-weather-card-weather-segment[attribute] { flex-shrink: 0 }`: "the condition text gives way
     * instead"); the condition, an `overflow: hidden` segment, shrinks to 0 and is cut with an ellipsis, rather than
     * running out and being clipped. Mirrored under RTL.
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
            icon.measure(MeasureSpec.makeMeasureSpec(iconSize, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(icon.layoutParams?.height?.takeIf { it > 0 } ?: iconSize, MeasureSpec.EXACTLY))
            value.measure(unspecified, unspecified)
            unit.measure(unspecified, unspecified)
            conditionView.measure(unspecified, unspecified)
            val temp = value.measuredWidth + unit.measuredWidth
            val cond = conditionView.measuredWidth
            val content = iconSize + tempGap + temp + condGap + cond
            val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) content else MeasureSpec.getSize(widthMeasureSpec)
            val over = content - w
            // Only the condition gives up the overflow, down to 0; past that the row runs on (the header clips it).
            val condW = if (over > 0) (cond - over).coerceIn(0, cond) else cond
            if (condW != cond) conditionView.measure(MeasureSpec.makeMeasureSpec(condW, MeasureSpec.EXACTLY), unspecified)
            setMeasuredDimension(w, maxOf(icon.measuredHeight, value.measuredHeight, conditionView.measuredHeight))
            exacts.set(this, maxOf(exacts.of(icon), exacts.of(value), exacts.of(conditionView)))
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
        /**
         * The max-content columns, px, at the texts' widths in Gecko's advances, as Gecko sizes them: whole-px columns
         * (Android's advances, each text rounded up) put the w150 lows, the bar and today's dot a device px right of HA's.
         */
        private var col1 = 0f
        private var col3 = 0f
        private var col5 = 0f
        private val extentLow: Double
        private val range: Double

        init {
            setWillNotDraw(false)
            clipChildren = false
            val spans = bars.orEmpty().mapNotNull { it.span }
            extentLow = spans.minOfOrNull { min(it.first, it.second) } ?: 0.0
            range = (spans.maxOfOrNull { max(it.first, it.second) } ?: 0.0) - extentLow
            bars?.forEach { b ->
                labels += segment(rem, 500).apply { text = b.row.label; ellipsize = TextUtils.TruncateAt.END; maxWidth = em(rem * 5); lined(this, rem, 1f) }.also(::addView)
                icons += MeteoconView(ctx.context).apply { set(model.listIconType, ClockWeatherCardModel.iconFile(b.row.forecast.condition.orEmpty(), b.row.isNight)) }.also(::addView)
                lows += whole(rem, 500).apply { text = b.low.orEmpty(); fontFeatureSettings = "tnum"; gravity = Gravity.END; lined(this, rem, 1f) }.also(::addView)
                highs += whole(rem, 500).apply { text = b.high.orEmpty(); fontFeatureSettings = "tnum"; lined(this, rem, 1f) }.also(::addView)
            }
        }

        private val spill = dev.glassworks.engine.vitro.ui.CardSpill(this)

        override fun onDetachedFromWindow() {
            spill.unspill()
            super.onDetachedFromWindow()
        }

        private fun percent(v: Double): Float = if (range == 0.0) 50f else (((v - extentLow) / range) * 100).coerceIn(0.0, 100.0).toFloat()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            (labels + lows + highs).forEach { it.measure(unspecified, unspecified) }
            // Gecko's advances (app units, unhinted), not Android's: Android's are whole px on the device ("Today" is
            // 56 device px there, 55.95 in Gecko).
            val au = dev.glassworks.engine.vitro.ui.GeckoTextCut.appUnitsPerDevPx(ctx.dp)
            fun exact(t: TextView): Float {
                val own = dev.glassworks.engine.vitro.ui.GeckoTextCut.advances(t.text, t.paint, au).sum().toFloat() / au + t.compoundPaddingLeft + t.compoundPaddingRight
                return if (t.maxWidth in 1 until Int.MAX_VALUE) min(own, t.maxWidth.toFloat()) else own
            }
            col1 = labels.maxOfOrNull(::exact) ?: 0f
            col3 = lows.maxOfOrNull(::exact) ?: 0f
            col5 = highs.maxOfOrNull(::exact) ?: 0f
            rowH = max(iconCol, (labels + lows + highs).maxOfOrNull { it.measuredHeight } ?: 0)
            icons.forEach { it.measure(MeasureSpec.makeMeasureSpec(iconCol, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(iconCol, MeasureSpec.EXACTLY)) }
            val rows = bars?.size ?: model.listCount
            setMeasuredDimension(w, rows * rowH)
        }

        private val gap get() = 8f * ctx.dp
        private val barX get() = col1 + gap + iconCol + gap + col3 + gap
        private val barW get() = max(0f, width - barX - gap - col5)

        /** How far the grid's exact top (Gecko's, [ExactHeights]) is below its whole-px one: its rows are placed by it. */
        private var shiftY = 0f

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            var actual = 0f
            var c: View = this
            while (c !== this@ClockWeatherCardView) { actual += c.top; c = c.parent as? View ?: break }
            shiftY = (exacts.top(this, this@ClockWeatherCardView) - actual).coerceIn(-2f, 2f)
            // The grid's columns run from inline-start: mirrored under RTL.
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            for (i in labels.indices) {
                val top = shiftY + i * rowH
                fun place(v: View, x: Int, w: Int = v.measuredWidth, h: Int = v.measuredHeight) {
                    val y = (top + (rowH - h) / 2f).roundToInt()
                    val left = if (rtl) width - x - w else x
                    v.layout(left, y, left + w, y + h)
                }
                // Each edge rounded where it falls, not each column's width.
                place(labels[i], 0)
                place(icons[i], (col1 + gap).roundToInt(), iconCol, iconCol)
                place(lows[i], (col1 + gap + iconCol + gap + col3).roundToInt() - lows[i].measuredWidth)
                // `1fr` has no least width but 0: past that the highs run on, out of the grid (`.rows` doesn't clip).
                place(highs[i], (barX + barW + gap).roundToInt())
            }
            // Past the grid, the highs run past the card too, as HA's do (`ha-card` doesn't clip): "15°C" at w150.
            if (highs.any { it.right > width || it.left < 0 }) spill.spill() else spill.unspill()
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            // `.bar-track { position: relative }` (and its dot's `z-index: 1`): the track, its fill and the dot paint
            // over the row's texts, as a positioned box paints over in-flow ones. A high pushed past a zero bar (w150)
            // runs under today's dot in HA.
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
                val cy = shiftY + i * rowH + rowH / 2f
                val x0 = barX.toFloat()
                snapped(rect, x0, cy - thickness / 2f, x0 + barW, cy + thickness / 2f)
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
                    snapped(rect, from, cy - thickness / 2f, to, cy + thickness / 2f)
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
                // Across, its edges snapped; down, a whole-px box (37.2 px is 37) centered where `translate(-50%, -50%)`
                // puts it, which isn't snapped: the w150 device run's dot is 37 px tall, its top and bottom rows half lit.
                val tall = dot.roundToInt() / 2f
                snapped(rect, cx - dot / 2f, cy - dot / 2f, cx + dot / 2f, cy + dot / 2f).apply { top = cy - tall; bottom = cy + tall }
                canvas.drawOval(rect, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2f * ctx.dp
                paint.color = text
                rect.inset(ctx.dp, ctx.dp)
                canvas.drawOval(rect, paint)
            }
        }
    }
}

/**
 * A box's edges snapped to device px, as Gecko snaps a box before painting its background and border (each edge to
 * the nearest px): the list's track, fill and today's dot drawn at a fraction of a px smeared their edges across two
 * columns, the w150 device run's last non-text difference.
 */
internal fun snapped(out: RectF, l: Float, t: Float, r: Float, b: Float): RectF =
    out.apply { set(Math.round(l).toFloat(), Math.round(t).toFloat(), Math.round(r).toFloat(), Math.round(b).toFloat()) }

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
