/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HistoryPoint

/**
 * What a mini-graph-card draws from its histories (`updateData`, `src/main.js:772-823`): each entity's series, the axes'
 * bounds and the extrema. One run at a time, on any thread: the graphs and the bounds of the run before are kept here, as
 * the card keeps them.
 */
internal class MiniGraphBuild(private val mg: MiniGraphConfig, private val colors: MiniGraphColors) {
    class Result(val series: List<MiniGraphChart.Series>, val bound: DoubleArray, val boundSecondary: DoubleArray, val extrema: MiniGraphData.Extrema?)

    private val graphs = MiniGraphData.graphs(mg)
    private var bound = doubleArrayOf(0.0, 0.0)
    private var boundSecondary = doubleArrayOf(0.0, 0.0)

    /**
     * The drawing of [history] (a list per entity, null for one that isn't graphed) in a window that ends at [endMs], or
     * null once [wanted] says nobody waits for it.
     */
    fun run(history: Array<List<HistoryPoint>?>, endMs: Double, wanted: () -> Boolean): Result? {
        mg.entities.forEachIndexed { i, e ->
            if (!wanted()) return null
            history[i]?.let { MiniGraphData.update(graphs[i], e, it, endMs) }
        }
        MiniGraphData.bounds(mg, graphs, bound, boundSecondary).let { (p, s) -> bound = p; boundSecondary = s }
        val visible = mg.visibleEntities.size
        val series = ArrayList<MiniGraphChart.Series>()
        mg.entities.forEachIndexed { i, e ->
            if (!wanted()) return null
            val g = graphs[i]
            if (!g.hasHistory || g.xs.isEmpty()) return@forEachIndexed
            val b = if (e.secondary) boundSecondary else bound
            g.min = b[0]
            g.max = b[1]
            series += if (mg.bars) bars(g, i, series.size, visible) else line(g, i, e)
        }
        return Result(series, bound, boundSecondary, history.getOrNull(mg.extremaEntity)?.let(MiniGraphData::extrema))
    }

    private fun bars(g: MiniGraphGraph, i: Int, position: Int, total: Int): MiniGraphChart.Series {
        val bars = g.bars(position, total, mg.barSpacing)
        return MiniGraphChart.Series(null, null, null, colors.of(0.0, i), null, null, bars, IntArray(bars.size) { colors.of(bars.v[it], i) }, entity = i)
    }

    private fun line(g: MiniGraphGraph, i: Int, e: MiniGraphConfig.Entity): MiniGraphChart.Series {
        val coords = g.drawnCoords()
        val line = g.path(coords)
        val gradient = if (mg.thresholds.isNotEmpty() && e.color == null) colors.gradient(g.min, g.max) else null
        val points = if (mg.pointsDrawn && e.showPoints) g.points(coords) else null
        return MiniGraphChart.Series(
            line = line.takeIf { e.showLine },
            fill = if (mg.showFill && e.showFill) g.fill(line, coords) else null,
            points = points,
            // Without thresholds a color doesn't follow the state, and with them the gradient draws the line.
            color = colors.of(0.0, i),
            gradient = gradient,
            pointColors = if (gradient != null && points != null) IntArray(points.size) { colors.of(points.v[it], i) } else null,
            entity = i,
            // A smoothed line's points sit between two intervals and count as the later one (`i + 1`, graph.js:126).
            firstInterval = if (g.smoothing) 1 else 0,
            outlined = colors.known(i),
        )
    }

    companion object {
        /** A graph of more intervals or states than this is worked out off the main thread. */
        const val LIGHT = 300

        fun heavy(mg: MiniGraphConfig, history: Array<List<HistoryPoint>?>): Boolean =
            mg.hours * mg.pointsPerHour * mg.entities.size > LIGHT || history.sumOf { it?.size ?: 0 } > LIGHT
    }
}
