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
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * `statistics-chart` with `chart_type: bar`: each series' bars side by side at each time, from zero (or from the axis'
 * own ends when the card gives one), over [from]..[to] with half a place's room at both ends.
 *
 * Everything that doesn't need the chart's size is worked out when it's made, off the main thread; [scene] places it.
 */
class StatisticsBarChart(
    series: List<Bars>,
    from: Long,
    to: Long,
    private val unit: String?,
    /** The span the time labels are formatted for (`_minutesDifference`). */
    private val labelMinutes: Double,
    /** `period: month`: months are named and at least 28 days apart. */
    private val monthly: Boolean = false,
    private val minYAxis: Double? = null,
    private val maxYAxis: Double? = null,
    private val fitYData: Boolean = false,
) {
    /** A series' bars: their times, values (NaN: none there) and colors. */
    class Bars(val xs: DoubleArray, val ys: DoubleArray, val fill: Int, val border: Int) {
        /** Those in the axis' window, all that ECharts' `dataZoom` keeps (`filterMode: "filter"`). */
        fun within(from: Long, to: Long): Bars = if (xs.all { it >= from && it <= to }) this else pick(xs.indices.filter { xs[it] >= from && xs[it] <= to }.toIntArray())

        fun pick(at: IntArray) = Bars(DoubleArray(at.size) { xs[at[it]] }, DoubleArray(at.size) { ys[at[it]] }, fill, border)
    }

    val series: List<Bars> = series.map { it.within(from, to) }

    // calcNiceForTimeScale expands a time axis of no length by a day on each side, before the bars' room is added.
    private val axisMin = if (from == to) from - ECharts.DAY else from
    private val axisMax = if (from == to) to + ECharts.DAY else to

    /** The shortest time between two bars, a place's width; null when they're all at one time ([LONE_BAR]). */
    private val shortest: Double?

    private val first: Double
    private val span: Double

    private val scale: ECharts.ValueScale
    private val labels: List<String>

    init {
        val times = DoubleArray(this.series.sumOf { it.xs.size })
        var n = 0
        for (s in this.series) { s.xs.copyInto(times, n); n += s.xs.size }
        times.sort()
        var gap = Double.MAX_VALUE
        for (i in 1 until n) (times[i] - times[i - 1]).let { if (it > 0 && it < gap) gap = it }
        shortest = gap.takeIf { it != Double.MAX_VALUE }
        val length = (axisMax - axisMin).toDouble()
        val place = if (n == 0) 0.0 else shortest ?: (length * LONE_BAR)
        first = axisMin - place / 2
        span = (length + place).coerceAtLeast(1.0)

        val y = valueAxis()
        scale = y.first
        labels = y.second
    }

    /** The value axis and its labels: from zero, with no gap past the data, unless the card gives it an end (`scale`). */
    private fun valueAxis(): Pair<ECharts.ValueScale, List<String>> {
        if (minYAxis != null || maxYAxis != null) {
            val lines = series.map { ChartLine(it.xs, it.ys, it.fill) }
            // Only the numbers are wanted here: the labels are measured when the chart is drawn.
            val axis = HaLineChart.yAxis(LineChartSpec(lines, axisMin, axisMax, unit, 0f, true, minYAxis, maxYAxis, fitYData = fitYData)) { 0f }
            return axis.first to axis.second
        }
        var low = Double.POSITIVE_INFINITY
        var high = Double.NEGATIVE_INFINITY
        for (s in series) for (v in s.ys) {
            if (v < low) low = v
            if (v > high) high = v
        }
        if (low > high) return ECharts.ValueScale(0.0, 1.0, emptyList()) to emptyList()
        val digits = HaYBounds.of(low, high, unit, true, null, null).fractionDigits
        val scale = ECharts.valueScale(min(0.0, low), max(0.0, high), null, null, 0.0)
        return scale to scale.ticks.map { HaChartFormat.number(it, if (it == 0.0) 0 else digits, digits) }
    }

    /** The chart, [widthCss] by [heightCss]. */
    fun scene(widthCss: Float, heightCss: Float, ctx: VitroCardContext): ChartScene {
        val s = ChartScene()
        val divider = ctx.theme.dividerColor
        val color = ctx.theme.primaryTextColor
        fun share(ms: Double) = (ms - first) / span
        fun raw(ms: Long) = EDGE + share(ms.toDouble()) * (widthCss - 2 * EDGE)
        val period = if (monthly) "month" else null
        val ticks = TimeAxis.timeTicks(axisMin, axisMax, minInterval = if (monthly) MONTH else TimeAxis.minInterval(labelMinutes))

        // The grid as configured, 15/1/1/0, less the labels it holds; a time label past it takes it in by its overflow
        // over its share of the axis.
        var left = EDGE + (labels.maxOfOrNull { ChartView.width(it) + ChartText.LABEL_PAD_X + LABEL_GAP } ?: 0f)
        var right = EDGE
        for (l in timeLabelLayout(ticks, ::raw, labelMinutes, period = period)) {
            val p = share(l.tick.value.toDouble())
            val over = EDGE - l.left
            val past = l.right - (widthCss - EDGE)
            if (over > 0 && 1 - p > 1e-4) left = max(left, EDGE + (over / (1 - p)).toFloat())
            if (past > 0 && p > 1e-4) right = max(right, EDGE + (past / p).toFloat())
        }
        val top = TOP + if (labels.isEmpty()) 0f else ChartText.LABEL_H / 2
        val grid = RectF(left, top, widthCss - right, max(top, heightCss - LABEL_GAP - ChartText.X_LABEL_H))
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
        val times = timeLabelLayout(ticks, { x(it.toDouble()) }, labelMinutes, ::raw, period)
        val marks = Path()
        for (i in shown) snap(y(scale.ticks[i])).let { marks.moveTo(grid.left - MARK, it); marks.lineTo(grid.left, it) }
        for (l in times) snap(x(l.tick.value.toDouble())).let { marks.moveTo(it, grid.bottom); marks.lineTo(it, grid.bottom + MARK) }
        snap(grid.left.toDouble()).let { marks.moveTo(it, grid.top); marks.lineTo(it, grid.bottom) }
        s.stroke(ChartScene.Stroke(marks, divider, 1f, null))

        val place = (shortest?.div(span) ?: LONE_BAR) * grid.width()
        val (width, offsets) = barColumns(place.toFloat(), series.size)
        // The value axis' zero, or its nearest end's outside: a bar is cut to the grid.
        val zero = y(0.0).toFloat()
        series.forEachIndexed { i, bars -> draw(s, bars, grid, place.toFloat(), width, zero, { (x(it) + offsets[i]).toFloat() }, { y(it).toFloat() }) }

        for (i in shown) s.text(ChartScene.Text(labels[i], grid.left - LABEL_GAP, y(scale.ticks[i]).toFloat(), Paint.Align.RIGHT, color, false))
        if (!unit.isNullOrBlank()) {
            val name = if (scale.inverse) grid.bottom + NAME_GAP + ChartText.NAME_H / 2 else grid.top - NAME_GAP - ChartText.NAME_H / 2
            s.text(ChartScene.Text(unit, grid.left, name, Paint.Align.LEFT, color, false, rtl = pageRtl()))
        }
        for (l in timeLabelTexts(times, grid.bottom + LABEL_GAP + ChartText.X_LABEL_H / 2, color)) s.text(l)
        return s
    }

    /**
     * A series' bars, one fill and one border for them all: each inside its column by half its border, then cut to the
     * [grid], its far corners round.
     */
    private fun draw(
        s: ChartScene, bars: Bars, grid: RectF, place: Float, width: Float, zero: Float,
        leftOf: (Double) -> Float, yOf: (Double) -> Float,
    ) {
        // ECharts draws each bar on its own: where they're wider than their place, a border you can see through gets
        // darker with each one over it. Those that touch go to borders of their own.
        val touching = if (Color.alpha(bars.border) == 255 || place <= 0f) 1 else ceil(max(width, BORDER) / place).toInt().coerceIn(1, MAX_BORDERS)
        val fill = Path()
        val borders = List(touching) { Path() }
        for (i in bars.xs.indices) {
            val v = bars.ys[i]
            if (v.isNaN()) continue
            val end = yOf(v)
            val inset = min(BORDER, min(width, abs(end - zero))) / 2
            val at = leftOf(bars.xs[i])
            val left = max(at + inset, grid.left)
            val right = min(at + width - inset, grid.right)
            val top = max(min(end, zero) + inset, grid.top)
            val bottom = min(max(end, zero) - inset, grid.bottom)
            // Outside the grid. A bar no wider than its border comes out a hair under nothing: it's drawn.
            if (right < left - FLAT || bottom < top - FLAT) continue
            val border = borders[i % touching]
            if (right - left < FLAT || bottom - top < FLAT) {
                // A rectangle of no width or height: a line there and back, without the corners a square would add.
                border.moveTo(left, top)
                border.lineTo(right, bottom)
                continue
            }
            val r = min(CORNER, min((right - left) / 2, bottom - top))
            // `borderRadius` by the value's sign, whichever way the axis runs.
            val corners = if (v < 0) floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r) else floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            val box = RectF(left, top, right, bottom)
            fill.addRoundRect(box, corners, Path.Direction.CW)
            border.addRoundRect(box, corners, Path.Direction.CW)
        }
        s.fill(ChartScene.Fill(fill, bars.fill, null))
        if (Color.alpha(bars.border) != 0) for (b in borders) s.stroke(ChartScene.Stroke(b, bars.border, BORDER, null, miter = true))
    }

    companion object {
        /** `FALLBACK_BAND_WIDTH_RATIO`: a lone bar's place, of the axis. */
        private const val LONE_BAR = 0.8
        private const val MONTH = 28 * ECharts.DAY
        private const val BORDER = 1.5f
        private const val CORNER = 4f

        /** Thinner than this is nothing. */
        private const val FLAT = 1e-3f
        private const val MAX_BORDERS = 8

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

        /** [built]'s bars as ECharts samples them for a grid [gridPx] device px wide, over its time axis. */
        fun of(input: StatisticsChartData.Input, built: StatisticsChartData.Built, gridPx: Float): StatisticsBarChart {
            val minutes = floor(((input.picked?.end ?: input.nowMs) - built.minX) / 60_000.0)
            val series = built.series.map { s ->
                val bars = Bars(s.xs, s.ys, s.areaColor, s.color).within(built.minX, built.maxX)
                bars.pick(if (s.lttb) StatisticsChartData.lttbIndices(bars.ys, gridPx) else minmaxIndices(bars.ys, gridPx))
            }
            return StatisticsBarChart(series, built.minX, built.maxX, input.unit, minutes, input.period == "month", input.minYAxis, input.maxYAxis, input.fitYData)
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
