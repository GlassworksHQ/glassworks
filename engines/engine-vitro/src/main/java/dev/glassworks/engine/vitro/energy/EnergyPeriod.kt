/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * The time zones HA's energy dates are worked out in: the user's `time_zone` setting ([option], `server` or `local`),
 * Home Assistant's zone ([server], `hass.config.time_zone`), and the browser's ([local], the panel's).
 */
class EnergyZones(val option: String, val server: ZoneId, val local: ZoneId) {
    /** HA's `calcDate`: the server's zone for `server`, else the browser's. */
    val calc: ZoneId get() = if (option == "server") server else local
}

/**
 * HA's energy collection's day period (src/data/energy.ts, frontend 20261125.1) and the date-fns day arithmetic under
 * it (date-fns 4.4.0 in a zone, as HA's `calcDate` runs it on a `TZDate`). Times are epoch milliseconds. A wall time a
 * daylight-saving change skips moves past the gap, and one it repeats is the earlier, as a browser's `Date` does.
 */
object EnergyPeriod {
    private const val HOUR = 3_600_000L

    private fun local(ms: Long, zone: ZoneId): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone)

    private fun at(ldt: LocalDateTime, zone: ZoneId): Long = ZonedDateTime.ofLocal(ldt, zone, null).toInstant().toEpochMilli()

    /** date-fns' `startOfDay`. */
    fun startOfDay(ms: Long, zone: ZoneId): Long = at(local(ms, zone).toLocalDate().atStartOfDay(), zone)

    /** date-fns' `endOfDay`: 23:59:59.999. */
    fun endOfDay(ms: Long, zone: ZoneId): Long = at(local(ms, zone).toLocalDate().atTime(LocalTime.of(23, 59, 59, 999_000_000)), zone)

    /** date-fns' `addDays`: the same wall time [days] later (none for 0, which leaves the time as it is). */
    fun addDays(ms: Long, days: Int, zone: ZoneId): Long = if (days == 0) ms else at(local(ms, zone).plusDays(days.toLong()), zone)

    /** `getEnergyFirstStatisticAt`: an hour after the day starts, when the day's first hourly statistic exists. */
    fun firstStatisticAt(now: Long, zones: EnergyZones): Long = startOfDay(now, zones.calc) + HOUR

    /**
     * `shouldFallbackEnergyPeriodToYesterday`: the statistics view shows yesterday until 01:00, so it isn't empty; the
     * real-time view ([midnightRollover]) never does.
     */
    fun shouldFallbackToYesterday(midnightRollover: Boolean, now: Long, zones: EnergyZones): Boolean =
        !midnightRollover && now < firstStatisticAt(now, zones)

    /**
     * `getEnergyLiveDayPeriod`: today (start and end), or yesterday before the first statistic unless the period
     * already starts today ([currentStart]).
     */
    fun liveDayPeriod(midnightRollover: Boolean, now: Long, zones: EnergyZones, currentStart: Long): Pair<Long, Long> {
        val zone = zones.calc
        val todayStart = startOfDay(now, zone)
        if (shouldFallbackToYesterday(midnightRollover, now, zones) && currentStart != todayStart) {
            val yesterday = addDays(now, -1, zone)
            return startOfDay(yesterday, zone) to endOfDay(yesterday, zone)
        }
        return todayStart to endOfDay(now, zone)
    }

    /**
     * `getNextEnergyPeriodStart`: when the day period rolls over, at midnight for the real-time view and an hour later
     * otherwise, or at today's first statistic for a period still on yesterday ([periodStart]).
     */
    fun nextPeriodStart(midnightRollover: Boolean, now: Long, zones: EnergyZones, periodStart: Long? = null): Long {
        val zone = zones.calc
        val todayStart = startOfDay(now, zone)
        if (periodStart != null && shouldFallbackToYesterday(midnightRollover, now, zones) && periodStart != todayStart) {
            return firstStatisticAt(now, zones)
        }
        val nextMidnight = endOfDay(now, zone) + 1
        return if (midnightRollover) nextMidnight else nextMidnight + HOUR
    }

    /** date-fns' `differenceInDays(later, earlier)` in [zone]: whole days, the last one counted only when it's full. */
    fun differenceInDays(later: Long, earlier: Long, zone: ZoneId): Int {
        val l = local(later, zone)
        val e = local(earlier, zone)
        val sign = l.compareTo(e).let { if (it < 0) -1 else if (it > 0) 1 else 0 }
        val difference = Math.abs(ChronoUnit.DAYS.between(e.toLocalDate(), l.toLocalDate()).toInt())
        // `laterDate.setDate(laterDate.getDate() - sign * difference)`: the wall time moved back, a skipped one past its gap.
        val moved = local(at(l.minusDays((sign * difference).toLong()), zone), zone)
        val lastDayNotFull = if (moved.compareTo(e).let { if (it < 0) -1 else if (it > 0) 1 else 0 } == -sign) 1 else 0
        return sign * (difference - lastDayNotFull)
    }

    /**
     * `getSuggestedPeriod(start, end, fine)`: the statistics period for a range, in the browser's zone as HA's plain
     * `Date`s are. Energy: `month` for whole months over 35 days, `day` over 2 days, else `hour`; power ([fine]): `day`
     * over 64 days, `hour` over 8, else `5minute`.
     */
    fun suggestedPeriod(start: Long, end: Long, local: ZoneId, fine: Boolean = false): String {
        val days = differenceInDays(end, start, local)
        if (fine) return if (days > 64) "day" else if (days > 8) "hour" else "5minute"
        val firstDay = local(start, local).dayOfMonth == 1
        val endDate = local(end, local).toLocalDate()
        val lastDay = endDate.dayOfMonth == endDate.lengthOfMonth()
        return if (firstDay && lastDay && days > 35) "month" else if (days > 2) "day" else "hour"
    }

    /**
     * HA's `shiftToServerTimeZone`: a date worked out in the browser's zone moved to the same wall time in Home
     * Assistant's, for the statistics Home Assistant groups by its own calendar. As it is with the `server` setting, or
     * when the two zones are the same.
     */
    fun shiftToServerTimeZone(date: Long, zones: EnergyZones): Long {
        if (zones.option == "server" || zones.local.id == zones.server.id) return date
        return at(local(date, zones.local), zones.server)
    }
}
