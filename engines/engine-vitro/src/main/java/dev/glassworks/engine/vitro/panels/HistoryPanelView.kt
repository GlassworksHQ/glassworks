/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.ChartZoom
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.cards.HaGraph
import dev.glassworks.engine.vitro.cards.HaHistory
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.HaTimelineChart
import dev.glassworks.engine.vitro.cards.HiddenSeries
import dev.glassworks.engine.vitro.cards.HistoryLineWords
import dev.glassworks.engine.vitro.cards.HistoryResult
import dev.glassworks.engine.vitro.cards.HistoryState
import dev.glassworks.engine.vitro.cards.HistoryWork
import dev.glassworks.engine.vitro.cards.LegendItem
import dev.glassworks.engine.vitro.cards.LineChartHost
import dev.glassworks.engine.vitro.cards.LineChartSpec
import dev.glassworks.engine.vitro.cards.TimelineBars
import dev.glassworks.engine.vitro.cards.TimelineWords
import dev.glassworks.engine.vitro.cards.historyEntry
import dev.glassworks.engine.vitro.cards.scrollingLegend
import dev.glassworks.engine.vitro.cards.stateHistoryLineSpec
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.max

/** HA's state-history-charts, with hourly statistics before the first state and a chart per unit and device class. */
internal class HistoryPanelView(
    ctx: VitroCardContext, query: HistoryQuery, onFrontend: (String) -> Unit, onNavigate: (String) -> Unit,
    onBack: () -> Unit, wide: Boolean = false, reroute: (String) -> String? = { null },
    worker: java.util.concurrent.Executor = LogbookPanelView.WORKER,
    restored: Restored? = null,
) : RecorderPanelView(ctx, query, onFrontend, onNavigate, onBack, wide, reroute, worker, restored) {
    override fun rebuildForLocale(ctx: VitroCardContext): NativePanelView? = snapshotForLocale()?.let {
        withSavedSources(HistoryPanelView(ctx, rebuiltQuery(), onFrontend, onNavigate, onBack, wide, reroute, worker, it))
    }
    private var unsubscribe: (() -> Unit)? = null

    /** The stream, and all it has answered; joined on the graph thread once that's long ([read]). */
    private class Joined(val stream: HaGraph.Stream) {
        var states: Map<String, List<HistoryState>>? = null
    }
    private var joined: Joined? = null
    private var stateHistory: HistoryResult? = null
    private var statistics: HistoryResult? = null
    private var statsDone = false
    private var generation = 0

    /** The lines of the charts, and whether what they're from is long enough to be read off the main thread too. */
    private val work = HistoryWork(ctx.main)
    private var apart = false

    /** The lines each chart's legend has hidden: new data keeps them, another range doesn't. */
    private val hidden = HashMap<String, HiddenSeries>()
    private fun hiddenOf(key: String) = hidden.getOrPut(key) { HiddenSeries() }

    /** What the statistics answered, kept to compute the charts again as targets' states land. */
    private var statsAnswer: JSONObject? = null

    /** What HA says of the external statistics picked, by id: their names and units (`recorder/get_statistics_metadata`). */
    private var metadata: Map<String, JSONObject> = emptyMap()

    /** The statistics' wait for HA's connection to come back (they failed with it). */
    private val statsRetry = AskWhenBack(ctx)

    /** The targets the store had no state for: followed until theirs lands ([followTargets]). */
    private val awaited = HashMap<String, () -> Unit>()

    init {
        // The charts take the results' width: the pane opening or closing changes it, and they're drawn again once
        // laid out at the new one (after this layout pass, not inside it).
        results.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol && or - ol > 0) post { render() }
        }
    }

    /** The charts' shared zoom. Made in the constructor above this one's ([aroundResults]), before any field here has a value. */
    private lateinit var zoom: HistoryZoom

    override fun aroundResults(scroller: android.view.View): android.view.View =
        HistoryZoom(ctx, scroller, wide).also { zoom = it }

    override fun applyBottomCover(area: android.graphics.Rect?) {
        super.applyBottomCover(area)
        zoom.cover(area)
    }

    override fun cancelLoad() {
        zoom.clear()
        awaited.values.forEach { it() }
        awaited.clear()
        statsRetry.cancel()
        generation++
        unsubscribe?.invoke()
        unsubscribe = null
        joined = null
        work.drop()
        apart = false
        hidden.clear()
        // The new dates are already visible. Drop the previous range before asynchronous source resolution.
        stateHistory = null
        statistics = null
        statsAnswer = null
        statsDone = false
        results.removeAllViews()
    }

    /**
     * HA's panel reads every target's name, icon, unit and device class from `hass.states`, which holds every entity;
     * Vitro's store holds the dashboard's. A target it has no state for is asked of HA ([VitroCardContext.watchEntity])
     * and, once its state lands, the charts are computed again with it (its name, its device class's chart).
     */
    private fun followTargets(ids: List<String>) {
        for (id in ids) {
            // Asked for even with a state: a dialog may have brought it, and takes it along when it closes.
            if (ctx.store[id] != null) ctx.watchEntity(id)
            if (ctx.store[id] != null || id in awaited) continue
            awaited[id] = ctx.store.subscribe(id) { st ->
                ctx.main.post {
                    if (id !in awaited) return@post
                    // The pane's rows follow their entities themselves ("Entity not found" included): here, the charts,
                    // once its state lands.
                    if (st == null) return@post
                    awaited.remove(id)?.invoke()
                    recompute()
                }
            }
            ctx.watchEntity(id)
        }
    }

    /** The charts again from what HA answered, with the states the store has now. */
    private fun recompute() {
        val stats = statsAnswer
        // Drawn once: with the statistics, which are read after it.
        joined?.let { of -> readHistory(of, then = { if (stats == null) render() }) }
        stats?.let(::readStatistics)
    }

    /**
     * [make]s what it reads of HA's answers, then [done] unless another range was asked for meanwhile. Off the main thread once
     * there are too many [values] for it, and then for all that follows on this range: each answer joins the last.
     */
    private fun <T : Any> read(values: Int, make: () -> T?, done: (T) -> Unit) {
        val gen = generation
        apart = apart || !HistoryWork.light(HistoryWork.values(stateHistory) + HistoryWork.values(statistics) + values, first = loading)
        val land = { made: T? -> if (gen == generation && made != null) done(made) }
        if (apart) GraphWork.run(ctx.main, make, land) else land(make())
    }

    /** The states of the range's [ids] as they are now, for the thread that [read]s. */
    private fun statesOf(ids: List<String>): (String) -> EntityState? = ids.associateWith { ctx.store[it] }::get

    /** The history of all that's been joined [of] the stream, once [join] has added [news] more values; nothing before the first answer. */
    private fun readHistory(of: Joined, news: Int = 0, then: () -> Unit = ::render, join: () -> Unit = {}) {
        val entities = sourceIds.filterNot(HaHistory::isExternal)
        val states = statesOf(entities)
        val unit = temperatureUnit()
        read(news, {
            join()
            of.states?.let { HaHistory.compute(states, it, entities, unit, splitDeviceClasses = true) }
        }) {
            // The stream may have failed since.
            if (joined === of) {
                stateHistory = it
                then()
            }
        }
    }

    private fun readStatistics(answer: JSONObject) {
        val ids = sourceIds
        val states = statesOf(ids)
        val named = metadata
        read(ids.sumOf { answer.optJSONArray(it)?.length() ?: 0 }, { HaHistory.statisticsToHistory(states, answer, ids, splitDeviceClasses = true, named) }) {
            // Asked for again since, for a connection lost, and answered: that one counts, a refusal too.
            if (statsAnswer === answer) {
                statistics = it
                statsDone = true
                render()
            }
        }
    }

    // --- The results ------------------------------------------------------------------------------------------------

    /**
     * `_getHistory` and `_getStats`: the stream for the range, and the hourly statistics from an hour before it. External
     * statistics have no states, and HA refuses a stream that names one, for every entity in it (#3782): they're left
     * out, and with nothing else picked there is no stream to wait for.
     */
    override fun load() {
        val gen = generation
        val ids = sourceIds
        // The sources list every picked entity by its name and icon, also one the filters leave out of the query.
        (query.entityIds - ids.toSet()).filterNot(HaHistory::isExternal).forEach(ctx::watchEntity)
        if (ids.isEmpty()) return showEmpty(hasTargets = query.targetCount > 0)
        val entities = ids.filterNot(HaHistory::isExternal)
        followTargets(entities)
        showSpinner()
        loadStatistics(gen, ids)
        if (entities.isEmpty()) {
            stateHistory = HistoryResult(emptyList(), emptyList())
            return render()
        }
        val of = Joined(HaGraph.Stream(null))
        joined = of
        unsubscribe = ctx.subscribeWsFresh({ streamMessage(entities) }, { ev, first ->
            ctx.main.post {
                if (gen != generation || joined !== of) return@post
                val at = ctx.now()
                val news = ev.optJSONObject("states")?.let { all -> entities.sumOf { all.optJSONArray(it)?.length() ?: 0 } } ?: 0
                readHistory(of, news, join = {
                    if (first) of.stream.restart()
                    of.states = of.stream.process(ev, at)
                })
            }
        }, { _ ->
            ctx.main.post {
                if (gen != generation) return@post
                joined = null
                // `_subscribed.catch`: an empty history, so the empty state.
                stateHistory = HistoryResult(emptyList(), emptyList())
                render()
            }
        })
    }

    /**
     * `_getStats`: the hourly statistics from an hour before the range. One that failed because HA's connection did
     * (`disconnected`, `send_failed`: no answer of HA's) leaves what the range had before, and is asked again for the same
     * range ([gen]) once HA is back; HA's own refusal stands.
     */
    private fun loadStatistics(gen: Int, ids: List<String>) {
        val epoch = ctx.haConnectionEpoch()
        val again = { statsRetry.begin(epoch) { loadStatistics(gen, ids) } }
        // `statsStartDate.setHours(statsStartDate.getHours() - 1)`, on the device's clock.
        val statsStart = Calendar.getInstance().apply { timeInMillis = query.startMs; add(Calendar.HOUR_OF_DAY, -1) }.timeInMillis
        val msg = JSONObject().put("type", "recorder/statistics_during_period")
            .put("start_time", HaGraph.isoString(statsStart))
            .put("end_time", HaGraph.isoString(query.endMs))
            .put("statistic_ids", JSONArray(ids))
            .put("period", "hour")
            .put("types", JSONArray(listOf("mean", "state")))
        // `Promise.all`: both, and without the metadata an external statistic is still drawn, under its id.
        val external = ids.filter(HaHistory::isExternal)
        var named = external.isEmpty()
        var answer: (() -> Unit)? = null
        if (!named) ctx.callWs(JSONObject().put("type", "recorder/get_statistics_metadata").put("statistic_ids", JSONArray(external))) { ok, result, error ->
            ctx.main.post {
                if (gen != generation) return@post
                val rows = (result as? JSONArray)?.takeIf { ok }
                if (!ok && AskWhenBack.isLost(error)) again()
                else metadata = (0 until (rows?.length() ?: 0)).mapNotNull { rows?.optJSONObject(it) }.associateBy { it.optString("statistic_id") }
                named = true
                answer?.invoke()
            }
        }
        ctx.callWs(msg) { ok, result, error ->
            ctx.main.post {
                if (gen != generation) return@post
                val lost = !ok && AskWhenBack.isLost(error)
                if (lost) again()
                answer = {
                    if (!lost) statsAnswer = (result as? JSONObject)?.takeIf { ok }
                    statsAnswer?.let(::readStatistics) ?: run {
                        statsDone = true
                        statistics = HistoryResult(emptyList(), emptyList())
                        render()
                    }
                }
                if (named) answer?.invoke()
            }
        }
    }

    /** `subscribeHistory(hass, …, start, end, ids)`. */
    private fun streamMessage(ids: List<String>): JSONObject = JSONObject()
        .put("type", "history/stream")
        .put("entity_ids", JSONArray(ids))
        .put("start_time", HaGraph.isoString(query.startMs))
        .put("end_time", HaGraph.isoString(query.endMs))
        .put("minimal_response", true)
        .put("no_attributes", !ids.any { HaGraph.needsAttributes(it, ctx.store[it] != null) })

    private fun temperatureUnit(): String? = ctx.haConfig().optJSONObject("unit_system")?.optString("temperature")?.takeIf { it.isNotEmpty() }

    private fun showSpinner() {
        loading = true
        results.removeAllViews()
        // `.progress-wrapper`: 16 px padding, the spinner centered at the top.
        results.addView(FrameLayout(ctx.context).apply {
            setPadding(0, ctx.px(16f), 0, ctx.px(16f))
            addView(HaSpinner(ctx, 48f), FrameLayout.LayoutParams(ctx.px(48f), ctx.px(48f), Gravity.CENTER_HORIZONTAL))
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /**
     * The panel's `render`: loading until the history answered, then the charts, which the statistics join once they're
     * there (`_stateHistory || _statisticsHistory`), or the empty state when both hold nothing. HA shows that one before
     * the statistics are there; here the loading goes on until they are.
     */
    private fun render() {
        val live = stateHistory ?: return
        if (!statsDone && live.line.isEmpty() && live.timeline.isEmpty()) return
        val history = HaHistory.merge(live, statistics)
        val start = query.startMs
        val now = ctx.now()
        // `_computedEndTime`: the range's end, or now while it is still to come.
        val end = minOf(query.endMs, max(now, newest(history)))
        val width = chartWidthCss()
        val tempUnit = temperatureUnit()
        val states = statesOf(history.line.flatMap { u -> u.data.map { it.entityId } })
        val gen = generation
        val of = joined
        work.run(HistoryWork.light(HistoryWork.values(history), first = loading), {
            history.line.map { u -> stateHistoryLineSpec(ctx, u, start, end, width, emptyMap(), emptyMap(), true, tempUnit, null, null, false, now, states) }
        }) { specs ->
            zoom.afterTouch {
                when {
                    // Another range, or the stream has failed: its history is gone.
                    gen != generation || joined !== of -> Unit
                    // Another width meanwhile: these are sampled for the old one, and as high as it asks.
                    chartWidthCss() != width -> render()
                    else -> drawCharts(history, specs, start, end, width)
                }
            }
        }
    }

    private fun drawCharts(history: HistoryResult, specs: List<Pair<LineChartSpec, List<LegendItem>>>, start: Long, end: Long, width: Double) {
        loading = false
        if (history.line.isEmpty() && history.timeline.isEmpty()) {
            zoom.clear()
            return showEmpty(hasTargets = true)
        }
        renderedWidthCss = width
        // `_maxYWidth`: the line charts' y axes; a timeline with names inside reports none.
        val padding = specs.maxOfOrNull { HaLineChart.yAxis(it.first).third } ?: 0f
        val keys = history.line.map { HaHistory.groupKey(it.unit, it.deviceClass, split = true) }
        fun shown(i: Int) = specs[i].first.without(hiddenOf(keys[i]).ids)
        zoom.begin { z ->
            if (!z.isZoomed && hidden.values.all { it.ids.isEmpty() }) padding
            else maxOf(padding, specs.indices.maxOfOrNull { HaLineChart.yAxis(shown(it).at(z, padding)).third } ?: 0f)
        }
        // After that, as an open box goes with its chart.
        results.removeAllViews()
        var index = 0
        if (history.timeline.isNotEmpty()) {
            val rows = history.timeline
            for (r in rows) for (st in r.data) HaTimelineChart.stateColor(ctx, r.entityId, st.state)
            val chart = ChartView(ctx.context, ctx.dp).apply { heightCss = HaTimelineChart.height(rows.size, insideLabels = true) }
            val bars = TimelineBars(ctx, rows, start, end)
            zoom.add(chart, "timeline", { TimelineWords(ctx, rows, bars, insideLabels = true) }) { z, pad -> chart.setScene { w -> HaTimelineChart.scene(rows, emptyMap(), start, end, pad, w, ctx, true, insideLabels = true, zoom = z, bars = bars) } }
            results.addView(historyEntry(ctx, chart, timeline = true, first = index++ == 0, timelineTopMargin = 0f))
        }
        for ((i, both) in specs.withIndex()) {
            val (spec, legend) = both
            val box = LinearLayout(ctx.context).apply { orientation = VERTICAL }
            val host = LineChartHost(ctx, shown(i).at(ChartZoom.WHOLE, padding))
            zoom.add(host.chart, keys[i], { z -> HistoryLineWords(ctx, history.line[i], shown(i).at(z, padding)) }) { z, pad -> host.update(shown(i).at(z, pad)) }
            box.addView(host, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            val chips = ChartLegendView(ctx).apply {
                // From the chart's exact bottom.
                origin = { spec.heightCss * ctx.dp - host.height }
                // `_handleLegendLabelClick`: an external statistic has no dialog.
                onLabel = { id -> if (!HaHistory.isExternal(id)) ctx.openMoreInfo(id) }
                onToggle = { id, solo ->
                    hiddenOf(keys[i]).toggle(id, solo, legend)
                    hidden = hiddenOf(keys[i]).ids
                    setItems(legend)
                    zoom.redraw()
                }
                hidden = hiddenOf(keys[i]).ids
                setItems(legend)
            }
            box.addView(scrollingLegend(chips), LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            results.addView(historyEntry(ctx, box, timeline = false, first = index++ == 0))
        }
        zoom.drawn()
        applyHistoryScroll()
    }

    private fun newest(h: HistoryResult): Long = max(
        h.timeline.maxOfOrNull { it.data.lastOrNull()?.lastChanged ?: 0.0 } ?: 0.0,
        h.line.maxOfOrNull { u -> u.data.maxOfOrNull { it.states.lastOrNull()?.lastChanged ?: 0.0 } ?: 0.0 } ?: 0.0,
    ).toLong()

    /** The charts' width (CSS px): the results' less their sides. */
    private fun chartWidthCss(): Double =
        (results.width.takeIf { it > 0 }?.let { (it - results.paddingLeft - results.paddingRight) / ctx.dp.toDouble() }) ?: FALLBACK_WIDTH

    /** The width the charts were last drawn for, CSS px (tests). */
    internal var renderedWidthCss = 0.0
        private set

    companion object {
        /** Until laid out: the Mirror's width less the results' sides. */
        const val FALLBACK_WIDTH = 704.0
    }
}
