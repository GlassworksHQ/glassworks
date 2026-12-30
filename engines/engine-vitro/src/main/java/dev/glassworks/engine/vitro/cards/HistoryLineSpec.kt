/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.max
import kotlin.math.min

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
): Pair<LineChartSpec, List<LegendItem>> = scopedHistoryLineSpec(
    ctx, u, start, end, widthCss, names, colors, showNames, tempUnit, minYAxis, maxYAxis, fitYData, now,
    graphColor = { HaGraphColors.byIndex(ctx.theme, it) }, themeVar = { _, fallback -> fallback() }, state = state,
)

/** [stateHistoryLineSpec] using card/stack-scoped graph and state colors resolved from [GraphPalette]. */
internal fun scopedHistoryLineSpec(
    ctx: VitroCardContext, u: LineUnit, start: Long, end: Long, widthCss: Double,
    names: Map<String, String>, colors: Map<String, Int>, showNames: Boolean, tempUnit: String?,
    minYAxis: Double?, maxYAxis: Double?, fitYData: Boolean, now: Long,
    graphColor: (Int) -> Int, themeVar: (String, () -> Int) -> Int?, state: (String) -> EntityState? = { ctx.store[it] },
): Pair<LineChartSpec, List<LegendItem>> {
    val lines = ArrayList<ChartLine>()
    val legend = ArrayList<LegendItem>()
    val endD = end.toDouble()
    for ((e, series) in historySeries(ctx, u, end, now, names, colors, showNames, graphColor, themeVar, state)) {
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
        minYAxis, maxYAxis, fitYData = fitYData, noiseIsFlat = HaRelease.has(HaChange.CHART_NOISE_FLAT, ctx.haConfig())) to legend
}

/** [u]'s series up to [end], as HA makes them at [now], before any is left out for the chart's width. */
internal fun historySeries(
    ctx: VitroCardContext, u: LineUnit, end: Long, now: Long, names: Map<String, String>, colors: Map<String, Int>, showNames: Boolean,
    graphColor: (Int) -> Int = { HaGraphColors.byIndex(ctx.theme, it) },
    themeVar: (String, () -> Int) -> Int? = { _, fallback -> fallback() },
    state: (String) -> EntityState? = { ctx.store[it] },
): List<Pair<LineEntity, List<HistorySeries>>> {
    val colorIndex = intArrayOf(0)
    return u.data.map { e ->
        e to HaHistoryLines.series(e, end.toDouble(), now.toDouble(), names[e.entityId] ?: e.name, colors[e.entityId], showNames, ctx.theme, colorIndex, state(e.entityId), graphColor, themeVar)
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

/** ECharts' `LineView` defaults `areaStyle.opacity` to 0.7, multiplying any alpha already in `areaStyle.color`. */
internal fun areaStyleColor(color: Int, colorAlpha: Int): Int =
    Color.argb(Math.round(colorAlpha * ECHARTS_AREA_OPACITY), Color.red(color), Color.green(color), Color.blue(color))

private const val ECHARTS_AREA_OPACITY = 0.7f

/** `_getDefaultHeight`: half the chart's width, at least 200, at most `--chart-max-height` (350). */
internal fun defaultHistoryChartHeight(widthCss: Double): Float = min(max(widthCss.toFloat() / 2f, 200f), 350f)
