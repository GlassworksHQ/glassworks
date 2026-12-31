/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * How the bars and stacks are laid out is ported to Kotlin from Apache ECharts 6.1.0 (https://github.com/apache/echarts),
 * Copyright 2017-2026 The Apache Software Foundation, under the Apache License 2.0 (LICENSES/Apache-2.0.txt):
 * `src/layout/barGrid.ts`, `src/chart/bar/BarView.ts` and `src/coord/scaleRawExtentInfo.ts`. Changed: only what Home
 * Assistant's energy charts use, on Android's own canvas.
 */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import dev.glassworks.engine.vitro.energy.EnergyAxis
import dev.glassworks.engine.vitro.energy.EnergyCap
import dev.glassworks.engine.vitro.energy.EnergyColor
import dev.glassworks.engine.vitro.energy.EnergyPoint
import dev.glassworks.engine.vitro.energy.EnergySeries
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Captured with the layout on the UI thread. The graph thread never reads the live CSS variables. */
internal class EnergyInk(
    ctx: VitroCardContext,
    val palette: EnergyColorSnapshot = EnergyColorSnapshot(ctx.theme, emptyMap(), ctx.primaryInk),
) {
    val theme = ctx.theme
    val dp = ctx.dp
    val primary = ctx.primaryInk
    val forecast = palette.primaryText
    val divider = ctx.livePaint("divider-color")
}

/** An energy series' color in the theme in force, opaque ([EnergyColor.of]). */
internal fun EnergyColor.of(
    theme: ResolvedTheme,
    scoped: ((key: String, css: Boolean) -> Int?)? = null,
    hasLocal: ((key: String) -> Boolean)? = null,
    primaryText: (() -> Int)? = null,
    secondaryText: (() -> Int)? = null,
    graphColor: ((Int) -> Int)? = null,
): Int = graph?.let { graphColor?.invoke(it) ?: HaGraphColors.byIndex(theme, it) } ?: (Color.BLACK or of(theme.dark) { name ->
    // The color of one of several is only the theme's own; the base has HA's default.
    val key = name.removePrefix("--")
    val local = hasLocal?.invoke(key) == true
    when {
        name != prop -> if (local) scoped?.invoke(key, false) else HaStateColor.chart(theme, key)
        // A local declaration (including `initial`, empty, or unresolvable `var()`) hides the theme's value.
        local -> scoped?.invoke(key, css)
        // HA's default is the disabled text's color.
        key == "state-unavailable-color" && key !in theme.vars -> theme.disabledTextColor
        else -> (if (css && key == "primary-text-color") primaryText?.invoke()
            else if (css && key == "secondary-text-color") secondaryText?.invoke()
            else if (css) null
            else HaStateColor.chart(theme, key))
            ?: theme.color(key)
    }
})

/** Between two columns of one place, of a column's width (HA's charts all leave ECharts' own). */
private const val BAR_GAP = 0.1f

/**
 * ECharts' columns in a [place] wide place (`layout/barGrid.ts`): how wide each of its [count] is, at most [widest]
 * (`barMaxWidth`, none by default) and at least 1 px, and where each starts from the place's middle.
 */
internal fun barColumns(place: Float, count: Int, widest: Float = Float.MAX_VALUE): Pair<Float, FloatArray> {
    if (count == 0) return 0f to FloatArray(0)
    val between = place * max(35 - count * 4, 15) / 100f
    val width = max(1f, min(widest, max(0f, place - between) / (count + (count - 1) * BAR_GAP)))
    val all = width * (count + (count - 1) * BAR_GAP)
    return width to FloatArray(count) { -all / 2 + it * width * (1 + BAR_GAP) }
}

/**
 * HA's energy charts as ECharts 6.1.0 lays them out: stacks of bars side by side at each period (`layout/barGrid.ts`,
 * `chart/bar/BarView.ts`), or stacked lines, on a value axis from zero and a time axis with half a bar's room at both
 * ends (`coord/scaleRawExtentInfo.ts`' `containShape`), in `getCommonOptions`' grid.
 *
 * Zoomed ([at], #3830) it's the same sums and the same places for the bars, as ECharts works both out before its `dataZoom`
 * filters the points. An end that's zoomed is where the window ends, without a bar's room, and the value axis fits what shows.
 */
internal class EnergyChart(
    val series: List<EnergySeries>,
    val axis: EnergyAxis,
    val unit: String?,
    /** The series the legend hides: still there, with no data. */
    private val hidden: Set<String> = emptySet(),
    val zoom: ChartZoom = ChartZoom.WHOLE,
    private val whole: EnergyChart? = null,
    /** The value axis it's drawn on whatever shows, while fingers move it ([ChartPan]). */
    private val held: ChartAxis? = null,
) {
    /** This with only [zoom] of its time showing. */
    fun at(zoom: ChartZoom, held: ChartAxis? = null): EnergyChart =
        if (zoom == this.zoom && held === this.held) this else EnergyChart(series, axis, unit, hidden, zoom, whole ?: this, held)

    /** A series' points in the axis' window, each from the one under it ([from]) to its own value on top ([to]). */
    class Stacked(val series: EnergySeries, val points: List<EnergyPoint>, val from: DoubleArray, val to: DoubleArray)

    private val all: List<Stacked> = whole?.all ?: run {
        // By stack: the running sum at each time, up and down (ECharts' `samesign`).
        val up = HashMap<String, HashMap<Long, Double>>()
        val down = HashMap<String, HashMap<Long, Double>>()
        series.map { s ->
            val points = if (s.id in hidden) emptyList() else s.points.filter { it.x in axis.min..axis.max }
            val from = DoubleArray(points.size)
            val to = DoubleArray(points.size)
            points.forEachIndexed { i, p ->
                val sums = (if (p.y > 0 || p.y == 0.0 && up[s.stack]?.get(p.x) != null) up else down).getOrPut(s.stack) { HashMap() }
                val under = sums[p.x] ?: 0.0
                from[i] = under
                to[i] = ECharts.addSafe(under, p.y)
                if (p.y != 0.0) sums[p.x] = to[i]
            }
            Stacked(s, points, from, to)
        }
    }

    /** The first and last ms that show. */
    private val window: Pair<Long, Long> = zoom.axis(axis.min, axis.max)

    /** The points that show: a chart of bars has those in the window (`filter`), one of lines the next past each end too (`boundaryFilter`). */
    val stacked: List<Stacked> = if (!zoom.isZoomed) all else {
        val edges = all.none { it.series.line == null }
        all.map { s ->
            val last = s.points.lastIndex
            var from = s.points.indexOfFirst { it.x >= window.first }.let { if (it < 0) last + 1 else it }
            var to = s.points.indexOfLast { it.x <= window.second }
            if (edges) { from = max(0, from - 1); to = min(last, to + 1) }
            if (from > to) Stacked(s.series, emptyList(), DoubleArray(0), DoubleArray(0))
            else Stacked(s.series, s.points.subList(from, to + 1), s.from.copyOfRange(from, to + 1), s.to.copyOfRange(from, to + 1))
        }
    }

    private val drawn = stacked.filter { it.points.isNotEmpty() }
    val empty: Boolean get() = drawn.isEmpty()

    /** The shortest time between two bars, which is as wide as a bar's place is; 0.8 of the axis when all are at one. */
    private val gap: Double = whole?.gap ?: run {
        val times = all.filter { it.series.line == null }.flatMap { s -> s.points.map { it.x } }.distinct().sorted()
        if (times.isEmpty()) 0.0 else times.zipWithNext { a, b -> (b - a).toDouble() }.minOrNull() ?: Double.NaN
    }
    private val band: Double = if (gap.isNaN()) (window.second - window.first) * LONE_BAR else gap
    private val first = window.first - if (zoom.start == 0.0) band / 2 else 0.0
    private val span = (window.second + (if (zoom.end == 100.0) band / 2 else 0.0) - first).coerceAtLeast(1.0)

    private val low = min(0.0, drawn.minOfOrNull { it.to.min() } ?: 0.0)
    private val high = max(0.0, drawn.maxOfOrNull { it.to.max() } ?: 0.0)
    private val scale = held?.first ?: ECharts.valueScale(low, high, null, null, 0.0)
    private val digits = HaChartFormat.yFractionDigits(low, high, true)
    private val labels = held?.second ?: if (empty) emptyList() else scale.ticks.map { HaChartFormat.number(it, if (it == 0.0) 0 else digits, digits) }

    /** Its value axis, for [at]. */
    val values: ChartAxis get() = Triple(scale, labels, 0f)

    /** How wide a bar is where a place is [place] wide, and where each stack's starts from the place's middle. */
    internal fun columns(place: Float): Pair<Float, Map<String, Float>> {
        val stacks = series.filter { it.line == null }.map { it.stack }.distinct()
        val (width, offsets) = barColumns(place, stacks.size, BAR_MAX)
        return width to stacks.withIndex().associate { (i, s) -> s to offsets[i] }
    }

    /** The chart where it's laid out: its grid and what's at each place, CSS px. */
    inner class Layout(val widthCss: Float, val heightCss: Float, val density: Float = 0f) {
        val chart: EnergyChart get() = this@EnergyChart
        private val minutes = floor((axis.max - axis.min) / 60_000.0)
        private val ticks = TimeAxis.timeTicks(
            window.first, window.second, axis.splits ?: TIME_SPLITS, TimeAxis.minInterval(minutes),
        )

        // Months are named whatever the axis' length.
        private val labelMinutes = if (axis.splits != null) max(minutes, MONTHS) else minutes
        private fun share(ms: Long) = (ms - first) / span
        private fun raw(ms: Long) = EDGE + share(ms) * (widthCss - 2 * EDGE)

        val grid: RectF = run {
            var left = EDGE + (labels.maxOfOrNull { ChartView.width(it, density = density) + ChartText.LABEL_PAD_X + LABEL_GAP } ?: 0f)
            var right = EDGE
            // A time label past the grid as configured takes the grid in by its overflow over its share of the axis.
            for (l in timeLabelLayout(ticks, ::raw, labelMinutes, density = density)) {
                val p = share(l.tick.value)
                val over = EDGE - l.left
                val past = l.right - (widthCss - EDGE)
                if (over > 0 && 1 - p > 1e-4) left = max(left, EDGE + (over / (1 - p)).toFloat())
                if (past > 0 && p > 1e-4) right = max(right, EDGE + (past / p).toFloat())
            }
            RectF(left, TOP + if (labels.isEmpty()) 0f else ChartText.LABEL_H / 2, widthCss - right, heightCss - LABEL_GAP - ChartText.X_LABEL_H)
        }

        fun x(ms: Long): Float = x(ms.toDouble())
        private fun x(ms: Double): Float = (grid.left + (ms - first) / span * grid.width()).toFloat()
        fun y(v: Double): Float = (grid.bottom - (v - scale.min) / (scale.max - scale.min) * grid.height()).toFloat()

        /** A place's width, and its bars ([columns]). */
        val bars = columns((band / span).toFloat() * grid.width())

        val timeLabels = timeLabelLayout(ticks, { x(it).toDouble() }, labelMinutes, ::raw, density = density)

        /** [pan]: fingers move it, and its series are drawn apart, on past the plot as far as their own window goes. */
        fun scene(ink: EnergyInk, pan: ChartPan? = null): ChartScene {
            val s = ChartScene()
            s.straight = pan != null
            s.plotted(grid, first, span)
            val lines = Path()
            val marks = Path()
            fun snap(at: Float) = ECharts.subPixel(at.toDouble(), 1f)
            if (labels.isNotEmpty()) for (v in scale.ticks) snap(y(v)).let { lines.moveTo(grid.left, it); lines.lineTo(grid.right, it); marks.moveTo(grid.left - TICK, it); marks.lineTo(grid.left, it) }
            for (tick in ticks) snap(x(tick.value)).let { lines.moveTo(it, grid.top); lines.lineTo(it, grid.bottom) }
            for (l in timeLabels) snap(x(l.tick.value)).let { marks.moveTo(it, grid.bottom); marks.lineTo(it, grid.bottom + TICK) }
            snap(grid.left).let { marks.moveTo(it, grid.top); marks.lineTo(it, grid.bottom) }
            s.stroke(ChartScene.Stroke(lines, ink.divider, 1f, null))
            s.stroke(ChartScene.Stroke(marks, ink.divider, 1f, null))
            if (pan == null) series(ink, drawn, grid, s::fill, s::stroke)
            else pan.drawn?.let { at(it, values) }?.let { wide ->
                val room = RectF(x(wide.first), grid.top, x(wide.first + wide.span), grid.bottom)
                // A bar the axis has no room for yet comes with the axis that has, as its place does in the chart itself.
                val later = HashSet<Long>()
                for (d in wide.drawn) if (d.series.line == null) for ((i, p) in d.points.withIndex()) if (d.to[i] !in scale.min..scale.max && p.x !in window.first..window.second) later += p.x
                series(ink, wide.drawn, room, { s.series += it }, { s.series += it }, later)
                for (d in wide.drawn) for ((i, p) in d.points.withIndex()) if (d.to[i] !in scale.min..scale.max) {
                    val line = d.series.line != null
                    val from = d.points[if (line) max(0, i - 1) else i].x.toDouble()
                    val until = d.points[if (line) min(d.points.size - 1, i + 1) else i].x.toDouble()
                    pan.leaves(from, until, window.first.toDouble(), window.second.toDouble()) { (it - axis.min) / (axis.max - axis.min).toDouble() * 100 }
                }
            }
            for ((i, v) in (if (labels.isEmpty()) emptyList() else scale.ticks).withIndex()) s.text(ChartScene.Text(labels[i], grid.left - LABEL_GAP, y(v), Paint.Align.RIGHT, ink.primary, false))
            if (!unit.isNullOrBlank()) s.text(ChartScene.Text(unit, grid.left, grid.top - 2f - ChartText.NAME_H / 2, Paint.Align.LEFT, ink.primary, false, rtl = pageRtl()))
            for (l in timeLabelTexts(timeLabels, grid.bottom + LABEL_GAP + ChartText.X_LABEL_H / 2, ink.primary)) s.text(l)
            return s
        }

        /** ECharts' order: by `z`, and in one the bars, the areas under lines, then the lines; all cut to [room]; no bars at the times [without]. */
        private fun series(ink: EnergyInk, drawn: List<Stacked>, room: RectF, fill: (ChartScene.Fill) -> Unit, stroke: (ChartScene.Stroke) -> Unit, without: Set<Long> = emptySet()) {
            val palette = ink.palette
            for (z in drawn.map { it.series.z }.distinct().sorted()) {
                val here = drawn.filter { it.series.z == z }
                here.filter { it.series.line == null }.forEach { bars(palette, it, room, fill, stroke, without) }
                val paths = here.filter { it.series.line != null }.map { it to line(it, ink.dp) }
                for ((d, _) in paths) if (d.series.line == EnergySeries.Line.POWER) area(palette, d, ink.dp, room, fill)
                for ((d, line) in paths) stroke(line(ink, d, line, room))
            }
        }

        /** The time of the bar or point nearest to [x], for a tap in the grid; null outside it, or with nothing there. */
        fun timeAt(x: Float, y: Float): Long? {
            if (!grid.contains(x, y)) return null
            return times.minByOrNull { abs(x(it) - x) }
        }

        /** Every time the chart has a point at, in order. */
        val times: List<Long> get() = drawn.filter { it.series.line != EnergySeries.Line.ZERO }.flatMap { d -> d.points.map { it.x } }.distinct().sorted()

        /** Whether [time] is in the grid: the point past a zoomed chart's end isn't. */
        fun shows(time: Long): Boolean = x(time).let { it >= grid.left - 0.5f && it <= grid.right + 0.5f }

        /** ECharts' axis pointer at [time], a dashed line, with a dot on each of the lines there. */
        fun pointer(
            time: Long,
            ctx: VitroCardContext,
            palette: EnergyColorSnapshot = EnergyColorSnapshot(ctx.theme, emptyMap(), ctx.primaryInk),
        ): ChartScene {
            val s = ChartScene()
            if (!shows(time)) return s
            val at = ECharts.subPixel(x(time).toDouble(), 1f)
            s.stroke(ChartScene.Stroke(Path().apply { moveTo(at, grid.top); lineTo(at, grid.bottom) }, ctx.livePaint("info-color"), 1f, null, floatArrayOf(4f, 2f)))
            for (d in drawn) {
                if (d.series.line == null || d.series.line == EnergySeries.Line.ZERO) continue
                val i = d.points.indexOfFirst { it.x == time }
                if (i >= 0) s.fill(ChartScene.Fill(Path().apply { addCircle(x(time), y(d.to[i]), POINT, Path.Direction.CW) }, d.series.color?.let(palette::colorOf) ?: palette.primaryText, null))
            }
            return s
        }

        /** A series' bars, each cut to the [room], half see-through in a 1 px border. */
        private fun bars(palette: EnergyColorSnapshot, d: Stacked, room: RectF, fill: (ChartScene.Fill) -> Unit, stroke: (ChartScene.Stroke) -> Unit, without: Set<Long>) {
            val (width, offsets) = bars
            val offset = offsets.getValue(d.series.stack)
            val path = Path()
            val corners = FloatArray(8)
            for ((i, p) in d.points.withIndex()) {
                if (p.y == 0.0 || p.x in without) continue
                val left = max(x(p.x) + offset, room.left)
                val right = min(x(p.x) + offset + width, room.right)
                if (right < left) continue
                val top = y(max(d.from[i], d.to[i]))
                val bottom = y(min(d.from[i], d.to[i]))
                val r = if (p.cap == EnergyCap.TOP || p.cap == EnergyCap.BOTTOM) min(CORNER, min((right - left) / 2, bottom - top)) else 0f
                // Also with no corner to round: up to Android 11 a Path piles boxes added by addRect up in a Region.
                val up = p.cap == EnergyCap.TOP
                for (c in corners.indices) corners[c] = if (up == c < 4) r else 0f
                path.addRoundRect(left, top, right, bottom, corners, Path.Direction.CW)
            }
            val color = d.series.color?.let(palette::colorOf) ?: return
            fill(ChartScene.Fill(path, see(color, if (d.series.compare) 0x32 else 0x7F), null))
            stroke(ChartScene.Stroke(path, see(color, if (d.series.compare) 0x7F else 0xFF), 1f, null, miter = true))
        }

        private fun smooth(line: EnergySeries.Line?) = if (line == EnergySeries.Line.POWER || line == EnergySeries.Line.USAGE) 0.4 else 0.0
        private fun xs(d: Stacked) = DoubleArray(d.points.size) { x(d.points[it].x).toDouble() }

        private fun line(d: Stacked, dpr: Float): Path = pen(d, dpr).apply { finish() }.path

        private fun pen(d: Stacked, dpr: Float) = ChartPen(Path(), dpr).also { ECharts.polyline(xs(d), DoubleArray(d.points.size) { i -> y(d.to[i]).toDouble() }, smooth(d.series.line), it) }

        /** The area between a line and the one it's stacked on, fading toward the axis. */
        private fun area(palette: EnergyColorSnapshot, d: Stacked, dpr: Float, room: RectF, fill: (ChartScene.Fill) -> Unit) {
            val pen = pen(d, dpr)
            ECharts.polyline(xs(d), DoubleArray(d.points.size) { i -> y(d.from[i]).toDouble() }, smooth(d.series.line), pen, reverse = true, continuePath = true)
            pen.close()
            val path = pen.path
            val box = RectF().also { @Suppress("DEPRECATION") path.computeBounds(it, true) }
            val color = d.series.color?.let(palette::colorOf) ?: return
            val (outer, inner) = if (d.series.stack == "positive") box.top to box.bottom else box.bottom to box.top
            // From 0.75 to 0.25, at the 0.7 ECharts draws an area. One of no height has no gradient to speak of.
            val shader = if (box.height() <= 0f) null else LinearGradient(0f, outer, 0f, inner, see(color, 0x86), see(color, 0x2D), Shader.TileMode.CLAMP)
            fill(ChartScene.Fill(path, if (shader == null) see(color, 0x2D) else color, ECharts.lineClip(room, 1f), shader))
        }

        private fun line(ink: EnergyInk, d: Stacked, line: Path, room: RectF): ChartScene.Stroke {
            val color = d.series.color?.let(ink.palette::colorOf) ?: ink.forecast
            val (width, dash) = when (d.series.line) {
                EnergySeries.Line.FORECAST -> 1.5f to floatArrayOf(7f, 5f)
                EnergySeries.Line.USAGE -> 1.5f to floatArrayOf(7f, 2f)
                EnergySeries.Line.ZERO -> 1.5f to null
                else -> 1f to null
            }
            return ChartScene.Stroke(line, color, width, ECharts.lineClip(room, width), dash)
        }
    }

    companion object {
        /** `FALLBACK_BAND_WIDTH_RATIO`. */
        private const val LONE_BAR = 0.8
        private const val BAR_MAX = 50f

        /** The grid as configured: 15 px over it and 1 at its sides. */
        private const val TOP = 15f
        private const val EDGE = 1f
        private const val LABEL_GAP = 8f
        private const val TICK = 5f
        private const val POINT = 3f
        private const val CORNER = 4f
        private const val TIME_SPLITS = 6

        /** Long enough for `formatTimeLabel` to name months. */
        private const val MONTHS = 90.0 * 24 * 60

        /** [color] as see-through as [alpha] (0 to 255). */
        internal fun see(color: Int, alpha: Int) = (color and 0xFFFFFF) or (alpha shl 24)
    }
}
