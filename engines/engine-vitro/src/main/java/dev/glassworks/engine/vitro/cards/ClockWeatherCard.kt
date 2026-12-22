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
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaErrorSeverity
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.errorCardContent
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.rtlByHand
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
class ClockWeatherCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight {
    internal val model = ClockWeatherCardModel(config.raw, HaLocale.current, ctx.haConfig())
    internal val text = ctx.theme.primaryTextColor
    internal val rem = 14f
    /** The card's context, for its list grid ([ListGrid]). */
    internal val cardCtx: VitroCardContext get() = ctx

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
    /**
     * The type each of [forecasts] came from ([sourceType]): a daily list made of an hourly-only entity's hours isn't
     * shown once the entity's daily forecast backs the list ([forecastFor]).
     */
    private val forecastSource = HashMap<String, String>()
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

    /** [forecasts] for a section's [type], if it came from the type that backs the section now. */
    private fun forecastFor(type: String): List<ForecastDay>? = forecasts[type]?.takeIf { forecastSource[type] == sourceType(type) }
    /**
     * The strip's row and its scroller, kept for the card's life as Lit keeps the card's `.strip`: a render whose items
     * are the same (every minute's tick, most state changes) leaves them be, and new items refill the row in place, so
     * a scrolled strip keeps its place and a drag isn't cut off.
     */
    private val stripRow by lazy { SpaceBetween() }
    private val stripScroll by lazy { RtlStripScroll() }

    /** Keeps an overflowing RTL strip anchored at its right edge initially and across refills/resizes (#3112). */
    private inner class RtlStripScroll : HorizontalScrollView(ctx.context) {
        private var rtlAnchored = false
        private var rightOffset = 0
        private var syncing = false
        private var lastMax = -1
        private var lastWidth = -1

        init {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            addView(stripRow, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }

        private fun maxScroll(): Int = (stripRow.width - (width - paddingLeft - paddingRight)).coerceAtLeast(0)

        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            if (!syncing && rtlAnchored && rtlByHand(this)) {
                rightOffset = (maxScroll() - l).coerceAtLeast(0)
            }
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val prevScrollX = scrollX
            // HorizontalScrollView.onLayout can clamp scrollX during resize; ignore that clamp as user scrolling.
            syncing = true
            try { super.onLayout(changed, l, t, r, b) } finally { syncing = false }
            if (!rtlByHand(this)) {
                rtlAnchored = false
                rightOffset = 0
                lastMax = -1
                lastWidth = -1
                return
            }
            val max = maxScroll()
            if (!rtlAnchored) {
                rtlAnchored = true
                rightOffset = 0
            }
            val target = (max - rightOffset).coerceIn(0, max)
            val geometryChanged = max != lastMax || width != lastWidth || scrollX != prevScrollX || scrollX != target
            lastMax = max
            lastWidth = width
            if (geometryChanged) {
                syncing = true
                try {
                    if (scrollX != target) scrollTo(target, scrollY)
                    // Stop any running OverScroller on resize/clamp: Android 12+ can absorb fling(0) during an edge
                    // stretch. Two zero-delta calls hit abortAnimation() unconditionally.
                    smoothScrollBy(0, 0)
                    smoothScrollBy(0, 0)
                } finally {
                    syncing = false
                }
            }
        }
    }
    /** What the strip and the list last drew, to leave them be when a render computes the same again. */
    private var stripDrawn: Any? = Unit
    private var listDrawn: Any? = Unit
    /** The card's error in place of its content ("Referenced entity … does not exist"), while one is shown. */
    private var entityError: View? = null
    /** Each box's height before rounding ([ExactHeights]), for the list's rows. */
    internal val exacts = ExactHeights { it is SpaceBetween }
    private lateinit var column: LinearLayout
    override val exactHeightPx: Float get() = paddingTop + paddingBottom + exacts.of(column)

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
                exacts.setLines(this, 1.2f * textSize)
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
        // On a right-to-left page, digits-only time must still follow the page direction so it cuts from the left (":08…").
        timeView = segment(rem * 4).apply {
            ellipsize = TextUtils.TruncateAt.END
            (this as? GeckoCutText)?.pageParagraph = true
        }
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
    internal fun em(css: Float): Int = ctx.px(css * ctx.theme.fontScale)

    /** [lineBox], its line's exact height recorded. */
    internal fun lined(tv: TextView, size: Float, lineHeight: Float) {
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
    private fun iconLine(name: String, weight: Int): IconLine {
        val probe = segment(rem, weight)
        val fm = probe.paint.fontMetrics
        // The x-height from the glyph's outline, in float px: getTextBounds rounds the ink to whole px, a third of a px
        // off at 21 px, and the line (and the header's height at w150) with it.
        val xHeight = android.graphics.Path().also { probe.paint.getTextPath("x", 0, 1, 0f, 0f, it) }
            .let { path -> android.graphics.RectF().also { r -> @Suppress("DEPRECATION") path.computeBounds(r, true) } }.let { -it.top }
        val size = probe.textSize
        val iconTop = -(xHeight + size) / 2f
        fun heightAt(top: Float) = size + kotlin.math.abs(top - iconTop)
        // Android's header rows still need room for the actual font. The forecast below them
        // uses Gecko's running sum, which splits the leading around whole-pixel font metrics.
        val strutTop = fm.ascent - (size - (fm.descent - fm.ascent)) / 2f
        val lineH = heightAt(strutTop)
        return IconLine(lineH).apply {
            exacts.set(this, heightAt(-CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, size, size)))
            addView(MdiIconView(ctx.context).apply { setIcon(name, text) },
                android.widget.FrameLayout.LayoutParams(size.roundToInt(), size.roundToInt()).apply { topMargin = (iconTop - min(strutTop, iconTop)).roundToInt() })
            // Its height rounded; in the header the rows' edges are rounded at their exact running sum (HeaderGrid).
            layoutParams = LinearLayout.LayoutParams(size.roundToInt(), lineH.roundToInt())
        }
    }

    private inner class IconLine(val lineHeight: Float) : android.widget.FrameLayout(ctx.context)

    internal fun segment(size: Float, weight: Int = 400): TextView = cssText(ctx, size, text, weight).apply {
        maxLines = 1
        includeFontPadding = false
    }

    /**
     * A run the card never cuts (`.label`, `.temperature-low`, the list's temperatures: no `overflow` or
     * `text-overflow` of their own): one line, its own width, never ellipsized. [segment]'s text is cut where
     * GeckoView would cut it, which dropped the "C" of a strip's "12°C" on the device (its advances there are wider
     * than Android's by a fraction of a pixel).
     */
    internal fun whole(size: Float, weight: Int = 400): TextView = TextView(ctx.context).apply {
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
     * empty, and is asked for again once the entity's state differs from the one the request was made under (an
     * intentional divergence from upstream `abstract-forecast-section.ts`, which records `failedEntityState` when the
     * refusal arrives and therefore stays empty until another change if the entity updated in flight).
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
                // The state the request was made under: one that changed since asks again on the next render.
                if (failed) failedState[type] = state
                forecasts[type] = if (source == type) days else ForecastMerge.daily(days, source, model)
                forecastSource[type] = source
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

    /**
     * The current time and data drawn, then the next tick, both under the card's guard ([guardedCallback]), from one
     * reading of the clock: read twice, a minute turning between the reads drew the old minute and waited a whole
     * minute more to draw the next.
     */
    private fun redraw(where: String) {
        guardedCallback(where) {
            val now = ctx.now()
            render(now)
            schedule(now)
        }
    }

    private fun schedule(now: Long = ctx.now()) {
        ctx.main.removeCallbacks(tick)
        if (failure == null && running && isShown && !paused) ctx.main.postDelayed(tick, 60_000L - (now % 60_000L))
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

    private fun render(now: Long = ctx.now()) {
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
        val days = forecastFor(model.stripType)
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
        // `padding: 4px 7px` around a 40 px icon (54 CSS px = 81 px at 1.5x). Rounding the 14 px total instead of
        // truncating each 7 px side avoids an 80 px pitch that drifts 1 px per item in `w324/rtl-he-clock-weather`.
        val halfPad = ctx.px(7f)
        val otherPad = (14f * ctx.dp).roundToInt() - halfPad
        val padStart = if (first) 0 else halfPad
        val padEnd = if (last) 0 else otherPad
        minimumWidth = ((40f + (if (first) 0f else 7f) + (if (last) 0f else 7f)) * ctx.dp).roundToInt()
        if (rtlByHand(this@ClockWeatherCardView)) setPadding(padEnd, ctx.px(4f), padStart, ctx.px(4f))
        else setPaddingRelative(padStart, ctx.px(4f), padEnd, ctx.px(4f))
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
            val row = MirrorLinearLayout(ctx.context).apply {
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
        val days = forecastFor(model.listType)
        val hourly = model.listType == "hourly"
        val bars = days?.let { model.listBars(model.visibleRows(it, hourly, model.listCount, now, sun, source), hourly, model.currentTemperature(weather)) }
        val drawn: Any? = bars ?: "skeleton"
        if (drawn == listDrawn) return
        listDrawn = drawn
        listSection.removeAllViews()
        if (bars != null && bars.isEmpty()) return
        listSection.addView(divider(listSection), dividerParams())
        listSection.addView(ListGrid(this, bars), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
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
        private val thermometer = iconLine("mdi:thermometer", 400)
        private val calendar = iconLine("mdi:calendar", 400)
        private fun row(gravity: Int) = LinearLayout(ctx.context).apply { orientation = LinearLayout.HORIZONTAL; this.gravity = gravity or Gravity.CENTER_VERTICAL }
        private val r2 = row(Gravity.CENTER_HORIZONTAL).apply { addView(timeView) }
        // The date's flex row: its calendar icon on the right in a right-to-left page (#3112).
        private val r3 = MirrorLinearLayout(ctx.context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL }

        init {
            clipChildren = false
            addView(headerIcon)
            val gap = ctx.px(2f)
            val r1 = TemperatureRow(thermometer)
            r3.apply {
                addView(calendar)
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
            // Cut RTL time (":08…") stays flush with the details box's right edge; uncut time is centered by r2.
            val tg = Gravity.CENTER_VERTICAL or if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
            if (timeView.gravity != tg) timeView.gravity = tg
            if (size != timeSize) {
                timeSize = size
                clockSize = size
                timeView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size * ctx.theme.fontScale)
                lined(timeView, size, 1f)
            }
            // The rows' edges where Gecko rounds them: at their exact running sum (two ~22.6 px icon lines, 2 px gaps and
            // the clock's line, 42.48 px at w150), each edge once, not each box.
            val line = thermometer.lineHeight
            val clock = exacts.of(timeView)
            val g = 2f * ctx.dp
            fun r(v: Float) = v.roundToInt()
            thermometer.layoutParams.height = r(line)
            (r2.layoutParams as LinearLayout.LayoutParams).apply { topMargin = r(line + g) - r(line); height = r(line + g + clock) - r(line + g) }
            (r3.layoutParams as LinearLayout.LayoutParams).topMargin = r(line + 2 * g + clock) - r(line + g + clock)
            calendar.layoutParams.height = r(2 * line + 2 * g + clock) - r(line + 2 * g + clock)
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
            fun x(start: Int, width: Int) = if (pageRtl(this)) w - start - width else start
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
            val rtl = pageRtl(this)
            fun place(v: View, x: Int) {
                val left = if (rtl) w - x - v.measuredWidth else x
                val top = (h - v.measuredHeight) / 2
                v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
            }
            place(icon, 0)
            // The number and its unit read "12°C" either way: right to left, the unit is the nearer the icon (#3112).
            place(value, icon.measuredWidth + tempGap + if (rtl) unit.measuredWidth else 0)
            place(unit, icon.measuredWidth + tempGap + if (rtl) 0 else value.measuredWidth)
            // The spacer takes what's left: the condition ends at the row's end.
            val tempEnd = icon.measuredWidth + tempGap + value.measuredWidth + unit.measuredWidth
            place(conditionView, max(tempEnd + condGap, w - conditionView.measuredWidth))
        }
    }

    // --- The strip row ----------------------------------------------------------------------------------------------

    /** `.strip { display: flex; justify-content: space-between }`: spread over the width, or side by side to scroll. */
    private inner class SpaceBetween : ViewGroup(ctx.context) {
        private fun exactWidth(i: Int): Float {
            val v = getChildAt(i)
            if (v !is ViewGroup) return v.measuredWidth.toFloat()
            val au = dev.glassworks.engine.vitro.ui.GeckoTextCut.appUnitsPerDevPx(ctx.dp)
            var inner = 40f * ctx.dp
            for (j in 0 until v.childCount) {
                val c = v.getChildAt(j)
                val w = if (c is TextView) {
                    val raw = dev.glassworks.engine.vitro.ui.GeckoTextCut.advances(c.text, c.paint, au).sum().toFloat() / au
                    if (c.maxWidth in 1 until Int.MAX_VALUE) min(raw, c.maxWidth.toFloat()) else raw
                } else {
                    c.measuredWidth.toFloat()
                }
                inner = max(inner, w)
            }
            return inner + (if (i == 0) 0f else 7f * ctx.dp) + (if (i == childCount - 1) 0f else 7f * ctx.dp)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            var exactTotal = 0f
            var h = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                c.measure(unspecified, unspecified)
                exactTotal += exactWidth(i)
                h = max(h, c.measuredHeight)
            }
            val total = exactTotal.roundToInt()
            // The items' own width, unless asked EXACTLY: the scroll view filling its viewport (`isFillViewport`) measures
            // again at its width when the items are narrower. Its parent's width is the last layout's, stale while a card resizes.
            val avail = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(widthMeasureSpec) else 0
            setMeasuredDimension(max(total, avail), h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val widths = FloatArray(childCount) { exactWidth(it) }
            val spare = max(0f, (r - l) - widths.sum())
            val step = if (childCount > 1) spare / (childCount - 1) else 0f
            var x = 0f
            val rtl = pageRtl(this)
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                val padStart = if (i == 0) 0f else 7f * ctx.dp
                val padEnd = if (i == childCount - 1) 0f else 7f * ctx.dp
                val content = widths[i] - padStart - padEnd
                // Center each item's drawn content on its unrounded CSS content center (stripItem pads 10/11 at 1.5x).
                val center = if (rtl) (r - l) - (x + padStart + content / 2f) else x + padStart + content / 2f
                val left = (center - (c.paddingLeft + (c.measuredWidth - c.paddingLeft - c.paddingRight) / 2f)).roundToInt()
                c.layout(left, 0, left + c.measuredWidth, c.measuredHeight)
                x += widths[i] + step
            }
        }
    }

    // --- The forecast list --------------------------------------------------------------------------------------------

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

internal fun withAlpha(c: Int, a: Float): Int = Color.argb((Color.alpha(c) * a).roundToInt(), Color.red(c), Color.green(c), Color.blue(c))
