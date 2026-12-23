/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * Parts are ported to Kotlin from Apache ECharts 6.1.0 (https://github.com/apache/echarts), Copyright 2017-2026 The Apache
 * Software Foundation, under the Apache License 2.0 (LICENSES/Apache-2.0.txt): `src/scale/Time.ts`, whose levels were
 * copied from d3.js, Copyright 2010-2016 Mike Bostock, under the BSD 3-Clause License (LICENSES/BSD-3-Clause.txt).
 * Changed: only what Home Assistant's charts use.
 */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaLocale
import java.time.Instant
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.max

/** The marks of a chart's time axis, as Home Assistant's charts get them from ECharts 6.1.0 (`scale/Time.ts`). */
object TimeAxis {
    /** One time-axis tick: its value, level (higher wins overlaps) and whether it's an extent end (no label). */
    class TimeTick(val value: Long, val level: Int, val notNice: Boolean)

    private fun hourInterval(a: Double): Int { val h = a / ECharts.HOUR; return if (h > 12) 12 else if (h > 6) 6 else if (h > 3.5) 4 else if (h > 2) 2 else 1 }
    private fun dateInterval(a: Double): Int { val d = a / ECharts.DAY; return if (d > 16) 16 else if (d > 7.5) 7 else if (d > 3.5) 4 else if (d > 1.5) 2 else 1 }
    /** `getMonthInterval` divides by 30 days. The 31 in ECharts is `scaleIntervals`', which only chooses the unit. */
    private fun monthInterval(a: Double): Int { val m = a / (ECharts.DAY * 30); return if (m > 6) 6 else if (m > 3) 3 else if (m > 2) 2 else 1 }
    private fun minSecInterval(a: Double, unit: Long): Int { val v = a / unit; return if (v > 30) 30 else if (v > 20) 20 else if (v > 15) 15 else if (v > 10) 10 else if (v > 5) 5 else if (v > 2) 2 else 1 }

    /**
     * `ha-chart-base`'s `minInterval` of a time axis over [minutes] (`_minutesDifference`): a day between ticks past two
     * days, a month (28 days) from a quarter (89) on.
     */
    fun minInterval(minutes: Double): Long? {
        val days = minutes / 60 / 24
        return if (days >= 89) 28 * ECharts.DAY else if (days > 2) ECharts.DAY else null
    }

    /**
     * The ticks of a time axis over [min]..[max] in the zone the labels are written in ([HaLocale.timeZone];
     * `calcNiceForTimeScale` and `createIntervalTicks`): year, month, day, hour, minute and second starts, level by level,
     * each stepped by ECharts' interval for the approximate one (span / [splitNumber], at least [minInterval]) inside each
     * pair of ticks of the level above. Plus the extent's ends (not nice, never labelled).
     */
    fun timeTicks(min: Long, max: Long, splitNumber: Int = 6, minInterval: Long? = null): List<TimeTick> {
        if (max <= min) return emptyList()
        val approx = max((max - min).toDouble() / splitNumber, (minInterval ?: 0L).toDouble())
        val bottom = bottomLevel(approx)
        val target = (max - min) / approx
        val zone = HaLocale.timeZone().toZoneId()
        fun at(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDateTime()
        fun ms(t: LocalDateTime) = t.atZone(zone).toInstant().toEpochMilli()
        val first = at(min)
        val last = at(max)
        val levels = ArrayList<List<Long>>()
        // Added up over the levels: a tick that a finer level has too counts again (#3873).
        var count = 0
        for (level in LEVELS.indices) {
            // Both ends in the same year, month, …: the level has nothing to say.
            if (first.truncated(level) == last.truncated(level)) continue
            val starts = levels.lastOrNull() ?: listOf(ms(first.truncated(level - 1)), max)
            val ticks = ArrayList<Long>()
            for (i in 0 until starts.size - 1) {
                if (starts[i] == starts[i + 1] || starts[i + 1] < min || starts[i] > max) continue
                var t = starts[i]
                while (t < starts[i + 1] && t <= max && ticks.size < SAFE_TICKS) {
                    ticks += t
                    // JavaScript's `date.setHours(date.getHours() + n)`: the clock's hour, whatever the day's length.
                    val next = ms(at(t).step(level, approx))
                    if (next <= t) break
                    t = next
                }
                // Past the end it only bounds the next level's last span.
                ticks += t
            }
            if (ticks.isEmpty()) continue
            val own = ticks.distinct().sorted()
            val before = count
            count += own.count { it in min..max }
            // Too many with this level, and not too few without it.
            if (count > target * 1.5 && before > target / 1.5) break
            levels += own
            if (count > target || level == bottom) break
        }
        val shown = levels.map { l -> l.filter { it in min..max } }.filter { it.isNotEmpty() }
        // The coarsest level a time belongs to gives it its priority.
        val byTime = java.util.TreeMap<Long, TimeTick>()
        for ((i, l) in shown.withIndex()) for (v in l) if (v !in byTime) byTime[v] = TimeTick(v, shown.size - 1 - i, false)
        val ticks = ArrayList(byTime.values)
        if (ticks.isEmpty() || ticks.first().value > min) ticks.add(0, TimeTick(min, 0, true))
        if (ticks.last().value < max) ticks += TimeTick(max, 0, true)
        return ticks
    }

    /** ECharts' primary time units, coarse to fine; a level is its place here. */
    private val LEVELS = listOf(ChronoUnit.YEARS, ChronoUnit.MONTHS, ChronoUnit.DAYS, ChronoUnit.HOURS, ChronoUnit.MINUTES, ChronoUnit.SECONDS)

    /** `safeLimit`: a level never has more ticks. */
    private const val SAFE_TICKS = 3000

    /**
     * The level the ticks end at (`calcNiceForTimeScale`'s `minLevelUnit`): the unit one under [approx] in `scaleIntervals`.
     * Null where that's a quarter or half a day, a week, a quarter or half a year, which no level is: the count ends them.
     */
    private fun bottomLevel(approx: Double): Int? = when {
        approx <= ECharts.MINUTE -> 5
        approx <= ECharts.HOUR -> 4
        approx <= 6 * ECharts.HOUR -> 3
        approx <= ECharts.DAY * 1.2 -> null
        approx <= ECharts.DAY * 3.5 -> 2
        approx <= ECharts.DAY * 31 -> null
        approx <= ECharts.DAY * 95 -> 1
        else -> null
    }

    /** `roundTime`: the start of this time's year, month, … */
    private fun LocalDateTime.truncated(level: Int): LocalDateTime = when {
        level <= 0 -> truncatedTo(ChronoUnit.DAYS).withDayOfYear(1)
        level == 1 -> truncatedTo(ChronoUnit.DAYS).withDayOfMonth(1)
        else -> truncatedTo(LEVELS[level])
    }

    private fun LocalDateTime.step(level: Int, approx: Double): LocalDateTime = plus(when (level) {
        0 -> max(1, Math.round(approx / ECharts.DAY / 365).toInt())
        1 -> monthInterval(approx)
        2 -> dateInterval(approx)
        3 -> hourInterval(approx)
        4 -> minSecInterval(approx, ECharts.MINUTE)
        else -> minSecInterval(approx, ECharts.SECOND)
    }.toLong(), LEVELS[level])
}
