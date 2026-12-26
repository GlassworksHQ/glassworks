/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Path
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min

/**
 * The time ECharts snaps a tap at [time] to: the nearest any of the series has a point at, the earlier of two as near
 * (`buildPayloadsBySeries`, axisTrigger.ts). Null without a point.
 */
internal fun nearestTime(series: List<DoubleArray>, time: Double): Double? {
    var best: Double? = null
    for (xs in series) for (x in xs) {
        val b = best
        val far = abs(x - time)
        if (!x.isNaN() && (b == null || far < abs(b - time) || far == abs(b - time) && x < b)) best = x
    }
    return best
}

/** The first number a series has at exactly [time]; NaN for none. */
private fun valueAt(xs: DoubleArray, ys: DoubleArray, time: Double): Double {
    for (i in xs.indices) if (xs[i] == time && !ys[i].isNaN()) return ys[i]
    return Double.NaN
}

/**
 * ECharts' axis pointer: a dashed line in the theme's info color at [time], over a dot on each of [points]' values, whose
 * lines are brighter. For the point outside an end of the plot ([inWindow]) it's under the [finger], without a dot
 * (`processOnAxis`, axisTrigger.ts). The line [under] the finger is brighter as well.
 */
private fun line(
    scene: ChartScene, time: Double, finger: Float, theme: ResolvedTheme, points: List<Pair<Int, Double>> = emptyList(), dots: Boolean = false,
    under: Int? = null,
): ChartScene {
    val over = ChartScene()
    over.lit = (points.map { it.first } + listOfNotNull(under)).toSet()
    val plot = scene.plot ?: return over
    val own = scene.xOf(time)
    val outside = own < plot.left - 0.5f || own > plot.right + 0.5f
    val x = if (outside) finger else own
    for ((color, value) in if (dots && !outside) points else emptyList()) {
        val y = scene.yOf?.invoke(value)?.toFloat() ?: continue
        // As ECharts, none for a value past the axis' own end (`_clipShapeForSymbol`).
        if (y < plot.top - 0.1f || y > plot.bottom + 0.1f) continue
        over.fill(ChartScene.Fill(Path().apply { addCircle(x, y, POINT, Path.Direction.CW) }, over.lift(color), null))
    }
    val at = ECharts.subPixel(x.toDouble(), 1f)
    over.stroke(ChartScene.Stroke(Path().apply { moveTo(at, plot.top); lineTo(at, plot.bottom) }, theme.color("info-color"), 1f, null, floatArrayOf(4f, 2f)))
    return over
}

/** This line's color for its point at [time]: a statistic's is half as strong, as the line is there (`visualMap`). */
private fun ChartLine.colorAt(time: Double): Int = if (time < fadedBefore) CardSurface.withAlpha(color, 0.5f) else color

/** `symbolSize: 1`, three times as big under a finger, from the middle out. */
private const val POINT = 3f

private fun ChartScene.inPlot(x: Float, y: Float): Boolean = plot?.let { x >= it.left && x <= it.right && y >= it.top && y <= it.bottom } == true

/** A line of words without a dot. */
private fun plain(text: String) = ChartTip.Row(null, text, null)

private fun time(ms: Double) = HaFormat.formatDateTimeWithSeconds(ms.toLong())

/**
 * A history line chart's (`state-history-chart-line.ts`, `_renderTooltip`): every series, at the time of the nearest point.
 * ECharts knows only the points the chart has room for, so that's one of those. A series without one at that time says its
 * last number before it, of all it has.
 */
internal class HistoryLineWords(private val ctx: VitroCardContext, private val unit: LineUnit, private val spec: LineChartSpec) : ChartTapWords {
    override fun at(scene: ChartScene, x: Float, y: Float): ChartTapWords.Tapped? {
        if (!scene.inPlot(x, y)) return null
        val said = spec.linesShown().filter { it.history != null }
        val time = nearestTime(said.map { it.xs }, scene.timeAt(x)) ?: return null
        val rows = said.flatMap { rows(it, time) }
        if (rows.isEmpty()) return null
        val points = said.map { it.colorAt(time) to valueAt(it.xs, it.ys, time) }.filter { !it.second.isNaN() }
        val marks = line(scene, time, x, ctx.theme, points, dots = true, under = scene.alsoUnder(x, y, spec.linesShown().map { it.color }, points.map { it.first }))
        return ChartTapWords.Tapped(ChartTip(listOf(ChartTip.Part(null, listOf(plain(time(time))) + rows))), marks, level = false)
    }

    private fun rows(drawn: ChartLine, time: Double): List<ChartTip.Row> {
        val history = drawn.history ?: return emptyList()
        val (at, value) = valueAt(drawn.xs, drawn.ys, time).takeIf { !it.isNaN() }?.let { time to it } ?: history.before(time) ?: return emptyList()
        val entity = history.entity
        val words = words(entity.entityId, VisibilityCondition.jsNumber(value))
        // The last number before is told for a series without a point at this time: `dataset.color`, never faded.
        val color = if (at == time) drawn.colorAt(time) else drawn.color
        val row = if (history.name.isEmpty()) ChartTip.Row(color, words, null) else ChartTip.Row(color, history.name, words)
        if (entity.statistics.isNullOrEmpty()) return listOf(row)
        val first = entity.states.firstOrNull()?.lastChanged
        val source = if (first == null || at < first) HaText.ui("ui.components.history_charts.source_stats") else HaText.ui("ui.components.history_charts.source_history")
        return listOf(row, plain("\u00A0".repeat(5) + source))
    }

    /** `formatEntityState` with the point's value for its state; an entity that's gone has its chart's unit. */
    private fun words(id: String, value: String): String =
        ctx.store[id]?.copy(state = value)?.plainState()
            ?: HaFormat.formatNumberWithUnit(value, unit.unit.trim(), options = HaFormat.numberOptions(null, null, HaDisplay.displayPrecision(id)))
}

/**
 * A timeline's (`state-history-chart-timeline.ts`, `_renderTooltip`): the bar that's tapped, its start, its end and how long
 * it is. A tap on a row's name opens its entity (`_handleChartClick`).
 */
internal class TimelineWords(
    private val ctx: VitroCardContext, private val rows: List<TimelineRow>, private val bars: TimelineBars,
    private val names: Map<String, String> = emptyMap(), private val showNames: Boolean = true, private val insideLabels: Boolean = false,
) : ChartTapWords {
    private fun name(row: TimelineRow) = if (showNames) names[row.entityId] ?: row.name else ""

    /** The row at [y], and how far that is from its bar's middle. */
    private fun rowAt(scene: ChartScene, y: Float): Pair<Int, Float>? {
        val plot = scene.plot ?: return null
        if (rows.isEmpty() || y < plot.top || y > plot.bottom) return null
        val band = plot.height() / rows.size
        val i = min(floor((y - plot.top) / band).toInt(), rows.size - 1)
        return i to y - (plot.top + band * (i + 0.5f))
    }

    override fun at(scene: ChartScene, x: Float, y: Float): ChartTapWords.Tapped? {
        if (!scene.inPlot(x, y)) return null
        val (i, off) = rowAt(scene, y)?.takeIf { abs(it.second) <= BAR / 2 } ?: return null
        val time = scene.timeAt(x)
        val bar = bars.shown.getOrNull(i)?.lastOrNull { time >= it.start && time <= it.end } ?: return null
        val said = listOf(
            ChartTip.Row(bar.color, bar.label, null, tight = true), plain(time(bar.start)), plain(time(bar.end)),
            plain("${HaText.ui("ui.components.history_charts.duration")}: ${ButtonCardText.duration(bar.end - bar.start)}"),
        )
        val marks = if (HaRelease.has(HaChange.TIMELINE_TAP_LINE, ctx.haConfig())) line(scene, time, x, ctx.theme) else ChartScene()
        marks.litBar = scene.rects.lastOrNull { x >= it.rect.left && x <= it.rect.right && y >= it.rect.top && y <= it.rect.bottom }
        return ChartTapWords.Tapped(ChartTip(listOf(ChartTip.Part(name(rows[i]).ifEmpty { null }, said))), marks, level = true)
    }

    /** What each row says at the end of what shows: now, unless it's zoomed. */
    override fun last(scene: ChartScene): ChartTapWords.Tapped? {
        val end = scene.from + scene.span
        val said = rows.indices.mapNotNull { i ->
            val bar = bars.shown.getOrNull(i)?.lastOrNull { it.start <= end && it.end >= scene.from } ?: return@mapNotNull null
            name(rows[i]).let { if (it.isEmpty()) ChartTip.Row(bar.color, bar.label, null) else ChartTip.Row(bar.color, it, bar.label) }
        }
        return if (said.isEmpty()) null else ChartTapWords.Tapped(ChartTip(listOf(ChartTip.Part(null, said))), ChartScene(), level = true)
    }

    override fun entityAt(scene: ChartScene, x: Float, y: Float): String? {
        if (!showNames) return null
        val plot = scene.plot ?: return null
        val (i, off) = rowAt(scene, y) ?: return null
        val rtl = pageRtl()
        val wide = ChartView.width(name(rows[i]))
        if (insideLabels) {
            // Under its bar, from the plot's start: the page's own side.
            val from = if (rtl) plot.right - x else x - plot.left
            return rows[i].entityId.takeIf { off > BAR / 2 && from >= 0f && from <= wide + ROUND_NAME }
        }
        // Beside its bar, up against the plot, and cut where the column ends.
        val from = if (rtl) x - plot.right else plot.left - x
        return rows[i].entityId.takeIf { from > 0f && from <= wide + 2 * ROUND_NAME }
    }

    private companion object {
        const val BAR = 20f

        /** A name's letters are 12 px high: a finger has its whole row, and this much past its ends. */
        const val ROUND_NAME = 8f
    }
}

/** A statistics chart's (`statistics-chart.ts`, `_renderTooltip`): the series with a point at the nearest time. */
internal class StatisticsWords(private val ctx: VitroCardContext, private val out: StatisticsChartData.Prepared, private val zoom: ChartZoom = ChartZoom.WHOLE) : ChartTapWords {
    private val input = out.input

    /** A series as it's drawn: its points and its dot's color. */
    private class Drawn(val xs: DoubleArray, val ys: DoubleArray, val color: Int)

    override fun at(scene: ChartScene, x: Float, y: Float): ChartTapWords.Tapped? {
        if (!scene.inPlot(x, y)) return null
        val drawn = out.bars?.shown(zoom)?.map { Drawn(it.xs, it.ys, it.fill) } ?: out.spec(0f, zoom).linesShown().map { Drawn(it.xs, it.ys, it.color) }
        val time = nearestTime(drawn.map { it.xs }, scene.timeAt(x)) ?: return null
        val rows = ArrayList<ChartTip.Row>()
        val points = ArrayList<Pair<Int, Double>>()
        drawn.zip(out.made).forEach { (d, made) ->
            val value = valueAt(d.xs, d.ys, time)
            if (value.isNaN()) return@forEach
            val (id, type) = made
            if (out.bars == null) points += d.color to value
            // Only the first says when.
            if (rows.isEmpty()) rows += plain(if (out.bars == null) time(time) else period(id, time))
            rows += ChartTip.Row(d.color, seriesName(id, type), words(id, value), ltr = true)
        }
        if (rows.isEmpty()) return null
        val under = if (out.bars == null) scene.alsoUnder(x, y, drawn.map { it.color }, points.map { it.first }) else null
        return ChartTapWords.Tapped(ChartTip(listOf(ChartTip.Part(null, rows))), line(scene, time, x, ctx.theme, points, under = under), level = false)
    }

    private fun seriesName(id: String, type: String): String {
        val of = StatisticsGraphCardView.typeName(type)
        val name = input.names[id] ?: id
        return if (name.isEmpty()) of else "$name ($of)"
    }

    private fun words(id: String, value: Double): String {
        val s = ctx.store[id]
        val options = HaFormat.numberOptions(s?.state, s?.attributes?.get("step"), HaDisplay.displayPrecision(id)) ?: HaFormat.NumberOptions(maximumFractionDigits = 2)
        return HaFormat.formatNumberWithUnit(VisibilityCondition.jsNumber(value), input.unit, options = options)
    }

    /** When the bar at [time] is from and to: the days, or for a day its date, and for less the times. */
    private fun period(id: String, time: Double): String {
        val rows = input.result.optJSONArray(id)
        var span: Pair<Long, Long>? = null
        for (i in 0 until (rows?.length() ?: 0)) {
            val row = rows!!.optJSONObject(i) ?: continue
            val start = StatisticsGraphCardView.rowTime(row.opt("start")) ?: continue
            val end = StatisticsGraphCardView.rowTime(row.opt("end")) ?: continue
            if (input.barTime(start, end) == time) { span = start.toLong() to end.toLong(); break }
        }
        val (start, end) = span ?: return time(time)
        return when (input.period) {
            "day" -> HaFormat.formatDate(start)
            "week", "month", "year" -> "${HaFormat.formatDate(start)} \u2013 ${HaFormat.formatDate(end)}"
            else -> "${HaFormat.formatDateTimeWithSeconds(start)} \u2013 ${HaFormat.formatTimeWithSeconds(end)}"
        }
    }
}
