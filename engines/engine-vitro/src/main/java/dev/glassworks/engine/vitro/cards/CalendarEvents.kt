/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.GeckoWrap
import java.util.Calendar
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

/** Home Assistant's calendar events as it sends them (data/calendar.ts, `normalizeSubscriptionEventData`). */
internal object CalendarEvents {
    private val DATE_ONLY = Regex("""^\d{4}-\d{2}-\d{2}$""")
    private val NO_OFFSET = Regex("""^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})(?::(\d{2})(?:\.(\d+))?)?$""")

    /**
     * A subscription event's (or the REST answer's) events: `start` / `end` as strings, or `{dateTime}` /
     * `{date}`. A date is all day, from that day's midnight in [tz], the calendar's zone. An event that lacks its start
     * or its end is left out.
     */
    fun parse(arr: JSONArray?, calendarId: String, tz: TimeZone): List<CalendarEvent> {
        if (arr == null) return emptyList()
        val out = ArrayList<CalendarEvent>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val (start, allDay) = parseWhen(o.opt("start"), tz) ?: continue
            val end = parseWhen(o.opt("end"), tz)?.first ?: continue
            // A title's and a location's line breaks are spaces wherever HA writes them; only the description keeps its own.
            out += CalendarEvent(GeckoWrap.collapse(o.text("summary").orEmpty(), preLine = false), start, end, allDay, calendarId,
                o.opt("status") == "tentative", o.text("location")?.let { GeckoWrap.collapse(it, preLine = false) }, o.text("description"), o.text("rrule"))
        }
        return out
    }

    private fun parseWhen(v: Any?, tz: TimeZone): Pair<Long, Boolean>? {
        val text = when (v) {
            is JSONObject -> v.optString("dateTime", "").ifEmpty { v.optString("date", "") }
            is String -> v
            else -> ""
        }.trim()
        if (text.isEmpty()) return null
        if (DATE_ONLY.matches(text)) {
            val parts = text.split('-').map { it.toInt() }
            return Calendar.getInstance(tz).apply { clear(); set(parts[0], parts[1] - 1, parts[2]) }.timeInMillis to true
        }
        // FullCalendar reads a time without an offset as the calendar's own (`createMarkerMeta`): the panel's zone or the
        // server's, as the user's profile says.
        NO_OFFSET.matchEntire(text)?.let { m ->
            val (year, month, day, hour, minute, second, fraction) = m.destructured
            return Calendar.getInstance(tz).apply {
                clear()
                set(year.toInt(), month.toInt() - 1, day.toInt(), hour.toInt(), minute.toInt(), second.ifEmpty { "0" }.toInt())
                set(Calendar.MILLISECOND, fraction.padEnd(3, '0').take(3).toInt())
            }.timeInMillis to false
        }
        val sec = EntityStore.parseTimestamp(text)
        return if (sec > 0) (sec * 1000).toLong() to false else null
    }
}
