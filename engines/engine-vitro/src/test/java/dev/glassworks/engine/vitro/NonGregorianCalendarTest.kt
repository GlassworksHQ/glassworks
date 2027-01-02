/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.CalendarEvents
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.todoDueMs
import dev.glassworks.engine.vitro.cards.todoDueToday
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.jsDateMs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

/** Gregorian ISO-8601 parsing and year comparisons must ignore non-Gregorian default locales (Buddhist, Japanese). */
class NonGregorianCalendarTest {
    private val utc: TimeZone = TimeZone.getTimeZone("UTC")

    private fun utcMs(y: Int, m: Int, d: Int, h: Int = 0, mi: Int = 0, s: Int = 0, ms: Int = 0): Long =
        GregorianCalendar(utc).apply {
            clear()
            set(y, m - 1, d, h, mi, s)
            set(java.util.Calendar.MILLISECOND, ms)
        }.timeInMillis

    @Test fun parsesIsoDatesAndComparesYearsUnderNonGregorianCalendars() {
        val prevLocale = Locale.getDefault()
        val prevTz = HaLocale.deviceTimeZone
        HaLocale.deviceTimeZone = { utc }
        try {
            val rawEvents = JSONArray()
                .put(JSONObject().put("summary", "All day").put("start", "2027-01-15").put("end", "2027-01-16"))
                .put(JSONObject().put("summary", "Local time").put("start", "2027-01-15T09:30:00").put("end", "2027-01-15T10:30:00"))
            for (tag in listOf("th-TH-u-ca-buddhist", "ja-JP-u-ca-japanese")) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                val events = CalendarEvents.parse(rawEvents, "calendar.home", utc)
                assertEquals(tag, 2, events.size)
                assertEquals(tag, utcMs(2027, 1, 15), events[0].startMs)
                assertTrue(tag, events[0].allDay)
                assertEquals(tag, utcMs(2027, 1, 15, 9, 30, 0), events[1].startMs)
                assertEquals(tag, utcMs(2027, 1, 15), jsDateMs("2027-01-15"))
                assertEquals(tag, utcMs(2027, 1, 15, 9, 30, 0), jsDateMs("2027-01-15T09:30:00Z"))
                assertEquals(tag, utcMs(2027, 1, 15, 23, 59, 59, 999), todoDueMs("2027-01-15"))
                assertTrue(tag, todoDueToday(TodoItem(uid = "1", summary = "Milk", completed = false, due = "2027-01-15"), utcMs(2027, 1, 15, 10, 0, 0)))
                // Across the Japanese Heisei/Reiwa era boundary (2018 -> 2019 = +1 year, never -29).
                assertEquals(tag, 1L to "year", HaFormat.selectUnit(utcMs(2019, 6, 1), utcMs(2018, 6, 1), zone = utc))
            }
        } finally {
            Locale.setDefault(prevLocale)
            HaLocale.deviceTimeZone = prevTz
        }
    }
}
