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
import dev.glassworks.engine.vitro.cards.HaGraph
import dev.glassworks.engine.vitro.cards.HaHistory
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.HaTimelineChart
import dev.glassworks.engine.vitro.cards.HistoryResult
import dev.glassworks.engine.vitro.cards.LineChartHost
import dev.glassworks.engine.vitro.cards.LineChartSpec
import dev.glassworks.engine.vitro.cards.historyEntry
import dev.glassworks.engine.vitro.cards.scrollingLegend
import dev.glassworks.engine.vitro.cards.stateHistoryLineSpec
import dev.glassworks.engine.vitro.data.HaDashboardClient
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
) : RecorderPanelView(ctx, query, onFrontend, onNavigate, onBack, wide, reroute, worker) {
    private var unsubscribe: (() -> Unit)? = null
    private var stream: HaGraph.Stream? = null
    private var stateHistory: HistoryResult? = null
    private var statistics: HistoryResult? = null
    private var statsDone = false
    private var generation = 0

    /** What the stream and the statistics answered, kept to compute the charts again as targets' states land. */
    private var streamed: Map<String, List<dev.glassworks.engine.vitro.cards.HistoryState>>? = null
    private var statsAnswer: JSONObject? = null

    /** What HA says of the external statistics picked, by id: their names and units (`recorder/get_statistics_metadata`). */
    private var metadata: Map<String, JSONObject> = emptyMap()

    /** The statistics' wait for HA's connection to come back (they failed with it), or null. */
    private var statsRetry: (() -> Unit)? = null

    /** The targets the store had no state for: followed until theirs lands ([followTargets]). */
    private val awaited = HashMap<String, () -> Unit>()

    init {
        // The charts take the results' width: the pane opening or closing changes it, and they're drawn again once
        // laid out at the new one (after this layout pass, not inside it).
        results.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol && or - ol > 0) post { if (stateHistory != null && statsDone) render() }
        }
    }

    override fun cancelLoad() {
        awaited.values.forEach { it() }
        awaited.clear()
        statsRetry?.invoke()
        statsRetry = null
        generation++
        unsubscribe?.invoke()
        unsubscribe = null
        stream = null
        // The new dates are already visible. Drop the previous range before asynchronous source resolution.
        stateHistory = null
        statistics = null
        streamed = null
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
        val entities = sourceIds.filterNot(HaHistory::isExternal)
        streamed?.let { stateHistory = HaHistory.compute({ ctx.store[it] }, it, entities, temperatureUnit(), splitDeviceClasses = true) }
        statsAnswer?.let { statistics = HaHistory.statisticsToHistory({ ctx.store[it] }, it, sourceIds, splitDeviceClasses = true, metadata) }
        render()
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
        if (ids.isEmpty()) return showEmpty(hasTargets = query.targetCount > 0)
        val entities = ids.filterNot(HaHistory::isExternal)
        followTargets(entities)
        showSpinner()
        loadStatistics(gen, ids)
        if (entities.isEmpty()) {
            stateHistory = HistoryResult(emptyList(), emptyList())
            return render()
        }
        val s = HaGraph.Stream(null)
        stream = s
        unsubscribe = ctx.subscribeWsFresh({ streamMessage(entities) }, { ev, first ->
            ctx.main.post {
                if (gen != generation || stream !== s) return@post
                if (first) s.restart()
                val combined = s.process(ev, ctx.now())
                streamed = combined
                stateHistory = HaHistory.compute({ ctx.store[it] }, combined, entities, temperatureUnit(), splitDeviceClasses = true)
                render()
            }
        }, { _ ->
            ctx.main.post {
                if (gen != generation) return@post
                // `_subscribed.catch`: an empty history, so the empty state.
                stateHistory = HistoryResult(emptyList(), emptyList())
                render()
            }
        })
    }

    /**
     * `_getStats`: the hourly statistics from an hour before the range. One that failed because HA's connection did
     * (`disconnected`, `send_failed`: no answer of HA's) counts as none for now, and is asked again for the same range
     * ([gen]) once HA is back; HA's own refusal stands.
     */
    private fun loadStatistics(gen: Int, ids: List<String>) {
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
        if (!named) ctx.callWs(JSONObject().put("type", "recorder/get_statistics_metadata").put("statistic_ids", JSONArray(external))) { ok, result, _ ->
            ctx.main.post {
                if (gen != generation) return@post
                val rows = (result as? JSONArray)?.takeIf { ok }
                metadata = (0 until (rows?.length() ?: 0)).mapNotNull { rows?.optJSONObject(it) }.associateBy { it.optString("statistic_id") }
                named = true
                answer?.invoke()
            }
        }
        ctx.callWs(msg) { ok, result, error ->
            ctx.main.post {
                if (gen != generation) return@post
                if (!ok && error?.optString("code") in CONNECTION_ERRORS && statsRetry == null) {
                    var handle: (() -> Unit)? = null
                    handle = ctx.watchConnection { connected ->
                        if (connected) ctx.main.post {
                            if (gen != generation || statsRetry !== handle) return@post
                            statsRetry = null
                            handle?.invoke()
                            loadStatistics(gen, ids)
                        }
                    }
                    statsRetry = handle
                }
                answer = {
                    statsDone = true
                    statsAnswer = (result as? JSONObject)?.takeIf { ok }
                    statistics = if (ok && result is JSONObject) HaHistory.statisticsToHistory({ ctx.store[it] }, result, ids, splitDeviceClasses = true, metadata)
                    else HistoryResult(emptyList(), emptyList())
                    render()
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
     * The panel's `render`: loading until the history (and the statistics, which merge into it) answered, then the
     * charts, or the empty state when they hold nothing.
     */
    private fun render() {
        val states = stateHistory ?: return
        if (!statsDone) return
        val history = HaHistory.merge(states, statistics)
        loading = false
        if (history.line.isEmpty() && history.timeline.isEmpty()) return showEmpty(hasTargets = true)
        results.removeAllViews()
        val start = query.startMs
        // `_computedEndTime`: the range's end, or now while it is still to come.
        val end = minOf(query.endMs, max(ctx.now(), newest(history)))
        val width = chartWidthCss()
        renderedWidthCss = width
        val tempUnit = temperatureUnit()
        val specs = history.line.map { u -> stateHistoryLineSpec(ctx, u, start, end, width, emptyMap(), emptyMap(), true, tempUnit, null, null, false) }
        // `_maxYWidth`: the line charts' y axes; a timeline with names inside reports none.
        val padding = specs.maxOfOrNull { HaLineChart.yAxis(it.first).third } ?: 0f
        var index = 0
        if (history.timeline.isNotEmpty()) {
            val rows = history.timeline
            for (r in rows) for (st in r.data) HaTimelineChart.stateColor(ctx, r.entityId, st.state)
            val chart = ChartView(ctx.context, ctx.dp).apply { heightCss = HaTimelineChart.height(rows.size, insideLabels = true) }
            chart.setScene { w -> HaTimelineChart.scene(rows, emptyMap(), start, end, padding, w, ctx, true, insideLabels = true) }
            results.addView(historyEntry(ctx, chart, timeline = true, first = index++ == 0, timelineTopMargin = 0f))
        }
        for ((spec, legend) in specs) {
            val padded = LineChartSpec(spec.lines, spec.xMin, spec.xMax, spec.unit, spec.heightCss, false, null, null, padding, windowStart = spec.windowStart)
            val box = LinearLayout(ctx.context).apply { orientation = VERTICAL }
            val host = LineChartHost(ctx, padded)
            box.addView(host, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            val chips = ChartLegendView(ctx).apply {
                // From the chart's exact bottom.
                origin = { spec.heightCss * ctx.dp - host.height }
                setItems(legend)
                // `_handleLegendLabelClick`: an external statistic has no dialog.
                onLabel = { id -> if (!HaHistory.isExternal(id)) ctx.openMoreInfo(id) }
            }
            box.addView(scrollingLegend(chips), LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            results.addView(historyEntry(ctx, box, timeline = false, first = index++ == 0))
        }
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
        /** A call that failed with HA's connection, not by HA's answer ([HaDashboardClient]'s own codes). */
        private val CONNECTION_ERRORS = setOf(HaDashboardClient.DISCONNECTED, HaDashboardClient.SEND_FAILED)

        /** Until laid out: the Mirror's width less the results' sides. */
        const val FALLBACK_WIDTH = 704.0
    }
}
