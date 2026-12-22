/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HistoryPoint
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * mini-graph-card 0.13.0's `updateData` steps that don't draw (`src/main.js:772-892`, `1021-1037`): a graph per
 * entity, the two axes' bounds, and the extrema of the first entity's history. The card and its tests share them.
 */
internal object MiniGraphData {
    /** One [MiniGraphGraph] per entity, as `setConfig` makes them (`main.js:110-126`). */
    fun graphs(mg: MiniGraphConfig): List<MiniGraphGraph> = mg.entities.map { e ->
        MiniGraphGraph(
            mg.hours, mg.pointsPerHour, e.aggregate ?: mg.aggregate,
            e.smoothing ?: mg.smoothing ?: !e.entity.startsWith("binary_sensor."),
            if (mg.showFill) 0.0 else mg.lineWidth, mg.lineWidth, mg.height,
        )
    }

    /**
     * `getEndDate` (`main.js:1048-1063`): where the window ends, ms: at [nowMs], or at the next midnight or full hour in
     * the browser's [zone] for `group_by: date` and `hour`, so an interval is a day or an hour of the clock.
     */
    fun windowEnd(groupBy: String, nowMs: Long, zone: ZoneId): Long {
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        return when (groupBy) {
            "date" -> now.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            "hour" -> now.truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli()
            else -> nowMs
        }
    }

    /**
     * [history] as the card's own read of the window from [startMs] gives it: the state it opened with stands at its
     * start. Vitro reads back from now, which is longer for a window that ends later.
     */
    fun window(history: List<HistoryPoint>, startMs: Double): List<HistoryPoint> {
        val first = history.indexOfFirst { it.epochSec * 1000 > startMs }
        val opened = if (first < 0) history.lastIndex else first - 1
        return if (opened < 0) history else listOf(HistoryPoint(startMs / 1000, history[opened].value)) + history.drop(opened + 1)
    }

    /** Feeds [history] (ms, in time order) to [graph] as `updateEntity` does: `fixed_value` keeps the last state alone. */
    fun update(graph: MiniGraphGraph, entity: MiniGraphConfig.Entity, history: List<HistoryPoint>, endMs: Double) {
        if (history.isEmpty()) return
        val pts = if (entity.fixedValue) listOf(history.last(), history.last()) else history
        graph.update(DoubleArray(pts.size) { pts[it].epochSec * 1000 }, DoubleArray(pts.size) { pts[it].value }, endMs)
    }

    /**
     * `updateBounds` (`main.js:876-892`): the primary and secondary axes' `[min, max]` from their visible graphs, the
     * bounds options and the bounds before ([previous], [previousSecondary]).
     */
    fun bounds(mg: MiniGraphConfig, graphs: List<MiniGraphGraph>, previous: DoubleArray, previousSecondary: DoubleArray): Pair<DoubleArray, DoubleArray> {
        val visible = mg.visibleEntities
        val primary = visible.filter { !mg.entities[it].secondary }
        val secondary = visible.filter { mg.entities[it].secondary }
        return MiniGraphConfig.boundaries(primary.map { graphs[it].min }, primary.map { graphs[it].max }, mg.lowerBound, mg.upperBound, previous, mg.minBoundRange) to
            MiniGraphConfig.boundaries(secondary.map { graphs[it].min }, secondary.map { graphs[it].max }, mg.lowerBoundSecondary, mg.upperBoundSecondary, previousSecondary, mg.minBoundRangeSecondary)
    }

    /** The extrema `updateExtrema` lists: the first lowest and first highest state, with their times, and the mean. */
    class Extrema(val min: HistoryPoint, val avg: Double, val max: HistoryPoint)

    /** `getMin`, `getAvg` and `getMax` (`utils.js:3-11`) over the entity's history, or null without one. */
    fun extrema(history: List<HistoryPoint>): Extrema? {
        if (history.isEmpty()) return null
        var lo = history[0]
        var hi = history[0]
        var sum = 0.0
        for (p in history) {
            if (p.value < lo.value) lo = p
            if (p.value > hi.value) hi = p
            sum += p.value
        }
        return Extrema(lo, sum / history.size, hi)
    }
}
