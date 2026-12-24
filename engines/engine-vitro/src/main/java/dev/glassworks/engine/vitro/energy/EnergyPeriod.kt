/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * How a wall time in [zone] becomes an instant, as HA's dates do it: a browser's `Date` when [system] is null (a time a
 * daylight-saving change skips moves past the gap, one it repeats is the earlier), else HA's `TZDate` in [zone] run by
 * a browser in [system] (@date-fns/tz 1.5.0), whose choice for a skipped or repeated time follows both zones.
 */
class Wall(val zone: ZoneId, val system: ZoneId? = null) {
    /** The instant (epoch ms) of [ldt] in [zone]. */
    fun at(ldt: LocalDateTime): Long = if (system == null) jsLocal(ldt, zone) else tzDate(ldt, zone, system)

    /** [ms]'s wall time in [zone]. */
    fun local(ms: Long): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone)

    companion object {
        /** A browser's local `Date` set to [ldt] in [zone]: past a skipped time's gap, the earlier of a repeated one. */
        fun jsLocal(ldt: LocalDateTime, zone: ZoneId): Long = ZonedDateTime.ofLocal(ldt, zone, null).toInstant().toEpochMilli()

        /** `tzOffset(zone, date)`: the zone's UTC offset at [ms], in minutes. */
        private fun offset(zone: ZoneId, ms: Long): Int = zone.rules.getOffset(Instant.ofEpochMilli(ms)).totalSeconds / 60

        /** `targetInternalTime`: [ms]'s wall time in [zone], as epoch ms read as UTC. */
        private fun internal(zone: ZoneId, ms: Long): Long = ms + offset(zone, ms) * 60_000L

        /**
         * `TZDate`'s setter (`syncFromInternal` then `adjustToSystemTZ`, @date-fns/tz 1.5.0) for the wall time [ldt] in
         * [target], in a browser whose zone is [system]: the browser's `Date` takes the fields first, then the
         * system-target offset difference moves it, with TZDate's corrections where either zone changes its offset.
         * Zones with seconds in their offset (historical ones) aren't handled: no zone in use today has them.
         */
        fun tzDate(ldt: LocalDateTime, target: ZoneId, system: ZoneId): Long {
            val expectedInternal = ldt.toInstant(ZoneOffset.UTC).toEpochMilli()
            // `Date.prototype.setFullYear` and `setHours` with the target's fields: the browser's zone reads them.
            var ext = jsLocal(ldt, system)
            val tzOffset = offset(target, ext)
            val systemOffset = offset(system, ext)
            val prevHourSystemOffset = offset(system, ext - 3_600_000L)
            var systemOffsetForDiff = systemOffset
            if (systemOffset - prevHourSystemOffset != 0 && systemOffset != tzOffset) {
                val systemHour = LocalDateTime.ofInstant(Instant.ofEpochMilli(ext), system).hour
                if (systemHour != ldt.hour) {
                    val test = ext + (systemOffset - tzOffset) * 60_000L
                    if (offset(target, test) == tzOffset) systemOffsetForDiff = prevHourSystemOffset
                }
            }
            val offsetDiff = systemOffsetForDiff - tzOffset
            ext += offsetDiff * 60_000L
            // The post-adjustment DST fix: the first move crossed one of the target's changes.
            val postOffset = offset(target, ext)
            val postDiff = (offset(system, ext) - postOffset) - offsetDiff
            val targetShift = postOffset - tzOffset
            val candidate = expectedInternal - postOffset * 60_000L
            val normalizedGap = targetShift > 0 && internal(target, ext) - expectedInternal == targetShift * 60_000L &&
                internal(target, candidate) != expectedInternal
            if (postOffset != tzOffset && postDiff != 0 && !normalizedGap) {
                ext += postDiff * 60_000L
                val change = postOffset - offset(target, ext)
                if (change != 0 && postDiff < 0) ext += change * 60_000L
            }
            // A small drift from the wall time asked for is corrected; a DST gap's hour stays.
            val drift = expectedInternal - internal(target, ext)
            if (drift != 0L && Math.abs(drift) < 30 * 60_000L) ext += drift
            return ext
        }
    }
}

/**
 * The time zones HA's energy dates are worked out in: the user's `time_zone` setting ([option], `server` or `local`),
 * Home Assistant's zone ([server], `hass.config.time_zone`), and the browser's ([local], the panel's).
 */
class EnergyZones(val option: String, val server: ZoneId, val local: ZoneId) {
    /** HA's `calcDate`: a `TZDate` in the server's zone for `server`, else the browser's own `Date`. */
    val calc: Wall get() = if (option == "server") Wall(server, local) else Wall(local)

    /** The browser's own `Date`s, as HA's plain dates are. */
    val browser: Wall get() = Wall(local)
}

/**
 * HA's energy collection's day period (src/data/energy.ts, frontend 20261125.1) and the date-fns day arithmetic under
 * it (date-fns 4.4.0, on a `TZDate` where HA's `calcDate` gives one, [Wall]). Times are epoch milliseconds.
 */
object EnergyPeriod {
    private const val HOUR = 3_600_000L

    /** date-fns' `startOfDay`. */
    fun startOfDay(ms: Long, wall: Wall): Long = wall.at(wall.local(ms).toLocalDate().atStartOfDay())

    /** date-fns' `endOfDay`: 23:59:59.999. */
    fun endOfDay(ms: Long, wall: Wall): Long = wall.at(wall.local(ms).toLocalDate().atTime(LocalTime.of(23, 59, 59, 999_000_000)))

    /** date-fns' `addDays`: the same wall time [days] later (none for 0, which leaves the time as it is). */
    fun addDays(ms: Long, days: Int, wall: Wall): Long = if (days == 0) ms else wall.at(wall.local(ms).plusDays(days.toLong()))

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
        val wall = zones.calc
        val todayStart = startOfDay(now, wall)
        if (shouldFallbackToYesterday(midnightRollover, now, zones) && currentStart != todayStart) {
            val yesterday = addDays(now, -1, wall)
            return startOfDay(yesterday, wall) to endOfDay(yesterday, wall)
        }
        return todayStart to endOfDay(now, wall)
    }

    /**
     * `getNextEnergyPeriodStart`: when the day period rolls over, at midnight for the real-time view and an hour later
     * otherwise, or at today's first statistic for a period still on yesterday ([periodStart]).
     */
    fun nextPeriodStart(midnightRollover: Boolean, now: Long, zones: EnergyZones, periodStart: Long? = null): Long {
        val wall = zones.calc
        val todayStart = startOfDay(now, wall)
        if (periodStart != null && shouldFallbackToYesterday(midnightRollover, now, zones) && periodStart != todayStart) {
            return firstStatisticAt(now, zones)
        }
        val nextMidnight = endOfDay(now, wall) + 1
        return if (midnightRollover) nextMidnight else nextMidnight + HOUR
    }

    private fun sign(c: Int) = if (c < 0) -1 else if (c > 0) 1 else 0

    /** date-fns' `differenceInDays(later, earlier)` on the browser's `Date`s: whole days, the last one only when full. */
    fun differenceInDays(later: Long, earlier: Long, local: ZoneId): Int = differenceInDays(later, earlier, Wall(local))

    /** date-fns' `differenceInDays` on the dates [wall] gives (HA's `calcDateDifferenceProperty`). */
    fun differenceInDays(later: Long, earlier: Long, wall: Wall): Int {
        val l = wall.local(later)
        val e = wall.local(earlier)
        val s = sign(l.compareTo(e))
        val difference = Math.abs(ChronoUnit.DAYS.between(e.toLocalDate(), l.toLocalDate()).toInt())
        // `laterDate.setDate(laterDate.getDate() - sign * difference)`: the wall time moved back, a skipped one past its gap.
        val moved = wall.local(wall.at(l.minusDays((s * difference).toLong())))
        val lastDayNotFull = if (sign(moved.compareTo(e)) == -s) 1 else 0
        return s * (difference - lastDayNotFull)
    }

    /**
     * `getSuggestedPeriod(start, end, fine)`: the statistics period for a range ending at [end], or at [now] without
     * one, on the browser's `Date`s. Energy: `month` for whole months (open-ended counts) over 35 days, `day` over 2
     * days, else `hour`; power ([fine]): `day` over 64 days, `hour` over 8, else `5minute`.
     */
    fun suggestedPeriod(start: Long, end: Long?, local: ZoneId, now: Long, fine: Boolean = false): String {
        val days = differenceInDays(end ?: now, start, local)
        if (fine) return if (days > 64) "day" else if (days > 8) "hour" else "5minute"
        val wall = Wall(local)
        val firstDay = wall.local(start).dayOfMonth == 1
        val lastDay = end == null || wall.local(end).toLocalDate().let { it.dayOfMonth == it.lengthOfMonth() }
        return if (firstDay && lastDay && days > 35) "month" else if (days > 2) "day" else "hour"
    }

    /**
     * HA's `shiftToServerTimeZone`: a date worked out in the browser's zone moved to the same wall time in Home
     * Assistant's (`new TZDate(fields…, server)`), for the statistics Home Assistant groups by its own calendar. As it
     * is with the `server` setting, or when the two zones are the same.
     */
    fun shiftToServerTimeZone(date: Long, zones: EnergyZones): Long {
        if (zones.option == "server" || zones.local.id == zones.server.id) return date
        return Wall.tzDate(Wall(zones.local).local(date), zones.server, zones.local)
    }
}
