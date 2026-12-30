/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * How the bars are laid out and sampled is ported to Kotlin from Apache ECharts 6.1.0 (https://github.com/apache/echarts),
 * Copyright 2017-2026 The Apache Software Foundation, under the Apache License 2.0 (LICENSES/Apache-2.0.txt):
 * `src/layout/barGrid.ts`, `src/chart/bar/BarView.ts`, `src/coord/axisBand.ts`, `src/coord/scaleRawExtentInfo.ts`,
 * `src/processor/dataSample.ts` and `src/data/DataStore.ts` (`minmaxDownSample`). Changed: only what Home Assistant's
 * statistics graph uses, on Android's own canvas.
 */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.glassworks.engine.vitro.energy.EnergyGraphDates
import dev.glassworks.engine.vitro.energy.EnergyRange
import dev.glassworks.engine.vitro.energy.Wall
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * `statistics-chart` with `chart_type: bar`: each series' bars side by side at each time, from zero (or from the axis'
 * own ends when the card gives one), over [from]..[to] with half a place's room at both ends.
 *
 * Everything that doesn't need the chart's size is worked out when it's made, off the main thread; [scene] places it. A
 * zoomed chart's [Part] is worked out when it's drawn: its bars are sampled again from [all], as ECharts samples what its
 * `dataZoom` leaves, so more of them show the closer it gets.
 */
class StatisticsBarChart(
    private val all: List<Bars>,
    private val from: Long,
    private val to: Long,
    private val unit: String?,
    /** The span the time labels are formatted for (`_minutesDifference`). */
    private val labelMinutes: Double,
    /** `period: month`: months are named and at least 28 days apart. */
    private val monthly: Boolean = false,
    private val minYAxis: Double? = null,
    private val maxYAxis: Double? = null,
    private val fitYData: Boolean = false,
    /** The grid's width ECharts samples for, device px; 0 for all the bars. */
    private val gridPx: Float = 0f,
    private val noiseIsFlat: Boolean = false,
) {
    /** A series' bars: their times, values (NaN: none there) and colors, and whether LTTB samples them or `minmax`. */
    class Bars(val xs: DoubleArray, val ys: DoubleArray, val fill: Int, val border: Int, private val lttb: Boolean = false) {
        /** Those in the axis' window, all that ECharts' `dataZoom` keeps (`filterMode: "filter"`, zoomed or not). */
        fun within(from: Long, to: Long): Bars {
            // A plain array: a zoom goes through every bar for each frame.
            val keep = IntArray(xs.size)
            var n = 0
            for (i in xs.indices) if (xs[i] >= from && xs[i] <= to) keep[n++] = i
            return pick(keep.copyOf(n))
        }

        fun sampled(gridPx: Float): Bars = pick(if (lttb) StatisticsChartData.lttbIndices(ys, gridPx) else minmaxIndices(ys, gridPx))

        /** All of them are these ones, not a copy. As many aren't yet: the sampling can take one twice. */
        private fun pick(at: IntArray) =
            if (at.size == xs.size && at.indices.all { at[it] == it }) this else Bars(DoubleArray(at.size) { xs[at[it]] }, DoubleArray(at.size) { ys[at[it]] }, fill, border, lttb)
    }

    /**
     * The shortest time between two bars, a place's width; null when they're all at one time ([LONE_BAR]). It's that of
     * all the data, whatever shows of it (`AXIS_STATISTICS` runs before the zoom and the sampling).
     */
    private val shortest: Double?
    private val none = all.all { it.xs.isEmpty() }

    init {
        val times = DoubleArray(all.sumOf { it.xs.size })
        var n = 0
        for (s in all) { s.xs.copyInto(times, n); n += s.xs.size }
        times.sort()
        var gap = Double.MAX_VALUE
        for (i in 1 until n) (times[i] - times[i - 1]).let { if (it > 0 && it < gap) gap = it }
        shortest = gap.takeIf { it != Double.MAX_VALUE }
    }

    /** What shows of the chart at [zoom]: its bars and both axes. */
    private inner class Part(val zoom: ChartZoom) {
        val axisMin: Long
        val axisMax: Long
        val first: Double
        val span: Double

        /** Both only when they're asked for: a frame of a pinch has them already ([ChartPan]). */
        val series: List<Bars> by lazy(LazyThreadSafetyMode.NONE) { all.map { it.within(axisMin, axisMax).sampled(gridPx) } }
        val axis: ChartAxis by lazy(LazyThreadSafetyMode.NONE) { valueAxis(series, axisMin, axisMax).let { Triple(it.first, it.second, 0f) } }

        init {
            // calcNiceForTimeScale expands a time axis of no length by a day on each side, before the bars' room is added,
            // but after the zoom has picked its window: any part of one moment is that moment.
            val ends = if (from == to) from - ECharts.DAY to to + ECharts.DAY else zoom.axis(from, to)
            axisMin = ends.first
            axisMax = ends.second
            val length = (axisMax - axisMin).toDouble()
            val room = if (none) 0.0 else (shortest ?: (length * LONE_BAR)) / 2
            // Only an end the zoom leaves alone has room for half a place (`adoptScaleExtentKindMapping`): at the others
            // the axis ends where the window does, and cuts the bars there.
            first = axisMin - if (zoom.start == 0.0) room else 0.0
            span = (axisMax + (if (zoom.end == 100.0) room else 0.0) - first).coerceAtLeast(1.0)
        }
    }

    private val whole = Part(ChartZoom.WHOLE)

    /** The zoomed part drawn last: a tap on it asks for its bars. */
    private var zoomed: Part? = null

    private fun part(zoom: ChartZoom): Part = if (!zoom.isZoomed) whole else zoomed?.takeIf { it.zoom == zoom } ?: Part(zoom).also { zoomed = it }

    /** All the bars as they're drawn, and those that show at a zoom. */
    val series: List<Bars> get() = whole.series
    fun shown(zoom: ChartZoom): List<Bars> = part(zoom).series

    /** The value axis and its labels: from zero, with no gap past the data, unless the card gives it an end (`scale`). */
    private fun valueAxis(series: List<Bars>, axisMin: Long, axisMax: Long): Pair<ECharts.ValueScale, List<String>> {
        if (minYAxis != null || maxYAxis != null) {
            val lines = series.map { ChartLine(it.xs, it.ys, it.fill) }
            // Only the numbers are wanted here: the labels are measured when the chart is drawn.
            val axis = HaLineChart.yAxis(LineChartSpec(lines, axisMin, axisMax, unit, 0f, true, minYAxis, maxYAxis, fitYData = fitYData, noiseIsFlat = noiseIsFlat)) { 0f }
            return axis.first to axis.second
        }
        var low = Double.POSITIVE_INFINITY
        var high = Double.NEGATIVE_INFINITY
        for (s in series) for (v in s.ys) {
            if (v < low) low = v
            if (v > high) high = v
        }
        if (low > high) return ECharts.ValueScale(0.0, 1.0, emptyList()) to emptyList()
        val digits = HaYBounds.of(low, high, unit, true, null, null, noiseIsFlat).fractionDigits
        val scale = ECharts.valueScale(min(0.0, low), max(0.0, high), null, null, 0.0)
        return scale to scale.ticks.map { HaChartFormat.number(it, if (it == 0.0) 0 else digits, digits) }
    }

    /** What shows of the chart at [zoom], [widthCss] by [heightCss]. [pan]: fingers move it. */
    fun scene(widthCss: Float, heightCss: Float, ctx: VitroCardContext, zoom: ChartZoom = ChartZoom.WHOLE, pan: ChartPan? = null): ChartScene = with(part(zoom)) {
        val s = ChartScene()
        s.straight = pan != null
        val (scale, labels) = pan?.axis ?: axis.also { pan?.axis = it }
        val divider = ctx.liveColor("divider-color")
        val color = ctx.primaryInk
        fun share(ms: Double) = (ms - first) / span
        fun raw(ms: Long) = EDGE + share(ms.toDouble()) * (widthCss - 2 * EDGE)
        val period = if (monthly) "month" else null
        // Written for the part that shows; the least between two marks stays the whole axis'.
        val shownMinutes = zoom.share * labelMinutes
        val ticks = TimeAxis.timeTicks(axisMin, axisMax, minInterval = if (monthly) MONTH else TimeAxis.minInterval(labelMinutes))

        // The grid as configured, 15/1/1/0, less the labels it holds; a time label past it takes it in by its overflow
        // over its share of the axis.
        var left = EDGE + (labels.maxOfOrNull { ChartView.width(it, density = ctx.dp) + ChartText.LABEL_PAD_X + LABEL_GAP } ?: 0f)
        var right = EDGE
        // Measure once at the canvas density. Even a fraction of a pixel can change
        // which labels overlap in the estimate and hence which survive the final pass.
        val timeLabels = timeLabelsOf(ticks, shownMinutes, period, ctx.dp)
        for (l in placeTimeLabels(timeLabels, ::raw)) {
            val p = share(l.tick.value.toDouble())
            val over = EDGE - l.left
            val past = l.right - (widthCss - EDGE)
            if (over > 0 && 1 - p > 1e-4) left = max(left, EDGE + (over / (1 - p)).toFloat())
            if (past > 0 && p > 1e-4) right = max(right, EDGE + (past / p).toFloat())
        }
        val top = TOP + if (labels.isEmpty()) 0f else ChartText.LABEL_H / 2
        val grid = RectF(left, top, widthCss - right, max(top, heightCss - LABEL_GAP - ChartText.X_LABEL_H))
        s.plotted(grid, first, span)
        fun x(ms: Double): Double = grid.left + share(ms) * grid.width()
        val height = (scale.max - scale.min).takeIf { it != 0.0 } ?: 1.0
        fun y(v: Double): Double = ((v - scale.min) / height * grid.height()).let { if (scale.inverse) grid.top + it else grid.bottom - it }
        fun snap(at: Double) = ECharts.subPixel(at, 1f)

        val splits = Path()
        for (v in scale.ticks) snap(y(v)).let { splits.moveTo(grid.left, it); splits.lineTo(grid.right, it) }
        for (tick in ticks) snap(x(tick.value.toDouble())).let { splits.moveTo(it, grid.top); splits.lineTo(it, grid.bottom) }
        s.stroke(ChartScene.Stroke(splits, divider, 1f, null))

        // fixMinMaxLabelShow: the first and the last value label, and their marks, give way to a neighbor they overlap.
        val last = scale.ticks.size - 1
        fun close(a: Int, b: Int) = abs(y(scale.ticks[a]) - y(scale.ticks[b])) < ChartText.LABEL_H - 0.2
        val shown = scale.ticks.indices.filter { i -> last < 1 || !(i == 0 && close(0, 1) || i == last && close(last, last - 1)) }
        val times = placeTimeLabels(timeLabels, { x(it.toDouble()) }, ::raw)
        val marks = Path()
        for (i in shown) snap(y(scale.ticks[i])).let { marks.moveTo(grid.left - MARK, it); marks.lineTo(grid.left, it) }
        for (l in times) snap(x(l.tick.value.toDouble())).let { marks.moveTo(it, grid.bottom); marks.lineTo(it, grid.bottom + MARK) }
        snap(grid.left.toDouble()).let { marks.moveTo(it, grid.top); marks.lineTo(it, grid.bottom) }
        s.stroke(ChartScene.Stroke(marks, divider, 1f, null))

        val place = (shortest?.div(span) ?: LONE_BAR) * grid.width()
        val (width, offsets) = barColumns(place.toFloat(), all.size)
        // The value axis' zero, or its nearest end's outside: a bar is cut to the grid.
        val zero = y(0.0).toFloat()
        // Drawn apart, they go on past the plot, as far as their own window does.
        val wide = pan?.drawn?.let(::Part)
        val room = wide?.let { RectF(x(it.first).toFloat(), grid.top, x(it.first + it.span).toFloat(), grid.bottom) } ?: grid
        (if (pan == null) series else wide?.series.orEmpty()).forEachIndexed { i, bars ->
            // A bar the axis has no room for yet comes with the axis that has.
            fun later(n: Int) = pan != null && bars.ys[n] !in scale.min..scale.max && !(bars.xs[n] >= axisMin && bars.xs[n] <= axisMax)
            draw(s, bars, room, width, zero, { (x(it) + offsets[i]).toFloat() }, { y(it).toFloat() }, apart = pan != null, ::later)
            if (pan != null) for (n in bars.xs.indices) {
                val v = bars.ys[n]
                if (!v.isNaN() && v !in scale.min..scale.max) pan.leaves(bars.xs[n], bars.xs[n], axisMin.toDouble(), axisMax.toDouble()) { (it - from) / (to - from).toDouble() * 100 }
            }
        }

        for (i in shown) s.text(ChartScene.Text(labels[i], grid.left - LABEL_GAP, y(scale.ticks[i]).toFloat(), Paint.Align.RIGHT, color, false))
        if (!unit.isNullOrBlank()) {
            val name = if (scale.inverse) grid.bottom + NAME_GAP + ChartText.NAME_H / 2 else grid.top - NAME_GAP - ChartText.NAME_H / 2
            s.text(ChartScene.Text(unit, grid.left, name, Paint.Align.LEFT, color, false, rtl = pageRtl()))
        }
        for (l in timeLabelTexts(times, grid.bottom + LABEL_GAP + ChartText.X_LABEL_H / 2, color)) s.text(l)
        s
    }

    /**
     * A series' bars, each inside its column by half its border, then cut to the [grid], its far corners round. They're
     * one fill and one border for them all, but for those no wider or higher than their border: a line is all there is
     * of such a bar, and there can be thousands ([ChartScene.Lines]).
     */
    private fun draw(s: ChartScene, bars: Bars, grid: RectF, width: Float, zero: Float, leftOf: (Double) -> Float, yOf: (Double) -> Float, apart: Boolean, without: (Int) -> Boolean) {
        val path = Path()
        val corners = FloatArray(8)
        val lines = FloatArray(bars.xs.size * 4)
        var n = 0
        for (i in bars.xs.indices) {
            val v = bars.ys[i]
            if (v.isNaN() || without(i)) continue
            val end = yOf(v)
            val inset = min(BORDER, min(width, abs(end - zero))) / 2
            val at = leftOf(bars.xs[i])
            val left = max(at + inset, grid.left)
            val right = min(at + width - inset, grid.right)
            val top = max(min(end, zero) + inset, grid.top)
            val bottom = min(max(end, zero) - inset, grid.bottom)
            // Outside the grid. A bar no wider than its border comes out a hair under nothing: it's drawn.
            if (right < left - FLAT || bottom < top - FLAT) continue
            if (right - left < FLAT || bottom - top < FLAT) {
                lines[n++] = left
                lines[n++] = top
                lines[n++] = right
                lines[n++] = bottom
                continue
            }
            val r = min(CORNER, min((right - left) / 2, bottom - top))
            // `borderRadius` by the value's sign, whichever way the axis runs.
            for (c in corners.indices) corners[c] = if ((v < 0) == (c >= 4)) r else 0f
            path.addRoundRect(left, top, right, bottom, corners, Path.Direction.CW)
        }
        val seen = Color.alpha(bars.border) != 0
        if (!path.isEmpty) {
            ChartScene.Fill(path, bars.fill, null).let { if (apart) s.series += it else s.fill(it) }
            if (seen) ChartScene.Stroke(path, bars.border, BORDER, null, miter = true).let { if (apart) s.series += it else s.stroke(it) }
        }
        if (n > 0 && seen) ChartScene.Lines(lines.copyOf(n), bars.border, BORDER).let { if (apart) s.series += it else s.lines(it) }
    }

    companion object {
        /** `FALLBACK_BAND_WIDTH_RATIO`: a lone bar's place, of the axis. */
        private const val LONE_BAR = 0.8
        private const val MONTH = 28 * ECharts.DAY
        private const val BORDER = 1.5f
        private const val CORNER = 4f

        /** Thinner than this is nothing. */
        private const val FLAT = 1e-3f

        /** The grid as configured: 15 px over it and 1 at its sides. */
        private const val TOP = 15f
        private const val EDGE = 1f
        private const val LABEL_GAP = 8f
        private const val NAME_GAP = 2f
        private const val MARK = 5f

        /** `getSuggestedMax`: bars over a picked [range] end where the last one stands, not at the period's end. */
        fun toLastPlace(range: EnergyRange, period: Any, local: ZoneId?): EnergyRange =
            if (local == null || period !is String || period == "5minute") range
            else EnergyRange(range.start, EnergyGraphDates(Wall(local)).lastPlace(range.end, period))

        /** [built]'s bars over its time axis, sampled for a grid [gridPx] device px wide. */
        fun of(input: StatisticsChartData.Input, built: StatisticsChartData.Built, gridPx: Float): StatisticsBarChart {
            val minutes = floor(((input.picked?.end ?: input.nowMs) - built.minX) / 60_000.0)
            val series = built.series.map { Bars(it.xs, it.ys, it.areaColor, it.color, it.lttb) }
            return StatisticsBarChart(series, built.minX, built.maxX, input.unit, minutes, input.period == "month", input.minYAxis, input.maxYAxis, input.fitYData, gridPx, input.noiseIsFlat)
        }

        /**
         * ECharts' `dataSample` for `sampling: "minmax"`: past 10 values and about one per device pixel of the grid
         * ([gridPx]), the lowest and the highest of each frame, in their order (twice the same one when all are equal).
         */
        fun minmaxIndices(values: DoubleArray, gridPx: Float): IntArray {
            val all = IntArray(values.size) { it }
            if (values.size <= 10 || gridPx <= 0f) return all
            val rate = floor(values.size / gridPx.toDouble() + 0.5)
            if (rate <= 1) return all
            val frame = floor(1 / (1 / rate)).toInt()
            val out = ArrayList<Int>((values.size / frame + 1) * 2)
            for (from in values.indices step frame) {
                var low = from
                var high = from
                for (i in from until min(from + frame, values.size)) {
                    if (values[i] < values[low]) low = i
                    if (values[i] > values[high]) high = i
                }
                out += min(low, high)
                out += max(low, high)
            }
            return out.toIntArray()
        }
    }
}
