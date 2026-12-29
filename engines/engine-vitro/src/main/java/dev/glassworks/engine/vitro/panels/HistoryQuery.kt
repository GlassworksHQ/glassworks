/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import dev.glassworks.engine.vitro.cards.HaGraph
import dev.glassworks.engine.vitro.data.HaLocale
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Calendar
import java.util.TimeZone

/**
 * What HA's History panel shows (`ha-panel-history`, frontend 20261125.1), or its Logbook panel (`ha-panel-logbook`,
 * whose URL is the same: [panel] says which): its targets and its date range, read from its URL as the panel reads them (`decodeHistoryLogbookQueryParams`, `src/common/url/history-logbook-query-params.ts`)
 * and written back as it writes them (`createHistoryLogbookUrl`) when the range moves.
 *
 * [targets] by key (`entity_id`, `label_id`, `floor_id`, `area_id`, `device_id`), each a list as the URL's comma list.
 * [back]: `back=1`, the panel's back arrow (HA drops it from the URL once read). [foreignDate]: a `start_date` or
 * `end_date` outside the ECMAScript date format ([parseDate]), which a browser's `new Date` reads by rules of its own:
 * HA's frontend shows such a URL ([NativePanels.frontendReason]).
 */
data class HistoryQuery(
    val targets: Map<String, List<String>>,
    val startMs: Long,
    val endMs: Long,
    val back: Boolean = false,
    val foreignDate: Boolean = false,
    /** The panel's path: [PATH] (History) or [LOGBOOK_PATH]. */
    val panel: String = PATH,
    internal val filters: RecorderFilters = RecorderFilters(),
) {
    /** Whether this is the Logbook panel's query. */
    val isLogbook: Boolean get() = panel == LOGBOOK_PATH

    /** The panel's entity ids: its targets' `entity_id`s. Devices, areas, floors and labels resolve through the registries. */
    val entityIds: List<String> get() = targets["entity_id"].orEmpty()

    /** `countTargets`: every picked target, whatever its type. */
    val targetCount: Int get() = targets.values.sumOf { it.size }

    /** `createHistoryLogbookUrl(panel, targets, start, end)`: the targets in HA's key order, then the dates. */
    fun path(): String {
        val parts = ArrayList<String>()
        for (k in TARGET_KEYS) targets[k]?.takeIf { it.isNotEmpty() }?.let { parts += "$k=" + enc(it.joinToString(",")) }
        parts += "start_date=" + enc(HaGraph.isoString(startMs))
        parts += "end_date=" + enc(HaGraph.isoString(endMs))
        return panel + "?" + parts.joinToString("&")
    }

    companion object {
        const val PATH = "/history"

        /** The Logbook panel's path. */
        const val LOGBOOK_PATH = "/logbook"

        /** `historyLogbookTargetParamKeys`, in the order `createQueryString` writes them. */
        val TARGET_KEYS = listOf("entity_id", "label_id", "floor_id", "area_id", "device_id")

        /** True when [url] is the History panel's page (`/history`, with or without a query). */
        fun isHistory(url: String): Boolean = runCatching { URI(url).path?.trimEnd('/') == PATH }.getOrDefault(false)

        /** True when [url] is the Logbook panel's page (`/logbook`, with or without a query). */
        fun isLogbook(url: String): Boolean = runCatching { URI(url).path?.trimEnd('/') == LOGBOOK_PATH }.getOrDefault(false)

        /**
         * The panel's state for [url], as it starts: the URL's targets and dates, and for a date it leaves out the
         * panel's own default (`constructor`: from the hour before [nowMs] to two hours after it, whole hours, in the
         * device's zone as the browser's `setHours`).
         */
        fun of(url: String, nowMs: Long, zone: TimeZone = HaLocale.deviceTimeZone()): HistoryQuery {
            val query = runCatching { URI(url).rawQuery }.getOrNull().orEmpty()
            val params = LinkedHashMap<String, String>()
            for (pair in query.split('&')) {
                if (pair.isEmpty()) continue
                val k = dec(pair.substringBefore('='))
                // URLSearchParams keeps the first value of a key it reads with get().
                if (k !in params) params[k] = dec(pair.substringAfter('=', ""))
            }
            val targets = LinkedHashMap<String, List<String>>()
            for (k in TARGET_KEYS) {
                val v = params[k]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
                if (v.isNotEmpty()) targets[k] = v
            }
            fun hour(offset: Int): Long {
                // Date.setHours changes the wall clock first, then chooses the earlier of two matching instants.
                val hourMs = 3_600_000L
                val wall = nowMs + zone.getOffset(nowMs)
                val whole = kotlin.math.floor(wall.toDouble() / hourMs).toLong()
                return localInstant((whole + offset) * hourMs, zone)
            }
            val dates = listOf("start_date", "end_date").map { k -> params[k]?.let { parseDate(it, zone) } }
            return HistoryQuery(
                targets = targets,
                startMs = dates[0]?.ms ?: hour(-1),
                endMs = dates[1]?.ms ?: hour(2),
                back = params["back"] == "1",
                foreignDate = dates.any { it?.foreign == true },
                panel = if (isLogbook(url)) LOGBOOK_PATH else PATH,
            )
        }

        /**
         * What `new Date(value)` makes of a URL's date: [ms], or null for HA's Invalid Date (left out: the default);
         * [foreign] for a value outside the ECMAScript format, which each browser's own fallback parser reads, so Vitro
         * doesn't guess.
         */
        data class JsDate(val ms: Long?, val foreign: Boolean = false)

        /**
         * The ECMAScript Date Time String Format (ECMA-262 21.4.1.32), with any number of a fraction's digits (browsers
         * read them, to the millisecond). Its six-digit years stay [JsDate.foreign]: no URL of HA's has one.
         */
        private val JS_DATE = Regex(
            """(\d{4})(?:-(\d{2})(?:-(\d{2}))?)?(?:T(\d{2}):(\d{2})(?::(\d{2})(?:\.(\d+))?)?(Z|[+-]\d{2}:\d{2})?)?"""
        )

        /**
         * `decodeQueryParams`' `new Date(value)` (`src/common/url/query-params.ts`) for [v], as the spec has it: a date
         * alone (`2026-12-10`, `2026-12`, `2026`) is UTC's midnight, a date and time without an offset is local time
         * ([zone], the browser's), and one with `Z` or an offset is that instant. Empty is Invalid Date (null
         * [JsDate.ms]); anything else, or a field out of range, is [JsDate.foreign]. No `java.time`: minSdk 23.
         */
        fun parseDate(v: String, zone: TimeZone = HaLocale.deviceTimeZone()): JsDate {
            if (v.isEmpty()) return JsDate(null)
            val foreign = JsDate(null, foreign = true)
            val g = JS_DATE.matchEntire(v)?.groupValues ?: return foreign
            val year = g[1].toInt()
            val month = g[2].ifEmpty { "01" }.toInt()
            val day = g[3].ifEmpty { "01" }.toInt()
            val hour = g[4].ifEmpty { "00" }.toInt()
            val minute = g[5].ifEmpty { "00" }.toInt()
            val second = g[6].ifEmpty { "00" }.toInt()
            val milli = g[7].take(3).padEnd(3, '0').toInt()
            // The fields as UTC's wall clock, on the proleptic Gregorian calendar, as ECMAScript's (no Julian dates).
            val cal = java.util.GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
                gregorianChange = java.util.Date(Long.MIN_VALUE)
                clear()
                set(year, 0, 1)
            }
            if (month !in 1..12) return foreign
            cal.set(Calendar.MONTH, month - 1)
            val inRange = day in 1..cal.getActualMaximum(Calendar.DAY_OF_MONTH) && minute in 0..59 && second in 0..59 &&
                (hour in 0..23 || (hour == 24 && minute == 0 && second == 0 && milli == 0))
            if (!inRange) return foreign
            cal.set(Calendar.DAY_OF_MONTH, day)
            cal.set(Calendar.HOUR_OF_DAY, hour)
            cal.set(Calendar.MINUTE, minute)
            cal.set(Calendar.SECOND, second)
            cal.set(Calendar.MILLISECOND, milli)
            val wall = cal.timeInMillis
            val offset = g[8]
            return when {
                g[4].isEmpty() || offset == "Z" -> JsDate(wall)
                offset.isEmpty() -> JsDate(localInstant(wall, zone))
                else -> {
                    // `±HH:mm`: an hour or minute out of range is no offset (the browser's Invalid Date, here HA's to read).
                    val h = offset.substring(1, 3).toInt()
                    val m = offset.substring(4, 6).toInt()
                    if (h > 23 || m > 59) return foreign
                    JsDate(wall - (if (offset[0] == '-') -1 else 1) * (h * 60L + m) * 60_000L)
                }
            }
        }

        /**
         * ECMA-262's `UTC(t)` for a local wall clock [wall] (its fields as UTC's) in [zone]: of the instants that read
         * [wall] there, the earliest (a time the clocks went back over happens twice: the first); a time they jumped
         * over reads with the offset before the jump.
         */
        private fun localInstant(wall: Long, zone: TimeZone): Long {
            val day = 86_400_000L
            val offsets = listOf(zone.getOffset(wall - day), zone.getOffset(wall), zone.getOffset(wall + day)).distinct()
            return offsets.map { wall - it }.filter { t -> zone.getOffset(t).toLong() == wall - t }.minOrNull()
                ?: (wall - zone.getOffset(wall - day))
        }

        /**
         * `shiftDateRange` (`src/common/datetime/calc_date.ts`): a whole number of months moves by its months, a range
         * of days by its days, anything else by its length, forward or back, in HA's zone for the user ([zone]).
         * HA's test for a range of days compares only the milliseconds of the start with its day's start's and of the
         * end with its day's end's (`startOfDay(d).getMilliseconds() === d.getMilliseconds()`): kept as HA has it.
         */
        fun shift(startMs: Long, endMs: Long, forward: Boolean, zone: TimeZone = HaLocale.timeZone()): Pair<Long, Long> {
            fun cal(ms: Long) = Calendar.getInstance(zone).apply { timeInMillis = ms }
            val start = cal(startMs)
            val end = cal(endMs)
            val sign = if (forward) 1 else -1
            val firstOfMonth = start.get(Calendar.DAY_OF_MONTH) == 1 && start.get(Calendar.HOUR_OF_DAY) == 0 &&
                start.get(Calendar.MINUTE) == 0 && start.get(Calendar.SECOND) == 0 && start.get(Calendar.MILLISECOND) == 0
            val lastOfMonth = end.get(Calendar.DAY_OF_MONTH) == end.getActualMaximum(Calendar.DAY_OF_MONTH) &&
                end.get(Calendar.HOUR_OF_DAY) == 23 && end.get(Calendar.MINUTE) == 59 && end.get(Calendar.SECOND) == 59 &&
                end.get(Calendar.MILLISECOND) == 999
            if (firstOfMonth && lastOfMonth) {
                val months = (monthsBetween(end, start) + 1) * sign
                val s = cal(startMs).apply { add(Calendar.MONTH, months) }
                val e = cal(endMs).apply {
                    add(Calendar.MONTH, months)
                    // endOfMonth
                    set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH))
                    set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 999)
                }
                return s.timeInMillis to e.timeInMillis
            }
            if (start.get(Calendar.MILLISECOND) == 0 && end.get(Calendar.MILLISECOND) == 999) {
                val days = (daysBetween(end, start) + 1) * sign
                return cal(startMs).apply { add(Calendar.DAY_OF_MONTH, days) }.timeInMillis to
                    cal(endMs).apply { add(Calendar.DAY_OF_MONTH, days) }.timeInMillis
            }
            val d = (endMs - startMs) * sign
            return startMs + d to endMs + d
        }

        /** date-fns `differenceInMonths(later, earlier)`: whole calendar months, less one when the day hasn't come. */
        private fun monthsBetween(later: Calendar, earlier: Calendar): Int {
            var months = (later.get(Calendar.YEAR) - earlier.get(Calendar.YEAR)) * 12 + later.get(Calendar.MONTH) - earlier.get(Calendar.MONTH)
            val probe = (earlier.clone() as Calendar).apply { add(Calendar.MONTH, months) }
            if (probe.after(later)) months--
            return months
        }

        /**
         * date-fns `differenceInDays(later, earlier)`: whole days by the calendar, a partial last day not counted. The
         * calendar days between the two dates, less one when the last isn't whole: no walk a day at a time (a range of
         * millennia would take the UI thread most of a second).
         */
        private fun daysBetween(later: Calendar, earlier: Calendar): Int {
            fun dayNumber(c: Calendar): Long = java.util.GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
                gregorianChange = java.util.Date(Long.MIN_VALUE)
                clear()
                set(c.get(Calendar.ERA).let { if (it == java.util.GregorianCalendar.BC) 1 - c.get(Calendar.YEAR) else c.get(Calendar.YEAR) },
                    c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH))
            }.timeInMillis.floorDiv(86_400_000L)
            // A first guess from the dates, then put right by the calendar's own steps: a few at most (a partial last
            // day; the days the calendar's Julian dates before 1582 count differently).
            var days = (dayNumber(later) - dayNumber(earlier)).toInt()
            fun at(n: Int) = (earlier.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, n) }
            while (days > 0 && at(days).after(later)) days--
            while (!at(days + 1).after(later)) days++
            return days
        }

        private fun dec(s: String): String = URLDecoder.decode(s, "UTF-8")
        private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    }
}
