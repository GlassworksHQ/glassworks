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
 * What HA's History panel shows (`ha-panel-history`, frontend 20261125.1): its targets and its date range, read from
 * its URL as the panel reads them (`decodeHistoryLogbookQueryParams`, `src/common/url/history-logbook-query-params.ts`)
 * and written back as it writes them (`createHistoryLogbookUrl`) when the range moves.
 *
 * [targets] by key (`entity_id`, `label_id`, `floor_id`, `area_id`, `device_id`), each a list as the URL's comma list.
 * [back]: `back=1`, the panel's back arrow (HA drops it from the URL once read).
 */
data class HistoryQuery(
    val targets: Map<String, List<String>>,
    val startMs: Long,
    val endMs: Long,
    val back: Boolean = false,
) {
    /** The panel's entity ids: its targets' `entity_id`s. Devices, areas, floors and labels resolve through the registries. */
    val entityIds: List<String> get() = targets["entity_id"].orEmpty()

    /** `countTargets`: every picked target, whatever its type. */
    val targetCount: Int get() = targets.values.sumOf { it.size }

    /** `createHistoryLogbookUrl("/history", targets, start, end)`: the targets in HA's key order, then the dates. */
    fun path(): String {
        val parts = ArrayList<String>()
        for (k in TARGET_KEYS) targets[k]?.takeIf { it.isNotEmpty() }?.let { parts += "$k=" + enc(it.joinToString(",")) }
        parts += "start_date=" + enc(HaGraph.isoString(startMs))
        parts += "end_date=" + enc(HaGraph.isoString(endMs))
        return PATH + "?" + parts.joinToString("&")
    }

    companion object {
        const val PATH = "/history"

        /** `historyLogbookTargetParamKeys`, in the order `createQueryString` writes them. */
        val TARGET_KEYS = listOf("entity_id", "label_id", "floor_id", "area_id", "device_id")

        /** True when [url] is the History panel's page (`/history`, with or without a query). */
        fun isHistory(url: String): Boolean = runCatching { URI(url).path?.trimEnd('/') == PATH }.getOrDefault(false)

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
            fun hour(offset: Int) = Calendar.getInstance(zone).apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, get(Calendar.HOUR_OF_DAY) + offset)
                set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            return HistoryQuery(
                targets = targets,
                startMs = params["start_date"]?.let(::parseDate) ?: hour(-1),
                endMs = params["end_date"]?.let(::parseDate) ?: hour(2),
                back = params["back"] == "1",
            )
        }

        /** `new Date(value)` for the ISO dates HA writes; null for one that doesn't parse (HA's Invalid Date is dropped). */
        fun parseDate(v: String): Long? = runCatching { java.time.Instant.parse(v).toEpochMilli() }.getOrNull()
            ?: runCatching { java.time.OffsetDateTime.parse(v).toInstant().toEpochMilli() }.getOrNull()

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

        /** date-fns `differenceInDays(later, earlier)`: whole days by the calendar, a partial last day not counted. */
        private fun daysBetween(later: Calendar, earlier: Calendar): Int {
            var days = 0
            val probe = earlier.clone() as Calendar
            while (true) {
                probe.add(Calendar.DAY_OF_MONTH, 1)
                if (probe.after(later)) return days
                days++
            }
        }

        private fun dec(s: String): String = URLDecoder.decode(s, "UTF-8")
        private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    }
}
