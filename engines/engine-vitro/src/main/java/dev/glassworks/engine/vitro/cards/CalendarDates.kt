/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import java.util.Calendar
import java.util.TimeZone

internal object CalendarDates {
    private const val MONTH = CalendarCardView.MONTH
    private const val DAY = CalendarCardView.DAY
    private const val WEEK = CalendarCardView.WEEK
    /**
     * The range a view shows (and asks HA for): the month grid's 6 weeks from the user's first weekday (HA's
     * `firstDay: firstWeekdayIndex`) on or before the 1st, a day, or the list's 7 days from the shown day; midnights
     * in the zone HA's calendar uses.
     */
    fun range(view: String, anchorMs: Long, tz: TimeZone, firstWeekday: Int = HaFormat.firstWeekdayIndex()): Pair<Long, Long> {
        val day = startOfDay(anchorMs, tz)
        return when (view) {
            MONTH -> {
                val c = Calendar.getInstance(tz).apply { timeInMillis = day; set(Calendar.DAY_OF_MONTH, 1) }
                val back = (c.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY - firstWeekday + 14) % 7
                val start = addDays(c.timeInMillis, -back, tz)
                start to addDays(start, 42, tz)
            }
            WEEK -> {
                val weekday = Calendar.getInstance(tz).apply { timeInMillis = day }.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY
                val start = addDays(day, -((weekday - firstWeekday + 7) % 7), tz)
                start to addDays(start, 7, tz)
            }
            DAY -> day to addDays(day, 1, tz)
            else -> day to addDays(day, 7, tz)
        }
    }

    /**
     * FullCalendar's title in the user's language: "November 2026" (`{month: "long", year: "numeric"}`), "November
     * 24, 2026", or the list's range of `{year, month: "short", day}` dates as `Intl` writes it ("Nov 24 – 30, 2026",
     * "24.–30. Nov. 2026"). FullCalendar's own words ("All-day", "No events to display") come from its locales, as HA's
     * do ([FullCalendarLocale]).
     */
    fun title(view: String, anchorMs: Long, tz: TimeZone): String {
        val (start, end) = range(view, anchorMs, tz)
        val locale = HaLocale.current
        return when (view) {
            MONTH -> zoned(HaIntl.of(locale.language).dateFormat("monthYear"), anchorMs, tz)
            DAY -> zoned(HaIntl.of(locale.language).dateFormat("date"), start, tz)
            else -> {
                val intl = HaIntl.of(locale.language)
                val t = intl.dateFormat("dateShort") ?: HaIntl.of("en").dateFormat("dateShort")!!
                val last = addDays(end, -1, tz)
                // `Intl` writes once what both ends share, in the locale's own calendar. Gecko's puts plain spaces around
                // the dash, where the tables' Chromium has thin ones, so a narrow title breaks there.
                val kind = listOf("y" to "otherYear", "M" to "sameYear").firstOrNull { (f, _) -> t.field(f, start, tz) != t.field(f, last, tz) }?.second ?: "sameMonth"
                intl.dateFormat("dateShortRange.$kind")?.formatRange(start, last, tz)?.replace("\u200E", "")?.replace('\u2009', ' ') ?: "${t.format(start, tz)} – ${t.format(last, tz)}"
            }
        }
    }

    private fun zoned(t: HaIntl.DateTemplate?, ms: Long, tz: TimeZone): String = t?.format(ms, tz).orEmpty()

    internal fun overlaps(e: CalendarEvent, dayStart: Long, dayEnd: Long): Boolean =
        e.startMs < dayEnd && (e.endMs > dayStart || (e.endMs == e.startMs && e.startMs >= dayStart))

    /**
     * When [e] is, as FullCalendar says it for the days from [from] to [to] (`buildEventRangeTimeText`): "9:30 AM -
     * 10:15 AM", its start alone when it has no length, or null for an all-day event and for days it neither starts
     * nor ends on. The list cuts an event at its day's midnights ([sliced]), the day view says its own times.
     */
    internal fun hours(e: CalendarEvent, from: Long, to: Long, tz: TimeZone, sliced: Boolean = true): String? {
        val starts = e.startMs >= from
        val ends = e.endMs <= to
        if (e.allDay || !starts && !ends) return null
        val start = timeText(if (starts || !sliced) e.startMs else from, tz)
        return if (e.endMs <= e.startMs) start else "$start - ${timeText(if (ends || !sliced) e.endMs else to, tz)}"
    }

    /**
     * The day view's header, "Thursday 12": `{weekday: "long", day: "numeric"}` as FullCalendar tidies `Intl`'s parts
     * (`omitCommas`, `weekdayJustify: "start"`, `omitTrailing`, @full-ui/headless-calendar 7.1.5 `postProcessParts`):
     * no commas, the weekday first where only a space joins the two, no full stop at the end. The week view's columns
     * have the [short] weekday, "Thu 12" (`computeFallbackHeaderFormat`). [older]: FullCalendar 6's, "Thursday" and
     * "Thu 11/12", in the language's own order.
     */
    internal fun dayHeader(ms: Long, tz: TimeZone, short: Boolean = false, older: Boolean = false): String {
        if (older) {
            val plain = if (short) "weekdayShortNumeric" else "weekday"
            val text = HaIntl.of(HaLocale.current.language).dateFormat(plain)?.format(ms, tz) ?: HaFormat.formatDateWeekday(ms)
            return text.replace("\u200E", "").replace(",", "").replace(Regex("\\s+"), " ").trim()
        }
        val t = HaIntl.of(HaLocale.current.language).dateFormat(if (short) "weekdayShortDay" else "weekdayDay")
            ?: return if (short) HaFormat.formatDateWeekdayShort(ms) else HaFormat.formatDateWeekday(ms)
        var parts = t.parts(ms, tz).map { (name, text) -> name to if (name == "literal") text.replace("\u200E", "").replace(",", "") else text }
        if (parts.size == 3 && parts[1].second.isBlank() && parts[2].first == "E") parts = parts.reversed()
        val text = parts.joinToString("") { it.second }
        return if (parts.last().first == "literal") text.trimEnd { it.isWhitespace() || it == '.' || it == ',' } else text
    }

    /**
     * FullCalendar's event time, as HA sets it: the hour and minutes in the calendar's zone, "09:30" on a 24-hour clock. HA formats it
     * with the browser's `Intl` (ha-full-calendar.ts, `_formatEventTime`).
     */
    internal fun timeText(ms: Long, tz: TimeZone): String {
        val name = if (HaFormat.useAmPm()) "eventTime.h12" else "eventTime.h23"
        val t = HaIntl.of(HaLocale.current.language).dateFormat(name) ?: HaIntl.of("en").dateFormat(name)!!
        return t.format(ms, tz)
    }
}
