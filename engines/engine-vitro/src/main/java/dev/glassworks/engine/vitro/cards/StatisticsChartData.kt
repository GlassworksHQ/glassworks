/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * `lttbIndices` is ported to Kotlin from Apache ECharts 6.1.0 (https://github.com/apache/echarts), Copyright 2017-2026 The
 * Apache Software Foundation, under the Apache License 2.0 (LICENSES/Apache-2.0.txt): `src/data/DataStore.ts`
 * (`lttbDownSample`) and `src/processor/dataSample.ts`. Changed: it gives the kept points' indices, not a new store.
 */

package dev.glassworks.engine.vitro.cards

import android.os.Handler
import android.util.Log
import dev.glassworks.engine.vitro.energy.EnergyRange
import dev.glassworks.engine.vitro.ui.CardSurface
import org.json.JSONObject
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Every card shares one thread for sampling series, one for history [lines] and one for [labels]. Preparing
 * captions for the far end of a long page must never hold up the next data for a visible chart.
 */
object GraphWork {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "vitro-graph").apply { isDaemon = true } }

    /** Jobs started and not yet handed to the main thread (the parity harness waits for none before drawing). */
    val pending = AtomicInteger()

    /** The history lines' own thread ([HistoryWork]): a history's lines don't wait for another card's answer to be read. */
    internal val lines: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "vitro-lines").apply { isDaemon = true } }

    private val sequence = AtomicLong()
    private class LabelTask(val visible: Boolean, val work: Runnable) : Runnable by work, Comparable<LabelTask> {
        private val order = sequence.getAndIncrement()
        override fun compareTo(other: LabelTask): Int =
            if (visible == other.visible) order.compareTo(other.order) else other.visible.compareTo(visible)
    }

    private val labelWorker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, PriorityBlockingQueue<Runnable>()) { r ->
        Thread(r, "vitro-labels").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 }
    }

    /** A barrier submitted here waits behind both visible and offscreen charts, in submission order within each group. */
    internal val labels = Executor { labelWorker.execute(LabelTask(false, it)) }

    /** Runs [work] on the graph thread and [done] with its result on [main]; a failed job is logged and dropped. */
    fun <T> run(main: Handler, work: () -> T, done: (T) -> Unit) = run(main, work, executor, done)

    /** The worker publishes the finished pixels itself. A subsequent invalidation needn't run for them to be ready. */
    internal fun render(visible: Boolean, failed: () -> Unit = {}, work: () -> Unit) {
        pending.incrementAndGet()
        labelWorker.execute(LabelTask(visible) {
            try {
                runCatching(work).onFailure {
                    failed()
                    Log.w("VitroGraph", "graph drawing failed", it)
                }
            } finally {
                pending.decrementAndGet()
            }
        })
    }

    internal fun <T> run(main: Handler, work: () -> T, on: Executor, done: (T) -> Unit) {
        pending.incrementAndGet()
        on.execute {
            val result = runCatching(work)
            val posted = main.post {
                try {
                    result.onSuccess(done).onFailure { Log.w("VitroGraph", "graph data failed", it) }
                } finally {
                    pending.decrementAndGet()
                }
            }
            if (!posted) pending.decrementAndGet()
        }
    }
}

/**
 * The statistics graph's data (`statistics-chart-data.ts`) and the down-sampling HA's chart applies to it before it
 * draws, as pure functions of what the card read on the main thread, so they can run on [GraphWork]'s thread:
 *
 * - every series but a band's edges: `ha-chart-base`'s `minmax` (`downSampleLineData`), one frame per device pixel of
 *   the chart's width, which keeps each frame's lowest and highest point and its gap markers;
 * - a band's edges (`sampling: "lttb"`): ECharts' own `dataSample` processor when a series has more points than the
 *   grid has device pixels, which keeps the gaps (a frame's first null) and leaves the band's area on the top edge's
 *   points, as ECharts' stack does.
 */
object StatisticsChartData {
    /** What the card read on the main thread: the answer, and the names, states and units of its statistics. */
    data class Input(
        val ids: List<String>,
        val result: JSONObject,
        val statTypes: List<String>,
        val hideLegend: Boolean,
        val names: Map<String, String>,
        /** Each statistic's entity state now, when it's a number. */
        val current: Map<String, Double?>,
        /** Each statistic's display unit (`getDisplayUnit`). */
        val statUnits: Map<String, String?>,
        /** The chart's unit. */
        val unit: String?,
        /** The graph colors by index. */
        val colors: List<Int>,
        /** Per-statistic `entities[].color` resolved via HA's `theme2hex` (#5596). */
        val entityColors: Map<String, Int> = emptyMap(),
        val nowMs: Long,
        val minYAxis: Double?,
        val maxYAxis: Double?,
        val fitYData: Boolean,
        /** Down-sample as HA 2026.12's frontend does ([HaGraph.downSample]'s `holdLast`). */
        val since202612: Boolean = true,
        /** Values that differ only by rounding are one value ([LineChartSpec.noiseIsFlat]). */
        val noiseIsFlat: Boolean = false,
        /** The card's recorder `period` (e.g. `"month"` forces a month x-axis as `statistics-chart` does). */
        val period: String? = null,
        /** The time axis over the energy date picker's period; null: from the first point to the last. */
        val picked: EnergyRange? = null,
        /** HA's words for the [statTypes], which a single statistic's legend names. */
        val typeNames: Map<String, String> = emptyMap(),
        /** `chart_type: bar`: a bar for each bucket ([StatisticsBarChart]) instead of lines and bands. */
        val bars: Boolean = false,
    ) {
        /** Where a bucket's bar stands: in the middle of an hour or five minutes, else at its start. */
        internal fun barTime(start: Double, end: Double) = if (period == "5minute" || period == "hour") (start + end) / 2 else start
    }

    /** One series before sampling: its points, and for a band's top edge the band's bottom edge at the same rows. */
    class Series(
        val xs: DoubleArray, val ys: DoubleArray, val color: Int,
        /** A band's area's color, or a bar's inside its border of [color]. */
        val areaColor: Int,
        /** Sampled by ECharts' LTTB (a band's edge), else by `minmax`. */
        val lttb: Boolean,
        /** The values LTTB chooses by: a band top's height over its bottom (`|top - bottom|`), else [ys]. */
        val sampleBy: DoubleArray,
        /** A band's top edge: the bottom edge's values at the same rows, the area's lower side. */
        val bandBottom: DoubleArray?,
        /** The statistic and the type it's of. */
        val statistic: String, val type: String,
    )

    class Built(val series: List<Series>, val legend: List<LegendItem>, val minX: Long, val maxX: Long) {
        internal fun made() = series.map { it.statistic to it.type }
    }

    /** The chart, ready to draw: its sampled lines, legend and the time axis' span. */
    class Prepared internal constructor(
        val lines: List<ChartLine>, val legend: List<LegendItem>, val minX: Long, val maxX: Long,
        internal val input: Input,
        /** The bars, for a chart of them; [lines] is empty then. */
        val bars: StatisticsBarChart? = null,
        /** The statistic and the type each of [lines] or [bars] is of, in their order. */
        internal val made: List<Pair<String, String>> = emptyList(),
        /** For each of [lines] that ECharts samples itself, a band's edge, all its points and how a zoomed part of them is sampled. */
        private val whole: List<Band?> = emptyList(),
    ) {
        /** Statistics came, but nothing of the types asked for. */
        val empty: Boolean get() = lines.isEmpty() && bars == null

        /**
         * The line chart's spec for a [heightCss] high chart, and what of it shows at [zoom]. Lines are sampled once
         * (`ha-chart-base` does it before ECharts gets them), a band's edges again for each part.
         */
        fun spec(heightCss: Float, zoom: ChartZoom = ChartZoom.WHOLE): LineChartSpec {
            val lines = if (!zoom.isZoomed) lines else {
                val (lo, hi) = zoom.times(minX, maxX)
                lines.mapIndexed { i, line -> whole.getOrNull(i)?.at(lo, hi) ?: line }
            }
            // ha-chart-base: differenceInMinutes(axis.max || new Date(), axis.min); a max is only set over a picked period.
            val minutes = floor(((input.picked?.end ?: input.nowMs) - minX) / 60000.0)
            val monthPeriod = input.period == "month"
            return LineChartSpec(lines, minX, maxX, input.unit, heightCss, true, input.minYAxis, input.maxYAxis,
                minInterval = if (monthPeriod) 28 * ECharts.DAY else null, labelMinutes = minutes, fitYData = input.fitYData,
                timeAxisPeriod = if (monthPeriod) "month" else null, noiseIsFlat = input.noiseIsFlat).let { if (zoom.isZoomed) it.at(zoom) else it }
        }
    }

    /** A band's edge with all its points ([Series.lttb]), sampled for a grid [gridPx] device px wide. */
    internal class Band(private val s: Series, private val gridPx: Float) {
        /** All of it, or what's from [lo] to [hi] with the point past each ([ChartLine.inWindow]). */
        fun at(lo: Double = Double.NEGATIVE_INFINITY, hi: Double = Double.POSITIVE_INFINITY): ChartLine {
            val shown = windowOf(s.xs, lo, hi)
            val keep = lttbIndices(s.sampleBy.pick(shown), gridPx).let { k -> IntArray(k.size) { shown[k[it]] } }
            val xs = s.xs.pick(keep)
            val bottom = s.bandBottom?.let { ChartLine(xs, it.pick(keep), 0, smooth = 0.4) }
            return ChartLine(xs, s.ys.pick(keep), s.color, 1.5f, smooth = 0.4, bandBottom = bottom, areaColor = s.areaColor)
        }
    }

    /** [build] then [sample], for a [widthCss] wide chart at [density], without what the legend has [hidden]. */
    fun prepare(input: Input, widthCss: Float, density: Float, hidden: Set<String> = emptySet()): Prepared =
        sample(input, build(input, hidden), widthCss, density)

    /**
     * `generateStatisticsChartData` for lines and bars: per statistic a series per type, its band and the legend. What the
     * legend has [hidden] is there without points: a statistic, by its id (`hiddenStats`), or with only one, a type of it.
     */
    fun build(input: Input, hidden: Set<String> = emptySet()): Built {
        val out = ArrayList<Series>()
        val legendItems = ArrayList<LegendItem>()
        val statLegend = ArrayList<LegendItem>()
        var colorIndex = 0
        var minX = Long.MAX_VALUE
        var maxX = Long.MIN_VALUE
        // The axis is over the statistics that show, or over them all when none does.
        var everyMin = Long.MAX_VALUE
        var everyMax = Long.MIN_VALUE
        val result = input.result
        val statTypes = input.statTypes
        // The chart's end (statistics-chart-data): the latest bucket start of any statistic, never after now.
        val nowD = input.nowMs.toDouble()
        val limit = min(nowD, input.picked?.end?.toDouble() ?: input.ids.mapNotNull { id ->
            result.optJSONArray(id)?.takeIf { it.length() > 0 }?.let { a -> StatisticsGraphCardView.rowTime(a.optJSONObject(a.length() - 1)?.opt("start")) }
        }.maxOrNull() ?: nowD)
        for (id in input.ids) {
            val rows = result.optJSONArray(id) ?: continue
            if (rows.length() == 0) continue
            val stats = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
            val color = input.entityColors[id] ?: input.colors.getOrElse(colorIndex++) { input.colors.lastOrNull() ?: 0 }
            val name = input.names[id] ?: id
            // recorder.isExternalStatistic: a source and key separated by a colon.
            val entity = ':' !in id
            fun has(type: String) = stats.any { it.has(type) && !it.isNull(type) }
            val hasMean = "mean" in statTypes && has("mean")
            val hasMax = "max" in statTypes && has("max")
            val hasMin = "min" in statTypes && has("min")
            val drawBands = listOf(hasMean, hasMax, hasMin).count { it } > 1
            val bandTop = if (hasMax) "max" else "mean"
            val bandBottom = if (hasMin) "min" else "mean"
            val sorted = if (drawBands) StatisticsGraphCardView.sortBandTypes(statTypes) else statTypes
            val types = sorted.filter { has(it) }
            // Without its bottom edge a band's top is a line.
            val isBandTop: (String) -> Boolean = { t -> drawBands && t == bandTop && bandTop != bandBottom && "$id-$bandBottom" !in hidden }
            // Points per type: each stat at its start, gaps where a stat doesn't start where the last one ended,
            // then the last one's end. A band's top also keeps its bottom edge and its height at the same rows.
            // Duplicate types share a column, just as they share a key in the legend.
            val columns = types.distinct().associateWith { Column(it, stats.size + 2, isBandTop(it)) }
            val series = Array(types.size) { columns.getValue(types[it]) }
            var prevStart = Double.NaN
            var prevEnd = Double.NaN
            var prevBottom = Double.NaN
            var prevHeight = Double.NaN
            var firstSum = Double.NaN
            for (st in stats) {
                val start = StatisticsGraphCardView.rowTime(st.opt("start")) ?: continue
                if (prevStart == start) continue
                val rowEnd = StatisticsGraphCardView.rowTime(st.opt("end")) ?: continue
                prevStart = start
                if (start > limit) continue
                // Hold the last value up to the gap, then break the line.
                if (!prevEnd.isNaN() && prevEnd != start) {
                    for (s in series) {
                        s.push(prevEnd, s.last, prevBottom, prevHeight)
                        s.push(prevEnd, Double.NaN, Double.NaN, Double.NaN)
                    }
                }
                fun value(t: String) = if (st.has(t) && !st.isNull(t)) st.optDouble(t) else Double.NaN
                // LTTB samples a band by its height. A missing edge stays a gap.
                val bottom = if (drawBands) value(bandBottom) else Double.NaN
                val top = if (drawBands) value(bandTop) else Double.NaN
                val height = if (top.isNaN() || bottom.isNaN()) Double.NaN else abs(top - bottom)
                for (s in series) {
                    val v = value(s.type)
                    // A cumulative sum starts at zero at the first known value in the window.
                    s.last = when {
                        s.type != "sum" -> v
                        firstSum.isNaN() -> { firstSum = v; 0.0 }
                        else -> (if (v.isNaN()) 0.0 else v) - firstSum
                    }
                }
                val at = if (input.bars) input.barTime(start, rowEnd) else start
                for (s in series) s.push(at, s.last, bottom, height)
                if (!input.bars) {
                    prevEnd = min(rowEnd, limit)
                    prevBottom = bottom
                    prevHeight = height
                }
            }
            if (!prevEnd.isNaN()) for (s in series) s.push(prevEnd, s.last, prevBottom, prevHeight)
            // The current state at now when the statistics reach within 10 minutes of it, in the chart's unit (or
            // when either is unknown): a live value in another unit isn't converted.
            val current = input.current[id]
            val statUnit = input.statUnits[id]
            val sameUnit = input.unit == null || statUnit == null || input.unit == statUnit
            if (entity && nowD - limit <= 600_000 && current != null && sameUnit) {
                // For a band, the current value is both its top and its bottom: its height is 0.
                for (s in series) if (s.type != "sum" && s.type != "change") s.push(nowD, current, current, 0.0)
            }
            for (t in types) {
                val band = drawBands && (t == bandTop || t == bandBottom)
                val dim = band && hasMin && hasMax && hasMean || "state" in statTypes && (t == "change" || t == "sum")
                // A hidden legend hides these too (`color + "00"`); shown, they're at half opacity.
                val lineColor = if (dim) CardSurface.withAlpha(color, if (input.hideLegend) 0f else 0x7F / 255f) else color
                val column = columns.getValue(t)
                val lx = column.xs.array()
                val ly = column.ys.array()
                val off = id in hidden || "$id-$t" in hidden
                // HA sets areaStyle: { color: color + "3F" } with no opacity; ECharts' LineView defaults
                // areaStyle.opacity to 0.7 -> alpha round(0x3F * 0.7) = 44 (0x2C) (#2375).
                val inside = if (input.bars) CardSurface.withAlpha(color, (if (band) 0x3F else 0x7F) / 255f) else areaStyleColor(color, 0x3F)
                out += if (off) Series(NO_POINTS, NO_POINTS, lineColor, inside, lttb = band, sampleBy = NO_POINTS, bandBottom = null, statistic = id, type = t)
                else Series(lx, ly, lineColor, inside, lttb = band,
                    sampleBy = column.heights?.array() ?: ly,
                    bandBottom = column.bottoms?.array(), statistic = id, type = t)
                // The legend's dot is a line's color, or a bar's inside (`dataset.color`).
                val dot = if (input.bars) inside else lineColor
                legendItems += LegendItem("$id-$t", "$name (${input.typeNames[t] ?: t})", dot, null, opens = entity, entity = id)
                // With several statistics, one entry each: its mean, else its first series.
                if (if (hasMean) t == "mean" else statLegend.none { it.id == id }) {
                    statLegend += LegendItem(id, name, dot, null, opens = entity)
                }
                lx.forEach { x -> if (!x.isNaN()) { everyMin = min(everyMin, x.toLong()); everyMax = max(everyMax, x.toLong()) } }
                if (id !in hidden) lx.forEach { x -> if (!x.isNaN()) { minX = min(minX, x.toLong()); maxX = max(maxX, x.toLong()) } }
            }
        }
        // HA groups by statistic only if several statistics supplied the requested types.
        val legend = if (input.hideLegend) emptyList() else if (statLegend.size > 1) statLegend else legendItems
        if (minX > maxX) { minX = everyMin; maxX = everyMax }
        return Built(out, legend, input.picked?.start ?: minX, input.picked?.end ?: maxX)
    }

    /** Points for one statistic type. Only a band's top also keeps its height and bottom edge. */
    private class Column(val type: String, capacity: Int, top: Boolean) {
        val xs = ChartValues(capacity)
        val ys = ChartValues(capacity)
        val heights = if (top) ChartValues(capacity) else null
        val bottoms = if (top) ChartValues(capacity) else null
        var last = Double.NaN

        fun push(x: Double, y: Double, bottom: Double, height: Double) {
            xs.add(x)
            ys.add(y)
            heights?.add(height)
            bottoms?.add(bottom)
        }
    }

    private val NO_POINTS = DoubleArray(0)

    /**
     * Down-samples [built] for a [widthCss] wide chart at [density], as HA's chart does before it draws (see the
     * object's comment).
     */
    fun sample(input: Input, built: Built, widthCss: Float, density: Float): Prepared {
        if (built.series.isEmpty()) return Prepared(emptyList(), built.legend, built.minX, built.maxX, input)
        // The grid ECharts samples for is the one as configured, 1 px in at both sides: it makes room for the labels only
        // once the data is processed (`Grid.create`, whose `resize` is told `beforeDataProcessing`).
        val gridWidth = widthCss - 2f
        if (input.bars) return Prepared(emptyList(), built.legend, built.minX, built.maxX, input, StatisticsBarChart.of(input, built, gridWidth * density), built.made())
        val frames = widthCss * density
        // ha-chart-base's minmax frames run from the x axis' min (the earliest point), to its max over a picked period.
        val minX = built.minX.toDouble()
        val bands = built.series.map { s -> if (s.lttb) Band(s, gridWidth * density) else null }
        val lines = built.series.mapIndexed { i, s ->
            bands[i]?.at() ?: run {
                val (xs, ys) = HaGraph.downSample(s.xs, s.ys, frames.toDouble(), minX, input.picked?.end?.toDouble(), input.since202612)
                ChartLine(xs, ys, s.color, 1.5f, smooth = 0.4)
            }
        }
        return Prepared(lines, built.legend, built.minX, built.maxX, input, made = built.made(), whole = bands)
    }

    /**
     * ECharts' `dataSample` for `sampling: "lttb"`: nothing for 10 points or fewer, or when there are no more than
     * about one per device pixel of the grid ([sizePx]); else `DataStore.lttbDownSample` at that rate. Returns the
     * indices of [values] kept (NaN is a null).
     */
    fun lttbIndices(values: DoubleArray, sizePx: Float): IntArray {
        val len = values.size
        val all = IntArray(len) { it }
        if (len <= 10 || sizePx <= 0f) return all
        val rate = (len / sizePx.toDouble()).let { if (it.isFinite()) jsRound(it) else return all }
        if (rate <= 1) return all
        val frameSize = rate.toInt()
        val out = ArrayList<Int>(min((ceil(len.toDouble() / frameSize).toInt() + 2) * 2, len))
        var current = 0
        out += current
        var i = 1
        while (i < len - 1) {
            val nextFrameStart = min(i + frameSize, len - 1)
            val nextFrameEnd = min(i + frameSize * 2, len)
            val avgX = (nextFrameEnd + nextFrameStart) / 2.0
            var avgY = 0.0
            for (idx in nextFrameStart until nextFrameEnd) {
                val y = values[idx]
                if (y.isNaN()) continue
                avgY += y
            }
            avgY /= (nextFrameEnd - nextFrameStart)
            val frameStart = i
            val frameEnd = min(i + frameSize, len)
            val pointAX = (i - 1).toDouble()
            val pointAY = values[current]
            var maxArea = -1.0
            var next = frameStart
            var firstNaN = -1
            var countNaN = 0
            for (idx in frameStart until frameEnd) {
                val y = values[idx]
                if (y.isNaN()) {
                    countNaN++
                    if (firstNaN < 0) firstNaN = idx
                    continue
                }
                val area = abs((pointAX - avgX) * (y - pointAY) - (pointAX - idx) * (avgY - pointAY))
                if (area > maxArea) { maxArea = area; next = idx }
            }
            if (countNaN > 0 && countNaN < frameEnd - frameStart) {
                // A frame's first null stays, in order, so a gap survives.
                out += min(firstNaN, next)
                next = max(firstNaN, next)
            }
            out += next
            current = next
            i += frameSize
        }
        out += len - 1
        return out.toIntArray()
    }

    /** JavaScript's `Math.round`: halves round up. */
    private fun jsRound(v: Double): Double = floor(v + 0.5)
}
