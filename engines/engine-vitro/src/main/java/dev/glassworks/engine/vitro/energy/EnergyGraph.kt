/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import dev.glassworks.engine.vitro.theme.HaPalette

/**
 * An energy series' color: HA's `getEnergyColor` of the theme's [prop], for the [idx]th of several its own `-<idx>` or
 * that many steps of light apart (common/color.ts), or the graph palette's color [graph] (`getGraphColorByIndex`).
 * [css] for one HA reads straight from the page (`getPropertyValue`), where `red` is the browser's and not its palette's.
 */
data class EnergyColor(val prop: String = "", val idx: Int? = null, val graph: Int? = null, val css: Boolean = false) {
    /** The color itself (`0xRRGGBB`) in a theme whose variables [read] gives, null for one it doesn't set. */
    fun of(dark: Boolean, read: (String) -> Int?): Int {
        if (graph != null) return (read("--graph-color-${graph + 1}") ?: read("--color-${graph % GRAPH_COLORS + 1}") ?: 0) and RGB
        val own = if (idx != null) read("$prop-$idx") else null
        val color = (own ?: read(prop) ?: 0) and RGB
        if (own != null || idx == null || idx == 0) return color
        return (HaPalette.shade(color, if (dark) idx else -idx) ?: color) and RGB
    }

    private companion object {
        /** `COLORS_COUNT`. */
        const val GRAPH_COLORS = 54
        const val RGB = 0xFFFFFF
    }
}

/** Which end of its stack a bar rounds off, or [FLAT]: one of no height, drawn without its border. */
enum class EnergyCap { NONE, TOP, BOTTOM, FLAT }

/**
 * A point of an energy series (HA's `EnergyDataPoint`): where it stands and the start of the period it's of, which
 * points HA fills in don't have, both epoch ms, and its value.
 */
class EnergyPoint(val x: Long, val y: Double, val start: Long? = null, val cap: EnergyCap = EnergyCap.NONE)

/** One of an energy chart's series, in HA's order: bars, or a line ([line]). */
class EnergySeries(
    val id: String,
    val name: String,
    val stack: String,
    val color: EnergyColor?,
    /** Of the period it's compared with: paler, and behind the others. */
    val compare: Boolean,
    var points: List<EnergyPoint>,
    val line: Line? = null,
    /** What a line is drawn over: ECharts' `z`. */
    val z: Int = 2,
) {
    /** How a line series is drawn. */
    enum class Line { FORECAST, POWER, USAGE, ZERO }
}

/** What an energy chart is of: its series and the period under them, with the legend and the totals some cards add. */
class EnergyGraph(
    val series: List<EnergySeries>,
    val start: Long,
    val end: Long,
    val compared: EnergyRange?,
    val legend: List<Entry> = emptyList(),
    val total: Double? = null,
    val cost: Double? = null,
    val unit: String? = null,
) {
    /** A legend entry: the series it's named after, and the others it hides with it ([secondary]). */
    class Entry(val id: String, val secondary: List<String>, val name: String, val value: String? = null, val opens: Boolean = false)
}

/** What the statistics are called, as Home Assistant names their entities. */
interface EnergyNames {
    /** `getStatisticLabel`: an entity's name, or the statistic's own. */
    fun label(id: String): String

    /** The name of the entity's device alone, null or empty without one. */
    fun device(id: String): String?

    /** `computeEnergyLabel` without a name of its own: the device's, else the statistic's. */
    fun energy(id: String): String = device(id)?.ifEmpty { null } ?: label(id)

    /**
     * `computeEnergyDeviceLabels`: the devices' names, their own in the preferences first. Several meters of one device
     * would share its name, and then have their entity's whole name, unless that doesn't tell them apart either.
     */
    fun devices(devices: List<EnergyPrefs.DeviceConsumption>, statistic: (EnergyPrefs.DeviceConsumption) -> String?): Map<String, String> {
        fun given(d: EnergyPrefs.DeviceConsumption) = (d.raw.opt("name") as? String)?.ifEmpty { null }
        val all = devices.mapNotNull { d -> statistic(d)?.ifEmpty { null }?.let { it to d } }
        val named = all.filter { given(it.second) != null }.mapTo(HashSet()) { it.first }
        val shared = all.mapNotNull { (id, d) -> (given(d) ?: device(id)?.ifEmpty { null })?.let { it to id } }.groupBy({ it.first }, { it.second }).values.map { it.distinct() }.filter { it.size > 1 }
        val ambiguous = shared.flatMapTo(HashSet()) { ids ->
            val unnamed = ids.filter { it !in named }
            if (unnamed.size < ids.size || unnamed.distinctBy(::label).size > 1) unnamed else emptyList()
        }
        return all.associate { (id, d) -> id to (given(d) ?: if (id in ambiguous) label(id) else energy(id)) }
    }
}

/** What the energy charts are worked out from beside their collection's data. */
class EnergyGraphInput(
    val data: EnergyData,
    /** The browser's time zone, whose dates HA's charts are drawn on. */
    val local: java.time.ZoneId,
    /** The clock, ms, and the day's end HA takes for a period without one (`endOfToday()`). */
    val now: Long,
    val endOfToday: Long,
    /** HA's words, by key after `ui.panel.lovelace.cards.energy.`. */
    val say: (key: String, args: Map<String, Any?>) -> String,
    val names: EnergyNames,
    /** `combine_sources`, or the collection's choice. */
    val combine: Boolean = false,
) {
    val start: Long get() = data.start
    val end: Long get() = data.end ?: endOfToday

    /** `getSuggestedPeriod(start, end)`. */
    val period: String = EnergyPeriod.suggestedPeriod(start, end, local, now)

    internal val dates = EnergyGraphDates(Wall(local))

    /**
     * The time axis (`getCommonOptions`): bars end at their last period's place, or where the compared period's do when
     * they go on past them; a line ([fine], the power chart) goes on to the period's end.
     */
    fun axis(fine: Boolean = false): EnergyAxis {
        val by = axisPeriod(fine)
        fun last(at: Long) = if (fine || by == "5minute") at else dates.lastPlace(at, by)
        var max = last(end)
        // HA's power chart, the fine one, never has the period it's compared with.
        data.compared?.takeIf { !fine }?.let { moved(it.end) }?.takeIf { it > max }?.let { max = last(it) }
        if (by != "month") return EnergyAxis(start, max, null)
        return EnergyAxis(dates.addDays(start, -MONTH_PADDING), dates.addDays(max, MONTH_PADDING), dates.monthsApart(start, end).coerceAtMost(MONTH_SPLITS))
    }

    /** The period each place on the axis is, for a line ([fine]) a shorter one. */
    fun axisPeriod(fine: Boolean): String = if (fine) EnergyPeriod.suggestedPeriod(start, end, local, now, fine = true) else period

    private companion object {
        /** `MONTH_TIME_AXIS_PADDING`, days, and the most intervals the months' axis is asked for. */
        const val MONTH_PADDING = 5
        const val MONTH_SPLITS = 5
    }

    /** Where a compared period's time stands on the axis (`getCompareTransform`). */
    val moved: (Long) -> Long by lazy { dates.compareTransform(start, data.compared?.start) }
}

/** A chart's time axis: its ends, and the intervals ECharts is asked for ([splits]; null: its own number). */
data class EnergyAxis(val min: Long, val max: Long, val splits: Int?)

/** HA's energy charts' dates (common/energy-chart-options.ts), on the browser's calendar as its plain `Date`s are. */
internal class EnergyGraphDates(private val wall: Wall) {
    /** `computeStatMidpoint`: the middle of an hour or of 5 minutes, the start of anything longer. */
    fun midpoint(start: Long, end: Long, period: String, moved: ((Long) -> Long)?): Long {
        val s = moved?.invoke(start) ?: start
        if (!centered(period)) return s
        return (s + (moved?.invoke(end) ?: end)) / 2
    }

    fun addDays(at: Long, days: Int): Long = EnergyPeriod.addDays(at, days, wall)

    /** date-fns' `differenceInCalendarMonths(later, earlier)`. */
    fun monthsApart(earlier: Long, later: Long): Int {
        val e = wall.local(earlier)
        val l = wall.local(later)
        return (l.year - e.year) * 12 + l.monthValue - e.monthValue
    }

    /** `getSuggestedMax` for bars: the middle of the hour [end] is in, or its day's or month's start. */
    fun lastPlace(end: Long, period: String): Long {
        val at = wall.local(end)
        if (period == "hour") return wall.at(at.withMinute(30).withSecond(0).withNano(0))
        // A day that ends an hour late, at 0:59, is still the day before.
        val day = (if (at.hour == 0) wall.local(end - 3_600_000L) else at).toLocalDate()
        return wall.at((if (period == "month") day.withDayOfMonth(1) else day).atStartOfDay())
    }

    fun centered(period: String) = period == "hour" || period == "5minute"

    /** `getPeriodMidpointOffset`: how far a period's middle is from its start; [gap] is between the first two starts. */
    fun midpointOffset(period: String, gap: Long?): Long {
        val nominal = when (period) { "5minute" -> 300_000L; "hour" -> 3_600_000L; else -> 0L }
        return (if (gap == null || gap == 0L) nominal else minOf(gap, nominal)) / 2
    }

    /** The same offset for a chart that knows only its periods' [starts], in their order. */
    fun midpointOffset(period: String, starts: List<Long>): Long = midpointOffset(period, if (starts.size >= 2) starts[1] - starts[0] else null)

    /** `getCompareTransform`: by whole years, months or days where the two periods start on one, else by the time between. */
    fun compareTransform(start: Long, compareStart: Long?): (Long) -> Long {
        if (compareStart == null) return { it }
        val days = EnergyPeriod.differenceInDays(start, compareStart, wall)
        val at = wall.local(start)
        fun shifted(months: Int): (Long) -> Long = { t ->
            val to = EnergyRanges.addMonths(t, months, wall)
            // A day the other month doesn't have would share its last day's place: moved by days instead.
            if (wall.local(to).dayOfMonth == wall.local(t).dayOfMonth) to else EnergyPeriod.addDays(t, days, wall)
        }
        val midnight = start == EnergyPeriod.startOfDay(start, wall)
        val years = yearsBetween(start, compareStart)
        if (years != 0 && midnight && at.dayOfYear == 1) return shifted(years * 12)
        val months = EnergyRanges.monthsBetween(start, compareStart, wall)
        if (months != 0 && midnight && at.dayOfMonth == 1) return shifted(months)
        if (days != 0 && midnight) return { EnergyPeriod.addDays(it, days, wall) }
        return { it + (start - compareStart) }
    }

    /** date-fns' `differenceInYears(later, earlier)`: whole years. */
    private fun yearsBetween(later: Long, earlier: Long): Int {
        val l = wall.local(later)
        val e = wall.local(earlier)
        val sign = Integer.signum(l.compareTo(e))
        val years = Math.abs(l.year - e.year)
        // Both in one leap year: whether the last year is full.
        val partial = Integer.signum(l.withYear(LEAP).compareTo(e.withYear(LEAP))) == -sign
        return sign * (years - if (partial) 1 else 0)
    }

    /** `generateFillBuckets`: every period of the chart, stepped from a bar it has, so that each has a place. */
    fun buckets(series: List<EnergySeries>, start: Long, end: Long, period: String): List<Long> {
        fun first(compare: Boolean) = series.firstOrNull { it.line == null && it.points.isNotEmpty() && (compare || !it.id.startsWith(COMPARE)) }?.points?.first()?.x
        val anchor = first(false) ?: first(true) ?: return emptyList()
        fun at(n: Int): Long = when (period) {
            "5minute" -> anchor + n * 300_000L
            "hour" -> anchor + n * 3_600_000L
            "day" -> EnergyPeriod.addDays(anchor, n, wall)
            else -> EnergyRanges.addMonths(anchor, n, wall)
        }
        return generateSequence(0) { it - 1 }.map(::at).takeWhile { it >= start }.toList() + generateSequence(1) { it + 1 }.map(::at).takeWhile { it < end }.toList()
    }

    /**
     * `fillDataGapsAndRoundCaps`: every series that has points gets one of 0 at each time it lacks, and the outermost
     * bar of each stack is rounded, up and down.
     */
    fun fill(series: List<EnergySeries>, buckets: List<Long>) {
        val times = buckets.toMutableSet()
        for (s in series) for (point in s.points) times.add(point.x)
        val stacks = HashMap<String, Int>()
        val stack = IntArray(series.size) { stacks.getOrPut(series[it].stack) { stacks.size } }
        val top = BooleanArray(stacks.size)
        val bottom = BooleanArray(stacks.size)
        val next = IntArray(series.size)
        val data = series.map { ArrayList<EnergyPoint>(if (it.points.isEmpty()) 0 else times.size) }
        for (time in times.sorted()) {
            top.fill(false)
            bottom.fill(false)
            for (i in series.indices.reversed()) {
                val points = series[i].points
                if (points.isEmpty()) continue
                val p = points.getOrNull(next[i])
                if (p == null || p.x != time) {
                    data[i].add(EnergyPoint(time, 0.0, null, EnergyCap.FLAT))
                    continue
                }
                next[i]++
                val seen = if (p.y > 0) top else bottom
                val cap = when {
                    p.y == 0.0 -> EnergyCap.FLAT
                    seen[stack[i]] -> p.cap
                    else -> {
                        seen[stack[i]] = true
                        if (p.y > 0) EnergyCap.TOP else EnergyCap.BOTTOM
                    }
                }
                data[i].add(if (cap == p.cap) p else EnergyPoint(p.x, p.y, p.start, cap))
            }
        }
        // As with insertion, leave duplicate or out-of-order points after the filled buckets.
        for ((i, s) in series.withIndex()) {
            for (j in next[i] until s.points.size) data[i].add(s.points[j])
            s.points = data[i]
        }
    }

    private companion object {
        const val LEAP = 1584
        const val COMPARE = "compare-"
    }
}
