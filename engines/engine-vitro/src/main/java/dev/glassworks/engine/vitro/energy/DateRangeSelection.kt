/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

/**
 * What HA's date range picker holds while it's open (`date-range-picker.ts` over cally's `calendar-range`): the days
 * chosen, [first] to [last], and the [month] it shows. A tap starts a range that is that day alone, which Select takes
 * as it is, the next one ends it, whichever way round, and the one after starts over; each shows the tapped day's month.
 * [today] is the user's, which the Today button goes to, [browserToday] the panel's own, which the calendar marks.
 */
class DateRangeSelection(first: LocalDate, last: LocalDate, val firstWeekday: DayOfWeek, private val today: LocalDate, val browserToday: LocalDate = today) {
    var first: LocalDate = first
        private set
    var last: LocalDate = last
        private set
    var month: YearMonth = YearMonth.from(first)
        private set
    private var open = false

    fun tap(day: LocalDate) {
        when {
            !open -> { first = day; last = day }
            day.isBefore(first) -> { last = first; first = day }
            else -> last = day
        }
        open = !open
        month = YearMonth.from(day)
    }

    fun turn(months: Int) { month = month.plusMonths(months.toLong()) }

    fun showToday() { month = YearMonth.from(today) }
}
