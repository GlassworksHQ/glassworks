/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * The labels' places follow Apache ECharts 6.1.0 (https://github.com/apache/echarts), Copyright 2017-2026 The Apache
 * Software Foundation, under the Apache License 2.0 (LICENSES/Apache-2.0.txt): `src/label/labelLayoutHelper.ts`,
 * `src/component/axis/AxisBuilder.ts` and `src/coord/cartesian/Grid.ts`. Changed: ported to Kotlin, and only what Home
 * Assistant's line and timeline charts use.
 */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The boxes ECharts 6 lays a 12 px axis label out in (CSS px). Its outer bounds (`outerBoundsMode: 'auto'`) keep every
 * box inside the chart, moving the grid in when one would leave it.
 */
internal object ChartText {
    /**
     * A 12 px label's box height: value and time labels and the axis name. zrender's line height is the canvas' width
     * of "国" in the label's font (`getLineHeight`, zrender 6.1.0 `src/contain/text.ts`), which GeckoView on Android
     * draws from Noto Sans CJK, one em: 12 px. (Desktop Chromium's fallback font measured 12.252.) The device run's
     * history graphs show it: HA's grid ends 8 + 12 = 20 px above the chart's bottom, not 20.25.
     */
    const val LABEL_H = 12f
    /** The axis name's box. */
    const val NAME_H = LABEL_H
    /** A time label's box below the axis. */
    const val X_LABEL_H = LABEL_H
    /** A label's box is its text plus this much on the left and the right. */
    const val LABEL_PAD_X = 3f
    /** ECharts' outerBoundsClampWidth keeps at least 25% of the configured plot width. */
    const val MIN_PLOT_FRACTION = 0.25f
    /**
     * The axis name moves up off the top value label it would overlap, until the two boxes overlap by no more than
     * ECharts' touch threshold (0.05 px for each box).
     */
    const val NAME_OVERLAP = 0.1f
}

/** One line series of a chart: points (ms, value; NaN breaks the line), its color and how it's drawn. */
class ChartLine(
    val xs: DoubleArray, val ys: DoubleArray, val color: Int,
    val width: Float = 1.5f, val step: Boolean = false, val smooth: Double = 0.0,
    /** A band: the area down to this other line, filled with [areaColor]. */
    val bandBottom: ChartLine? = null, val areaColor: Int = 0,
    /** An area down to the value axis' origin (ECharts' `areaStyle` with `origin: auto`), filled with [areaColor]. */
    val areaToOrigin: Boolean = false,
    /** Drawn at half opacity before this time (ms): the part of a history from its long-term statistics; NaN for none. */
    val fadedBefore: Double = Double.NaN,
)

private fun theme(ctx: VitroCardContext) = ctx.theme

/**
 * The time labels under a chart, after ECharts' overlap hiding (`hideOverlap`: higher level first, then in order).
 *
 * ECharts 6 lays an axis' labels out twice when the grid's outer bounds move it (`layOutGridByOuterBounds`): an
 * estimate over the grid as configured, [estimateXOf], then the final layout over the grid that fits the labels,
 * [xOf]. The final pass takes the labels the estimate hid first (`suggestIgnore`), then the rest by level, so where
 * two labels overlap in both passes, the one the estimate dropped is the one drawn: a month's first day loses to the
 * next tick (`AxisBuilder.updateAxisLabelChangableProps`, `labelLayoutHelper.hideOverlap`). Null when the grid doesn't
 * move, where the estimate stands.
 */
internal fun timeLabels(
    ticks: List<TimeAxis.TimeTick>, xOf: (Long) -> Double, minutes: Double, y: Float, color: Int,
    estimateXOf: ((Long) -> Double)? = null, period: String? = null,
): List<ChartScene.Text> = timeLabelTexts(timeLabelLayout(ticks, xOf, minutes, estimateXOf, period), y, color)

/** The texts of time labels [timeLabelLayout] placed, centered on [y]. */
internal fun timeLabelTexts(labels: List<TimeLabel>, y: Float, color: Int): List<ChartScene.Text> = labels.map {
    ChartScene.Text(it.text, it.x.toFloat(), y, Paint.Align.CENTER, color, it.bold)
}

/** A time label ECharts draws: its tick, text, text width (CSS px, unrounded) and center. */
internal class TimeLabel(val tick: TimeAxis.TimeTick, val text: String, val bold: Boolean, val w: Float) {
    var x = 0.0
    /** Its box: the text plus axisLabel's textMargin, 3 px on each side. */
    val left get() = x - w / 2 - ChartText.LABEL_PAD_X
    val right get() = x + w / 2 + ChartText.LABEL_PAD_X
}

/** [timeLabels]' labels, in order along the axis. */
internal fun timeLabelLayout(
    ticks: List<TimeAxis.TimeTick>, xOf: (Long) -> Double, minutes: Double,
    estimateXOf: ((Long) -> Double)? = null, period: String? = null,
): List<TimeLabel> = placeTimeLabels(timeLabelsOf(ticks, minutes, period), xOf, estimateXOf)

/** The label of each of [ticks], not placed yet: writing and measuring them costs far more than placing them. */
internal fun timeLabelsOf(ticks: List<TimeAxis.TimeTick>, minutes: Double, period: String? = null): List<TimeLabel> = ticks.map {
    val (text, bold) = HaChartFormat.timeLabel(it.value, minutes, period)
    TimeLabel(it, text, bold, ChartView.width(text, 12f, bold))
}

/** The ones of [labels] that show, moved to their places: what an earlier call for the same [labels] gave moves too. */
internal fun placeTimeLabels(labels: List<TimeLabel>, xOf: (Long) -> Double, estimateXOf: ((Long) -> Double)? = null): List<TimeLabel> {
    // labelIntersect, with a touch threshold on each box.
    fun overlap(a: TimeLabel, b: TimeLabel, touch: Double) = a.left + touch <= b.right - touch && b.left + touch <= a.right - touch

    /**
     * One pass over the labels where [at] puts them, [ignored] the ones the pass before it dropped: `fixMinMaxLabelShow` first
     * (the axis' first and last label go when they aren't on a nice time, or were dropped before, or touch the next one),
     * then `hideOverlap` over the rest.
     */
    fun pass(at: (Long) -> Double, ignored: Set<TimeLabel>): Set<TimeLabel> {
        for (l in labels) l.x = at(l.tick.value)
        val gone = HashSet<TimeLabel>()
        fun outmost(out: TimeLabel?, inner: TimeLabel?) {
            if (out == null || inner == null) return
            if (out.tick.notNice || out in ignored) gone += out
            else if (inner in ignored) gone += inner
            else if (out !in gone && inner !in gone && overlap(out, inner, 0.1)) gone += out
        }
        outmost(labels.getOrNull(0), labels.getOrNull(1))
        outmost(labels.getOrNull(labels.size - 1), labels.getOrNull(labels.size - 2))
        val shown = LinkedHashSet<TimeLabel>()
        for (l in labels.filter { it !in gone && !it.tick.notNice }.sortedWith(compareByDescending<TimeLabel> { it in ignored }.thenByDescending { it.tick.level })) {
            if (shown.none { overlap(l, it, 0.05) }) shown += l
        }
        return shown
    }
    var shown = pass(estimateXOf ?: xOf, emptySet())
    if (estimateXOf != null) shown = pass(xOf, labels.toSet() - shown)
    return shown.sortedBy { it.x }
}

/**
 * What ECharts keeps of a line series once its `dataZoom` filters it: the points whose time is inside [lo]..[hi], the
 * axis' window. A history graph's long-term statistics before its window (an hourly mean ending at 10:00 for a window
 * from 10:08) are dropped, and the line starts at the window's first state, with no step at the plot's edge. A band's
 * bottom edge keeps the same rows.
 *
 * With [edges], a zoomed chart's: the nearest point outside each end stays too, so the line reaches both sides
 * (`boundaryFilter`, HA's `src/resources/echarts/axis-proxy-patch.ts`; read off its own page, #3783).
 */
internal fun ChartLine.inWindow(lo: Double, hi: Double, edges: Boolean = false): ChartLine {
    val before = if (edges) xs.indexOfLast { it < lo } else -1
    val after = if (edges) xs.indexOfFirst { it > hi } else -1
    // Plain arrays: a zoom goes through every point of every chart for each frame.
    val keep = IntArray(xs.size)
    var kept = 0
    for (i in xs.indices) if (i == before || i == after || xs[i] >= lo && xs[i] <= hi) keep[kept++] = i
    if (kept == xs.size) return this
    fun DoubleArray.pick() = DoubleArray(kept) { this[keep[it]] }
    val band = bandBottom?.takeIf { it.xs.size == xs.size }?.let { b ->
        ChartLine(b.xs.pick(), b.ys.pick(), b.color, b.width, b.step, b.smooth, null, b.areaColor, b.areaToOrigin)
    }
    return ChartLine(xs.pick(), ys.pick(), color, width, step, smooth, band ?: bandBottom, areaColor, areaToOrigin, fadedBefore)
}

/** [LineChartSpec.lines] as its window keeps them ([inWindow]). */
internal fun LineChartSpec.linesShown(): List<ChartLine> =
    if (zoom.isZoomed) zoom.times(xMin, xMax).let { (lo, hi) -> lines.map { it.inWindow(lo, hi, edges = true) } }
    else lines.map { it.inWindow(windowStart.toDouble(), xMax.toDouble()) }

/** The value axis' data extent: the values of [lines], the points the time window keeps. */
private fun extentOf(lines: List<ChartLine>): Pair<Double, Double> {
    var min = Double.POSITIVE_INFINITY
    var max = Double.NEGATIVE_INFINITY
    for (l in lines) for (v in l.ys) {
        if (v.isNaN()) continue
        if (v < min) min = v
        if (v > max) max = v
    }
    return min to max
}

/**
 * A line chart as `state-history-chart-line` and `statistics-chart` set ECharts up: a time x axis with split
 * lines (no axis line), a value y axis with HA's bounds, ticks and labels, the unit as the axis name, and the lines
 * clipped to the grid. [containLabel] lays the grid out like `statistics-chart` (labels inside a 15/1/1/0 rect,
 * with the y axis line), else like the history graph (`grid` 15/yWidth/1/20 inside ECharts 6's outer bounds).
 */
class LineChartSpec(
    val lines: List<ChartLine>,
    val xMin: Long, val xMax: Long,
    val unit: String?,
    val heightCss: Float,
    val containLabel: Boolean,
    val minYAxis: Double? = null,
    val maxYAxis: Double? = null,
    /** The y-axis width shared by the charts of one card (`paddingYAxis`). */
    val paddingYAxis: Float = 0f,
    /** The axis' own `minInterval` (a monthly period's), when it isn't `ha-chart-base`'s for its span ([TimeAxis.minInterval]). */
    val minInterval: Long? = null,
    /** The span the time labels are formatted for (`_minutesDifference`), when it isn't the axis' own. */
    val labelMinutes: Double? = null,
    /** `fit_y_data`: a configured bound widens to take in the data (rounded out to a whole number past 1). */
    val fitYData: Boolean = false,
    /**
     * Where the points ECharts keeps start ([inWindow]): the time axis' start, or a history's own first state when that
     * is earlier ([historyWindowStart]).
     */
    val windowStart: Long = xMin,
    /** Explicit time-axis period (`"month"` for `statistics-graph` `period: month`, `getAxisLabel("month")`). */
    val timeAxisPeriod: String? = null,
    /** The part of the time axis that shows. */
    val zoom: ChartZoom = ChartZoom.WHOLE,
)

object HaLineChart {
    /** The y labels and the width `_formatYAxisLabel` reports for them (`measureTextWidth + 5`, at least 25; 0 with none). */
    fun yAxis(spec: LineChartSpec, measure: (String) -> Float = { ChartView.measure(it) }): Triple<ECharts.ValueScale, List<String>, Float> =
        yAxis(spec, spec.linesShown(), measure)

    private fun yAxis(spec: LineChartSpec, lines: List<ChartLine>, measure: (String) -> Float = { ChartView.measure(it) }): Triple<ECharts.ValueScale, List<String>, Float> {
        val (dMin, dMax) = extentOf(lines)
        // fit_y_data: min(roundYAxis(min, floor), min_y_axis) and max(roundYAxis(max, ceil), max_y_axis), as HA's charts do.
        fun roundY(v: Double, f: (Double) -> Double) = if (kotlin.math.abs(v) < 1) v else f(v)
        val cfgMin = spec.minYAxis?.let { m -> if (spec.fitYData && dMin.isFinite()) min(roundY(dMin, ::floor), m) else m }
        val cfgMax = spec.maxYAxis?.let { m -> if (spec.fitYData && dMax.isFinite()) max(roundY(dMax, ::ceil), m) else m }
        val bounds = HaYBounds.of(dMin, dMax, spec.unit, false, cfgMin, cfgMax)
        val scale = when {
            dMin.isFinite() -> ECharts.valueScale(dMin, dMax, bounds.fixMin, bounds.fixMax, 0.02)
            // Not one number: the axis is blank (scaleRawExtentInfo's `isBlank`: no ticks, labels or split lines, #3759)
            // unless both its ends are given.
            bounds.fixMin != null && bounds.fixMax != null -> ECharts.valueScale(bounds.fixMin, bounds.fixMax, bounds.fixMin, bounds.fixMax, 0.02)
            else -> ECharts.ValueScale(0.0, 1.0, emptyList())
        }
        val labels = scale.ticks.map { v -> HaChartFormat.number(v, if (v == 0.0) 0 else bounds.fractionDigits, bounds.fractionDigits) }
        val width = labels.maxOfOrNull { max(measure(it) + 5f, 25f) } ?: 0f
        return Triple(scale, labels, width)
    }

    /**
     * `statistics-chart` with statistics but no series to draw (the rows carry none of the `stat_types` asked for):
     * both axes are blank, so ECharts draws no ticks, labels or split lines, only the value axis' line on the grid as
     * configured (15/1/1/0, nothing to contain) and its name nameGap (2 px) above it.
     */
    fun blankStatisticsScene(unit: String?, widthCss: Float, heightCss: Float, ctx: VitroCardContext): ChartScene {
        val t = theme(ctx)
        val s = ChartScene()
        val grid = RectF(1f, 15f, widthCss - 1f, heightCss)
        val x = ECharts.subPixel(grid.left.toDouble(), 1f)
        s.stroke(ChartScene.Stroke(Path().apply { moveTo(x, grid.top); lineTo(x, grid.bottom) }, t.dividerColor, 1f, null))
        if (!unit.isNullOrBlank()) {
            s.text(ChartScene.Text(unit, grid.left, grid.top - 2f - ChartText.NAME_H / 2, Paint.Align.LEFT, t.primaryTextColor, false, rtl = pageRtl()))
        }
        return s
    }

    /** The chart for [widthCss] x [heightCss] (its spec's height unless a fixed slot sizes it). */
    fun scene(spec: LineChartSpec, widthCss: Float, ctx: VitroCardContext, heightCss: Float = spec.heightCss): ChartScene {
        val t = theme(ctx)
        val s = ChartScene()
        val lines = spec.linesShown()
        val (scale, labels, yWidth) = yAxis(spec, lines)
        // HA's state-history-chart-line mirrors its y-axis and grid margins in RTL (frontend 20261125.5), keeping
        // statistics-chart (containLabel) on the left and leaving the time x-axis running left to right.
        val rtl = !spec.containLabel && pageRtl()
        val hasName = !spec.unit.isNullOrBlank()
        var left: Float
        val top: Float
        var bottom: Float
        var right: Float
        val labelMargin = if (spec.containLabel) 8f else 5f
        // A bound past the data turns the axis over (scaleRawExtentInfo's `tggAxInv`): its end, and with it the name,
        // is at the bottom.
        val inverse = scale.inverse
        // The widest value label's box, which the outer bounds keep inside the chart's outer edge.
        val widest = (labels.maxOfOrNull { ChartView.width(it) } ?: 0f) + ChartText.LABEL_PAD_X
        val valuesWide = if (labels.isEmpty()) 0f else widest + labelMargin
        val rawPad = max(spec.paddingYAxis, yWidth)
        val yPad = max(rawPad, valuesWide)
        if (spec.containLabel) {
            left = 1f + valuesWide
            top = 15f + if (labels.isEmpty()) 0f else ChartText.LABEL_H / 2
            bottom = 8f + ChartText.X_LABEL_H
            right = 1f
        } else {
            // The name's box starts its margin before the axis, and stays inside the chart too.
            left = if (rtl) 1f else max(yPad, if (hasName) ChartText.LABEL_PAD_X else 0f)
            top = if (labels.isEmpty()) 15f else max(15f, ChartText.LABEL_H / 2 + if (hasName && !inverse) ChartText.NAME_H - ChartText.NAME_OVERLAP else 0f)
            bottom = max(20f, 8f + ChartText.X_LABEL_H)
            right = if (rtl) yPad else 1f
        }
        // ECharts' calcNiceForTimeScale expands a zero-span time extent by one day on each side.
        val from = if (spec.xMin == spec.xMax) spec.xMin - ECharts.DAY else spec.xMin
        val to = if (spec.xMin == spec.xMax) spec.xMax + ECharts.DAY else spec.xMax
        val (xMin, xMax) = spec.zoom.axis(from, to)
        val span = (xMax - xMin).toDouble().coerceAtLeast(1.0)
        val minutes = spec.labelMinutes ?: floor((to - from).toDouble().coerceAtLeast(1.0) / 60000.0)
        // Zoomed, the labels are written for the part that shows; the least between two marks stays the whole axis'.
        val labelMinutes = spec.zoom.share * minutes
        val ticks = TimeAxis.timeTicks(xMin, xMax, minInterval = spec.minInterval ?: TimeAxis.minInterval(minutes))
        // The grid as configured, before the outer bounds fit it to the labels: `statistics-chart`'s 15/1/1/0 and
        // `state-history-chart-line`'s 15/yWidth/1/20 (swapped left/right in RTL). The time labels' first layout pass runs over it.
        val rawLeft = if (spec.containLabel || rtl) 1f else rawPad
        val rawRight = if (rtl) rawPad else 1f
        val rawWidth = (widthCss - rawRight) - rawLeft
        fun rawXOf(ms: Double) = rawLeft + (ms - xMin) / span * rawWidth
        // A time label past the outer bounds (the chart's edges; `statistics-chart`'s grid as configured) shrinks the
        // grid on that side by its overflow over its share of the axis, so that it fits once the grid is narrower
        // (layOutGridByOuterBounds' fillMarginOnOneDimension and applyProportion).
        val outerLeft = if (spec.containLabel) rawLeft else 0f
        val outerRight = if (spec.containLabel) widthCss - rawRight else widthCss
        var marginLeft = 0.0
        var marginRight = 0.0
        val timeLabels = timeLabelsOf(ticks, labelMinutes, spec.timeAxisPeriod)
        for (l in placeTimeLabels(timeLabels, { rawXOf(it.toDouble()) })) {
            val p = (l.tick.value - xMin) / span
            var over1 = outerLeft - l.left
            var over2 = l.right - outerRight
            if (over1 > 0 && 1 - p > 1e-4) over1 /= (1 - p)
            if (over2 > 0 && p > 1e-4) over2 /= p
            marginLeft = max(marginLeft, over1)
            marginRight = max(marginRight, over2)
        }
        left = max(left, rawLeft + marginLeft.toFloat())
        right = max(right, rawRight + marginRight.toFloat())
        // HA shares the tick padding between charts. ECharts fits this chart's left-aligned unit
        // separately, after estimating the time labels on the original grid.
        if (rtl && hasName && rawWidth > 0f) {
            right = max(right, ChartView.width(spec.unit) + ChartText.LABEL_PAD_X)
            val inset = (left - rawLeft) + (right - rawRight)
            val limit = rawWidth * (1f - ChartText.MIN_PLOT_FRACTION)
            if (inset > limit) {
                // expandOrShrinkRect divides the available inset between the two sides proportionally.
                left = rawLeft + (left - rawLeft) * limit / inset
                right = rawRight + (right - rawRight) * limit / inset
            }
        }
        // An inverse axis' name sits nameGap (2 px) below the grid, left-aligned at the axis. Where it would overlap a
        // time label (or its own axis' lowest one, below), ECharts moves it on down past that label (resolveAxisNameOverlap), and the history graph's outer
        // bounds then take the grid's bottom up to keep it inside; `statistics-chart` contains only the labels, and
        // its grid never moves a name (`defaultNameMoveOverlap = !containLabel`, Grid.js).
        // The outer bounds take the name where the estimate pass put it, off the labels the grid as configured draws;
        // the name drawn moves off the labels drawn, which a label the estimate drew and the final pass hid doesn't.
        val movesName = inverse && hasName && !spec.containLabel
        val nameMoved = 8f + ChartText.X_LABEL_H - ChartText.NAME_OVERLAP
        fun nameHits(labels: List<TimeLabel>, axisLeft: Float): Boolean {
            val nameRight = axisLeft + ChartView.width(spec.unit!!)
            return labels.any { l -> axisLeft + 0.05 <= l.right - 0.05 && l.left + 0.05 <= nameRight - 0.05 }
        }
        var nameTop = 2f
        if (movesName) {
            val rawAxisX = if (rtl) widthCss - rawRight else rawLeft
            val estimateTop = if (nameHits(placeTimeLabels(timeLabels, { rawXOf(it.toDouble()) }), rawAxisX)) nameMoved else 2f
            bottom = max(bottom, estimateTop + ChartText.NAME_H)
        }
        val grid = RectF(left, top, widthCss - right, max(top, heightCss - bottom))
        s.plotted(grid, xMin.toDouble(), span)
        val rawTop = 15f
        val rawBottom = if (spec.containLabel) 0f else 20f
        val gridMoved = left != rawLeft || right != rawRight || top != rawTop || bottom != rawBottom
        fun xOf(ms: Double) = grid.left + (ms - xMin) / span * grid.width()
        val vSpan = (scale.max - scale.min).takeIf { it != 0.0 } ?: 1.0
        fun yOf(v: Double) = if (inverse) grid.top + (v - scale.min) / vSpan * grid.height() else grid.bottom - (v - scale.min) / vSpan * grid.height()
        s.yOf = ::yOf
        val divider = t.dividerColor
        // Split lines, axis ticks and the axis line are 1 px lines ECharts snaps to the half pixel (subPixelOptimizeLine).
        fun snap(p: Double) = ECharts.subPixel(p, 1f)

        // Split lines: horizontal at the value ticks, vertical at the time ticks (extent ends included).
        val grids = Path()
        for (v in scale.ticks) { val y = snap(yOf(v)); grids.moveTo(grid.left, y); grids.lineTo(grid.right, y) }
        for (tk in ticks) { val x = snap(xOf(tk.value.toDouble())); grids.moveTo(x, grid.top); grids.lineTo(x, grid.bottom) }
        s.stroke(ChartScene.Stroke(grids, divider, 1f, null))
        // fixMinMaxLabelShow: the first and the last value label give way to their neighbour when the two overlap.
        val hidden = HashSet<Int>()
        val n = scale.ticks.size
        fun close(a: Int, b: Int) = kotlin.math.abs(yOf(scale.ticks[a]) - yOf(scale.ticks[b])) < ChartText.LABEL_H - 0.2
        if (n >= 2 && close(0, 1)) hidden += 0
        if (n >= 2 && close(n - 1, n - 2)) hidden += n - 1
        val estimate: ((Long) -> Double)? = if (gridMoved) { ms -> rawXOf(ms.toDouble()) } else null
        val timeShown = placeTimeLabels(timeLabels, { xOf(it.toDouble()) }, estimate)
        val finalAxisX = if (rtl) grid.right else grid.left
        if (movesName) {
            if (nameHits(timeShown, finalAxisX)) nameTop = nameMoved
            // Off the axis' own labels too: the lowest one drawn can reach past the grid (#4068).
            val lowest = scale.ticks.indices.filter { it !in hidden }.maxOfOrNull { yOf(scale.ticks[it]) }
            if (lowest != null) nameTop = max(nameTop, lowest.toFloat() + ChartText.LABEL_H / 2 - ChartText.NAME_OVERLAP - grid.bottom)
        }
        // Axis ticks, 5 px outward: the value axis' on the left (right in RTL), the time axis' below. Only under a label drawn: ECharts
        // hides the tick of every label its overlap rules hid (syncLabelIgnoreToMajorTicks), the extent's ends included.
        // Place each value label with its tick on the final grid. Carry the finished labels across the
        // series loops below, where #1333 lost the margin before the labels were positioned.
        val tickPath = Path()
        val valueLabels = ArrayList<ChartScene.Text>(n)
        val tickLeft = if (rtl) grid.right else grid.left - 5f
        val labelX = finalAxisX + if (rtl) labelMargin else -labelMargin
        val labelAlign = if (rtl) Paint.Align.LEFT else Paint.Align.RIGHT
        val text = t.primaryTextColor
        scale.ticks.forEachIndexed { i, v ->
            if (i in hidden) return@forEachIndexed
            val cy = yOf(v)
            val y = snap(cy)
            tickPath.moveTo(tickLeft, y)
            tickPath.lineTo(tickLeft + 5f, y)
            valueLabels += ChartScene.Text(labels[i], labelX, cy.toFloat(), labelAlign, text, false)
        }
        for (l in timeShown) { val x = snap(xOf(l.tick.value.toDouble())); tickPath.moveTo(x, grid.bottom); tickPath.lineTo(x, grid.bottom + 5f) }
        s.stroke(ChartScene.Stroke(tickPath, divider, 1f, null))
        if (spec.containLabel) {
            val x = snap(grid.left.toDouble())
            s.stroke(ChartScene.Stroke(Path().apply { moveTo(x, grid.top); lineTo(x, grid.bottom) }, divider, 1f, null))
        }

        // The series, clipped to the grid as ECharts clips a line series (createGridClipPath): all area fills (ECharts
        // LineView's `_polygon`, z2 = 0) under all line strokes (`_polyline`, z2 = 10), each in series order.
        val strokes = ArrayList<ChartScene.Stroke>()
        for (l in lines) {
            val clip = ECharts.lineClip(grid, l.width)
            val xs = DoubleArray(l.xs.size) { xOf(l.xs[it]) }
            val ys = DoubleArray(l.ys.size) { if (l.ys[it].isNaN()) Double.NaN else yOf(l.ys[it]) }
            val (px, py) = if (l.step) ECharts.stepEnd(xs, ys) else xs to ys
            val b = l.bandBottom
            if (b != null && b.xs.size == l.xs.size) {
                val bx = DoubleArray(b.xs.size) { xOf(b.xs[it]) }
                val by = DoubleArray(b.ys.size) { if (b.ys[it].isNaN()) Double.NaN else yOf(b.ys[it]) }
                // One closed area per run of points both edges have: a gap in the statistics stays unfilled.
                val area = ChartPen(Path(), ctx.dp)
                var i = 0
                while (i < px.size) {
                    while (i < px.size && (py[i].isNaN() || by[i].isNaN())) i++
                    val from = i
                    while (i < px.size && !py[i].isNaN() && !by[i].isNaN()) i++
                    if (i - from < 1) continue
                    ECharts.polyline(px.copyOfRange(from, i), py.copyOfRange(from, i), l.smooth, area)
                    ECharts.polyline(bx.copyOfRange(from, i), by.copyOfRange(from, i), b.smooth, area, reverse = true, continuePath = true)
                    area.close()
                }
                s.fill(ChartScene.Fill(area.path, l.areaColor, clip))
            }
            if (l.areaToOrigin) {
                // getValueStart: the axis' start when it's all positive, its end when all negative, else zero.
                val origin = yOf(if (scale.min > 0) scale.min else if (scale.max < 0) scale.max else 0.0).toFloat()
                // One closed area per run of points: a null ends it.
                val area = ChartPen(Path(), ctx.dp)
                var i = 0
                while (i < px.size) {
                    while (i < px.size && (py[i].isNaN() || px[i].isNaN())) i++
                    val from = i
                    while (i < px.size && !py[i].isNaN() && !px[i].isNaN()) i++
                    if (i - from < 1) continue
                    ECharts.polyline(px.copyOfRange(from, i), py.copyOfRange(from, i), l.smooth, area)
                    area.lineTo(px[i - 1].toFloat(), origin)
                    area.lineTo(px[from].toFloat(), origin)
                    area.close()
                }
                s.fill(ChartScene.Fill(area.path, l.areaColor, clip))
            }
            if (l.width > 0f) {
                val line = ChartPen(Path(), ctx.dp)
                ECharts.polyline(px, py, l.smooth, line)
                line.finish()
                val x = xOf(l.fadedBefore).toFloat()
                if (x.isNaN() || x <= clip.left) {
                    strokes += ChartScene.Stroke(line.path, l.color, l.width, clip)
                } else {
                    // HA's `visualMap` colors the line in two pieces, cut where the entity's first state is.
                    val cut = minOf(x, clip.right)
                    strokes += ChartScene.Stroke(line.path, CardSurface.withAlpha(l.color, 0.5f), l.width, RectF(clip.left, clip.top, cut, clip.bottom))
                    if (cut < clip.right) strokes += ChartScene.Stroke(line.path, l.color, l.width, RectF(cut, clip.top, clip.right, clip.bottom))
                }
            }
        }
        for (st in strokes) s.stroke(st)

        // Keep labels above the series, in value, name and time order.
        for (label in valueLabels) s.text(label)
        if (hasName) {
            // The name sits on top of the top label (ECharts moves it off the label it would overlap), or under an
            // inverse axis' bottom. `statistics-chart`'s grid contains its labels and moves no name: there the name's
            // box ends nameGap (2 px) above the grid, over the top label's box. So it does where there are no labels.
            val nameY = if (inverse) grid.bottom + nameTop + ChartText.NAME_H / 2
                else if (spec.containLabel || labels.isEmpty()) grid.top - 2f - ChartText.NAME_H / 2
                else grid.top - ChartText.LABEL_H / 2 + ChartText.NAME_OVERLAP - ChartText.NAME_H / 2
            // The page's paragraph, as ECharts' canvas inherits it: `°C` reads `C°` in Hebrew (#3222).
            s.text(ChartScene.Text(spec.unit, finalAxisX, nameY, Paint.Align.LEFT, text, false, rtl = pageRtl()))
        }
        for (lbl in timeLabelTexts(timeShown, grid.bottom + 8f + ChartText.X_LABEL_H / 2, text)) s.text(lbl)
        return s
    }
}

/**
 * `state-history-chart-timeline`: one 20 px bar row per entity, 30 px apart, its name on the left, the states as
 * colored rectangles with their label when it fits, and the time axis below with ticks but no split lines.
 *
 * With `inside-labels` (the history panel, a history graph card's `label_position: below`) each row is 64 px and its
 * name sits in the plot under its bar instead ([INSIDE_ROW_HEIGHT]): no name column, so the chart takes only the y-axis
 * width the line charts share.
 */
object HaTimelineChart {
    const val ROW_HEIGHT = 30f
    /** `ROW_HEIGHT_INSIDE_LABELS`: a row whose name is drawn under its bar. */
    const val INSIDE_ROW_HEIGHT = 64f
    const val GRID_BOTTOM = 30f
    /**
     * Inside names sit 18 px below the row center. HA pads the left by 2 px in LTR and aligns the name
     * flush with the plot's right edge in RTL.
     */
    private const val INSIDE_PAD_TOP = 18f
    private const val INSIDE_PAD_LEFT = 2f

    /**
     * `labelWidth`: each name's width + 5, at most 105 in a [narrow] card and 185 in a wider one; none when names are
     * hidden (`show_names`) or drawn inside the plot, which reports no width to share.
     */
    fun labelWidth(
        rows: List<TimelineRow>, names: Map<String, String>, showNames: Boolean = true, insideLabels: Boolean = false, narrow: Boolean = true,
    ): Float = if (!showNames || insideLabels) 0f else
        rows.maxOfOrNull { r -> min(ChartView.measure(names[r.entityId] ?: r.name) + 5f, if (narrow) 105f else 185f) } ?: 0f

    /**
     * [name] in [room] px, as ECharts' `overflow: "truncate"` cuts it (zrender's `truncateSingleLine`): "..." of three dots
     * after what two guesses at the length leave, so it can stop a letter early.
     */
    internal fun truncated(name: String, room: Float): String {
        val container = max(0f, room - 1f)
        if (ChartView.width(name) <= container) return name
        val dots = "...".takeIf { ChartView.width(it) <= container }.orEmpty()
        val content = container - ChartView.width(dots)
        var line = name
        for (guess in 0..1) {
            val width = ChartView.width(line)
            if (width <= content) break
            val keep = if (guess == 0) {
                var sum = 0f
                var n = 0
                // A letter that isn't ASCII counts as wide as a Chinese one.
                while (n < line.length && sum < content) sum += line[n++].let { if (it.code < 128) ChartView.width(it.toString()) else WIDE_LETTER }
                n
            } else {
                floor(line.length * content / width).toInt()
            }
            line = line.take(keep)
        }
        return line + dots
    }

    private const val WIDE_LETTER = 12f

    /** The chart's height: its rows (64 px each when their names show inside, else 30) and the time axis under them. */
    fun height(rows: Int, insideLabels: Boolean = false, showNames: Boolean = true) =
        rows * (if (insideLabels && showNames) INSIDE_ROW_HEIGHT else ROW_HEIGHT) + GRID_BOTTOM

    fun scene(
        rows: List<TimelineRow>, names: Map<String, String>, start: Long, end: Long, paddingYAxis: Float, widthCss: Float, ctx: VitroCardContext,
        showNames: Boolean = true, insideLabels: Boolean = false, narrow: Boolean = true, zoom: ChartZoom = ChartZoom.WHOLE,
        bars: TimelineBars = TimelineBars(ctx, rows, start, end),
    ): ChartScene {
        val t = theme(ctx)
        val s = ChartScene()
        // HA's state-history-chart-timeline puts the y-axis on the right and swaps grid left/right in RTL (frontend 20261125.5).
        val rtl = pageRtl()
        // Names in the column on the start side: the grid sits inside it. Inside: at the shared y-axis width.
        val sideNames = showNames && !insideLabels
        val labelW = if (sideNames) max(paddingYAxis, labelWidth(rows, names, narrow = narrow)) else paddingYAxis
        val h = height(rows.size, insideLabels, showNames)
        // ECharts' outer bounds: the widest name's box (5 px from the grid, as cut for labelW) stays inside the chart.
        val widest = if (sideNames) rows.maxOfOrNull { r -> ChartView.width(truncated(names[r.entityId] ?: r.name, labelW)) } ?: 0f else 0f
        val whole = (end - start).toDouble().coerceAtLeast(1.0)
        val (xMin, xMax) = zoom.axis(start, end)
        val span = (xMax - xMin).toDouble().coerceAtLeast(1.0)
        val wholeMinutes = floor(whole / 60000.0)
        val minutes = zoom.share * wholeMinutes
        val ticks = TimeAxis.timeTicks(xMin, xMax, minInterval = TimeAxis.minInterval(wholeMinutes))
        // A time label the estimate (the grid as configured: labelW to 1 px from the end, swapped in RTL) draws past the chart's
        // edges takes the grid in on that side by its overflow over its share of the axis (fillMarginOnOneDimension and
        // applyProportion), as in the line chart: a label the final pass hides still counts if the estimate drew it.
        val rawLeft = if (rtl) 1f else labelW
        val rawRight = if (rtl) labelW else 1f
        fun rawXOf(ms: Double) = rawLeft + (ms - xMin) / span * ((widthCss - rawRight) - rawLeft)
        var marginLeft = 0.0
        var marginRight = 0.0
        val timeLabels = timeLabelsOf(ticks, minutes)
        for (l in placeTimeLabels(timeLabels, { rawXOf(it.toDouble()) })) {
            val p = (l.tick.value - xMin) / span
            var over1 = -l.left
            var over2 = l.right - widthCss
            if (over1 > 0 && 1 - p > 1e-4) over1 /= (1 - p)
            if (over2 > 0 && p > 1e-4) over2 /= p
            marginLeft = max(marginLeft, over1)
            marginRight = max(marginRight, over2)
        }
        // ECharts includes the text margin in its outer bounds. A flush right inside label still needs
        // that margin when no line chart shares its y-axis padding.
        val namePad = when {
            sideNames -> max(labelW, widest + ChartText.LABEL_PAD_X + 5f)
            rtl && showNames && rows.isNotEmpty() -> max(labelW, ChartText.LABEL_PAD_X)
            else -> labelW
        }
        val left = max(if (rtl) 1f else namePad, rawLeft + marginLeft.toFloat())
        val right = max(if (rtl) namePad else 1f, rawRight + marginRight.toFloat())
        val grid = RectF(left, 10f, widthCss - right, h - GRID_BOTTOM)
        s.plotted(grid, xMin.toDouble(), span)
        fun xOf(ms: Double) = grid.left + (ms - xMin) / span * grid.width()
        val band = grid.height() / rows.size.coerceAtLeast(1)
        val drawn = bars.at(widthCss)
        rows.forEachIndexed { i, row ->
            val cy = grid.top + band * (i + 0.5f)
            for (bar in drawn[i]) {
                val x0 = max(xOf(bar.start).toFloat(), grid.left)
                val x1 = min(xOf(bar.end).toFloat(), grid.right)
                if (x1 <= x0) continue
                val color = bar.color
                val r = RectF(x0, cy - 10f, x1, cy + 10f)
                s.rect(ChartScene.Rect(r, color))
                val label = bar.label
                if (bar.labelWidth < r.width() - 8f) {
                    val fg = if (HaGraphColors.luminosity(color) > 0.5) Color.BLACK else Color.WHITE
                    // HA's canvas inherits the page direction even though the label stays anchored on the left.
                    s.text(ChartScene.Text(label, r.left + 4f, cy, Paint.Align.LEFT, fg, false, rtl = rtl))
                }
            }
            val name = names[row.entityId] ?: row.name
            if (sideNames) {
                val x = if (rtl) grid.right + 5f else grid.left - 5f
                val align = if (rtl) Paint.Align.LEFT else Paint.Align.RIGHT
                s.text(ChartScene.Text(truncated(name, labelW), x, cy, align, t.primaryTextColor, false))
            } else if (showNames) {
                val x = if (rtl) grid.right else grid.left + INSIDE_PAD_LEFT
                val align = if (rtl) Paint.Align.RIGHT else Paint.Align.LEFT
                s.text(ChartScene.Text(name, x, cy + INSIDE_PAD_TOP + ChartText.LABEL_H / 2, align, t.primaryTextColor, false))
            }
        }
        // The grid moves off its configured margins when a name's or a label's box doesn't fit: two
        // label passes then.
        val estimate: ((Long) -> Double)? = if (left != rawLeft || right != rawRight) { ms -> rawXOf(ms.toDouble()) } else null
        val shown = placeTimeLabels(timeLabels, { xOf(it.toDouble()) }, estimate)
        // A tick only under a label drawn (syncLabelIgnoreToMajorTicks), so none at the extent's ends.
        val tickPath = Path()
        for (l in shown) { val x = ECharts.subPixel(xOf(l.tick.value.toDouble()), 1f); tickPath.moveTo(x, grid.bottom); tickPath.lineTo(x, grid.bottom + 5f) }
        s.stroke(ChartScene.Stroke(tickPath, t.dividerColor, 1f, null))
        for (lbl in timeLabelTexts(shown, grid.bottom + 8f + ChartText.X_LABEL_H / 2, t.primaryTextColor)) s.text(lbl)
        return s
    }

    class Segment(val state: String, val label: String, var start: Double, var end: Double)

    internal fun segments(row: TimelineRow, start: Double, end: Double): List<Segment> {
        val out = ArrayList<Segment>()
        var prev: TimelineState? = null
        var prevChanged = start
        for (st in row.data) {
            if (st.lastChanged > end) continue
            val p = prev
            if (p == null) {
                prev = st; prevChanged = st.lastChanged
            } else if (st.state != p.state) {
                out += Segment(p.state, p.label, prevChanged, st.lastChanged)
                prev = st; prevChanged = st.lastChanged
            }
        }
        prev?.let { out += Segment(it.state, it.label, prevChanged, end) }
        return out
    }

    /**
     * `downSampleTimelineSegments`: segments narrower than a frame resolve to the state covering most of it. With
     * [keepRuns] (HA 2026.12), a run's first and last frames prefer any other state over the neighbour's they touch, so
     * a run never disappears into its neighbours.
     */
    fun downSample(segments: List<Segment>, frameMs: Double, keepRuns: Boolean = true): List<Segment> {
        if (frameMs <= 0) return segments
        val result = ArrayList<Segment>()
        fun push(seg: Segment) {
            val last = result.lastOrNull()
            if (last != null && last.state == seg.state && last.end == seg.start) { last.end = seg.end; return }
            result += seg
        }
        var index = 0
        while (index < segments.size) {
            if (segments[index].end - segments[index].start >= frameMs) {
                val g = segments[index]
                push(Segment(g.state, g.label, g.start, g.end))
                index++
                continue
            }
            val from = index
            index++
            while (index < segments.size && segments[index].end - segments[index].start < frameMs &&
                segments[index].start - segments[index - 1].end < frameMs) index++
            val last = result.lastOrNull()
            val next = segments.getOrNull(index)
            val before = if (keepRuns && last != null && last.end == segments[from].start) last.state else null
            val after = if (keepRuns && next != null && next.start == segments[index - 1].end) next.state else null
            collapse(segments, from, index, frameMs, before, after, ::push)
        }
        return result
    }

    private fun collapse(segs: List<Segment>, from: Int, to: Int, frameMs: Double, before: String?, after: String?, push: (Segment) -> Unit) {
        val runStart = segs[from].start
        val runEnd = segs[to - 1].end
        var frameStart = segs[from].start
        var index = from
        while (frameStart < runEnd) {
            val boundary = (floor(frameStart / frameMs) + 1) * frameMs
            val next = if (boundary > frameStart) boundary else frameStart + frameMs
            val frameEnd = if (next < runEnd) next else runEnd
            val durations = LinkedHashMap<String, Double>()
            val labels = HashMap<String, String>()
            var best: String? = null
            var bestDur = 0.0
            var cursor = index
            while (cursor < to && segs[cursor].start < frameEnd) {
                val g = segs[cursor]
                cursor++
                val os = max(g.start, frameStart)
                val oe = min(g.end, frameEnd)
                if (oe <= os) continue
                val d = (durations[g.state] ?: 0.0) + (oe - os)
                durations[g.state] = d
                if (g.state !in labels) labels[g.state] = g.label
                if (d > bestDur) { bestDur = d; best = g.state }
            }
            while (index < to && segs[index].end <= frameEnd) index++
            val avoidBefore = if (frameStart == runStart) before else null
            val avoidAfter = if (frameEnd == runEnd) after else null
            if (best != null && (best == avoidBefore || best == avoidAfter)) {
                var other = 0.0
                for ((state, d) in durations) {
                    if (state != avoidBefore && state != avoidAfter && d > other) { other = d; best = state }
                }
            }
            best?.let { push(Segment(it, labels.getValue(it), frameStart, frameEnd)) }
            frameStart = frameEnd
        }
    }

    /** The domains HA colors by state (`STATE_COLORED_DOMAIN`, `common/entity/state_color.ts`). */
    private val STATE_COLORED = setOf(
        "alarm_control_panel", "alert", "automation", "binary_sensor", "calendar", "camera", "climate", "cover",
        "device_tracker", "fan", "group", "humidifier", "input_boolean", "lawn_mower", "light", "lock", "media_player",
        "person", "plant", "remote", "schedule", "script", "siren", "sun", "switch", "timer", "timer_list", "update", "vacuum",
        "valve", "water_heater", "weather",
    )

    /** Whether HA gives [s] a state color (`stateColorProperties`): a state-colored domain, or a battery sensor. */
    fun isStateColored(s: EntityState): Boolean =
        s.domain in STATE_COLORED || (s.domain == "sensor" && s.deviceClass == "battery")

    /**
     * `computeTimelineColor`'s generic colors: one graph-palette index per state value, in the order they're first
     * seen, resolved against the current theme on every call (a theme change recolors them).
     */
    private val genericColors = HashMap<String, Int>()

    /** Forgets the generic colors handed out, as a fresh HA page starts its own map (the parity harness, per case). */
    internal fun resetGenericColors() = synchronized(genericColors) { genericColors.clear() }

    /**
     * `computeTimelineColor`: unavailable and unknown; a state-colored domain's active or inactive color; an option of
     * an `input_select`, `select` or enum sensor by its index among the options; any other value a graph color of its
     * own.
     */
    fun stateColor(ctx: VitroCardContext, entityId: String, state: String): Int {
        val st = ctx.store[entityId] ?: return Color.TRANSPARENT
        if (state == "unavailable") return Color.TRANSPARENT
        if (state == "unknown") return 0xFF606060.toInt()
        // A person's or tracker's zone (any state but home and not_home): its own `--state-<domain>-<zone>-color` when
        // the theme sets one, else a graph color of its own, as for any other value.
        val zoned = (st.domain == "person" || st.domain == "device_tracker") && state != "home" && state != "not_home"
        val slug by lazy { state.lowercase(java.util.Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").trim('_') }
        if (!zoned && st.domain in STATE_COLORED) {
            // `stateColorProperties`: the state's own color first (an alert on red, acknowledged orange; a lock locked
            // green), then the domain's active or inactive one.
            return HaStateColor.of(ctx, st, state)
                ?: if (st.copy(state = state).isActive) ctx.theme.activeColor(st.domain) else ctx.theme.stateInactiveColor
        }
        if (zoned || HaRelease.has(HaChange.TIMELINE_THEME_COLORS, ctx.haConfig())) {
            // A state without a state color takes the theme's exact variable when it sets one (HA 2026.12 for any domain,
            // its device class's first; before, only a zone): `--state-<domain>[-<device class>]-<state>-color`.
            val deviceClass = st.deviceClass?.takeIf { HaRelease.has(HaChange.TIMELINE_THEME_COLORS, ctx.haConfig()) }
            listOfNotNull(deviceClass?.let { "state-${st.domain}-$it-$slug-color" }, "state-${st.domain}-$slug-color")
                .firstNotNullOfOrNull { ThemeResolver.parseColor(ctx.theme.vars[it]) }?.let { return it }
        }
        val enumLike = st.domain == "select" || st.domain == "input_select" || (st.domain == "sensor" && st.deviceClass == "enum")
        val options = (st.attributes["options"] as? List<*>)?.map { it.toString() }
        if (enumLike && options != null) {
            val i = options.indexOf(state)
            if (i >= 0) return HaGraphColors.byIndex(ctx.theme, i)
        }
        val index = synchronized(genericColors) { genericColors.getOrPut(state) { genericColors.size } }
        return HaGraphColors.byIndex(ctx.theme, index)
    }
}

// ---------------------------------------------------------------------------------------------
// history-graph
// ---------------------------------------------------------------------------------------------
