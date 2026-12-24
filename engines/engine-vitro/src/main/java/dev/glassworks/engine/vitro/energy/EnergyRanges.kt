/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** HA's `CompareMode` (src/data/energy.ts): against nothing, the period before, or the same one a year earlier. */
enum class CompareMode { NONE, PREVIOUS, YOY }

/** A period, epoch ms, both ends in it. */
data class EnergyRange(val start: Long, val end: Long)

/**
 * The periods HA's energy date picker moves between (hui-energy-period-selector.ts, calc_date_range.ts and calc_date.ts,
 * frontend 20261125.5), with date-fns' arithmetic on the user's calendar ([EnergyZones.calc]). `EnergyOracleTest` checks
 * them against HA's own code (`ranges-*.json`).
 */
object EnergyRanges {
    /** The picker's presets, in its order (`RANGE_KEYS`), by HA's keys. */
    enum class Preset(val key: String) {
        TODAY("today"), YESTERDAY("yesterday"), THIS_WEEK("this_week"), THIS_MONTH("this_month"), THIS_QUARTER("this_quarter"),
        THIS_YEAR("this_year"), LAST_7_DAYS("now-7d"), LAST_30_DAYS("now-30d"), LAST_365_DAYS("now-365d"), LAST_12_MONTHS("now-12m");

        companion object {
            fun of(key: String?): Preset? = entries.firstOrNull { it.key == key }
        }
    }

    /** What the picker calls a period (`_simpleRange`), which decides how it's written and where Now goes. */
    enum class Kind { DAY, MONTH, QUARTER, YEAR, TWELVE_MONTHS, MONTHS, OTHER }

    private fun start(day: LocalDate, wall: Wall) = wall.at(day.atStartOfDay())
    private fun end(day: LocalDate, wall: Wall) = EnergyPeriod.endOfDay(wall.at(day.atStartOfDay()), wall)
    private fun days(first: LocalDate, last: LocalDate, wall: Wall) = EnergyRange(start(first, wall), end(last, wall))

    /** The days from [first] to [last], as the picker's calendar gives them. */
    fun of(first: LocalDate, last: LocalDate, zones: EnergyZones) = days(first, last, zones.calc)

    private fun firstOfQuarter(d: LocalDate) = d.withDayOfMonth(1).withMonth((d.monthValue - 1) / 3 * 3 + 1)

    /**
     * `calcDateRange`: [preset] at [now]. The last 7, 30 and 365 days are from this time of day, as HA gives them: the
     * picker and the collection both take whole days of it ([wholeDays]).
     */
    fun preset(preset: Preset, now: Long, zones: EnergyZones, firstWeekday: DayOfWeek): EnergyRange {
        val wall = zones.calc
        val today = wall.local(now).toLocalDate()
        fun last(n: Int) = EnergyRange(EnergyPeriod.addDays(now, -n, wall), now)
        return when (preset) {
            Preset.TODAY -> days(today, today, wall)
            // `addDays(today, -1)` is the browser's, before the calendar's day is taken.
            Preset.YESTERDAY -> wall.local(EnergyPeriod.addDays(now, -1, zones.browser)).toLocalDate().let { days(it, it, wall) }
            Preset.THIS_WEEK -> today.with(TemporalAdjusters.previousOrSame(firstWeekday)).let { days(it, it.plusDays(6), wall) }
            Preset.THIS_MONTH -> days(today.withDayOfMonth(1), today.with(TemporalAdjusters.lastDayOfMonth()), wall)
            Preset.THIS_QUARTER -> firstOfQuarter(today).let { days(it, it.plusMonths(3).minusDays(1), wall) }
            Preset.THIS_YEAR -> days(today.withDayOfYear(1), today.with(TemporalAdjusters.lastDayOfYear()), wall)
            Preset.LAST_7_DAYS -> last(7)
            Preset.LAST_30_DAYS -> last(30)
            Preset.LAST_365_DAYS -> last(365)
            Preset.LAST_12_MONTHS -> days(today.withDayOfMonth(1).minusMonths(11), today.with(TemporalAdjusters.lastDayOfMonth()), wall)
        }
    }

    /** The whole days [r] touches (`startOfDay` and `endOfDay` of its ends). */
    fun wholeDays(r: EnergyRange, zones: EnergyZones) = EnergyRange(EnergyPeriod.startOfDay(r.start, zones.calc), EnergyPeriod.endOfDay(r.end, zones.calc))

    private fun wholeMonths(r: EnergyRange, wall: Wall) = wall.local(r.start).dayOfMonth == 1 && wall.local(r.end).toLocalDate().let { it.dayOfMonth == it.lengthOfMonth() }

    /** What [r] is, as HA names it. */
    fun kind(r: EnergyRange, zones: EnergyZones): Kind {
        // `differenceInDays(end, start)`: on the browser's dates, whatever the user's zone is.
        if (EnergyPeriod.differenceInDays(r.end, r.start, zones.local) == 0) return Kind.DAY
        val wall = zones.calc
        if (!wholeMonths(r, wall)) return Kind.OTHER
        return when (monthsBetween(r.end, r.start, wall)) {
            0 -> Kind.MONTH
            // `startDate.getMonth()`: the browser's month.
            2 -> if ((zones.browser.local(r.start).monthValue - 1) % 3 == 0) Kind.QUARTER else Kind.MONTHS
            11 -> if (wall.local(r.end).year == wall.local(r.start).year) Kind.YEAR else Kind.TWELVE_MONTHS
            else -> Kind.MONTHS
        }
    }

    /** `shiftDateRange`: the period of the same length after [r], or before it. */
    fun shift(r: EnergyRange, forward: Boolean, zones: EnergyZones): EnergyRange {
        val wall = zones.calc
        val sign = if (forward) 1 else -1
        fun ms(at: Long) = wall.local(at).nano / 1_000_000
        if (wholeMonths(r, wall)) {
            val months = (monthsBetween(r.end, r.start, wall) + 1) * sign
            val last = wall.local(addMonths(r.end, months, wall)).toLocalDate()
            return EnergyRange(addMonths(r.start, months, wall), end(last.with(TemporalAdjusters.lastDayOfMonth()), wall))
        }
        if (ms(r.start) == 0 && ms(r.end) == 999) {
            val days = (EnergyPeriod.differenceInDays(r.end, r.start, wall) + 1) * sign
            return EnergyRange(EnergyPeriod.addDays(r.start, days, wall), EnergyPeriod.addDays(r.end, days, wall))
        }
        val length = (r.end - r.start) * sign
        return EnergyRange(r.start + length, r.end + length)
    }

    /** `_pickNow`: the period like [r] that [now] is in, or that ends with it. */
    fun current(r: EnergyRange, now: Long, zones: EnergyZones, firstWeekday: DayOfWeek): EnergyRange {
        val wall = zones.calc
        val today = wall.local(now).toLocalDate()
        fun preset(p: Preset) = preset(p, now, zones, firstWeekday)
        return when (kind(r, zones)) {
            Kind.MONTH -> preset(Preset.THIS_MONTH)
            Kind.QUARTER -> preset(Preset.THIS_QUARTER)
            Kind.YEAR -> preset(Preset.THIS_YEAR)
            Kind.TWELVE_MONTHS -> preset(Preset.LAST_12_MONTHS)
            Kind.MONTHS -> {
                val months = ChronoUnit.MONTHS.between(wall.local(r.start).toLocalDate().withDayOfMonth(1), wall.local(r.end).toLocalDate().withDayOfMonth(1))
                days(today.withDayOfMonth(1).minusMonths(months), today.with(TemporalAdjusters.lastDayOfMonth()), wall)
            }
            Kind.DAY, Kind.OTHER -> {
                val week = wall.local(r.end).toLocalDate().with(TemporalAdjusters.previousOrSame(firstWeekday))
                if (r == days(week, week.plusDays(6), wall)) preset(Preset.THIS_WEEK)
                else days(wall.local(EnergyPeriod.addDays(now, -EnergyPeriod.differenceInDays(r.end, r.start, wall), wall)).toLocalDate(), today, wall)
            }
        }
    }

    /** What `getEnergyData` compares [start] to [end] with, or null for [CompareMode.NONE]. */
    fun compared(mode: CompareMode, start: Long, end: Long?, now: Long, zones: EnergyZones): EnergyRange? {
        val wall = zones.calc
        val until = end ?: now
        return when (mode) {
            CompareMode.NONE -> null
            CompareMode.YOY -> EnergyRange(addMonths(start, -12, wall), addMonths(until, -12, wall))
            CompareMode.PREVIOUS -> EnergyRange(
                if (wholeMonths(EnergyRange(start, until), wall)) addMonths(start, -monthsBetween(until, start, wall) - 1, wall)
                // `dayDifference`: on the browser's dates.
                else EnergyPeriod.addDays(start, -(EnergyPeriod.differenceInDays(until, start, zones.local) + 1), wall),
                start - 1,
            )
        }
    }

    /** date-fns' `addMonths`: the same day and time [n] months on, or the month's last day when it has fewer. */
    internal fun addMonths(at: Long, n: Int, wall: Wall): Long = if (n == 0) at else wall.at(wall.local(at).plusMonths(n.toLong()))

    /** date-fns' `differenceInMonths(later, earlier)`: whole months, a last day of a month counting as its end. */
    internal fun monthsBetween(later: Long, earlier: Long, wall: Wall): Int {
        val l = wall.local(later)
        val e = wall.local(earlier)
        val sign = Integer.signum(l.compareTo(e))
        val difference = Math.abs((l.year - e.year) * 12 + l.monthValue - e.monthValue)
        if (difference < 1) return 0
        // `setDate(30)` late in February, then `setMonth`: JavaScript carries days a month doesn't have into the next.
        var moved = if (l.monthValue == 2 && l.dayOfMonth > 27) carried(l, l.year, 2, 30) else l
        val month = moved.monthValue - 1 - sign * difference
        moved = carried(moved, moved.year + Math.floorDiv(month, 12), Math.floorMod(month, 12) + 1, moved.dayOfMonth)
        var notFull = Integer.signum(wall.local(wall.at(moved)).compareTo(e)) == -sign
        if (l.toLocalDate().let { it.dayOfMonth == it.lengthOfMonth() } && difference == 1 && sign == 1) notFull = false
        return sign * (difference - if (notFull) 1 else 0)
    }

    private fun carried(time: LocalDateTime, year: Int, month: Int, day: Int): LocalDateTime =
        LocalDate.of(year, month, 1).plusDays(day - 1L).atTime(time.toLocalTime())
}
