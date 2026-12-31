/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyPeriod
import dev.glassworks.engine.vitro.energy.EnergyRange
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthy
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.WhileShown
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.guardedRunnable

/**
 * Native HA `statistics-graph` card (`hui-statistics-graph-card` and `statistics-chart`): the statistics' metadata,
 * then `recorder/statistics_during_period` over `days_to_show` (30) days by `period` (hour), drawn as HA draws a
 * line chart of them: per statistic its mean line, and its min and max as a band (both lines at half opacity, the
 * area between at a quarter), smoothed at 0.4, with the y axis' line and the legend under it. `chart_type: bar` draws a
 * bar for each type instead ([StatisticsBarChart]).
 */
class StatisticsGraphCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight {
    private val ids: List<String> = statisticIds(config)
    private val days: Double = config.raw.optDouble("days_to_show", 30.0).takeIf { !it.isNaN() && it != 0.0 } ?: 30.0

    /** The energy date picker's period, for a card with `energy_date_selection`; null until its first data. */
    private var picked: EnergyRange? = null
    private val feed = if (!truthy(config.raw.opt("energy_date_selection"))) null else EnergyFeed(ctx, EnergyFeed.key(ctx, config)) { d -> guarded("energy") { follow(d) } }

    // HA defaults a missing period or `auto` to `hour`, or over a picked period to the one that suits it. A blank one is the
    // same since frontend#57214; before, HA sent it on, and the recorder refused it.
    private val asked = config.raw.opt("period")?.takeUnless { it == "auto" || !truthy(it) }
    private var period: Any = asked ?: "hour"
    private var metadata: Map<String, JSONObject>? = null
    private val statTypes: List<String> = readStatTypes(config.raw.opt("stat_types"))

    /** The chart, which zooms by itself (#3784), and its place: it's a new one once it has gone, as HA's element is. */
    private val chartBox = FrameLayout(ctx.context)
    private var host = ZoomableChart(ctx).also(chartBox::addView)
    private val chart get() = host.chart
    private val legend = ChartLegendView(ctx)

    /** The legend in its scroller ([scrollingLegend]): what the card lays out and a fixed slot caps. */
    private val legendBox = scrollingLegend(legend)
    private val info = cssText(ctx, ctx.pageSize(PageSize.M), ctx.secondaryInk).apply {
        ctx.onColors(this) { setTextColor(ctx.secondaryInk) }
    }
    private val hideLegend = config.raw.optBoolean("hide_legend", false)
    private var generation = 0
    private val refresh = Runnable { fetch() }

    private val col = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    private var titleRow: CardHeaderRow? = null

    /** A tap on the chart shows its values (#3790). */
    private val taps = ChartTaps(ctx)
    internal val graphPalette = GraphPalette(ctx)
    private var seenPaletteVersion = -1L
    private val entityColors: Map<String, Int> = entityConfigColors(ctx.graphPageTheme(), ids, config)

    /**
     * The chart's default height from the cell's exact width, as the history graph's (#3469), and the title's exact line.
     * NaN in a fixed slot or with no exact width.
     */
    override val exactHeightPx: Float
        get() {
            val natural = paddingTop + paddingBottom + col.measuredHeight + (titleRow?.exactExtraPx ?: 0f)
            if (fixedHeight) return Float.NaN
            if (chartBox.visibility == GONE) return natural
            val width = ExactOrigin.exactWidthOf(this) ?: return Float.NaN
            return natural - chart.measuredHeight + exactChartPx(width)
        }

    /** The chart's default height in a card [width] device px wide, unrounded, device px. */
    private fun exactChartPx(width: Float): Float = defaultChartHeight(contentWidthCss(width)) * ctx.dp

    private fun contentWidthCss(width: Float) = (width - paddingLeft - paddingRight) / ctx.dp - 32f

    /** How far the legend's exact top is from its whole px: the card's, the title's line's, and its default chart's. */
    private fun legendFrom(): Float {
        val width = if (fixedHeight || chartBox.visibility == GONE) null else ExactOrigin.exactWidthOf(this)
        return ExactOrigin.ofY(this) + (titleRow?.exactExtraPx ?: 0f) + (width?.let { exactChartPx(it) - chart.height } ?: 0f)
    }

    init {
        config.title?.let {
            titleRow = cardHeader(ctx, it) {
                ctx.navigate(historyPath(ids, picked?.start ?: (ctx.now() - (24 * days + 1) * HaGraph.HOUR_MS).toLong()))
            }.also(col::addView)
        }
        val content = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(16f), if (config.title != null) 0 else ctx.px(16f), ctx.px(16f), ctx.px(16f))
        }
        // Until the width is known: ha-chart-base's default for the S1's card (half its 466 px chart).
        chart.heightCss = 233f
        // statistics-chart's `.info`: centered on a 60 px line.
        info.gravity = Gravity.CENTER
        info.visibility = GONE
        content.addView(info, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.round(60f * ctx.dp)))
        content.addView(chartBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        content.addView(legendBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        legend.origin = ::legendFrom
        legend.onLabel = { id -> if (ctx.store[id] != null) ctx.openMoreInfo(id) }
        legend.onToggle = ::toggle
        legend.expanded = config.raw.optBoolean("expand_legend", false)
        col.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(col, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val sensors = ids.filterNot { ':' in it }.toSet()
        if (sensors.isNotEmpty()) observeAny(sensors::contains, ::updateReadings)
        ctx.onColors(chartBox) {
            val v = graphPalette.sync()
            if (v == seenPaletteVersion) return@onColors
            seenPaletteVersion = v
            val prev = lastInput ?: return@onColors
            val next = graphPalette.resolveList(ids.size)
            if (next != prev.colors) {
                lastInput = prev.copy(colors = next)
                preparedWidth = Float.NaN
                prepare()
            }
        }
    }

    /** Asks Home Assistant while the card shows, and a little longer: what goes on by itself asks this whether to, not `isShown`. */
    private val statistics = WhileShown(ctx.main, ::begin, ::end, ctx.scope.gate)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        statistics.follow(isShown)
    }

    override fun onDetachedFromWindow() {
        pauseDrawing()
        statistics.end()
        super.onDetachedFromWindow()
    }

    /**
     * A cached view another one hides stays attached: it stops polling Home Assistant (an answer still on its way is
     * dropped), and asks once again when it shows. Attaching already fetched, so it doesn't ask twice.
     */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        // At once: it would float over the next view.
        if (!isShown) {
            taps.close()
            pauseDrawing()
        }
        if (!isAttachedToWindow) return
        // A short absence doesn't restart the recorder request. Catch up from its last answer.
        if (isShown && statistics.running) prepare()
        statistics.follow(isShown)
    }

    private fun begin() {
        if (feed == null) return fetch()
        if (failure != null) return
        // HA draws the last days until the energy data is there, and when it never comes: only then here.
        ctx.main.postDelayed(refresh, ENERGY_WAIT_MS)
        feed.start()
    }

    private fun end() {
        taps.close()
        feed?.stop()
        ctx.main.removeCallbacks(refresh)
        generation++
    }

    /** The picker's period, and what HA draws a line over it by. */
    private fun follow(d: EnergyData) {
        val zones = feed?.collection?.calendar()?.first ?: return
        val end = d.end
        picked = end?.let { EnergyRange(d.start, it) }
        period = if (end != null && asked == null) EnergyPeriod.suggestedPeriod(d.start, end, zones.local, ctx.now()) else asked ?: "hour"
        fetch()
    }

    override fun onCardFailed() {
        statistics.end()
        // A chart being prepared off the main thread doesn't land on the failed card.
        pauseDrawing()
    }

    private fun fetch() {
        ctx.main.removeCallbacks(refresh)
        if (ids.isEmpty() || failure != null) return
        val gen = ++generation
        // Asked for once by a card that follows the picker.
        metadata?.takeIf { feed != null }?.let { return fetchStatistics(gen, it) }
        ctx.callWs(JSONObject().put("type", "recorder/get_statistics_metadata").put("statistic_ids", JSONArray(ids))) { _, meta, _ ->
            ctx.main.post {
                if (gen != generation) return@post
                val known = (meta as? JSONArray)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.associateBy { it.optString("statistic_id") } }
                metadata = known
                fetchStatistics(gen, known.orEmpty())
            }
        }
    }

    private fun fetchStatistics(gen: Int, metadata: Map<String, JSONObject>) {
        val now = ctx.now()
        // `subHours` takes parts of an hour too: `days_to_show: 0.1` is 3.4 hours back.
        val from = (now - (24 * days + 1) * HaGraph.HOUR_MS).toLong()
        // The card's `unit` picks the statistic whose display unit it is; else the first statistic's unit class.
        fun classOf(m: JSONObject?) = m?.optString("unit_class")?.takeIf { it.isNotEmpty() && it != "null" }
        val cfgUnit = config.raw.truthyText("unit")
        val matching = cfgUnit?.let { u -> metadata.entries.firstOrNull { (id, m) -> displayUnit(id, m) == u } }
        val unitClass: String?
        val unit: String?
        if (matching != null && classOf(matching.value) != null) {
            unitClass = classOf(matching.value)
            unit = cfgUnit
        } else {
            val first = metadata[ids[0]]
            unitClass = classOf(first)
            unit = if (unitClass != null) displayUnit(ids[0], first) else null
        }
        val msg = JSONObject()
            .put("type", "recorder/statistics_during_period")
            .put("start_time", HaGraph.isoString(picked?.start ?: from))
        picked?.let { msg.put("end_time", HaGraph.isoString(it.end)) }
        msg.put("statistic_ids", JSONArray(ids))
            .put("period", period)
        if (unitClass != null) msg.put("units", JSONObject().put(unitClass, unit ?: JSONObject.NULL))
        msg.put("types", JSONArray(statTypes))
        ctx.callWs(msg) { ok, result, _ ->
            ctx.main.post {
                if (gen != generation) return@post
                if (ok && result is JSONObject) render(result, metadata, unit) else if (picked != null) return@post lost()
                // Over a picked period the collection says when: at every one of its own.
                if (picked == null && statistics.running) ctx.main.postDelayed(refresh, if (period == "5minute") 5 * 60_000L else 60 * 60_000L)
            }
        }
    }

    /** The picked period's statistics didn't come: never the last period's under it. HA says it loads them; asked again soon. */
    private fun lost() {
        lastInput = null
        pauseDrawing()
        say(HaText.ui("ui.components.statistics_charts.loading_statistics"))
        if (statistics.running) ctx.main.postDelayed(refresh, RETRY_MS)
    }

    /** [words] in place of the chart. */
    private fun say(words: String) {
        taps.close()
        legend.setItems(emptyList())
        legend.padWhenEmpty = false
        newChart()
        chartBox.visibility = GONE
        info.text = words
        info.visibility = VISIBLE
    }

    /** An empty chart, with nothing left of the last one's zoom, data or hidden entries. */
    private fun newChart() {
        hidden = HiddenSeries()
        chartBox.removeAllViews()
        host = ZoomableChart(ctx).also(chartBox::addView)
        taps.begin()
    }

    /** `getDisplayUnit`: the entity's unit, else the statistic's display unit. */
    private fun displayUnit(id: String, meta: JSONObject?): String? =
        ctx.store[id]?.unit ?: meta?.optString("display_unit_of_measurement")?.takeIf { it.isNotEmpty() && it != "null" }
            ?: meta?.optString("statistics_unit_of_measurement")?.takeIf { it.isNotEmpty() && it != "null" }

    /** The last statistics drawn, sampled again for a new width. */
    private var lastInput: StatisticsChartData.Input? = null
    private var lastMetadata: Map<String, JSONObject> = emptyMap()
    private var preparedWidth = Float.NaN
    private var preparing = false
    private var readingsDue = false
    private var nextReading = 0L
    private val drawReadings = guardedRunnable("update") { prepare() }

    private fun pauseDrawing() {
        ctx.main.removeCallbacks(drawReadings)
        preparedWidth = Float.NaN
        readingsDue = true
    }

    /**
     * The chart's width (CSS px) as HA lays it out in GeckoView: its own once laid out and shown, else the card's less
     * its border and padding and .content's 16 px sides.
     * A hidden chart ("No statistics found.") keeps the width of its last layout, which a resize since has outdated.
     */
    private fun chartWidthCss(): Float? =
        chart.width.takeIf { it > 0 && chartBox.visibility != GONE }?.let { it / ctx.dp }
            ?: width.takeIf { it > 0 }?.let { contentWidthCss(it.toFloat()) }

    /** `_getDefaultHeight`: half the chart's width, at least 200, at most `--chart-max-height` (350). */
    private fun defaultChartHeight(widthCss: Float): Float = min(max(widthCss / 2f, 200f), 350f)

    private val fixedHeight = hasFixedHeight(config)

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (fixedHeight && chartBox.visibility == VISIBLE && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            val natural = chartWidthCss()?.let(::defaultChartHeight) ?: chart.heightCss
            measureInSlot(this, listOf(SlotChart(chart, legendBox, natural)), widthMeasureSpec, heightMeasureSpec, ctx.dp, titleRow) { w, h -> super.measureCard(w, h) }
        } else {
            super.measureCard(widthMeasureSpec, heightMeasureSpec)
        }
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        // The column can change width with just the card-mod padding.
        val oldWidth = col.width
        super.layoutCard(changed, left, top, right, bottom)
        if (col.width != oldWidth && lastInput != null) post(guardedRunnable("update") { prepare() })
    }

    /**
     * hui-statistics-graph-card's `_computeNames`: an entity HA has a state for is `formatEntityName(stateObj, name)`,
     * else its id (an empty name too); any other statistic its plain `name`, its metadata name, or its id.
     */
    private fun seriesName(id: String, meta: JSONObject?): String {
        val s = ctx.store[id]
        val row = config.entities().firstOrNull { it.entity == id }
        if (s != null) return (row?.nameFor(s) ?: s.displayName).ifEmpty { id }
        return row?.takeIf { it.nameSpec == null }?.name?.ifEmpty { null }
            ?: meta?.takeIf { !it.isNull("name") }?.optString("name", "")?.ifEmpty { null }
            ?: id
    }

    private fun readings() = ids.associateWith { id -> ctx.store[id]?.state?.toDoubleOrNull()?.takeIf { it.isFinite() } }

    /** HA redraws on selected state changes between recorder answers. Keep the unit and period
     * of the answer on display even when another period is on its way. */
    private fun updateReadings() {
        if (lastInput == null) return
        readingsDue = true
        prepare()
    }

    private fun withReadings(input: StatisticsChartData.Input): StatisticsChartData.Input {
        val names = ids.associateWith { seriesName(it, lastMetadata[it]) }
        val units = ids.associateWith { displayUnit(it, lastMetadata[it]) }
        if (names == input.names && units == input.statUnits && statTypes.all { it == "sum" || it == "change" }) return input
        return input.copy(names = names, current = readings(), statUnits = units, nowMs = ctx.now())
    }

    /** What the chart needs from the card and the entities now, read on the main thread for [prepare]. */
    private fun render(result: JSONObject, metadata: Map<String, JSONObject>, cardUnit: String?) {
        val bars = config.raw.truthyText("chart_type") == "bar"
        val unit = cardUnit ?: ids.mapNotNull { displayUnit(it, metadata[it]) }.distinct().singleOrNull()
        lastMetadata = metadata
        lastInput = StatisticsChartData.Input(
            ids = ids,
            result = result,
            statTypes = statTypes,
            hideLegend = hideLegend,
            names = ids.associateWith { id -> seriesName(id, metadata[id]) },
            current = readings(),
            statUnits = ids.associateWith { id -> displayUnit(id, metadata[id]) },
            unit = unit,
            colors = graphPalette.resolveList(ids.size),
            entityColors = entityColors,
            nowMs = ctx.now(),
            minYAxis = config.raw.optDouble("min_y_axis").takeIf { !it.isNaN() },
            maxYAxis = config.raw.optDouble("max_y_axis").takeIf { !it.isNaN() },
            fitYData = config.raw.optBoolean("fit_y_data", false),
            since202612 = HaRelease.has(HaChange.GRAPH_DOWN_SAMPLING, ctx.haConfig()),
            noiseIsFlat = HaRelease.has(HaChange.CHART_NOISE_FLAT, ctx.haConfig()),
            // `_period`: undefined for the default, so a bar then stands on its hour's start, not in its middle.
            period = (period as? String).takeIf { asked != null || picked != null },
            typeNames = statTypes.associateWith { t -> typeName(t) },
            picked = if (bars) picked?.let { StatisticsBarChart.toLastPlace(it, period, feed?.collection?.calendar()?.first?.local) } else picked,
            bars = bars,
        )
        readingsDue = false
        preparedWidth = Float.NaN
        prepare()
    }

    /**
     * Builds the chart's series and down-samples them as HA's chart does, on [GraphWork]'s thread: a `period:
     * 5minute` chart over weeks holds thousands of points per series. The paths are built on the main thread from
     * what comes back. Without a width yet, [layoutCard] starts it.
     */
    private fun prepare() {
        if (preparing || failure != null || !statistics.running || !isShown) return
        val previous = lastInput ?: return
        val w = chartWidthCss() ?: return
        ctx.main.removeCallbacks(drawReadings)
        if (w == preparedWidth) {
            if (!readingsDue) return
            val now = SystemClock.uptimeMillis()
            if (now < nextReading) {
                ctx.main.postAtTime(drawReadings, nextReading)
                return
            }
            nextReading = now + 1000L
        }
        // Read the store once per build. Updates during sampling leave this result valid and
        // request just one more pass, even if a busy graph thread takes longer than a second.
        val input = if (readingsDue) withReadings(previous) else previous
        readingsDue = false
        if (input === previous && w == preparedWidth) return
        lastInput = input
        preparedWidth = w
        preparing = true
        val dp = ctx.dp
        val hide = hidden.ids
        GraphWork.run(ctx.main, { runCatching { StatisticsChartData.prepare(input, w, dp, hide) } }) { result ->
            preparing = false
            guarded("update") {
                // A new recorder answer, legend toggle or hide invalidated the sampled chart.
                if (preparedWidth == w && isShown) apply(result.getOrThrow())
                prepare()
            }
        }
    }

    /** The entries the legend has hidden: new statistics keep them, a new chart doesn't. */
    private var hidden = HiddenSeries()
    private var legendItems: List<LegendItem> = emptyList()

    private fun showLegend() {
        legend.hidden = hidden.ids
        legend.setItems(legendItems)
    }

    /** The circle changes at once, the chart as soon as it's prepared without the entry, or with it. */
    private fun toggle(id: String, solo: Boolean) {
        hidden.toggle(id, solo, legendItems)
        showLegend()
        preparedWidth = Float.NaN
        prepare()
    }

    private fun apply(out: StatisticsChartData.Prepared) {
        val input = lastInput
        if (out.empty && (input == null || input.ids.none { input.result.has(it) })) {
            // A successful answer with no statistic in it: HA's "No statistics found." in place of the chart.
            return say(HaText.ui("ui.components.statistics_charts.no_statistics_found"))
        }
        chartBox.visibility = VISIBLE
        info.visibility = GONE
        legendItems = out.legend
        showLegend()
        if (out.empty && input?.picked == null) {
            // Statistics whose rows hold none of the types asked for: HA draws the chart anyway, with blank axes and
            // its legend's empty list (still 12 px of padding unless `hide_legend`).
            legend.padWhenEmpty = !hideLegend
            taps.close()
            val unit = input?.unit
            // Blank axes have nothing to zoom.
            newChart()
            chart.heightCss = defaultChartHeight(preparedWidth)
            chart.setSizedScene { w, h -> HaLineChart.blankStatisticsScene(unit, w, h, ctx) }
            chart.requestLayout()
            return
        }
        // Over a picked period only the values' axis is blank.
        legend.padWhenEmpty = out.empty && !hideLegend
        val height = defaultChartHeight(preparedWidth)
        val bars = out.bars
        taps.begin()
        host.bars = bars != null
        host.draw(height) { z, w, h, pan -> bars?.scene(w, h, ctx, z, pan) ?: HaLineChart.scene(out.spec(height, z).moved(pan), w, ctx, h) }
        host.says(taps, "statistics") { z -> StatisticsWords(ctx, out, z) }
        chart.requestLayout()
        taps.done()
    }

    companion object {
        /** How long a card with `energy_date_selection` waits for its energy data before it draws its last days. */
        private const val ENERGY_WAIT_MS = 5_000L

        /** How long after a refused request for a picked period's statistics it's made again. */
        private const val RETRY_MS = 60_000L

        fun statisticIds(config: CardConfig): List<String> {
            val fromList = config.entities().filter { it.isEntity }.map { it.entity }
            return (fromList.ifEmpty { listOfNotNull(config.entity) }).distinct()
        }

        /**
         * `stat_types` as `hui-statistics-graph-card` reads it: a string is a list of one, a list is taken as it is
         * (an empty one asks the recorder for no types, since `[]` is truthy), and anything falsy asks for all six.
         * Like HA, a type the recorder doesn't know is passed on, and the recorder refuses the call.
         */
        fun readStatTypes(raw: Any?): List<String> = when (raw) {
            // HA tests for a string before falsiness, so even "" is a one-item list.
            is String -> listOf(raw)
            is JSONArray -> (0 until raw.length()).mapNotNull { raw.opt(it) as? String }
            null, JSONObject.NULL, false -> DEFAULT_TYPES
            is Number -> if (raw.toDouble() == 0.0 || raw.toDouble().isNaN()) DEFAULT_TYPES else emptyList()
            else -> emptyList()
        }

        private val DEFAULT_TYPES = listOf("change", "state", "sum", "min", "max", "mean")

        /** What a statistic's type is called: in a single one's legend, and over a tapped chart. */
        internal fun typeName(type: String): String = TYPE_NAMES[type]?.let { HaText.ui(it) }.orEmpty().ifEmpty { type }

        private val TYPE_NAMES = mapOf(
            "change" to "ui.components.statistics_charts.statistic_types.change",
            "state" to "ui.components.statistics_charts.statistic_types.state",
            "sum" to "ui.components.statistics_charts.statistic_types.sum",
            "min" to "ui.components.statistics_charts.statistic_types.min",
            "max" to "ui.components.statistics_charts.statistic_types.max",
            "mean" to "ui.components.statistics_charts.statistic_types.mean",
        )

        /** A recorder row's time in ms: epoch ms, or an ISO string from an older core; null when it's neither. */
        fun rowTime(v: Any?): Double? = when (v) {
            is Number -> v.toDouble().takeIf { it.isFinite() }
            is String -> dev.glassworks.engine.vitro.data.EntityStore.parseTimestamp(v).takeIf { it > 0 }?.times(1000.0)
            else -> null
        }

        /** An ISO time without milliseconds, as the logbook and calendar cards send it. */
        fun isoUtc(date: java.util.Date): String = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.ROOT)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            .format(date)

        /** The band's order (`statistics-chart-data.ts`): min first, max last, the rest as they were. */
        fun sortBandTypes(types: List<String>): List<String> =
            types.filter { it == "min" } + types.filter { it != "min" && it != "max" } + types.filter { it == "max" }
    }
}

internal object StatisticsGraphCardSpec : CardSpec(
    type = "statistics-graph",
    build = { StatisticsGraphCardView(ctx, card) },
    masonry = MasonrySize.Static {
        5 + (if (titled()) 2 else 0) +
            (if (!raw.optBoolean("hide_legend", false)) raw.optJSONArray("entities")?.length() ?: 0 else 0)
    },
    gridMinimums = { HaGridSize(6, 3) },
    fullHeight = true,
    heavy = { true },
    // hui-history-graph-card and hui-statistics-graph-card (whose entities may be external statistic ids).
    configError = {
        val e = raw.opt("entities")
        when {
            e !is JSONArray -> "Entities need to be an array"
            e.length() == 0 -> "You must include at least one entity"
            else -> processConfigEntities(e, checkEntityId = type == "history-graph")
        }
    },
)
