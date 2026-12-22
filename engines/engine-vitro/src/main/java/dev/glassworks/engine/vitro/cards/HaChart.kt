/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * Parts are ported to Kotlin from Apache ECharts 6.1.0 (https://github.com/apache/echarts), Copyright 2017-2026 The Apache
 * Software Foundation, under the Apache License 2.0 (LICENSES/Apache-2.0.txt): `src/util/number.ts` (not its `quantile`),
 * `src/coord/axisNiceTicks.ts`, `src/coord/scaleRawExtentInfo.ts`, `src/scale/Time.ts`, `src/chart/line/helper.ts`,
 * `src/chart/line/poly.ts` and `src/chart/helper/createClipPathFromCoordSys.ts`. The time axis' levels in `scale/Time.ts`
 * were copied from d3.js, Copyright 2010-2016 Mike Bostock, under the BSD 3-Clause License. And from zrender 6.1.0
 * (https://github.com/ecomfe/zrender), Copyright (c) 2017, Baidu Inc., under the BSD 3-Clause License
 * (LICENSES/BSD-3-Clause.txt): `src/graphic/helper/subPixelOptimize.ts` and `src/canvas/helper.ts`. Changed: only what
 * Home Assistant's charts use, on Android's own canvas.
 */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.primaryMetrics
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sqrt

/**
 * What Home Assistant's charts get from ECharts 6.1.0 (the version frontend 20261125.1 bundles, as 20261028.x did), ported for the
 * history and statistics graphs: the nice value scale (`util/number.ts` `nice`, `coord/axisNiceTicks.ts`), the
 * calendar-aligned time ticks (`scale/Time.ts`), label overlap hiding (`label/labelLayoutHelper.ts`), step lines
 * (`chart/line/helper.ts`) and the smoothed polyline (`chart/line/poly.ts`). Plus HA's own axis rules
 * (`components/chart/y-axis-fraction-digits.ts`, `axis-label.ts`).
 */
object ECharts {
    const val SECOND = 1000L
    const val MINUTE = 60 * SECOND
    const val HOUR = 60 * MINUTE
    const val DAY = 24 * HOUR

    /** `nice(val, round)`: 1, 2, 3, 5 or 10 times a power of ten. */
    fun nice(v: Double, roundMode: Boolean): Double {
        if (v == 0.0 || !v.isFinite()) return 1.0
        val exponent = floor(log10(v))
        val exp10 = 10.0.pow(exponent)
        val f = v / exp10
        val nf = if (roundMode) {
            when { f < 1.5 -> 1.0; f < 2.5 -> 2.0; f < 4 -> 3.0; f < 7 -> 5.0; else -> 10.0 }
        } else {
            when { f < 1 -> 1.0; f < 2 -> 2.0; f < 3 -> 3.0; f < 5 -> 5.0; else -> 10.0 }
        }
        val out = nf * exp10
        return if (exponent >= -20) roundTo(out, if (exponent < 0) (-exponent).toInt() else 0) else out
    }

    /** `getPrecision`: how many decimals [v] needs. */
    fun precision(v: Double): Int {
        if (v.isNaN()) return 0
        if (v > 1e-14) {
            var e = 1.0
            for (i in 0 until 15) {
                if (round(v * e) / e == v) return i
                e *= 10
            }
        }
        return BigDecimal(v.toString()).stripTrailingZeros().scale().coerceAtLeast(0)
    }

    /** `round(x, precision)`: `+x.toFixed(precision)`. */
    fun roundTo(x: Double, p: Int): Double =
        if (!x.isFinite()) x else BigDecimal(x).setScale(p.coerceIn(0, 20), RoundingMode.HALF_UP).toDouble()

    /** `addSafe`: a stack's sum with no more decimals than its parts have, 1.2 and not 1.2000000000000002. */
    fun addSafe(a: Double, b: Double): Double {
        if (a == 0.0) return b
        val p = maxOf(decimals(a), decimals(b))
        // Numbers of so many decimals (a sensor's mean) have none to clean up: their sum's error is as small as theirs.
        if (p > DECIMALS) return a + b
        val scale = POWERS[p]
        val shifted = (a + b) * scale
        // Both parts are whole at this scale, so their sum is the whole number beside it.
        return if (abs(shifted) < 1e15) Math.rint(shifted) / scale else a + b
    }

    /** [precision] without a text for each number: past [DECIMALS] it doesn't matter by how much. */
    private fun decimals(v: Double): Int {
        val m = abs(v)
        for (i in 0..DECIMALS) if (Math.rint(m * POWERS[i]) / POWERS[i] == m) return i
        return DECIMALS + 1
    }

    private const val DECIMALS = 12
    private val POWERS = DoubleArray(DECIMALS + 1) { Math.pow(10.0, it.toDouble()) }

    /** A value axis: its extent and the values of its ticks, and whether a bound past the data turned it over. */
    class ValueScale(val min: Double, val max: Double, val ticks: List<Double>, val inverse: Boolean = false)

    /**
     * An interval scale over data [dataMin]..[dataMax] widened by [boundaryGap] of the span on each side unless
     * [fixMin] / [fixMax] pin an end (`scaleRawExtentInfo.ts`), then niced to [splitNumber] intervals.
     */
    fun valueScale(dataMin: Double, dataMax: Double, fixMin: Double?, fixMax: Double?, boundaryGap: Double, splitNumber: Int = 5): ValueScale {
        val span = (dataMax - dataMin).takeIf { it != 0.0 } ?: abs(dataMin)
        var lo = fixMin ?: (dataMin - boundaryGap * span)
        var hi = fixMax ?: (dataMax + boundaryGap * span)
        // A bound past the data (`max` under it, `min` over it): ECharts swaps the ends, keeps which one is fixed as
        // it was, and turns the axis over (scaleRawExtentInfo's `needToggleAxisInverse`).
        val inverse = lo > hi
        if (inverse) { val t = lo; lo = hi; hi = t }
        if (lo == hi) {
            // intervalScaleEnsureValidExtent
            if (lo != 0.0) {
                val e = abs(lo)
                if (fixMax == null) { hi += e / 2; lo -= e / 2 } else lo -= e / 2
            } else hi = 1.0
        }
        val interval = nice((hi - lo) / splitNumber, true)
        val p = precision(interval)
        if (fixMin == null) lo = roundTo(floor(lo / interval) * interval, p)
        if (fixMax == null) hi = roundTo(ceil(hi / interval) * interval, p)
        val ticks = ArrayList<Double>()
        var t = roundTo(ceil(lo / interval) * interval, p)
        if (t > lo) ticks += lo
        // A pinned top is the end itself: no tolerance past it (a rounded tick above 0.29999… isn't drawn, 0.3 is).
        val last = if (fixMax != null) hi else hi + interval * 1e-9
        while (t <= last && ticks.size < 100) {
            ticks += t
            val next = roundTo(t + interval, p)
            // IntervalScale stops when rounding no longer moves the tick (an interval below what 20 places hold).
            if (next <= t) break
            t = next
        }
        if (ticks.last() < hi) ticks += hi
        return ValueScale(lo, hi, ticks, inverse)
    }

    /** One time-axis tick: its value, level (higher wins overlaps) and whether it's an extent end (no label). */
    class TimeTick(val value: Long, val level: Int, val notNice: Boolean)

    private fun hourInterval(a: Double): Int { val h = a / HOUR; return if (h > 12) 12 else if (h > 6) 6 else if (h > 3.5) 4 else if (h > 2) 2 else 1 }
    private fun dateInterval(a: Double): Int { val d = a / DAY; return if (d > 16) 16 else if (d > 7.5) 7 else if (d > 3.5) 4 else if (d > 1.5) 2 else 1 }
    private fun monthInterval(a: Double): Int { val m = a / (DAY * 30); return if (m > 6) 6 else if (m > 3) 3 else if (m > 2) 2 else 1 }
    private fun minSecInterval(a: Double, unit: Long): Int { val v = a / unit; return if (v > 30) 30 else if (v > 20) 20 else if (v > 15) 15 else if (v > 10) 10 else if (v > 5) 5 else if (v > 2) 2 else 1 }

    /**
     * The ticks of a time axis over [min]..[max] in the default time zone (`calcNiceForTimeScale` and
     * `createIntervalTicks`): year, month, day and hour boundaries down to the unit the approximate interval
     * (span / [splitNumber], at least [minInterval]) falls in, stepped by ECharts' interval for that unit inside each
     * boundary of the level above, plus the extent's ends (not nice, never labelled).
     */
    fun timeTicks(min: Long, max: Long, splitNumber: Int = 6, minInterval: Long? = null): List<TimeTick> {
        if (max <= min) return emptyList()
        var approx = (max - min).toDouble() / splitNumber
        if (minInterval != null && approx < minInterval) approx = minInterval.toDouble()
        // The finest level ECharts goes down to (scaleIntervals' unit just below the approximate interval).
        val bottom = when {
            approx < MINUTE -> 5
            approx < HOUR -> 4
            approx < DAY -> 3
            approx < DAY * 28 -> 2
            approx < DAY * 365 -> 1
            else -> 0
        }
        val target = (max - min) / approx
        // The zone the labels are written in (HaFormat): ticks fall on its hours and days.
        val cal = Calendar.getInstance(HaLocale.timeZone())
        // Level boundaries, coarse to fine: year (0), month (1), day (2), hour (3), minute (4), second (5).
        var upper: List<Long> = emptyList()
        val levels = ArrayList<List<Long>>()
        var count = 0
        for (level in 0..5) {
            val starts = if (upper.isEmpty()) listOf(firstOfUnit(min, level, cal), max) else upper + max
            val out = ArrayList<Long>()
            for (i in 0 until starts.size - 1) {
                val from = starts[i]
                val to = starts[i + 1]
                if (from == to || to < min || from > max) continue
                cal.timeInMillis = from
                var t = from
                var guard = 0
                while (t < to && t <= max && guard++ < 3000) {
                    out += t
                    when (level) {
                        0 -> cal.add(Calendar.YEAR, max(1, Math.round(approx / DAY / 365).toInt()))
                        1 -> cal.add(Calendar.MONTH, monthInterval(approx))
                        2 -> cal.add(Calendar.DAY_OF_MONTH, dateInterval(approx))
                        3 -> cal.add(Calendar.HOUR_OF_DAY, hourInterval(approx))
                        4 -> cal.add(Calendar.MINUTE, minSecInterval(approx, MINUTE))
                        else -> cal.add(Calendar.SECOND, minSecInterval(approx, SECOND))
                    }
                    t = cal.timeInMillis
                }
                out += t
            }
            val merged = (upper + out).distinct().sorted()
            val inExtent = merged.count { it in min..max }
            val previous = count
            count = inExtent
            if (count > target * 1.5 && previous > target / 1.5) break
            levels += merged
            upper = merged
            // Stop at the min-interval unit once ticks exist; if an extent shorter than minInterval yielded none at
            // coarse levels, keep descending (as ECharts' TimeScale.getTicks does when minLevelUnit is "week").
            if (count > target || (level >= bottom && count > 0)) break
        }
        val all = levels.lastOrNull().orEmpty()
        val maxLevel = levels.size - 1
        val ticks = ArrayList<TimeTick>()
        for (v in all) {
            if (v < min || v > max) continue
            // The coarsest level a value already belonged to gives it its priority.
            val lv = levels.indexOfFirst { v in it }
            ticks += TimeTick(v, maxLevel - lv, false)
        }
        if (ticks.isEmpty() || ticks.first().value > min) ticks.add(0, TimeTick(min, 0, true))
        if (ticks.last().value < max) ticks += TimeTick(max, 0, true)
        return ticks
    }

    private fun firstOfUnit(t: Long, level: Int, cal: Calendar): Long {
        cal.timeInMillis = t
        if (level <= 0) cal.set(Calendar.MONTH, 0)
        if (level <= 1) cal.set(Calendar.DAY_OF_MONTH, 1)
        if (level <= 2) cal.set(Calendar.HOUR_OF_DAY, 0)
        if (level <= 3) cal.set(Calendar.MINUTE, 0)
        if (level <= 4) cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    /**
     * zrender's `subPixelOptimize(position, lineWidth, true)`: a [lineWidth] line's center moved to where its edges
     * fall on whole pixels (in CSS px, the chart's own units). ECharts does it for split lines, axis ticks and axis
     * lines that run straight along an axis, never for a series' line.
     */
    fun subPixel(position: Double, lineWidth: Float): Float {
        if (lineWidth == 0f) return position.toFloat()
        val doubled = floor(position * 2 + 0.5)
        val w = floor(lineWidth + 0.5)
        return (if ((doubled + w) % 2.0 == 0.0) doubled / 2 else (doubled + 1) / 2).toFloat()
    }

    /**
     * `createGridClipPath`: a line series is clipped to its grid grown by half its line width on every side, so a line
     * on the grid's edge keeps its whole width; the width is rounded up, and a fractional left edge floored with a
     * pixel more width.
     */
    fun lineClip(grid: android.graphics.RectF, lineWidth: Float): android.graphics.RectF {
        var x = grid.left - lineWidth / 2f
        val y = grid.top - lineWidth / 2f
        var w = ceil((grid.width() + lineWidth).toDouble()).toFloat()
        val h = grid.height() + lineWidth
        if (x != floor(x.toDouble()).toFloat()) {
            x = floor(x.toDouble()).toFloat()
            w += 1f
        }
        return android.graphics.RectF(x, y, x + w, y + h)
    }

    /**
     * zrender's `getSize` (zrender 6.1.0 `src/canvas/helper.ts`, which `echarts.init` sizes its canvas by): the chart's
     * container's `clientWidth` or `clientHeight`, its box rounded to whole CSS px, round half up as GeckoView rounds
     * them. A history graph on a 672 px card sits in a box 638.67 px wide (GeckoView draws the card's 1 px border one
     * device px wide at 1.5x, as `CardSurface.borderPx` does) and 319.33 tall (`_getDefaultHeight`, half the width),
     * and ECharts lays it out 639 x 319.
     */
    fun clientSize(cssBox: Float): Float = floor(cssBox.toDouble() + 0.5 + 1e-3).toFloat()

    /** The displayed size in device px when the canvas starts on a whole pixel. */
    internal fun shownSize(cssSize: Float, dpr: Float): Float = floor(cssSize.toDouble() * dpr + 0.5 + 1e-3).toFloat()

    /**
     * How much GeckoView stretches an ECharts canvas along one side of [cssSize] CSS px ([clientSize]) at [dpr]. zrender
     * sizes the canvas' bitmap `cssSize * dpr` (`dom.width = width * dpr`, `Layer.ts`), which the canvas truncates to
     * whole pixels, and draws into it at `dpr`; GeckoView then shows that bitmap over the canvas' box snapped to whole
     * device pixels. A 639 CSS px chart at 1.5x is a 958 px bitmap. From a whole left edge, its right edge
     * rounds up to 959. From a whole right edge, its left edge rounds up instead, leaving [shown] at 958.
     */
    fun canvasStretch(cssSize: Float, dpr: Float, shown: Float = shownSize(cssSize, dpr)): Float {
        val box = cssSize.toDouble() * dpr
        // Within a thousandth of a pixel is whole: a Float size times the density may land a hair under it.
        val bitmap = floor(box + 1e-3)
        return if (bitmap <= 0.0) 1f else (shown / bitmap).toFloat()
    }

    /** `turnPointsIntoStep(…, 'end')`: each point holds until the next one's x, where the line steps. */
    fun stepEnd(xs: DoubleArray, ys: DoubleArray): Pair<DoubleArray, DoubleArray> {
        if (xs.size < 2) return xs to ys
        val ox = ArrayList<Double>(xs.size * 2)
        val oy = ArrayList<Double>(xs.size * 2)
        for (i in 0 until xs.size - 1) {
            ox += xs[i]; oy += ys[i]
            ox += xs[i + 1]; oy += ys[i]
        }
        ox += xs.last(); oy += ys.last()
        return ox.toDoubleArray() to oy.toDoubleArray()
    }

    /**
     * `drawSegment` of `poly.ts` for each run of non-null points, into [path]: straight ([smooth] 0) or smoothed
     * with control points clamped to each segment's box. Points with a NaN coordinate break the line.
     */
    fun polyline(xs: DoubleArray, ys: DoubleArray, smooth: Double, path: Path, scale: Float, reverse: Boolean = false, continuePath: Boolean = false) {
        val n = xs.size
        val idx = if (reverse) (n - 1 downTo 0).toList() else (0 until n).toList()
        var k = 0
        var first = true
        while (k < idx.size) {
            while (k < idx.size && (xs[idx[k]].isNaN() || ys[idx[k]].isNaN())) k++
            if (k >= idx.size) break
            var end = k
            while (end < idx.size && !xs[idx[end]].isNaN() && !ys[idx[end]].isNaN()) end++
            segment(xs, ys, idx.subList(k, end), smooth, path, scale, !(first && continuePath))
            first = false
            k = end
        }
    }

    private fun segment(xs: DoubleArray, ys: DoubleArray, idx: List<Int>, smooth: Double, path: Path, s: Float, move: Boolean) {
        var prevX = 0.0
        var prevY = 0.0
        var cpx0 = 0.0
        var cpy0 = 0.0
        var i = 0
        while (i < idx.size) {
            var x = xs[idx[i]]
            var y = ys[idx[i]]
            if (i == 0) {
                if (move) path.moveTo((x * s).toFloat(), (y * s).toFloat()) else path.lineTo((x * s).toFloat(), (y * s).toFloat())
                cpx0 = x; cpy0 = y
            } else {
                val dx = x - prevX
                val dy = y - prevY
                if (dx * dx + dy * dy < 0.5) { i++; continue }
                if (smooth > 0) {
                    var nextI = i + 1
                    var nextX = if (nextI < idx.size) xs[idx[nextI]] else Double.NaN
                    var nextY = if (nextI < idx.size) ys[idx[nextI]] else Double.NaN
                    while (nextX == x && nextY == y && nextI < idx.size) {
                        i++; nextI++
                        nextX = if (nextI < idx.size) xs[idx[nextI]] else Double.NaN
                        nextY = if (nextI < idx.size) ys[idx[nextI]] else Double.NaN
                        x = xs[idx[i]]; y = ys[idx[i]]
                    }
                    val cpx1: Double
                    val cpy1: Double
                    var nextCpx0 = x
                    var nextCpy0 = y
                    if (nextI >= idx.size || nextX.isNaN() || nextY.isNaN()) {
                        cpx1 = x; cpy1 = y
                    } else {
                        var vx = nextX - prevX
                        var vy = nextY - prevY
                        val dx0 = x - prevX; val dx1 = nextX - x
                        val dy0 = y - prevY; val dy1 = nextY - y
                        val lenPrev = sqrt(dx0 * dx0 + dy0 * dy0)
                        val lenNext = sqrt(dx1 * dx1 + dy1 * dy1)
                        val ratio = lenNext / (lenNext + lenPrev)
                        nextCpx0 = x + vx * smooth * ratio
                        nextCpy0 = y + vy * smooth * ratio
                        nextCpx0 = min(nextCpx0, max(nextX, x)); nextCpy0 = min(nextCpy0, max(nextY, y))
                        nextCpx0 = max(nextCpx0, min(nextX, x)); nextCpy0 = max(nextCpy0, min(nextY, y))
                        vx = nextCpx0 - x; vy = nextCpy0 - y
                        var c1x = x - vx * lenPrev / lenNext
                        var c1y = y - vy * lenPrev / lenNext
                        c1x = min(c1x, max(prevX, x)); c1y = min(c1y, max(prevY, y))
                        c1x = max(c1x, min(prevX, x)); c1y = max(c1y, min(prevY, y))
                        vx = x - c1x; vy = y - c1y
                        nextCpx0 = x + vx * lenNext / lenPrev
                        nextCpy0 = y + vy * lenNext / lenPrev
                        cpx1 = c1x; cpy1 = c1y
                    }
                    path.cubicTo((cpx0 * s).toFloat(), (cpy0 * s).toFloat(), (cpx1 * s).toFloat(), (cpy1 * s).toFloat(), (x * s).toFloat(), (y * s).toFloat())
                    cpx0 = nextCpx0; cpy0 = nextCpy0
                } else {
                    path.lineTo((x * s).toFloat(), (y * s).toFloat())
                }
            }
            prevX = x; prevY = y
            i++
        }
    }
}

/** HA's formatters for chart labels (`formatNumber`, `formatTime`, `formatDateVeryShort`, …), in the user's locale. */
object HaChartFormat {
    /**
     * `formatNumber(value, locale, {minimumFractionDigits, maximumFractionDigits})`, grouped like `Intl`, which rounds
     * ties away from zero (`halfExpand`) on the number's shortest decimal form: 2.5 at no decimals is "3".
     */
    fun number(v: Double, minFraction: Int, maxFraction: Int): String =
        HaFormat.formatNumber(if (v == 0.0) 0.0 else v, HaLocale.current, HaFormat.NumberOptions(minFraction, maxFraction))

    fun time(t: Long): String = HaFormat.formatTime(t)
    fun timeWithSeconds(t: Long): String = HaFormat.formatTimeWithSeconds(t)
    fun dateVeryShort(t: Long): String = HaFormat.formatDateVeryShort(t)
    fun weekdayShort(t: Long): String = HaFormat.formatDateWeekdayShort(t)
    fun month(t: Long): String = HaFormat.formatDateMonth(t)
    fun monthYear(t: Long): String = HaFormat.formatDateMonthYear(t)

    /** `formatTimeLabel` / `getAxisLabel("month")`: the label of a time tick, and whether it's bold (`{bold|…}`). */
    fun timeLabel(t: Long, minutes: Double, period: String? = null): Pair<String, Boolean> {
        val days = minutes / 60 / 24
        val cal = Calendar.getInstance(HaLocale.timeZone()).apply { timeInMillis = t }
        return when {
            period == "month" || days > 88 -> if (cal.get(Calendar.MONTH) == 0) monthYear(t) to true else month(t) to false
            days > 35 -> dateVeryShort(t) to (cal.get(Calendar.DAY_OF_MONTH) == 1)
            days > 7 -> dateVeryShort(t) to (cal.get(Calendar.DAY_OF_MONTH) == 1)
            days > 2 -> weekdayShort(t) to false
            minutes != 0.0 && minutes < 5 -> timeWithSeconds(t) to false
            cal.get(Calendar.HOUR_OF_DAY) == 0 && cal.get(Calendar.MINUTE) == 0 && cal.get(Calendar.SECOND) == 0 -> dateVeryShort(t) to true
            else -> time(t) to false
        }
    }

    /** `computeYAxisFractionDigits`: the decimals of the nice interval for a range split in five. */
    fun yFractionDigits(min: Double, max: Double, includeZero: Boolean = false): Int {
        val lo = if (includeZero) min(min, 0.0) else min
        val hi = if (includeZero) max(max, 0.0) else max
        val range = hi - lo
        if (!range.isFinite() || range <= 0) return 1
        val magnitude = max(abs(lo), abs(hi))
        if (range <= magnitude * 1e-10) return 1
        return ECharts.precision(ECharts.nice(range / 5, true))
    }
}

/**
 * HA's y-axis bounds (`createYAxisPrecisionBounds`): the ends ECharts must keep (zero for a positive series that comes
 * close to it, 100 for a percentage, a flat series' nice extent) and the label decimals.
 */
class HaYBounds(val fixMin: Double?, val fixMax: Double?, val fractionDigits: Int) {
    companion object {
        fun of(dataMin: Double, dataMax: Double, unit: String?, includeZero: Boolean, cfgMin: Double?, cfgMax: Double?): HaYBounds {
            val naturalMax = if (unit == "%") 100.0 else null
            var min = cfgMin
            var max = cfgMax
            var gap = 0.0
            if (!includeZero && dataMin.isFinite() && dataMax.isFinite()) {
                if (dataMin == dataMax) {
                    var lo = dataMin
                    var hi = dataMax
                    if (lo != 0.0) {
                        val e = abs(lo)
                        if (cfgMax == null) { hi += e / 2; lo -= e / 2 } else lo -= e / 2
                    } else hi = 1.0
                    val interval = ECharts.nice((hi - lo) / 5, true)
                    val p = ECharts.precision(interval)
                    val fMin = ECharts.roundTo(floor(lo / interval) * interval, p)
                    val fMax = ECharts.roundTo(ceil(hi / interval) * interval, p)
                    min = cfgMin ?: fMin
                    max = cfgMax ?: if (naturalMax != null && dataMax <= naturalMax) min(fMax, naturalMax) else fMax
                } else {
                    gap = (dataMax - dataMin) * 0.02
                    val floorV = if (dataMin >= 0) 0.0 else null
                    val ceiling = if (naturalMax != null && dataMax <= naturalMax) naturalMax else if (dataMax <= 0) 0.0 else null
                    min = cfgMin ?: if (floorV != null && dataMin - floorV < gap) floorV else null
                    max = cfgMax ?: if (ceiling != null && ceiling - dataMax < gap) ceiling else null
                }
            }
            val digits = HaChartFormat.yFractionDigits(min ?: (dataMin - gap), max ?: (dataMax + gap), includeZero)
            return HaYBounds(min, max, digits)
        }
    }
}

/** The theme's graph colors (`getGraphColorByIndex`): `--graph-color-N`, else HA's `--color-N` palette. */
object HaGraphColors {
    private val PALETTE = intArrayOf(
        0x4269d0, 0xf4bd4a, 0xff725c, 0x6cc5b0, 0xa463f2, 0xff8ab7, 0x9c6b4e, 0x97bbf5, 0x01ab63, 0x094bad,
        0xc99000, 0xd84f3e, 0x49a28f, 0x048732, 0xd96895, 0x8043ce, 0x7599d1, 0x7a4c31, 0x6989f4, 0xffd444,
        0xff957c, 0x8fe9d3, 0x62cc71, 0xffadda, 0xc884ff, 0xbadeff, 0xbf8b6d, 0x927acc, 0x97ee3f, 0xbf3947,
        0x9f5b00, 0xf48758, 0x8caed6, 0xf2b94f, 0xeff26e, 0xe43872, 0xd9b100, 0x9d7a00, 0x698cff, 0x00d27e,
        0xd06800, 0x009f82, 0xc49200, 0xcbe8ff, 0xfecddf, 0xc27eb6, 0x8cd2ce, 0xc4b8d9, 0xf883b0, 0xa49100,
        0xf48800, 0x27d0df, 0xa04a9b, 0x4269d0,
    )

    fun byIndex(theme: ResolvedTheme, index: Int): Int {
        ThemeResolver.parseColor(theme.vars["graph-color-${index + 1}"])?.let { return it }
        val i = index % PALETTE.size
        return ThemeResolver.parseColor(theme.vars["color-${i + 1}"]) ?: (0xFF000000.toInt() or PALETTE[i])
    }

    /** HA's `luminosity` (relative luminance, WCAG). */
    fun luminosity(c: Int): Double {
        fun ch(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * ch(Color.red(c)) + 0.7152 * ch(Color.green(c)) + 0.0722 * ch(Color.blue(c))
    }
}

/**
 * A chart Home Assistant draws with ECharts, drawn natively: [build] makes its [ChartScene] for a width (CSS px)
 * when the data or the size changes, and drawing only replays the paths. [heightCss] is the chart's own height.
 */
class ChartView(context: Context, private val density: Float) : View(context) {
    private var hCss = 200f

    /** The chart's height (CSS px). The scene is built again when it changes, like when the width does. */
    var heightCss: Float
        get() = hCss
        set(v) { if (hCss != v) { hCss = v; requestLayout() } }

    /**
     * Sets [heightCss] from a parent's measure pass (a graph card in a fixed `grid_options.rows` slot, which shrinks
     * the chart so the chart and its legend fill the slot): the parent measures this view next, so no layout request.
     */
    fun sizeInMeasure(heightCss: Float) { hCss = heightCss }

    private var build: ((Float, Float) -> ChartScene)? = null
    private var scene: ChartScene? = null

    /** What a tap put over the chart ([ChartTips]), or null. */
    internal var over: ChartScene? = null
        set(v) { field = v; invalidate() }

    /** The scene last built for this chart's size, or null before its first layout (tests). */
    internal val builtScene: ChartScene? get() = scene
    private var builtWidth = -1f
    private var builtHeight = Float.NaN
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /**
     * Each label of [labelsFor] drawn on the bitmap's grid at the stretch [labelsSx] by [labelsSy] ([rasterize]), with
     * where it goes: built together once per scene ([prepareLabels]), drawn as they are after.
     */
    private val labels = java.util.IdentityHashMap<ChartScene.Text, StretchedLabel>()
    private var labelsFor: ChartScene? = null
    private var labelsSx = 0f
    private var labelsSy = 0f

    /**
     * [labelsFor]'s labels by what they're made of ([LabelKey]), null for one that draws nothing: a new scene (new
     * data, the same axes) takes the labels it shares with the last one as they are, and rasterizes only the others.
     */
    private var labelsByValue = HashMap<LabelKey, StretchedLabel?>()

    /** What a stretched label's pixels follow from: the label as the scene gives it, and the stretch. */
    private data class LabelKey(
        val text: String, val x: Float, val cy: Float, val align: Paint.Align, val color: Int, val bold: Boolean,
        val size: Float, val maxWidth: Float, val border: Float, val sx: Float, val sy: Float,
    ) {
        constructor(t: ChartScene.Text, sx: Float, sy: Float) : this(t.drawn, t.x, t.cy, t.align, t.color, t.bold, t.size, t.maxWidth, t.border, sx, sy)
    }

    /** How many labels [rasterize] drew (tests). */
    internal var labelsRasterized = 0
        private set

    /** Filtered: a label lands on whole device px at the identity, but a matrix a float off it shouldn't snap it sharp. */
    private val labelPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private class StretchedLabel(val bitmap: android.graphics.Bitmap, val x: Int, val y: Int)

    fun setScene(builder: (widthCss: Float) -> ChartScene) = setSizedScene { w, _ -> builder(w) }

    /** A scene drawn for the chart's width and height (CSS px). */
    fun setSizedScene(builder: (widthCss: Float, heightCss: Float) -> ChartScene) {
        build = builder
        builtWidth = -1f
        ensureScene()
        invalidate()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        ensureScene()
    }

    /**
     * Builds the scene for the current width, once per data or size change, and describes its text (axis names and
     * labels, timeline rows and state labels) as the view's content description: what HA's chart shows as text, for
     * TalkBack and the parity harness, since none of it is a TextView.
     */
    private fun ensureScene() {
        val b = build ?: return
        if (width <= 0) return
        // ECharts lays the chart out at its container's clientWidth and clientHeight, whole CSS px.
        val w = ECharts.clientSize(boxWidthCss())
        if (builtWidth == w && builtHeight == hCss) return
        val sc = b(w, ECharts.clientSize(hCss))
        scene = sc
        builtWidth = w
        builtHeight = hCss
        contentDescription = sc.said ?: sc.texts.joinToString(", ") { it.text }.takeIf { it.isNotEmpty() }
        // The stretched labels wait for the scene's first draw ([onDraw]): a chart in a card the viewport leaves out
        // ([dev.glassworks.engine.vitro.ui.ViewportCull]) is laid out with the page but not drawn, and rasterizes its
        // labels only once it comes into the band.
    }

    /**
     * Rasterizes every label of [s] for the stretch [sx] by [sy] ([rasterize]), once: again only for another scene or
     * stretch, and then only the labels the last scene didn't have ([labelsByValue]), since a label's pixels follow
     * from its text, place, font and color and the stretch alone. Nothing on a canvas that isn't stretched, whose
     * labels are drawn straight. The source pixels and the stretched ones go through scratch arrays the labels share.
     */
    private fun prepareLabels(s: ChartScene, sx: Float, sy: Float) {
        if (labelsFor === s && labelsSx == sx && labelsSy == sy) return
        val previous = labelsByValue.takeIf { labelsSx == sx && labelsSy == sy }
        clearLabels()
        if (sx == 1f && sy == 1f) return
        labelsFor = s
        labelsSx = sx
        labelsSy = sy
        var scratch: LabelScratch? = null
        val next = HashMap<LabelKey, StretchedLabel?>()
        for (item in s.order) {
            if (item !is ChartScene.Text) continue
            val key = LabelKey(item, sx, sy)
            val label = when {
                key in next -> next[key]
                previous != null && key in previous -> previous[key]
                else -> rasterize(item, sx, sy, scratch ?: LabelScratch().also { scratch = it })
            }
            next[key] = label
            if (label != null) labels[item] = label
        }
        labelsByValue = next
        scratch?.source?.recycle()
    }

    /** What [rasterize] draws a label into and reads it back from, grown to the largest label of a scene. */
    private class LabelScratch {
        var source: android.graphics.Bitmap? = null
        var src = IntArray(0)
        var out = IntArray(0)

        /** Each stretched column's sample: the bitmap column at or left of it, and how far past that ([rasterize]). */
        var columns = IntArray(0)
        var columnFractions = FloatArray(0)

        fun source(w: Int, h: Int): android.graphics.Bitmap {
            val b = source
            if (b != null && b.width >= w && b.height >= h) return b.also { it.eraseColor(0) }
            b?.recycle()
            return android.graphics.Bitmap.createBitmap(maxOf(w, b?.width ?: 0), maxOf(h, b?.height ?: 0), android.graphics.Bitmap.Config.ARGB_8888)
                .also { source = it }
        }
    }

    /** A stack of history charts snaps consecutive edges together. ECharts still sees the CSS height. */
    internal var snappedHeightPx = -1

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), if (snappedHeightPx >= 0) snappedHeightPx else Math.round(hCss * density))
    }

    /**
     * The chart's box as HA's page lays it out (CSS px): its whole device px, unless the grid cell it sits in has an
     * exact width ([HaGridLayout.LayoutParams.exactWidthCss]), less what sits around the chart in that cell. A
     * 497.8 px card's chart is 464.47 px, where its 747 device px make 464.67, and ECharts takes 464, not 465.
     */
    private fun boxWidthCss(): Float {
        val own = width / density
        var v: View = this
        while (true) {
            val p = v.parent as? View ?: return own
            val lp = v.layoutParams
            if (lp is dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams && !lp.exactWidthCss.isNaN()) {
                val exact = lp.exactWidthCss - (v.width - width) / density
                // The cell's own rounding, never another layout: within a device px of the view's.
                return if (kotlin.math.abs(exact - own) * density < 1f) exact else own
            }
            v = p
        }
    }

    /**
     * HA's canvas is its container's clientWidth wide ([ECharts.clientSize]), which rounds up past the container by up
     * to half a CSS px, and the chart's parents show it there (`overflow: visible`): a 638.67 px box holds a 639 px
     * canvas whose last device px column draws the plot's right edge. The parents up to the first with room in its
     * padding for it (a card's content, `overflow: visible` in HA too) let this view draw there; [onDraw] clips to the
     * canvas itself. A scroller or the card itself is never one of them.
     */
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        var p = parent as? android.view.ViewGroup
        var depth = 0
        while (p != null && depth++ < 8) {
            if (p is android.widget.ScrollView || p is android.widget.HorizontalScrollView || p is dev.glassworks.engine.vitro.ui.CardSurface) break
            // Neither the children's boxes nor the padding box (which a ViewGroup clips to even with no padding).
            p.clipChildren = false
            p.clipToPadding = false
            if (p.paddingRight > 0) break
            p = p.parent as? android.view.ViewGroup
        }
    }

    override fun onDraw(canvas: Canvas) {
        ensureScene()
        val s = scene ?: return
        canvas.save()
        // The bitmap HA's canvas draws into is whole pixels, stretched over the canvas' box snapped to the device's.
        val box = boxWidthCss()
        val w = ECharts.clientSize(box)
        val h = ECharts.clientSize(hCss)
        // The canvas is a block at the inline start. In RTL its right edge stays at the container's
        // right edge. Snap the left edge after subtracting the rounded clientWidth. At w498 the
        // 464 CSS px canvas takes columns 1..696 of a 697 px box. Time still runs left to right.
        val rtl = pageRtl(this)
        val left = if (rtl) ExactOrigin.snap(ExactOrigin.of(this), (box.toDouble() - w) * density).toFloat() else 0f
        val shown = if (rtl) width - left else ECharts.shownSize(w, density)
        if (left != 0f) canvas.translate(left, 0f)
        canvas.clipRect(0f, 0f, shown, ECharts.shownSize(h, density))
        val sx = ECharts.canvasStretch(w, density, shown)
        val sy = ECharts.canvasStretch(h, density)
        canvas.scale(density * sx, density * sy)
        val stretched = sx != 1f || sy != 1f
        // Once a scene and stretch, at the scene's first draw ([prepareLabels]); again after a detach dropped them.
        if (stretched) prepareLabels(s, sx, sy)
        for (item in over?.let { s.order + it.order } ?: s.order) when (item) {
            is ChartScene.Fill -> {
                paint.style = Paint.Style.FILL
                paint.color = item.color
                paint.shader = item.gradient
                clipped(canvas, item.clip) { canvas.drawPath(item.path, paint) }
                paint.shader = null
            }
            is ChartScene.Rect -> {
                paint.style = Paint.Style.FILL
                paint.color = item.color
                canvas.drawRect(item.rect, paint)
            }
            is ChartScene.Stroke -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = item.width
                paint.strokeJoin = if (item.miter) Paint.Join.MITER else Paint.Join.BEVEL
                paint.strokeCap = Paint.Cap.BUTT
                paint.color = item.color
                paint.pathEffect = item.effect
                clipped(canvas, item.clip) { canvas.drawPath(item.path, paint) }
                paint.pathEffect = null
            }
            is ChartScene.Text -> if (stretched) drawStretchedText(canvas, item, sx, sy) else drawText(canvas, item)
        }
        canvas.restore()
    }

    override fun onDetachedFromWindow() {
        clearLabels()
        super.onDetachedFromWindow()
    }

    /** Dropped, not recycled: a display list drawn before may still hold a label's pixels. */
    private fun clearLabels() {
        labels.clear()
        labelsByValue = HashMap()
        labelsFor = null
        labelsSx = 0f
        labelsSy = 0f
    }

    /**
     * A label on a stretched canvas ([ECharts.canvasStretch]), as GeckoView shows it: zrender draws its glyphs into the
     * canvas' whole-px bitmap, and the bitmap is then shown, filtered, over the canvas' box snapped to device px, a px or
     * so wider and taller. So a label's glyphs land a fraction of a device px from their own raster, the more toward the
     * canvas' far side (`x * (959/958 - 1)`: 0.5 px in a 958 px bitmap's middle), and bilinear filtering spreads them over
     * the neighboring columns there. Drawn straight under the stretch, Android put each glyph on a whole device px, sharp,
     * and the shape gate read HA's blurred "8:00 PM" in the middle of a w672 timeline against it (SSIM 0.47, #1306), where
     * its labels near either edge matched.
     *
     * So the label is drawn as zrender draws it, into a bitmap of its own on the chart bitmap's grid (the canvas' scale is
     * the density alone there, and the origin a whole bitmap px), and that bitmap is stretched with bilinear filtering
     * ([rasterize]), as the canvas' whole bitmap is, and drawn on whole device px. Glyphs, rows and filtering are then the
     * ones GeckoView's composite gives: a whole bitmap row is the row [baselineY] picks. Built once per scene, at its
     * first draw, keeping the last scene's labels it shares ([prepareLabels]).
     */
    private fun drawStretchedText(canvas: Canvas, t: ChartScene.Text, sx: Float, sy: Float) {
        val label = labels[t] ?: return
        canvas.save()
        // Back to device px: the label is already stretched, and lands on whole px.
        canvas.scale(1f / (density * sx), 1f / (density * sy))
        canvas.drawBitmap(label.bitmap, label.x.toFloat(), label.y.toFloat(), labelPaint)
        canvas.restore()
    }

    /**
     * [t] drawn on the chart bitmap's grid, then stretched by [sx] and [sy] with bilinear filtering, as GeckoView shows
     * the canvas' bitmap: each device px samples the bitmap at its center, `(i + 0.5) / s - 0.5` bitmap px. Done here,
     * not by drawing the bitmap scaled with a filtering paint, because Skia draws a scaled bitmap whose bounds round to
     * its own size unfiltered, as a sprite (`SkTreatAsSprite`): a label 80 px wide near the canvas' start moves 0.004 px
     * and would stay sharp where GeckoView's whole 958 px bitmap is filtered. A label is one color, so only its coverage
     * (alpha) is resampled. Device px, from the chart's origin.
     */
    private fun rasterize(t: ChartScene.Text, sx: Float, sy: Float, scratch: LabelScratch): StretchedLabel? {
        textPaint.cssTypeface = VitroFonts.system(if (t.bold) 700 else 400)
        textPaint.textSize = t.size
        textPaint.color = t.color
        textPaint.textAlign = t.align
        textPaint.style = if (t.border > 0f) Paint.Style.STROKE else Paint.Style.FILL
        textPaint.strokeWidth = t.border
        var text = t.drawn
        if (t.maxWidth > 0 && textPaint.measureText(text) > t.maxWidth) text = truncate(text, t.maxWidth)
        if (text.isEmpty()) return null
        val by = baselineY(t.cy, t.size, density)
        val width = textPaint.measureText(text)
        val start = when (t.align) { Paint.Align.CENTER -> t.x - width / 2f; Paint.Align.RIGHT -> t.x - width; else -> t.x }
        val fm = textPaint.primaryMetrics()
        // Room for overhangs past the advances (an italic or a "j"'s hook) and for the filter's neighbor on each side.
        val pad = 2 + ceil(t.size * density * 0.25f).toInt()
        val x0 = floor(start * density).toInt() - pad
        val y0 = floor((by + fm.top) * density).toInt() - pad
        val x1 = ceil((start + width) * density).toInt() + pad
        val y1 = ceil((by + fm.bottom) * density).toInt() + pad
        if (x1 <= x0 || y1 <= y0) return null
        val sw = x1 - x0
        val sh = y1 - y0
        // Drawn into the scratch bitmap's top-left corner (cleared), and read back from there.
        val c = Canvas(scratch.source(sw, sh))
        // The same transform as the unstretched path's, moved by whole px: the same glyphs on the same grid.
        c.translate(-x0.toFloat(), -y0.toFloat())
        c.scale(density, density)
        c.drawText(text, t.x, by, textPaint)
        if (scratch.src.size < sw * sh) scratch.src = IntArray(sw * sh)
        val px = scratch.src
        scratch.source!!.getPixels(px, 0, sw, 0, 0, sw, sh)
        val dx0 = floor(x0 * sx).toInt()
        val dy0 = floor(y0 * sy).toInt()
        val dw = ceil((x0 + sw) * sx).toInt() - dx0
        val dh = ceil((y0 + sh) * sy).toInt() - dy0
        if (scratch.out.size < dw * dh) scratch.out = IntArray(dw * dh)
        val out = scratch.out
        val rgb = t.color and 0xFFFFFF
        fun alpha(x: Int, y: Int): Float = if (x < 0 || y < 0 || x >= sw || y >= sh) 0f else (px[y * sw + x] ushr 24).toFloat()
        // A column's sample is the same on every row: worked out once a column, by the same arithmetic.
        if (scratch.columns.size < dw) {
            scratch.columns = IntArray(dw)
            scratch.columnFractions = FloatArray(dw)
        }
        val cols = scratch.columns
        val colFractions = scratch.columnFractions
        for (i in 0 until dw) {
            val u = (dx0 + i + 0.5f) / sx - 0.5f - x0
            val iu = floor(u).toInt()
            cols[i] = iu
            colFractions[i] = u - iu
        }
        labelsRasterized++
        for (j in 0 until dh) {
            val v = (dy0 + j + 0.5f) / sy - 0.5f - y0
            val iv = floor(v).toInt()
            val fv = v - iv
            for (i in 0 until dw) {
                val iu = cols[i]
                val fu = colFractions[i]
                val a = (alpha(iu, iv) * (1 - fu) + alpha(iu + 1, iv) * fu) * (1 - fv) +
                    (alpha(iu, iv + 1) * (1 - fu) + alpha(iu + 1, iv + 1) * fu) * fv
                val ai = Math.round(a).coerceIn(0, 255)
                out[j * dw + i] = if (ai == 0) 0 else (ai shl 24) or rgb
            }
        }
        val bitmap = android.graphics.Bitmap.createBitmap(out, dw, dh, android.graphics.Bitmap.Config.ARGB_8888)
        return StretchedLabel(bitmap, dx0, dy0)
    }

    private inline fun clipped(canvas: Canvas, clip: RectF?, draw: () -> Unit) {
        if (clip == null) { draw(); return }
        canvas.save()
        canvas.clipRect(clip)
        draw()
        canvas.restore()
    }

    private fun drawText(canvas: Canvas, t: ChartScene.Text) {
        textPaint.cssTypeface = VitroFonts.system(if (t.bold) 700 else 400)
        textPaint.textSize = t.size
        textPaint.color = t.color
        textPaint.textAlign = t.align
        textPaint.style = if (t.border > 0f) Paint.Style.STROKE else Paint.Style.FILL
        textPaint.strokeWidth = t.border
        var text = t.drawn
        if (t.maxWidth > 0 && textPaint.measureText(text) > t.maxWidth) text = truncate(text, t.maxWidth)
        canvas.drawText(text, t.x, baselineY(t.cy, t.size, density), textPaint)
    }

    /** ECharts' `overflow: 'truncate'`: cut to fit with an ellipsis. */
    private fun truncate(text: String, maxWidth: Float): String {
        var end = text.length
        while (end > 0 && textPaint.measureText(text.substring(0, end) + "…") > maxWidth) end--
        return if (end <= 0) "" else text.substring(0, end) + "…"
    }

    companion object {
        private val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val drawnPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG)

        /**
         * How far below a label's center its baseline sits, in em: where GeckoView's software canvas puts a
         * `textBaseline: 'middle'` label in Roboto, which is how HA's chart draws every label. That is Android's Roboto
         * file (HA's `@font-face` rules resolve to it by `local()`), whose OS/2 typo metrics, 2146 up and 555 down, put
         * the middle 1591 / 5402 em above the baseline: 5.30 device px for a 12 px label at 1.5x before Gecko rounds
         * the baseline, so a label whose center sits .1986 of a device row past a whole row or more steps down a row.
         * Every y label of the 70 history and statistics graph cases on the emulator took that row (2026-12-02,
         * `debug/chart_labels.py`). GeckoView's accelerated canvas, which the device run left on until then, drew some
         * labels a row off from either rule; the .0025 step Vitro had here (0.305417 em) was read from runs with it on.
         * docs/research/vitro-device-parity.md, "Chart labels on GeckoView's accelerated canvas".
         */
        const val MIDDLE_EM = 1591f / 5402f

        /**
         * Where a label's baseline sits (CSS px) when its center is at [cy]: GeckoView draws the glyphs on the bitmap
         * row nearest the center's, [MIDDLE_EM] under it, in the canvas' own device pixels (zrender's bitmap is whole
         * pixels), and the bitmap is stretched over the canvas' box afterwards, so the row is found before the
         * stretch and drawn as that row.
         */
        fun baselineY(cy: Float, size: Float, density: Float): Float =
            floor((cy + size * MIDDLE_EM).toDouble() * density + 0.5).toFloat() / density

        /** HA's `measureTextWidth(text, size)`: the width of [text] in its chart font, rounded up (CSS px). */
        fun measure(text: String, size: Float = 12f, bold: Boolean = false): Float =
            ceil(width(text, size, bold).toDouble()).toFloat()

        /** The width [text] is drawn at in its chart font at 12 px, CSS px: a panel's own Roboto isn't as wide at [MEASURE_SIZE]. */
        fun drawnWidth(text: String, density: Float): Float {
            drawnPaint.cssTypeface = VitroFonts.system(400)
            drawnPaint.textSize = 12f * density
            return drawnPaint.measureText(text) / density
        }

        /**
         * The size text is measured at: Roboto's em (2048 units), where each glyph's advance is a whole number of
         * font units, so a whole-pixel advance is the exact one.
         */
        private const val MEASURE_SIZE = 2048f

        /**
         * The width of [text] in its chart font as ECharts lays it out, unrounded (CSS px): what the browser's canvas
         * `measureText` gives, Roboto's linear advances. Measured at 12 px, Android's advances come out in whole
         * pixels ("1,020" is 30 px where HA's canvas measures 29.31), which moved the history graph's grid a CSS
         * pixel right of HA's (#1038). Measured at the font's em and scaled, they're exact.
         */
        fun width(text: String, size: Float = 12f, bold: Boolean = false): Float {
            measurePaint.cssTypeface = VitroFonts.system(if (bold) 700 else 400)
            measurePaint.textSize = MEASURE_SIZE
            return measurePaint.measureText(text) * size / MEASURE_SIZE
        }
    }
}
