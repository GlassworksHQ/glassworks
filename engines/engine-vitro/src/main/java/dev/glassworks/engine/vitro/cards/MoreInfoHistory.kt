/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.subscriptionDisconnected
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.cssRow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoUnderlineText
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.PausableTimer
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.ceil
import kotlin.math.max
import dev.glassworks.engine.vitro.ui.guardedRunnable

/**
 * HA's `ha-more-info-history` (frontend 20261125.1), the history section of a More Info dialog (#885):
 *
 * - The header: "History", "5-minute aggregated" under it while statistics are drawn, and "Show more" at the inline end,
 *   a link to `/history` for the entity from the start of yesterday ([showMoreHref]), which [onShowMore] opens.
 * - A sensor with a `state_class` whose statistics the recorder has (HA's config lists `recorder`, and
 *   `recorder/get_statistics_metadata` answers something): the last 24 hours of 5-minute statistics (`state`, `min`, `mean`, `max`), as `statistics-chart`
 *   draws them without a legend, fetched again every minute.
 * - Anything else: `state-history-charts up-to-now`, the last 24 hours of the entity's states from a `history/stream`
 *   subscription, without names. Its time axis starts at the first returned state and follows the clock once a minute.
 *
 * Its sides are the dialog's 24 px (`padding-inline: var(--ha-space-6)`): the caller adds it at the dialog's full
 * width. [onGraph] is told when a chart got its data (Clarity's trace).
 */
internal class MoreInfoHistoryView(
    private val ctx: VitroCardContext,
    private val entityId: String,
    private val onShowMore: (String) -> Unit,
    private val onGraph: (View) -> Unit = {},
) : CssColumn(ctx.context), RecorderSection {
    private val theme = ctx.theme
    private val bodySize = ctx.pageSize(PageSize.M)
    private val smallSize = ctx.pageSize(PageSize.S)
    private val header = RecorderHeading(ctx)
    private val body = LinearLayout(ctx.context)
    private val aggregate: TextView
    private val charts = LinearLayout(ctx.context).apply { orientation = VERTICAL }
    /** A tap on a chart shows its values (#3790). */
    private val taps = ChartTaps(ctx)
    private val info = cssText(ctx, bodySize, theme.secondaryTextColor, ctx.pageWeight(PageWeight.NORMAL)).apply { gravity = Gravity.CENTER }
    private var statistics: JSONObject? = null
    private var metadata: JSONObject? = null
    private var stream: HaGraph.Stream? = null
    private var unsubscribe: (() -> Unit)? = null
    private var stateHistory: HistoryResult? = null
    private val work = HistoryWork(ctx.main)
    private var generation = 0
    private var prepareGeneration = 0
    private var started = false

    // Preparation continues while the panel moves. Only the latest result may resize it afterwards.
    private var pendingChart: (() -> Unit)? = null
    internal var opening = false
        set(value) {
            field = value
            if (value) return
            val draw = pendingChart
            pendingChart = null
            if (started && isAttachedToWindow) draw?.invoke()
        }

    private fun whenStill(draw: () -> Unit) {
        if (opening) pendingChart = draw else draw()
    }

    /** True once the history/statistics query settled with an explicit empty message ("No history found."). */
    internal var settledEmpty = false

    /** This shows the state history (not statistics), whether or not its subscription is up now: [reconnected]. */
    private var historyMode = false
    private val waitForStatistics = HaRelease.has(HaChange.HISTORY_STATISTICS_ERROR, ctx.haConfig())
    private var retryStatistics = false

    /**
     * Counts the statistics fetches ([fetchStatistics]): every minute's refresh is one, all in the same [generation].
     * An answer draws only if it is newer than the last one drawn ([statsApplied]), so a slow answer to an earlier
     * refresh can't put older data over a newer chart, and answers slower than a minute still draw.
     */
    private var statsAttempt = 0

    /** The attempt whose answer the chart shows now. */
    private var statsApplied = 0

    /** The first statistics attempt's deadline ([fetchStatistics]), until it settles. */
    private var pendingDeadline: Runnable? = null

    /**
     * The connection came back while this shows. A live state history's subscription is held by the client, which sends
     * it again itself; one Home Assistant refused has no subscription left, so it is asked for again here. Statistics
     * refresh on the next tick, except when the initial request lost its connection.
     */
    fun reconnected() {
        if (!started) return
        if (retryStatistics) {
            retryStatistics = false
            empty()
            info.visibility = VISIBLE
            fetchStatistics(generation, first = true)
        } else if (historyMode && unsubscribe == null) {
            subscribeHistory(generation)
        }
    }

    /**
     * `_setUpdateTimer`: statistics are fetched again, a state history's window follows the clock. It waits while the
     * dialog isn't shown (the screen off, HA's frontend in front: [onVisibilityChanged]), and runs at once as it shows
     * if a minute went by meanwhile.
     */
    private val tick: PausableTimer = PausableTimer(ctx.main) {
        if (statistics != null) fetchStatistics(generation) else if (stateHistory != null) render()
        tick.schedule(MINUTE_MS)
    }

    /** Whether the minute's update is posted (tests: nothing is while the dialog isn't shown). */
    internal val tickPosted: Boolean get() = tick.isPosted

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        tick.setPaused(!isShown)
        if (!isShown) taps.close()
    }

    init {
        orientation = VERTICAL
        val side = px(24f)
        // .header: History (and the aggregate note) at the inline start, Show more at the end, centred on each other:
        // from the right in a right-to-left page.
        header.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(side, 0, side, 0)
        }
        // Each title at the column's inline start: on its right in a right-to-left page.
        val titles = object : LinearLayout(ctx.context) {
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                mirrorChildren(this)
            }
        }.apply { orientation = VERTICAL }
        val headingSize = ctx.pageSize(PageSize.XL)
        val h2 = cssText(ctx, headingSize, theme.primaryTextColor, ctx.pageWeight(PageWeight.MEDIUM))
        line(h2, HaText.ui("ui.dialogs.more_info_control.history"), headingSize, 1.6f)
        titles.addView(h2, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        aggregate = cssText(ctx, smallSize, theme.secondaryTextColor, ctx.pageWeight(PageWeight.NORMAL))
        line(aggregate, HaText.ui("ui.dialogs.more_info_control.aggregate"), smallSize, 1.6f)
        aggregate.visibility = GONE
        titles.addView(aggregate, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        header.addView(titles, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val href = showMoreHref(entityId, ctx.now())
        val showMore = moreInfoShowMoreLink(ctx) { onShowMore(href) }
        header.addView(showMore, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // HA's history section sets no `direction`: its texts read in the page's (#3027).
        listOf(h2, aggregate).forEach { (it as? GeckoCutText)?.pageParagraph = true }
        addView(header, ctx.cssRow(ViewGroup.LayoutParams.MATCH_PARENT, bottom = 8f))

        body.apply {
            orientation = VERTICAL
            setPadding(side, 0, side, 0)
        }
        // Until data comes: HA's "Loading history…" on state-history-charts' 60 px line.
        line(info, HaText.ui("ui.components.history_charts.loading_history"), bodySize, 1.6f)
        body.addView(info, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(60f)))
        body.addView(charts, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(body, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    // historyEntry adds 8 CSS px above the first line chart. Timelines and statistics have no such inset.
    private fun chartInset() = if (kinds.firstOrNull()?.startsWith("line:") == true) 8f * ctx.dp else 0f

    override fun exactOf(c: View): Double {
        val height = super.exactOf(c)
        if (c !== body) return height
        val inset = chartInset()
        return height + inset - Math.round(inset)
    }

    override fun placeContent(fraction: Float) = header.placeBelow(body, fraction, chartInset())

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!started) start()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    /** Stops every request and timer: the dialog closed, or showed something else. */
    fun stop() {
        started = false
        pendingChart = null
        taps.close()
        settledEmpty = false
        historyMode = false
        retryStatistics = false
        generation++
        prepareGeneration++
        work.drop()
        tick.cancel()
        pendingDeadline?.let(ctx.main::removeCallbacks)
        pendingDeadline = null
        unsubscribe?.invoke()
        unsubscribe = null
        stream = null
    }

    /** `_getStateHistory`: statistics for a sensor with a state class that has them, else the state history. */
    private fun start() {
        started = true
        settledEmpty = false
        val gen = ++generation
        val state = ctx.store[entityId]
        val stateClass = state?.attributes?.get("state_class")
        // _getStateHistory: statistics only with the recorder loaded (isComponentLoaded(hass.config, "recorder")), for a
        // sensor with a state class; else the state history.
        if (recorderLoaded() && entityId.substringBefore('.') == "sensor" && stateClass != null && stateClass != JSONObject.NULL &&
            stateClass.toString().isNotEmpty()
        ) {
            fetchStatistics(gen, first = true)
            if (waitForStatistics) return
        } else {
            subscribeHistory(gen)
        }
        tick.schedule(MINUTE_MS)
    }

    /**
     * `_fetchStatistics`: the metadata and the last 24 hours of 5-minute statistics, asked for together. Statistics
     * without metadata are no statistics: the first time, the state history is drawn instead.
     */
    private fun fetchStatistics(gen: Int, first: Boolean = false) {
        val attempt = ++statsAttempt
        var meta: Any? = null
        var stats: JSONObject? = null
        var answers = 0
        var settled = false
        // A timeout still falls back to state history. From January an explicit refusal ends
        // the initial attempt immediately. A failed refresh keeps the chart it has.
        fun fallback() {
            subscribeHistory(gen)
            if (waitForStatistics) tick.schedule(MINUTE_MS)
        }
        val deadline = Runnable {
            if (settled || gen != generation) return@Runnable
            settled = true
            if (first) fallback()
        }
        if (first) {
            pendingDeadline = deadline
            ctx.main.postDelayed(deadline, FIRST_ANSWER_MS)
        }
        fun done(ok: Boolean, error: JSONObject?) {
            if (gen != generation || attempt <= statsApplied || settled) return
            if (!ok && first && waitForStatistics) {
                settled = true
                ctx.main.removeCallbacks(deadline)
                retryStatistics = error == null || subscriptionDisconnected(error)
                info.visibility = GONE
                empty()
                charts.addView(HaAlert(ctx).apply { bind(errorText(error, retryStatistics)) },
                    LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                return
            }
            if (++answers == 2) {
                settled = true
                ctx.main.removeCallbacks(deadline)
                val m = (meta as? JSONArray)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
                val s = stats
                if (m.isNotEmpty() && s != null) {
                    // Only statistics drawn count as the newest: a failed refresh leaves an earlier one free to draw.
                    statsApplied = attempt
                    metadata = m.firstOrNull { it.optString("statistic_id") == entityId } ?: m.first()
                    statistics = s
                    renderStatistics()
                    if (first && waitForStatistics) tick.schedule(MINUTE_MS)
                } else if (first) {
                    fallback()
                }
            }
        }
        ctx.callWs(JSONObject().put("type", "recorder/get_statistics_metadata").put("statistic_ids", JSONArray(listOf(entityId)))) { ok, result, error ->
            ctx.main.post { meta = if (ok) result else null; done(ok, error) }
        }
        // fetchStatistics(callWS, subHours(new Date(), 24), undefined, [id], "5minute", undefined, statTypes).
        val msg = JSONObject()
            .put("type", "recorder/statistics_during_period")
            .put("start_time", HaGraph.isoString(HaGraph.jsDateMs((ctx.now() - DAY_MS).toDouble())))
            .put("statistic_ids", JSONArray(listOf(entityId)))
            .put("period", "5minute")
            .put("types", JSONArray(STAT_TYPES))
        ctx.callWs(msg) { ok, result, error ->
            ctx.main.post { stats = if (ok) result as? JSONObject else null; done(ok, error) }
        }
    }

    private fun errorText(error: JSONObject?, disconnected: Boolean = false): String {
        val why = error?.optString("message")?.takeIf { it.isNotEmpty() }
            ?: if (disconnected) HaText.ui("ui.notification_toast.connection_lost") else error?.optString("code").orEmpty()
        val label = HaText.ui("ui.components.history_charts.error")
        return if (why.isEmpty()) label else "$label: $why"
    }

    /** `subscribeHistoryStatesTimeWindow(hass, …, 24, [id])`, computed as `computeHistory` does. */
    private fun subscribeHistory(gen: Int) {
        if (gen != generation || unsubscribe != null) return
        historyMode = true
        val s = HaGraph.Stream(HOURS)
        stream = s
        var apart = false
        // Built again for each connection: a reconnect asks for the window as it is then, and the stream starts over.
        unsubscribe = ctx.subscribeWsFresh({
            HaGraph.historyStreamMessage(listOf(entityId), HOURS, ctx.now()) { ctx.store[it] != null }
        }, { ev, first ->
            ctx.main.post {
                if (stream !== s) return@post
                val state = ctx.store[entityId]
                val unit = temperatureUnit()
                val at = ctx.now()
                val join = {
                    if (first) s.restart()
                    HaHistory.compute({ id -> state.takeIf { id == entityId } }, s.process(ev, at), listOf(entityId), unit)
                }
                val joined = { history: HistoryResult ->
                    if (stream === s) {
                        stateHistory = history
                        render()
                    }
                }
                // Once a long history is read off the main thread, all that follows is too: each answer joins the last.
                // While the dialog's enter animation is running, also offload non-trivial payloads so the 200 ms animation stays smooth.
                val news = ev.optJSONObject("states")?.optJSONArray(entityId)?.length() ?: 0
                val total = HistoryWork.values(stateHistory) + news
                apart = apart || !light(total) || (opening && total > OPENING_MAIN_LIMIT)
                if (apart) GraphWork.run(ctx.main, join, joined) else joined(join())
            }
        }, { error ->
            ctx.main.post {
                if (stream !== s) return@post
                stream = null
                unsubscribe = null
                // The error stays until a new subscription delivers: the minute tick mustn't redraw the old history.
                stateHistory = null
                settledEmpty = false
                work.drop()
                // HA's alert: "Unable to load history: <message>".
                taps.close()
                empty()
                line(info, errorText(error), bodySize, 1.6f)
                info.visibility = VISIBLE
            }
        })
    }

    /**
     * HA's `isComponentLoaded(hass.config, "recorder")`, from HA's config's `components`. A config that doesn't list them
     * (a test's) counts as one with the recorder, as MoreInfoSheet counts history.
     */
    private fun recorderLoaded(): Boolean {
        val components = ctx.haConfig().optJSONArray("components") ?: return true
        return (0 until components.length()).any { components.optString(it) == "recorder" }
    }

    private fun temperatureUnit(): String? = ctx.haConfig().optJSONObject("unit_system")?.optString("temperature")?.takeIf { it.isNotEmpty() }

    /** The charts' width, CSS px: the dialog's less its 24 px sides. */
    private fun chartWidthCss(): Double = (width.takeIf { it > 0 }?.let { it / ctx.dp - 48.0 }) ?: FALLBACK_WIDTH

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == oldw) return
        if (statistics != null) post(guardedRunnable("update") { renderStatistics() })
        else if (stateHistory != null) post(guardedRunnable("update") { render() })
    }

    /** `statistics-chart` with `hide-legend` and the statistic's own unit, sampled for the chart's width off the main thread. */
    private fun renderStatistics() {
        val result = statistics ?: return
        val meta = metadata
        val unit = ctx.store[entityId]?.unit
            ?: meta?.optString("display_unit_of_measurement")?.takeIf { it.isNotEmpty() && it != "null" }
            ?: meta?.optString("statistics_unit_of_measurement")?.takeIf { it.isNotEmpty() && it != "null" }
        val input = StatisticsChartData.Input(
            ids = listOf(entityId),
            result = result,
            statTypes = STAT_TYPES,
            hideLegend = true,
            // `_statNames = { [entityId]: "" }`
            names = mapOf(entityId to ""),
            current = mapOf(entityId to ctx.store[entityId]?.state?.toDoubleOrNull()?.takeIf { it.isFinite() }),
            statUnits = mapOf(entityId to unit),
            unit = unit,
            colors = listOf(HaGraphColors.byIndex(theme, 0)),
            nowMs = ctx.now(),
            minYAxis = null,
            maxYAxis = null,
            fitYData = false,
            since202612 = HaRelease.has(HaChange.GRAPH_DOWN_SAMPLING, ctx.haConfig()),
            noiseIsFlat = HaRelease.has(HaChange.CHART_NOISE_FLAT, ctx.haConfig()),
        )
        val w = chartWidthCss().toFloat()
        val gen = ++prepareGeneration
        val dp = ctx.dp
        GraphWork.run(ctx.main, { StatisticsChartData.prepare(input, w, dp) }) { out ->
            if (gen != prepareGeneration) return@run
            whenStill {
                if (gen != prepareGeneration) return@whenStill
                aggregate.visibility = VISIBLE
                taps.begin()
                if (out.lines.isEmpty()) {
                    taps.close()
                    empty()
                    settledEmpty = true
                    line(info, HaText.ui("ui.components.statistics_charts.no_statistics_found"), bodySize, 1.6f)
                    info.visibility = VISIBLE
                    return@whenStill
                }
                settledEmpty = false
                info.visibility = GONE
                val height = defaultHistoryChartHeight(w.toDouble())
                place(listOf("statistics")) { host, _ ->
                    charts.addView(host, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
                val host = shown.single()
                host.draw(height) { z, cw, ch, pan -> HaLineChart.scene(out.spec(height, z).moved(pan), cw, ctx, ch) }
                host.says(taps, "statistics") { z -> StatisticsWords(ctx, out, z) }
                taps.done()
                onGraph(host.chart)
            }
        }
    }

    /** Whether so many [values] are read, or drawn, on the main thread. */
    private fun light(values: Int) = HistoryWork.light(values, first = charts.childCount == 0)

    /** `state-history-charts up-to-now`, without names: a timeline for text states, a line chart per unit. */
    private fun render() {
        val history = stateHistory ?: return
        if (history.line.isEmpty() && history.timeline.isEmpty()) {
            work.drop()
            taps.begin()
            taps.close()
            empty()
            settledEmpty = true
            line(info, HaText.ui("ui.components.history_charts.no_history_found"), bodySize, 1.6f)
            info.visibility = VISIBLE
            return
        }
        // up-to-now: the window ends now, or at the newest state when the server is ahead of the clock.
        val newest = max(
            history.timeline.maxOfOrNull { it.data.lastOrNull()?.lastChanged ?: 0.0 } ?: 0.0,
            history.line.maxOfOrNull { u -> u.data.maxOfOrNull { it.states.lastOrNull()?.lastChanged ?: 0.0 } ?: 0.0 } ?: 0.0,
        )
        val now = ctx.now()
        val end = max(now, ceil(newest).toLong())
        // The dialog subscribes to 24 hours but passes neither startTime nor hoursToShow to the chart.
        // As in state-history-charts, use the earliest first state across the series, capped at the local clock.
        val start = minOf(
            now,
            history.timeline.minOfOrNull { it.data.firstOrNull()?.lastChanged?.toLong() ?: now } ?: now,
            history.line.minOfOrNull { unit ->
                unit.data.minOfOrNull { it.states.firstOrNull()?.lastChanged?.toLong() ?: now } ?: now
            } ?: now,
        )
        val width = chartWidthCss()
        val tempUnit = temperatureUnit()
        // HA's timeline takes its states' colors as its data arrives, before the Activity rows under it draw: a state with no
        // color of its own (a button's press time) gets the next graph color in the timeline's order, which the Activity's
        // dots then share (`computeTimeLineGenericColor`'s one map). The chart draws later, so its states claim theirs here.
        for (r in history.timeline) for (st in r.data) HaTimelineChart.stateColor(ctx, r.entityId, st.state)
        val states = history.line.flatMap { it.data }.associate { it.entityId to ctx.store[it.entityId] }
        val count = HistoryWork.values(history)
        work.run(light(count) && (!opening || count <= OPENING_MAIN_LIMIT), {
            history.line.map { u -> stateHistoryLineSpec(ctx, u, start, end, width, emptyMap(), emptyMap(), false, tempUnit, null, null, false, now, states::get).first }
        }) { specs ->
            when {
                !started || stateHistory == null -> Unit
                // Another width meanwhile: these are sampled for the old one, and as high as it asks.
                chartWidthCss() != width -> render()
                else -> whenStill {
                    if (chartWidthCss() != width) render() else place(Content(history, specs, start, end))
                }
            }
        }
    }

    /** What the state history's charts are drawn from, the last [render]'s. */
    private class Content(val history: HistoryResult, val specs: List<LineChartSpec>, val start: Long, val end: Long) {
        var padding = 0f
    }

    private var content: Content? = null

    private fun paddingOf(c: Content): Float = max(
        c.specs.withIndex().maxOfOrNull { (i, it) -> "line:${c.history.line[i].unit}".let { kind -> axisWidths.of(kind, it.at(zoomOf(kind))) } } ?: 0f,
        if (c.history.timeline.isNotEmpty()) HaTimelineChart.labelWidth(c.history.timeline, emptyMap(), false) else 0f,
    )

    /** A zoom is over: only what it did to the axes' width is left to see to, not the history. */
    private fun zoomed() {
        val c = content ?: return
        if (stateHistory != null && statistics == null && paddingOf(c) != c.padding) place(c)
    }

    private fun place(c: Content) {
        taps.begin()
        settledEmpty = false
        info.visibility = GONE
        val history = c.history
        val specs = c.specs
        val start = c.start
        val end = c.end
        val padding = paddingOf(c).also { c.padding = it }
        val rows = history.timeline
        place(listOfNotNull("timeline".takeIf { rows.isNotEmpty() }) + history.line.map { "line:${it.unit}" }) { host, i ->
            charts.addView(historyEntry(ctx, host, timeline = i == 0 && rows.isNotEmpty(), first = i == 0, timelineTopMargin = 0f))
        }
        // New charts came without any.
        content = c
        if (rows.isNotEmpty()) {
            val bars = TimelineBars(ctx, rows, start, end)
            shown[0].draw(HaTimelineChart.height(rows.size)) { z, w, _ -> HaTimelineChart.scene(rows, emptyMap(), start, end, padding, w, ctx, false, zoom = z, bars = bars) }
            shown[0].says(taps, "timeline") { TimelineWords(ctx, rows, bars, showNames = false) }
        }
        for ((i, spec) in specs.withIndex()) {
            val padded = LineChartSpec(spec.lines, spec.xMin, spec.xMax, spec.unit, spec.heightCss, false, null, null, padding, noiseIsFlat = spec.noiseIsFlat)
            val host = shown[i + if (rows.isEmpty()) 0 else 1]
            host.draw(padded.heightCss) { z, w, h, pan -> HaLineChart.scene(padded.at(z, pan = pan), w, ctx, h) }
            host.says(taps, history.line[i].unit) { z -> HistoryLineWords(ctx, history.line[i], padded.at(z)) }
        }
        taps.done()
        shown.firstOrNull()?.let { onGraph(it.chart) }
    }

    /** The charts on screen, and what each is of. They're drawn again in place: a finger on one, and its zoom, stay. */
    private var shown: List<ZoomableChart> = emptyList()
    private var kinds: List<String> = emptyList()
    private val axisWidths = AxisWidths()

    /** One chart for each of [wanted], the ones there when they're of the same; else new ones, which [add] puts in the page. */
    private fun place(wanted: List<String>, add: (ZoomableChart, Int) -> Unit) {
        if (wanted == kinds) return
        empty()
        kinds = wanted
        shown = wanted.map { kind -> ZoomableChart(ctx, grows = kind == "timeline", onSettled = ::zoomed) }
        shown.forEachIndexed { i, host -> add(host, i) }
    }

    private fun zoomOf(kind: String) = shown.getOrNull(kinds.indexOf(kind))?.zoom ?: ChartZoom.WHOLE

    private fun empty() {
        pendingChart = null
        charts.removeAllViews()
        axisWidths.clear()
        content = null
        shown = emptyList()
        kinds = emptyList()
    }

    private fun px(css: Float): Int = Math.round(css * ctx.dp)

    /** Sets [tv]'s text as one CSS line box ([lineHeight] × [sizeCss]), as HA's text sits in its line. */
    private fun line(tv: TextView, text: String, sizeCss: Float, lineHeight: Float) {
        tv.text = text
        lineBox(ctx, tv, sizeCss, lineHeight, gecko = true)
    }

    companion object {
        /** HA's `statTypes` for the dialog's statistics chart. */
        val STAT_TYPES = listOf("state", "min", "mean", "max")
        const val HOURS = 24.0

        /** How long the first statistics attempt may take before the state history is drawn instead. */
        const val FIRST_ANSWER_MS = 8_000L
        const val MINUTE_MS = 60_000L
        const val DAY_MS = 24 * 3_600_000L

        /** While the dialog's enter animation runs, histories larger than this parse and sample off the main thread. */
        const val OPENING_MAIN_LIMIT = 16

        /** Until laid out: the width of the S1's sheet less its sides. */
        const val FALLBACK_WIDTH = 912.0

        /**
         * `/history?entity_id=…&start_date=…&back=1` as `createSearchParam` writes it, with `startOfYesterday()`: the
         * start of yesterday on the device's clock (date-fns uses the browser's zone), as an ISO time in UTC.
         */
        fun showMoreHref(entityId: String, nowMs: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String {
            val cal = Calendar.getInstance(zone).apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                add(Calendar.DAY_OF_MONTH, -1)
            }
            fun enc(v: String) = java.net.URLEncoder.encode(v, "UTF-8")
            return "/history?entity_id=" + enc(entityId) + "&start_date=" + enc(HaGraph.isoString(cal.timeInMillis)) + "&back=1"
        }
    }
}

/** Both recorder headers use HA's link decoration. Android's default underline covers two rows at hdpi. */
internal fun moreInfoShowMoreLink(ctx: VitroCardContext, open: () -> Unit): TextView =
    GeckoUnderlineText(ctx.context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.pageCssPx(PageSize.M))
        setTextColor(ctx.theme.primaryColor)
        pageFont(ctx, ctx.pageWeight(PageWeight.NORMAL))
        includeFontPadding = false
        transformationMethod = PageParagraph
        underlineAll = true
        text = HaText.ui("ui.dialogs.more_info_control.show_more")
        lineBox(ctx, this, ctx.pageSize(PageSize.M), 1.6f, gecko = true)
        isFocusable = true
        setOnGuardedClick { open() }
    }

/** History and Activity use the same two-column header. Only History can have a second title line. */
internal class RecorderHeading(private val ctx: VitroCardContext) : MirrorLinearLayout(ctx.context), ExactHeight {
    override var exactHeightPx = Float.NaN
        private set

    /** Round the heading, gap and any inset on the first chart from the section's exact top. */
    fun placeBelow(body: View, fraction: Float, inset: Float = 0f) {
        val top = ExactOrigin.snap(fraction, exactHeightPx.toDouble() + 8f * ctx.dp + inset) - Math.round(inset)
        if (body.top != top) body.offsetTopAndBottom(top - body.top)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        exactHeightPx = measuredHeight.toFloat()
        val titles = getChildAt(0) as? ViewGroup
        val heading = (titles?.getChildAt(0) ?: getChildAt(0)) as? TextView ?: return
        val link = getChildAt(1) as? TextView ?: return
        val note = titles?.getChildAt(1) as? TextView
        val titleSize = heading.textSize + if (note?.visibility == VISIBLE) note.textSize else 0f
        val line = maxOf(titleSize, link.textSize) * 1.6f
        // At a narrow width the heading or the link can wrap. Keep its measured height then.
        if (kotlin.math.abs(line - measuredHeight) <= 1f) exactHeightPx = line
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val link = getChildAt(1) as? TextView ?: return
        val dp = ctx.dp
        link.baselineAt(GeckoSnap.centeredBaseline(0, GeckoSnap.au(exactHeightPx, dp), GeckoSnap.lineAu(link.paint, dp), link.paint, dp))
    }
}
