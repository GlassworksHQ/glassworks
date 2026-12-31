/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Path
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min

/** True when [xs] has no NaN entries and is non-decreasing, so binary search is exact. */
internal fun isSortedNoNaN(xs: DoubleArray): Boolean {
    if (xs.isEmpty()) return true
    var prev = xs[0]
    if (prev.isNaN()) return false
    for (i in 1 until xs.size) {
        val v = xs[i]
        if (v.isNaN() || v < prev) return false
        prev = v
    }
    return true
}

/** First index in sorted NaN-free [xs] with `xs[i] >= time`, or `xs.size`. */
private fun lowerBound(xs: DoubleArray, time: Double): Int {
    var lo = 0
    var hi = xs.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (xs[mid] < time) lo = mid + 1 else hi = mid
    }
    return lo
}

/** Nearest value to [time] in a non-empty sorted NaN-free array [xs], preferring the earlier on ties. */
private fun nearestInSorted(xs: DoubleArray, time: Double): Double {
    val hi = lowerBound(xs, time)
    if (hi == 0) return xs[0]
    if (hi >= xs.size) return xs[xs.lastIndex]
    val left = xs[hi - 1]
    val right = xs[hi]
    return if (abs(left - time) <= abs(right - time)) left else right
}

/**
 * The time ECharts snaps a tap at [time] to: the nearest any of the series has a point at, the earlier of two as near
 * (`buildPayloadsBySeries`, axisTrigger.ts). Null without a point.
 */
internal fun nearestTime(series: List<DoubleArray>, time: Double, sorted: BooleanArray? = null): Double? {
    var best: Double? = null
    fun consider(x: Double) {
        val b = best
        val far = abs(x - time)
        if (!x.isNaN() && (b == null || far < abs(b - time) || far == abs(b - time) && x < b)) best = x
    }
    for (s in series.indices) {
        val xs = series[s]
        if (xs.isEmpty()) continue
        if (sorted != null && sorted[s]) consider(nearestInSorted(xs, time)) else for (x in xs) consider(x)
    }
    return best
}

/** The first number a series has at exactly [time]; NaN for none. */
private fun valueAt(xs: DoubleArray, ys: DoubleArray, time: Double, sorted: Boolean = false): Double {
    if (sorted) {
        var i = lowerBound(xs, time)
        while (i < xs.size && xs[i] == time) {
            if (!ys[i].isNaN()) return ys[i]
            i++
        }
        return Double.NaN
    }
    for (i in xs.indices) if (xs[i] == time && !ys[i].isNaN()) return ys[i]
    return Double.NaN
}

private fun allColorsPresent(colors: List<Int>, points: List<Pair<Int, Double>>): Boolean {
    for (i in colors.indices) {
        val rgb = colors[i] and 0xFFFFFF
        var found = false
        for (j in points.indices) if ((points[j].first and 0xFFFFFF) == rgb) { found = true; break }
        if (!found) return false
    }
    return true
}

/** Reuses the last snapped [ChartTapWords.Tapped] while finger moves resolve to the same timestamp and entity states. */
private class TapCache {
    private var lastScene: ChartScene? = null
    private var lastTime = Double.NaN
    private var lastAllLit = false
    private var lastUnder: Int? = null
    private var lastLocale: FrontendLocale? = null
    private var lastTzId: String? = null
    private var lastLabelRev = -1L
    private var lastInfo = 0
    private var lastStates: Array<EntityState?>? = null
    private var lastTapped: ChartTapWords.Tapped? = null

    fun hit(
        scene: ChartScene, time: Double, x: Float, y: Float, colors: List<Int>,
        info: Int, locale: FrontendLocale, tzId: String, labelRev: Long, skipHover: Boolean,
        stateCount: Int, stateAt: (Int) -> EntityState?,
    ): ChartTapWords.Tapped? {
        val cached = lastTapped ?: return null
        val plot = scene.plot ?: return null
        val own = scene.xOf(time)
        if (own < plot.left - 0.5f || own > plot.right + 0.5f) return null
        if (info != lastInfo || scene !== lastScene || time != lastTime || locale != lastLocale || tzId != lastTzId || labelRev != lastLabelRev) return null
        val prev = lastStates ?: return null
        if (prev.size != stateCount) return null
        for (i in 0 until stateCount) if (stateAt(i) !== prev[i]) return null
        val underNow = if (skipHover || lastAllLit) null else scene.under(x, y, colors)
        return if (underNow == lastUnder) cached else null
    }

    fun store(
        scene: ChartScene, time: Double, allLit: Boolean, under: Int?,
        info: Int, locale: FrontendLocale, tzId: String, labelRev: Long,
        stateCount: Int, stateAt: (Int) -> EntityState?, tapped: ChartTapWords.Tapped,
    ) {
        lastScene = scene; lastTime = time; lastAllLit = allLit; lastUnder = under
        lastInfo = info; lastLocale = locale; lastTzId = tzId; lastLabelRev = labelRev
        val states = lastStates?.takeIf { it.size == stateCount } ?: arrayOfNulls<EntityState?>(stateCount).also { lastStates = it }
        for (i in 0 until stateCount) states[i] = stateAt(i)
        lastTapped = tapped
    }
}

private val POINTER_DASH = floatArrayOf(4f, 2f)

/**
 * ECharts' axis pointer: a dashed line in the theme's info color at [time], over a dot on each of [points]' values, whose
 * lines are brighter. For the point outside an end of the plot ([inWindow]) it's under the [finger], without a dot
 * (`processOnAxis`, axisTrigger.ts). The line [under] the finger is brighter as well.
 */
private fun line(
    scene: ChartScene, time: Double, finger: Float, ctx: VitroCardContext, points: List<Pair<Int, Double>> = emptyList(), dots: Boolean = false,
    under: Int? = null,
): ChartScene {
    val over = ChartScene()
    val litSet = HashSet<Int>(points.size + 1)
    for (i in points.indices) litSet += points[i].first
    if (under != null) litSet += under
    over.lit = litSet
    val plot = scene.plot ?: return over
    val own = scene.xOf(time)
    val outside = own < plot.left - 0.5f || own > plot.right + 0.5f
    val x = if (outside) finger else own
    val shownDots = if (dots && !outside) points else emptyList()
    for ((color, value) in shownDots) {
        val y = scene.yOf?.invoke(value)?.toFloat() ?: continue
        // As ECharts, none for a value past the axis' own end (`_clipShapeForSymbol`).
        if (y < plot.top - 0.1f || y > plot.bottom + 0.1f) continue
        over.fill(ChartScene.Fill(Path().apply { addCircle(x, y, POINT, Path.Direction.CW) }, over.lift(color), null))
    }
    val at = ECharts.subPixel(x.toDouble(), 1f)
    over.stroke(ChartScene.Stroke(Path().apply { moveTo(at, plot.top); lineTo(at, plot.bottom) }, ctx.liveColor("info-color"), 1f, null, POINTER_DASH))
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
    private class Prepared(
        val said: List<ChartLine>,
        val xs: List<DoubleArray>,
        val sorted: BooleanArray,
        val colors: List<Int>,
    )

    private val prep by lazy(LazyThreadSafetyMode.NONE) {
        val shown = spec.linesShown()
        val said = shown.filter { it.history != null }
        Prepared(said, said.map { it.xs }, BooleanArray(said.size) { isSortedNoNaN(said[it].xs) }, shown.map { it.color })
    }
    private val cache = TapCache()

    override fun at(scene: ChartScene, x: Float, y: Float): ChartTapWords.Tapped? {
        if (!scene.inPlot(x, y)) return null
        val p = prep
        val time = nearestTime(p.xs, scene.timeAt(x), p.sorted) ?: return null
        val locale = HaLocale.current
        val tzId = HaLocale.timeZone(locale).id
        val labelRev = HaDisplay.labelRevision
        cache.hit(scene, time, x, y, p.colors, ctx.liveColor("info-color"), locale, tzId, labelRev, skipHover = false, p.said.size) {
            ctx.store[p.said[it].history!!.entity.entityId]
        }?.let { return it }
        val rows = ArrayList<ChartTip.Row>(p.said.size * 2)
        val points = ArrayList<Pair<Int, Double>>(p.said.size)
        for (i in p.said.indices) {
            val line = p.said[i]
            val v = valueAt(line.xs, line.ys, time, p.sorted[i])
            if (!v.isNaN()) points += line.colorAt(time) to v
            rows += rows(line, time, v)
        }
        if (rows.isEmpty()) return null
        val allLit = allColorsPresent(p.colors, points)
        val under = if (allLit) null else scene.under(x, y, p.colors)
        val marks = line(scene, time, x, ctx, points, dots = true, under = under)
        val out = ChartTapWords.Tapped(ChartTip(listOf(ChartTip.Part(null, listOf(plain(time(time))) + rows))), marks, level = false)
        cache.store(scene, time, allLit, under, ctx.liveColor("info-color"), locale, tzId, labelRev, p.said.size, { ctx.store[p.said[it].history!!.entity.entityId] }, out)
        return out
    }

    private fun rows(drawn: ChartLine, time: Double, valueHere: Double): List<ChartTip.Row> {
        val history = drawn.history ?: return emptyList()
        val (at, value) = valueHere.takeIf { !it.isNaN() }?.let { time to it } ?: history.before(time) ?: return emptyList()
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
        val marks = if (HaRelease.has(HaChange.TIMELINE_TAP_LINE, ctx.haConfig())) line(scene, time, x, ctx) else ChartScene()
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

    private class Prepared(
        val drawn: List<Drawn>,
        val xs: List<DoubleArray>,
        val sorted: BooleanArray,
        val colors: List<Int>,
        val count: Int,
    )

    private val prep by lazy(LazyThreadSafetyMode.NONE) {
        val drawn = out.bars?.shown(zoom)?.map { Drawn(it.xs, it.ys, it.fill) }
            ?: out.spec(0f, zoom).linesShown().map { Drawn(it.xs, it.ys, it.color) }
        Prepared(
            drawn, drawn.map { it.xs }, BooleanArray(drawn.size) { isSortedNoNaN(drawn[it].xs) },
            drawn.map { it.color }, min(drawn.size, out.made.size),
        )
    }
    private val cache = TapCache()

    override fun at(scene: ChartScene, x: Float, y: Float): ChartTapWords.Tapped? {
        if (!scene.inPlot(x, y)) return null
        val p = prep
        val time = nearestTime(p.xs, scene.timeAt(x), p.sorted) ?: return null
        val locale = HaLocale.current
        val tzId = HaLocale.timeZone(locale).id
        val labelRev = HaDisplay.labelRevision
        cache.hit(scene, time, x, y, p.colors, ctx.liveColor("info-color"), locale, tzId, labelRev, skipHover = out.bars != null, p.count) {
            ctx.store[out.made[it].first]
        }?.let { return it }
        val u = input.unit
        val unitSuffix = if (u.isNullOrEmpty()) "" else "${HaFormat.blankBeforeUnit(u, locale)}$u"
        val rows = ArrayList<ChartTip.Row>(p.count + 1)
        val points = ArrayList<Pair<Int, Double>>(p.count)
        for (i in 0 until p.count) {
            val d = p.drawn[i]
            val value = valueAt(d.xs, d.ys, time, p.sorted[i])
            if (value.isNaN()) continue
            val (id, type) = out.made[i]
            if (out.bars == null) points += d.color to value
            // Only the first says when.
            if (rows.isEmpty()) rows += plain(if (out.bars == null) time(time) else period(id, time))
            rows += ChartTip.Row(d.color, seriesName(id, type), words(id, value, locale, unitSuffix), ltr = true)
        }
        if (rows.isEmpty()) return null
        val allLit = out.bars != null || allColorsPresent(p.colors, points)
        val under = if (allLit) null else scene.under(x, y, p.colors)
        val tapped = ChartTapWords.Tapped(ChartTip(listOf(ChartTip.Part(null, rows))), line(scene, time, x, ctx, points, under = under), level = false)
        cache.store(scene, time, allLit, under, ctx.liveColor("info-color"), locale, tzId, labelRev, p.count, { ctx.store[out.made[it].first] }, tapped)
        return tapped
    }

    private fun seriesName(id: String, type: String): String {
        val of = StatisticsGraphCardView.typeName(type)
        val name = input.names[id] ?: id
        return if (name.isEmpty()) of else "$name ($of)"
    }

    private fun words(id: String, value: Double, locale: FrontendLocale, unitSuffix: String): String {
        val s = ctx.store[id]
        val options = HaFormat.numberOptions(s?.state, s?.attributes?.get("step"), HaDisplay.displayPrecision(id)) ?: DEFAULT_OPTIONS
        val n = HaFormat.formatNumber(if (value == 0.0) 0.0 else value, locale, options)
        return if (unitSuffix.isEmpty()) n else n + unitSuffix
    }

    private companion object {
        val DEFAULT_OPTIONS = HaFormat.NumberOptions(maximumFractionDigits = 2)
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
