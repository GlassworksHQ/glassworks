/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.MeasuresFromOriginY
import dev.glassworks.engine.vitro.ui.PausableTimer
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.whileShown

/**
 * Native HA `history-graph` card (`hui-history-graph-card`): the entities' history from `history/stream` (merged with
 * hourly statistics before it, as HA does), drawn as HA's charts stack them (`state-history-charts`): one timeline
 * for the entities without a unit, then one line chart per unit with its legend. The charts share the y-axis width.
 */
class HistoryGraphCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight {
    private val entities = config.entities().filter { it.isEntity }
    private val entityIds = entities.map { it.entity }
    /**
     * The configured names, read when drawn: a name-picker `name` follows the registries and states. An empty one is
     * left out, as HA's charts take `names[id] || states.name`.
     */
    private val names: Map<String, String>
        get() = entities.mapNotNull { e -> e.nameFor(ctx.store[e.entity])?.takeIf { it.isNotEmpty() }?.let { e.entity to it } }.toMap()
    private val colors: Map<String, Int> = entities.mapNotNull { e ->
        (config.raw.optJSONArray("entities")?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.firstOrNull { it.text("entity") == e.entity } })
            ?.text("color")?.takeIf { it.isNotEmpty() }?.let { c -> HaStateColor.theme2hex(ctx.theme, c) }?.let { e.entity to it }
    }.toMap()
    private val hours: Double = config.raw.optDouble("hours_to_show", 24.0).takeIf { !it.isNaN() && it != 0.0 } ?: 24.0
    private val charts = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    private val showNames = config.raw.optBoolean("show_names", true)
    /** `label_position: below`: the timeline's names under its bars (`inside-labels`), as the history panel draws them. */
    private val insideLabels = config.raw.text("label_position") == "below"
    /** hui-history-graph-card's `narrow`: up to 12 grid columns, a section's width, which also stands for none given. */
    private val narrow = (config.raw.optJSONObject("grid_options")?.opt("columns") ?: 12).let { it is Number && it.toDouble() <= 12 }
    /** `split_device_classes`: a line chart per unit and device class, not per unit. */
    private val splitDeviceClasses = config.raw.optBoolean("split_device_classes", false)
    private val info = cssText(ctx, ctx.pageSize(PageSize.M), ctx.secondaryInk).apply {
        gravity = Gravity.CENTER
        ctx.onColors(this) { setTextColor(ctx.secondaryInk) }
    }

    private var stream: HaGraph.Stream? = null
    private var unsubscribe: (() -> Unit)? = null
    /** The history drawn: the stream's states merged with the statistics before them, built on [GraphWork]'s thread. */
    private var history: HistoryResult? = null
    /** The graph thread's own copies of the stream's history and the statistics, which each answer merges. */
    private var workerStates: HistoryResult? = null
    private var workerStats: HistoryResult? = null
    @Volatile private var generation = 0

    /**
     * The first statistics are still on their way while nothing is drawn: the history's first answer waits for them
     * (at most [STATS_WAIT_MS]), so the charts are built once with both rather than once for each.
     */
    private var awaitingStats = false
    private var statsWaitPosted = false
    private val statsWaitOver = Runnable {
        statsWaitPosted = false
        awaitingStats = false
        if (history != null) render()
    }

    private fun stopStatsWait() {
        ctx.main.removeCallbacks(statsWaitOver)
        statsWaitPosted = false
    }

    /** The charts on screen, by kind and unit: a history with the same ones redraws them in place ([render]). */
    private var shown: ShownCharts? = null

    /** The rejected stream's message: it stays on screen over any history held until a stream delivers again. */
    private var streamError: String? = null

    /** Makes the lines each [render] asks for. */
    private val work = HistoryWork(ctx.main)

    /** A render skipped while the card was hidden (a cached view) or not drawn ([culled]): done when it shows again. */
    private var renderPending = false

    /** Each entity's state (and when it was last updated) that the legends were last drawn with. */
    private val legendStates = HashMap<String, Pair<String, Any?>?>()
    private var legendRedrawPending = false

    /** `expand_legend`: the legends start expanded. */
    private val expandLegend = config.raw.optBoolean("expand_legend", false)

    /** Each line chart's legend expanded or collapsed by its chip, by unit. */
    private val legendExpanded = HashMap<String, Boolean>()

    /** Each chart's zoom, by its kind and unit: new data and a new set of charts keep it. */
    private val zooms = HashMap<String, ChartZoom>()
    private val axisWidths = AxisWidths()

    /** The lines the legend has hidden, for each line chart: new data and a new set of charts keep them. */
    private val hidden = HashMap<String, HiddenSeries>()
    private fun hiddenOf(key: String) = hidden.getOrPut(key) { HiddenSeries() }

    /** The line charts and legends a fixed slot sizes ([measureInSlot]). */
    private val slotCharts = ArrayList<SlotChart>()
    private val fixedHeight = hasFixedHeight(config)

    /** A tap on a chart shows its values (#3790). */
    private val taps = ChartTaps(ctx)

    /** The title's header row, when the card has a title. */
    private var titleRow: CardHeaderRow? = null

    override val willBeExact: Boolean get() = !fixedHeight && !shown?.lines.isNullOrEmpty()

    /**
     * The card's exact height ([ExactHeight], #3007): each line chart's default height from the cell's exact width
     * ([ExactOrigin.exactWidthOf]), not its whole-px one, and the title's exact line ([CardHeaderRow.exactExtraPx]).
     * NaN in a fixed slot, with no line chart or no exact width.
     */
    override val exactHeightPx: Float
        get() {
            val lines = shown?.lines
            if (fixedHeight || lines.isNullOrEmpty()) return Float.NaN
            val exact = ExactOrigin.exactWidthOf(this) ?: return Float.NaN
            var charts = 0
            for (i in lines.indices) charts += lines[i].host.chart.measuredHeight
            // The title's exact line too: 0.2 px past the view's at 1.5x (#2475).
            return exactHistoryHeightPx(measuredHeight - contentShiftPx, charts, lines.size, exact, paddingLeft + paddingRight, ctx.dp) +
                (titleRow?.exactExtraPx ?: 0f)
        }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (fixedHeight && slotCharts.isNotEmpty() && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            measureInSlot(this, slotCharts, widthMeasureSpec, heightMeasureSpec, ctx.dp, titleRow) { w, h -> super.measureCard(w, h) }
            shown?.lines?.forEach { it.legendFrom = ExactOrigin.ofY(this) + (titleRow?.exactExtraPx ?: 0f) }
        } else {
            super.measureCard(widthMeasureSpec, heightMeasureSpec)
        }
    }

    // A title that crosses a pixel boundary moves the entire chart stack. Remove that whole-pixel
    // shift from the measured height when adding the title's exact remainder above.
    private var contentShiftPx = 0

    /** The header has its current line count by the time LinearLayout measures the content under it. */
    private inner class HistoryColumn : LinearLayout(ctx.context), MeasuresFromOriginY {
        init { orientation = VERTICAL }

        // A new card-mod padding can resize the charts without resizing the card.
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w != oldw && history != null && !awaitingStats) post(guardedRunnable("update") { render() })
        }

        override fun measureChildWithMargins(child: View, widthSpec: Int, widthUsed: Int, heightSpec: Int, heightUsed: Int) {
            if (child !== titleRow && !fixedHeight) {
                contentShiftPx = snapChartHeights()
                (child.layoutParams as LinearLayout.LayoutParams).topMargin = contentShiftPx
            }
            super.measureChildWithMargins(child, widthSpec, widthUsed, heightSpec, heightUsed)
        }
    }

    /**
     * At 497.8 CSS px each line chart is 348.35 device px high. The timeline, legends and gaps add
     * whole pixels at 1.5x, preserving the fraction from the card's top, title and earlier charts.
     * A title line adds 43.2 px, so the first chart ends at .55 and rounds up instead of down.
     */
    private fun snapChartHeights(): Int {
        val lines = shown?.lines ?: return 0
        if (lines.isEmpty()) return 0
        val width = ExactOrigin.exactWidthOf(this)
        val height = width?.let { historyChartPx(it, paddingLeft + paddingRight, ctx.dp).toDouble() }
        val start = ExactOrigin.ofY(this).toDouble() + (titleRow?.exactExtraPx ?: 0f)
        val shift = if (height == null) 0 else ExactOrigin.roundHalfUp(start)
        for (i in lines.indices) {
            val chart = lines[i].host.chart
            val px = if (height == null) -1 else {
                val top = start + i * height
                ExactOrigin.roundHalfUp(top + height) - ExactOrigin.roundHalfUp(top)
            }
            // Its legend starts at the chart's exact bottom, which the view rounds. With no exact width the charts are whole
            // px, and only the title and the card's top move it.
            lines[i].legendFrom = if (height == null) start.toFloat() else ExactOrigin.fraction(start + (i + 1) * height)
            if (chart.snappedHeightPx == px) continue
            chart.snappedHeightPx = px
            // The content can get the same specs when only a track fraction or the card's top changed.
            var v: View? = chart
            while (v != null && v !is HistoryColumn) { v.forceLayout(); v = v.parent as? View }
        }
        return shift
    }

    init {
        val col = HistoryColumn()
        config.title?.let {
            col.addView(cardHeader(ctx, it) {
                // The header's link: the history panel for these entities from the window's start (local hours).
                val cal = Calendar.getInstance().apply { timeInMillis = ctx.now() }
                cal.set(Calendar.HOUR_OF_DAY, (cal.get(Calendar.HOUR_OF_DAY) - hours).toInt())
                ctx.navigate(historyPath(entityIds, cal.timeInMillis))
            }.also { row -> titleRow = row })
        }
        val content = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(16f), 0, ctx.px(16f), ctx.px(8f))
        }
        info.text = HaText.ui("ui.components.history_charts.loading_history")
        info.minHeight = Math.round(60f * ctx.dp)
        content.addView(info, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.round(60f * ctx.dp)))
        content.addView(charts, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(col, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // The legend shows each entity's current state (`state-history-chart-line`, from `hass.states`): a new state
        // shows there at once, before the history stream brings it (an entity gone unavailable reads "Unavailable"),
        // and an entity HA removes has none, so its value leaves the legend. The history itself stays until the stream
        // says. One redraw for a burst of changes.
        for (id in entityIds.distinct()) {
            observe(id) { s ->
                if (history == null || awaitingStats) return@observe
                val shownState = legendStates[id]
                val now = s?.let { it.state to it.lastUpdated }
                if (now == shownState && !(s == null && ctx.store.isMissing(id))) return@observe
                if (!legendRedrawPending) {
                    legendRedrawPending = true
                    ctx.main.post {
                        legendRedrawPending = false
                        if (history != null && !awaitingStats && failure == null) refresh()
                    }
                }
            }
        }
    }


    /**
     * `_redrawGraph`: once a minute the window follows the clock, from the history already held. It waits while the
     * card does ([paused]), and redraws at once on resume if a minute went by meanwhile.
     */
    private val redraw: PausableTimer = PausableTimer(ctx.main) {
        if (failure == null) {
            if (history != null && !awaitingStats) refresh()
            redraw.schedule(60_000L)
        }
    }

    /** Whether the minute redraw is posted (tests: nothing is while the card waits). */
    internal val redrawPosted: Boolean get() = redraw.isPosted

    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        redraw.setPaused(paused)
        // Lines on their way see to it themselves ([render]).
        if (!paused && !work.waiting && (renderPending || old())) catchUp()
    }

    /** Back in sight: a chart that looks as it should takes its turn. One that's well behind doesn't show like that. */
    private fun catchUp() {
        if (waitedOutOfSight && !old()) refresh() else guarded("update") { render() }
    }

    override fun onCardFailed() {
        taps.close()
        redraw.cancel()
        stopStatsWait()
        unsubscribe?.invoke()
        unsubscribe = null
        stream = null
        generation++
        work.drop()
        ctx.session.graphTurns.drop(this)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ctx.session.graphTurns.join(this)
        subscribe()
        if (renderPending && isShown) render()
        redraw.setPaused(paused)
        redraw.schedule(60_000L)
    }

    override fun onDetachedFromWindow() {
        redraw.cancel()
        stopStatsWait()
        awaitingStats = false
        unsubscribe?.invoke()
        unsubscribe = null
        stream = null
        generation++
        // Lines on their way when it went are made again, for the time and the width it comes back with.
        if (ctx.session.graphTurns.leave(this) || work.waiting) renderPending = true
        work.drop()
        super.onDetachedFromWindow()
    }

    private fun subscribe() {
        if (entityIds.isEmpty() || unsubscribe != null || failure != null) return
        val gen = ++generation
        val s = HaGraph.Stream(hours)
        stream = s
        // Built again for each connection: a reconnect asks for the window as it is then, and the stream starts over.
        val follows = ctx.whileShown.subscribeWsFresh({
            HaGraph.historyStreamMessage(entityIds, hours, ctx.now()) { ctx.store[it] != null }
        }, { ev, first ->
            ctx.main.post {
                if (stream !== s) return@post
                streamError = null
                // The states the history is read with, taken here: the graph thread doesn't read the store.
                val states = stateSnapshot()
                val unit = temperatureUnit()
                val at = ctx.now()
                GraphWork.run(ctx.main, {
                    if (first) s.restart()
                    val combined = s.process(ev, at)
                    val computed = HaHistory.compute({ states[it] }, combined, entityIds, unit, splitDeviceClasses = splitDeviceClasses)
                    workerStates = computed
                    HaHistory.merge(computed, workerStats)
                }) { merged ->
                    if (stream !== s) return@run
                    history = merged
                    if (!awaitingStats) {
                        refresh()
                    } else if (!statsWaitPosted) {
                        statsWaitPosted = true
                        ctx.main.postDelayed(statsWaitOver, STATS_WAIT_MS)
                    }
                }
            }
        }, { error ->
            ctx.main.post {
                if (stream !== s) return@post
                // HA shows the error instead of the charts (`ui.components.history_charts.error`).
                stream = null
                unsubscribe?.invoke()
                unsubscribe = null
                val why = error?.optString("message")?.takeIf { it.isNotEmpty() } ?: error?.optString("code").orEmpty()
                streamError = HaText.ui("ui.components.history_charts.error").let { if (why.isEmpty()) it else "$it: $why" }
                render()
            }
        })
        val statistics = if (hours >= 1) ctx.whileShown.eachTime { askStatistics(gen) } else null
        unsubscribe = {
            follows()
            statistics?.invoke()
        }
    }

    /** `_fetchStatistics`, for each time the card asks: an answer counts while [gen] is the current one. */
    private fun askStatistics(gen: Int) {
        val now = ctx.now()
        // _fetchStatistics: from an hour before the window (setHours on the local clock) to now, hourly.
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        cal.set(Calendar.HOUR_OF_DAY, (cal.get(Calendar.HOUR_OF_DAY) - hours - 1).toInt())
        val stats = JSONObject()
            .put("type", "recorder/statistics_during_period")
            .put("start_time", HaGraph.isoString(cal.timeInMillis))
            .put("end_time", HaGraph.isoString(now))
            .put("statistic_ids", JSONArray(entityIds))
            .put("period", "hour")
            .put("types", JSONArray(listOf("mean", "state")))
        // Nothing drawn yet: the first history waits for these.
        if (history == null) awaitingStats = true
        ctx.callWs(stats) { ok, result, _ ->
            ctx.main.post {
                if (gen != generation) return@post
                if (!ok || result !is JSONObject) {
                    statsArrived(null)
                    return@post
                }
                val states = stateSnapshot()
                GraphWork.run(ctx.main, {
                    // A newer subscription's statistics replace these: drop them unread.
                    if (gen != generation) return@run null
                    val lts = HaHistory.statisticsToHistory({ states[it] }, result, entityIds, splitDeviceClasses)
                    workerStats = lts
                    workerStates?.let { HaHistory.merge(it, lts) }
                }) { merged -> if (gen == generation) statsArrived(merged) }
            }
        }
    }

    /** The statistics answered (or failed: [merged] null and no history yet): draw what there is, once. */
    private fun statsArrived(merged: HistoryResult?) {
        if (merged != null) history = merged
        val waited = awaitingStats
        awaitingStats = false
        stopStatsWait()
        // A history that waited for these draws now; one already drawn draws again with them.
        if (history != null && (waited || merged != null)) refresh()
    }

    /** The card's entities as the store has them now, for the graph thread. */
    private fun stateSnapshot(): Map<String, EntityState?> {
        val out = HashMap<String, EntityState?>(entityIds.size * 2)
        for (id in entityIds) out[id] = ctx.store[id]
        return out
    }

    private fun temperatureUnit(): String? = ctx.haConfig().optJSONObject("unit_system")?.optString("temperature")?.takeIf { it.isNotEmpty() }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isShown) taps.close()
        if (renderPending && isShown) render()
    }

    /**
     * New data for charts that are there already: they take it in when it's this card's turn ([GraphTurns]). While the card
     * isn't drawn ([culled]) that's only once they'd look different, so a scroll back finds little to do.
     */
    private fun refresh() {
        if (shown == null || streamError != null) return render()
        if (waits()) return
        // It may have left the page's visible part since.
        ctx.session.graphTurns.ask(this) { moves -> guarded("update") { if (!waits()) render(mayWait = !moves) } }
    }

    /** True when new data can wait until the card shows again, which then draws it ([renderPending]). */
    private fun waits(): Boolean = (paused && !(culled && old())).also { if (it) renderPending = true }

    /** Whether the charts end so long ago that it shows: two pixels or so of a chart as wide as a phone. */
    private fun old(): Boolean = content?.let { ctx.now() - it.end > (it.end - it.start) / 200 } == true

    private fun render() = render(mayWait = false)

    /** Has the lines made of what the history says now, and then draws them ([place]). [mayWait]: not if the page scrolls by then. */
    private fun render(mayWait: Boolean) {
        ctx.session.graphTurns.drop(this)
        streamError?.let {
            work.drop()
            content = null
            renderPending = false
            taps.close()
            charts.removeAllViews()
            slotCharts.clear()
            shown = null
            info.text = it
            info.visibility = VISIBLE
            return
        }
        val history = this.history ?: return
        // A hidden card (a cached view) keeps its history but builds nothing until it shows.
        if (!isShown && isAttachedToWindow) {
            renderPending = true
            return
        }
        renderPending = false
        if (history.line.isEmpty() && history.timeline.isEmpty()) {
            work.drop()
            content = null
            taps.close()
            charts.removeAllViews()
            slotCharts.clear()
            shown = null
            info.text = HaText.ui("ui.components.history_charts.no_history_found")
            info.visibility = VISIBLE
            return
        }
        // state-history-charts: the window ends now, or at the newest state when the server is ahead of the clock.
        val newest = max(
            history.timeline.maxOfOrNull { it.data.lastOrNull()?.lastChanged ?: 0.0 } ?: 0.0,
            history.line.maxOfOrNull { u -> u.data.maxOfOrNull { it.states.lastOrNull()?.lastChanged ?: 0.0 } ?: 0.0 } ?: 0.0,
        )
        val now = ctx.now()
        val end = max(now, ceil(newest).toLong())
        val start = (end - hours * HaGraph.HOUR_MS).toLong()
        // The names once per render: the shared axis is sized with the names it draws.
        val names = this.names
        val states = stateSnapshot()
        for (id in entityIds) legendStates[id] = states[id]?.let { it.state to it.lastUpdated }
        val width = chartWidthCss()
        val unit = temperatureUnit()
        val min = config.raw.optDouble("min_y_axis").takeIf { !it.isNaN() }
        val max = config.raw.optDouble("max_y_axis").takeIf { !it.isNaN() }
        val fit = config.raw.optBoolean("fit_y_data", false)
        work.run(HistoryWork.light(HistoryWork.values(history), first = shown == null), {
            history.line.map { u -> stateHistoryLineSpec(ctx, u, start, end, width, names, colors, showNames, unit, min, max, fit, now, states::get) }
        }) { lines ->
            when {
                failure != null -> Unit
                // Hidden meanwhile: made again when it shows, up to that moment.
                !isShown && isAttachedToWindow -> renderPending = true
                // Another width meanwhile: these are sampled for the old one, and as high as it asks.
                chartWidthCss() != width -> render()
                mayWait && ctx.session.graphTurns.moving -> refresh()
                else -> {
                    place(Content(history, lines, names, start, end))
                    // A value came while it was out of sight, and it's back since: these lines are without it.
                    if (renderPending && !paused && !work.waiting) catchUp()
                }
            }
        }
    }

    /** What the charts are drawn from, the last [render]'s. */
    private class Content(val history: HistoryResult, val lines: List<Pair<LineChartSpec, List<LegendItem>>>, val names: Map<String, String>, val start: Long, val end: Long) {
        var padding = 0f
    }

    private var content: Content? = null

    /** The charts share the widest y axis (paddingYAxis). */
    private fun paddingOf(c: Content): Float = max(
        c.lines.withIndex().maxOfOrNull { (i, it) -> chartKey(c.history.line[i]).let { key -> axisWidths.of(key, it.first.without(hiddenOf(key).ids).at(zoomOf("line:$key"))) } } ?: 0f,
        if (c.history.timeline.isNotEmpty()) HaTimelineChart.labelWidth(c.history.timeline, c.names, showNames, insideLabels, narrow) else 0f,
    )

    /** A zoom is over: only what it did to the axes' width is left to see to, not the history. */
    private fun zoomed() {
        val c = content ?: return
        if (failure == null && paddingOf(c) != c.padding) place(c)
    }

    /** The legend of the chart [key] hides or shows [id]: the charts are drawn again from the lines they have. */
    private fun toggle(key: String, id: String, solo: Boolean) {
        val c = content ?: return
        val i = c.history.line.indexOfFirst { chartKey(it) == key }
        hiddenOf(key).toggle(id, solo, c.lines.getOrNull(i)?.second ?: return)
        place(c)
    }

    private fun place(c: Content) {
        content = c
        info.visibility = GONE
        val history = c.history
        val names = c.names
        val start = c.start
        val end = c.end
        val lineSpecs = c.lines
        val padding = paddingOf(c).also { c.padding = it }
        // Each line chart by its group (unit, and device class when split), which keeps its legend's chip state.
        val padded = lineSpecs.mapIndexed { i, (spec, legend) ->
            Triple(LineChartSpec(spec.without(hiddenOf(chartKey(history.line[i])).ids).lines, spec.xMin, spec.xMax, spec.unit, spec.heightCss, false, config.raw.optDouble("min_y_axis").takeIf { !it.isNaN() }, config.raw.optDouble("max_y_axis").takeIf { !it.isNaN() }, padding,
                fitYData = config.raw.optBoolean("fit_y_data", false)), legend, chartKey(history.line[i]))
        }
        val rows = history.timeline
        val bars = TimelineBars(ctx, rows, start, end)
        fun timeline(host: ZoomableChart) {
            host.draw(HaTimelineChart.height(rows.size, insideLabels, showNames)) { z, w, _ -> HaTimelineChart.scene(rows, names, start, end, padding, w, ctx, showNames, insideLabels, narrow, z, bars) }
            host.says(taps, "timeline") { TimelineWords(ctx, rows, bars, names, showNames, insideLabels) }
        }
        fun line(host: ZoomableChart, i: Int, spec: LineChartSpec) {
            host.draw(spec.heightCss) { z, w, h, pan -> HaLineChart.scene(spec.at(z, pan = pan), w, ctx, h) }
            host.says(taps, chartKey(history.line[i])) { z -> HistoryLineWords(ctx, history.line[i], spec.at(z)) }
        }
        taps.begin()
        val kinds = buildList {
            if (rows.isNotEmpty()) add("timeline")
            padded.forEach { add("line:" + it.third) }
        }
        // The same charts as on screen (a new answer, the minute's redraw, a new width): their scenes are drawn again
        // where they are, as the chart elements of HA's page update in place.
        val current = shown
        if (current != null && current.kinds == kinds) {
            current.timeline?.let(::timeline)
            slotCharts.clear()
            current.lines.forEachIndexed { i, line ->
                val (spec, legend) = padded[i]
                line(line.host, i, spec)
                line.legend?.let {
                    it.hidden = hiddenOf(padded[i].third).ids
                    if (!it.update(legend)) it.setItems(legend)
                }
                slotCharts += SlotChart(line.host.chart, line.legendBox, spec.heightCss)
            }
            return taps.done()
        }
        charts.removeAllViews()
        slotCharts.clear()
        var index = 0
        var timelineChart: ZoomableChart? = null
        if (rows.isNotEmpty()) {
            val chart = zoomable("timeline", grows = true)
            timeline(chart)
            charts.addView(entry(chart, timeline = true, first = index++ == 0))
            timelineChart = chart
        }
        val lines = ArrayList<ShownLine>()
        for ((withPad, legend, key) in padded) {
            val box = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
            val chart = zoomable("line:$key")
            line(chart, lines.size, withPad)
            box.addView(chart, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            var legendView: View? = null
            var legendChips: ChartLegendView? = null
            if (showNames) {
                legendChips = ChartLegendView(ctx).apply {
                    // The chip's state outlives the redraw each minute, as the frontend's chart element does.
                    expanded = legendExpanded[key] ?: expandLegend
                    onExpandedChange = { legendExpanded[key] = it }
                    onLabel = { id -> ctx.openMoreInfo(id) }
                    onToggle = { id, solo -> toggle(key, id, solo) }
                    hidden = hiddenOf(key).ids
                    setItems(legend)
                }
                legendView = scrollingLegend(legendChips)
                box.addView(legendView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            slotCharts += SlotChart(chart.chart, legendView, withPad.heightCss)
            lines += ShownLine(chart, legendChips, legendView)
            charts.addView(entry(box, timeline = false, first = index++ == 0))
        }
        shown = ShownCharts(kinds, timelineChart, lines)
        taps.done()
    }

    /** The charts [render] built, so a history with the same kinds and units redraws them where they are. */
    private class ShownCharts(val kinds: List<String>, val timeline: ZoomableChart?, val lines: List<ShownLine>)
    private class ShownLine(val host: ZoomableChart, val legend: ChartLegendView?, val legendBox: View?) {
        /** How far the legend's exact top is from its whole px ([snapChartHeights]). */
        var legendFrom = 0f
        init { legend?.origin = { legendFrom } }
    }

    private fun zoomOf(kind: String) = zooms[kind] ?: ChartZoom.WHOLE

    /** A chart of [kind], at the zoom the last one of it had. Once the fingers are gone, the axes all fit again. */
    private fun zoomable(kind: String, grows: Boolean = false) = ZoomableChart(ctx, grows, zoomOf(kind), { zooms[kind] = it }, ::zoomed)

    private fun entry(child: View, timeline: Boolean, first: Boolean): View = historyEntry(ctx, child, timeline, first)

    /** A line chart's group: its unit, and its device class when they're split (two charts may share a unit then). */
    private fun chartKey(u: LineUnit): String = HaHistory.groupKey(u.unit, u.deviceClass, split = true)

    /** ha-chart-base sees the width inside ha-card's border and padding and .content's 16 px sides. */
    private fun chartWidthCss(): Double =
        (width.takeIf { it > 0 }?.let { (it - paddingLeft - paddingRight) / ctx.dp.toDouble() - 32.0 }) ?: 466.0

}

/** How long a history graph's first answer waits for its statistics before it draws without them. */
private const val STATS_WAIT_MS = 500L

/** `.entry-container`: a line chart 8 px down, a first timeline 16 px down; later ones under a 2 px divider. */
internal fun historyEntry(ctx: VitroCardContext, child: View, timeline: Boolean, first: Boolean, timelineTopMargin: Float = 16f): View {
    val box = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    if (!first) {
        box.addView(View(ctx.context).apply {
            setBackgroundColor(ctx.liveColor("divider-color"))
            ctx.onColors(this) { setBackgroundColor(ctx.liveColor("divider-color")) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.round(2f * ctx.dp)))
    }
    if (!timeline) box.setPadding(0, if (first) Math.round(8f * ctx.dp) else 0, 0, 0)
    box.addView(child, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        if (!first && !timeline) topMargin = Math.round(8f * ctx.dp)
    })
    val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    // `.entry-container.timeline:first-child { margin-top: var(--timeline-top-margin) }`: the history graph card sets it
    // to 16 px; More Info leaves it unset ([timelineTopMargin] 0).
    lp.topMargin = Math.round((if (first) (if (timeline) timelineTopMargin else 0f) else if (timeline) 32f else 16f) * ctx.dp)
    box.layoutParams = lp
    return box
}

/** ECharts' `LineView` defaults `areaStyle.opacity` to 0.7, multiplying any alpha already in `areaStyle.color`. */
internal fun areaStyleColor(color: Int, colorAlpha: Int): Int =
    Color.argb(Math.round(colorAlpha * ECHARTS_AREA_OPACITY), Color.red(color), Color.green(color), Color.blue(color))

private const val ECHARTS_AREA_OPACITY = 0.7f

/**
 * A history graph card's exact height, device px: its [measured] height with its [count] line charts' whole-px
 * heights ([charts], summed) replaced by their default one ([defaultHistoryChartHeight]) from the card's [exactWidthPx] less its [insetsPx] and 32 px
 * of content padding. A 497.8 CSS px card at 1.5x: 464.47 px charts, 232.23 tall (348.35 px where the view is 349), so
 * 429 px is 428.35, HA's 285.567 (#3007).
 */
internal fun exactHistoryHeightPx(measured: Int, charts: Int, count: Int, exactWidthPx: Float, insetsPx: Int, dp: Float): Float {
    return measured - charts + count * historyChartPx(exactWidthPx, insetsPx, dp)
}

private fun historyChartPx(width: Float, insets: Int, dp: Float) =
    defaultHistoryChartHeight((width - insets) / dp.toDouble() - 32.0) * dp

/** `_getDefaultHeight`: half the chart's width, at least 200, at most `--chart-max-height` (350). */
internal fun defaultHistoryChartHeight(widthCss: Double): Float = min(max(widthCss.toFloat() / 2f, 200f), 350f)

/**
 * `generateStateHistoryChartLineData`: [u]'s series over [start]..[end], down-sampled for a [widthCss] wide chart, and
 * the legend (fills aren't in it). Shared by the history graph card and the More Info dialog's history (#885). Off the
 * main thread, [now] and [state] are what the main thread read.
 */
internal fun stateHistoryLineSpec(
    ctx: VitroCardContext, u: LineUnit, start: Long, end: Long, widthCss: Double,
    names: Map<String, String>, colors: Map<String, Int>, showNames: Boolean, tempUnit: String?,
    minYAxis: Double?, maxYAxis: Double?, fitYData: Boolean,
    now: Long = ctx.now(), state: (String) -> EntityState? = { ctx.store[it] },
): Pair<LineChartSpec, List<LegendItem>> {
    val lines = ArrayList<ChartLine>()
    val legend = ArrayList<LegendItem>()
    val endD = end.toDouble()
    for ((e, series) in historySeries(ctx, u, end, now, names, colors, showNames, state)) {
        val current = state(e.entityId)
        val from = statesFrom(e, start)
        for (sr in series) {
            // ha-chart-base's minmax down-sampling: one frame per device pixel of the chart's width.
            val sampled = HaGraph.downSample(sr.xs.indices.map { doubleArrayOf(sr.xs[it], sr.ys[it]) }, widthCss * ctx.dp, start.toDouble(), endD, false,
                HaRelease.has(HaChange.GRAPH_DOWN_SAMPLING, ctx.haConfig())).let { all -> if (from.isNaN()) all else all.filter { it[0] >= from } }
            val xs = DoubleArray(sampled.size) { sampled[it][0] }
            val ys = DoubleArray(sampled.size) { sampled[it][1] }
            lines += if (sr.fill) {
                // A fill: no line, the area down to the axis (`areaStyle: { color: color + "7F" }` multiplied by
                // ECharts' default `areaStyle.opacity` of 0.7 -> alpha 89 / 0x59).
                ChartLine(xs, ys, sr.color, 0f, step = true, areaColor = areaStyleColor(sr.color, 0x7F), areaToOrigin = true)
            } else {
                ChartLine(xs, ys, sr.color, 1.5f, step = true,
                    fadedBefore = if (e.statistics.isNullOrEmpty()) Double.NaN else e.states.firstOrNull()?.lastChanged ?: Double.POSITIVE_INFINITY,
                    // All of them only if some were left out.
                    history = if (xs.size == sr.xs.size) HistoryPoints(e, sr.id, sr.name, xs, ys) else HistoryPoints(e, sr.id, sr.name, sr.xs.toDoubleArray(), sr.ys.toDoubleArray()))
            }
            if (!sr.fill) legend += LegendItem(sr.id, sr.name, sr.color, HaHistoryLines.legendValue(sr.id, current, tempUnit), entity = e.entityId)
        }
    }
    // The same bounds as the chart drawn, so the shared y-axis width is measured from its labels.
    return LineChartSpec(lines, start, end, u.unit, defaultHistoryChartHeight(widthCss), false,
        minYAxis, maxYAxis, fitYData = fitYData) to legend
}

/** [u]'s series up to [end], as HA makes them at [now], before any is left out for the chart's width. */
internal fun historySeries(
    ctx: VitroCardContext, u: LineUnit, end: Long, now: Long, names: Map<String, String>, colors: Map<String, Int>, showNames: Boolean,
    state: (String) -> EntityState? = { ctx.store[it] },
): List<Pair<LineEntity, List<HistorySeries>>> {
    val colorIndex = intArrayOf(0)
    return u.data.map { e ->
        e to HaHistoryLines.series(e, end.toDouble(), now.toDouble(), names[e.entityId] ?: e.name, colors[e.entityId], showNames, ctx.theme, colorIndex, state(e.entityId))
    }
}

/**
 * When [e]'s own states start, if that's right at a chart's [start]: no statistic from before then counts. The history's
 * first state is the one at the moment it was asked for, and the chart starts that long ago as it's drawn, a little later.
 * So on a real clock that state is the nearest point before the start ([inWindow]), not a statistic. On a clock that
 * stands still or is set back, as in the tests, it would come out the other way round now and then.
 */
private fun statesFrom(e: LineEntity, start: Long): Double =
    if (e.statistics.isNullOrEmpty()) Double.NaN else e.states.firstOrNull()?.lastChanged?.takeIf { it <= start + 60_000 } ?: Double.NaN

/** A line chart, as high as its spec unless a fixed slot sizes it. */
internal class LineChartHost(private val ctx: VitroCardContext, spec: LineChartSpec) : LinearLayout(ctx.context) {
    val chart = ChartView(ctx.context, ctx.dp).apply { heightCss = spec.heightCss }

    init {
        chart.setSizedScene { w, h -> HaLineChart.scene(spec, w, ctx, h) }
        addView(chart, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** Draws [spec] in this chart instead (a new answer or width for the same unit). */
    fun update(spec: LineChartSpec) {
        chart.heightCss = spec.heightCss
        chart.setSizedScene { w, h -> HaLineChart.scene(spec, w, ctx, h) }
    }
}

internal object HistoryGraphCardSpec : CardSpec(
    type = "history-graph",
    build = { HistoryGraphCardView(ctx, card) },
    masonry = MasonrySize.Live {
        // Before January the title branch returned 2 without adding the series.
        val series = 2.0 * (raw.optJSONArray("entities")?.length() ?: 0).coerceAtLeast(1)
        when {
            revisedEstimates -> series + if (raw.truthyText("title") != null) 2.0 else 0.0
            titled() -> 2.0
            else -> series
        }
    },
    gridMinimums = { HaGridSize(6, 2) },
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
