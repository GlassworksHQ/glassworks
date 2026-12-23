/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * Ported from rrule.js v2.8.1 (https://github.com/jkbrzt/rrule), Copyright 2010, Jakub Roztocil and Lars Schöning, under
 * the BSD 3-Clause License (LICENSES/BSD-3-Clause.txt): `src/nlp/totext.ts`, with the words Home Assistant's frontend
 * gives it (`src/panels/calendar/recurrence.ts`, Apache License 2.0). Rewritten in Kotlin over the rule's text; the words
 * Home Assistant leaves empty are left out.
 */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import java.util.TimeZone
import kotlin.math.abs

/**
 * An event's recurrence rule in words, as HA's event dialog says it: "Every 2 weeks on Thursday for 6 times". HA calls
 * rrule.js 2.8.1's `RRule.toText` with its own translations (src/panels/calendar/recurrence.ts, `renderRRuleAsText`);
 * this follows that function's order of words, quirks included (HA translates no "1st" or "the", so it says "on the 2
 * Tuesday"), checked against the library's own output (CalendarLiveTest).
 */
internal object CalendarRecurrence {
    private const val ON_THE = "on the"
    private const val KEYS = "ui.components.calendar.event.rrule."

    /** The words HA translates; rrule.js asks for others too ("st", "hours"), which HA leaves empty. */
    private val WORDS = setOf(
        "every", "years", "year", "months", "month", "weeks", "week", "weekdays", "weekday", "days", "day", "until", "for", "in", "on",
        ON_THE, "and", "or", "at", "last", "time", "times",
    )
    private val DAYS = listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")
    private val FREQUENCIES = listOf("YEARLY", "MONTHLY", "WEEKLY", "DAILY", "HOURLY", "MINUTELY", "SECONDLY")
    private val NUMBERS = setOf("COUNT", "INTERVAL", "BYSETPOS", "BYMONTH", "BYMONTHDAY", "BYYEARDAY", "BYWEEKNO", "BYHOUR", "BYMINUTE", "BYSECOND")
    private val COMMON = setOf("COUNT", "UNTIL", "INTERVAL", "BYDAY", "BYMONTHDAY", "BYMONTH")
    private val OTHERS = setOf("BYEASTER", "DTSTART", "TZID", "WKST")

    private fun word(id: String) = if (id in WORDS) HaText.ui(KEYS + id) else ""

    /**
     * `_renderRRuleAsText`: the rule in words. Of one that has none, or can't be read, it only says that the event repeats,
     * in HA's word for it, where HA's dialog has two English sentences about the rule.
     */
    fun text(rule: String): String {
        val words = try { Rule(rule).text() } catch (_: IllegalArgumentException) { null }
        return words?.replaceFirstChar { it.uppercase(java.util.Locale.forLanguageTag(HaLocale.current.language)) } ?: HaText.ui("ui.components.calendar.event.repeat.label")
    }

    /** A weekday of the week, or the [n]th of the month or year (0: every one). */
    private class Weekday(val day: Int, val n: Int)

    private class Rule(text: String) {
        /** Each property, in the rule's order. */
        private val options = LinkedHashMap<String, String>()

        init {
            for (part in text.removePrefix("RRULE:").split(';')) {
                val key = part.substringBefore('=').uppercase().let { if (it == "BYWEEKDAY") "BYDAY" else it }
                require(key in COMMON || key in NUMBERS || key in OTHERS || key == "FREQ")
                options[key] = part.substringAfter('=', "")
            }
            require(options["FREQ"]?.uppercase().let { it == null || it in FREQUENCIES })
        }

        private val frequency = options["FREQ"]?.uppercase() ?: "YEARLY"
        private val interval = options["INTERVAL"]?.toInt() ?: 1

        /** Whether the rule names [key], as rrule.js asks: a lone 0 is a number, which JavaScript takes for nothing. */
        private fun has(key: String) = options[key].let { it != null && it.trim().toIntOrNull() != 0 }

        private fun numbers(key: String): List<Int> = options[key]?.split(',')?.map { it.trim().toInt() }.orEmpty()

        private val weekdays = options["BYDAY"]?.split(',')?.map { d ->
            val day = DAYS.indexOf(d.takeLast(2).uppercase())
            require(day >= 0)
            Weekday(day, d.dropLast(2).ifEmpty { "0" }.toInt())
        }
        private val everyWeek = weekdays.orEmpty().filter { it.n == 0 }.sortedBy { it.day }
        private val someWeeks = weekdays.orEmpty().filter { it.n != 0 }.sortedBy { it.day }
        private val dayNumbers = weekdays.orEmpty().map { it.day }.toSet()
        private val isWeekdays = dayNumbers == (0..4).toSet()
        private val isEveryDay = dayNumbers == (0..6).toSet()

        /** 1, 2, 3, …, then the ones counted from the month's end: -1, -2, … */
        private val monthDays = numbers("BYMONTHDAY").let { all -> all.filter { it > 0 }.sorted() + all.filter { it < 0 }.sortedDescending() }

        private val words = ArrayList<String>()

        private fun add(vararg more: String) { words += more }
        private fun say(vararg ids: String) { for (id in ids) words += word(id) }
        private fun plural(n: Int) = n % 100 != 1

        /**
         * `isFullyConvertible`: rrule.js stops at the first of `FREQ`, `WKST`, `DTSTART` and `TZID`, so only a property
         * before those is looked at.
         */
        private fun convertible(): Boolean {
            if (frequency == "SECONDLY" || "UNTIL" in options && "COUNT" in options) return false
            for (key in options.keys) {
                if (key in setOf("DTSTART", "TZID", "WKST", "FREQ")) return true
                val fine = key in COMMON || key == "BYHOUR" && frequency == "DAILY" || (key == "BYWEEKNO" || key == "BYYEARDAY") && frequency == "YEARLY"
                if (!fine) return false
            }
            return true
        }

        fun text(): String? {
            if (!convertible()) return null
            say("every")
            when (frequency) {
                "DAILY" -> daily()
                "WEEKLY" -> weekly()
                "MONTHLY" -> monthly()
                "YEARLY" -> yearly()
                // HA has no words for hours and minutes.
                else -> if (interval != 1) add("$interval")
            }
            val until = options["UNTIL"]
            if (until != null) {
                say("until")
                add(date(until))
            } else options["COUNT"]?.toInt()?.takeIf { it != 0 }?.let { n ->
                say("for")
                add("$n")
                say(if (plural(n)) "times" else "time")
            }
            // A word HA leaves empty leaves its spaces, which the page shows as one.
            return words.filter { it.isNotEmpty() }.joinToString(" ")
        }

        private fun daily() {
            if (interval != 1) add("$interval")
            say(if (isWeekdays) (if (plural(interval)) "weekdays" else "weekday") else if (plural(interval)) "days" else "day")
            if (has("BYMONTH")) { say("in"); months() }
            when {
                monthDays.isNotEmpty() -> onMonthDays()
                weekdays != null -> onWeekdays()
                has("BYHOUR") -> atHours()
            }
        }

        private fun weekly() {
            if (interval != 1) { add("$interval"); say(if (plural(interval)) "weeks" else "week") }
            when {
                isWeekdays -> if (interval == 1) say("weekday") else say("on", "weekdays")
                isEveryDay -> say(if (plural(interval)) "days" else "day")
                else -> {
                    if (interval == 1) say("week")
                    if (has("BYMONTH")) { say("in"); months() }
                    if (monthDays.isNotEmpty()) onMonthDays() else if (weekdays != null) onWeekdays()
                    if (has("BYHOUR")) atHours()
                }
            }
        }

        private fun monthly() {
            if (has("BYMONTH")) {
                if (interval != 1) { add("$interval"); say("months"); if (plural(interval)) say("in") }
                months()
            } else {
                if (interval != 1) add("$interval")
                say(if (plural(interval)) "months" else "month")
            }
            if (monthDays.isNotEmpty()) onMonthDays() else if (isWeekdays) say("on", "weekdays") else if (weekdays != null) onWeekdays()
        }

        private fun yearly() {
            if (has("BYMONTH")) {
                if (interval != 1) { add("$interval"); say("years") }
                months()
            } else {
                if (interval != 1) add("$interval")
                say(if (plural(interval)) "years" else "year")
            }
            if (monthDays.isNotEmpty()) onMonthDays() else if (weekdays != null) onWeekdays()
            if ("BYYEARDAY" in options) { say(ON_THE); add(list(numbers("BYYEARDAY").map(::nth), "and")); say("day") }
            if ("BYWEEKNO" in options) numbers("BYWEEKNO").let { w -> say("in", if (plural(w.size)) "weeks" else "week"); add(list(w.map { "$it" }, "and")) }
        }

        private fun months() = add(list(numbers("BYMONTH").map(::monthName), "and"))
        private fun atHours() { say("at"); add(list(numbers("BYHOUR").map { "$it" }, "and")) }

        private fun onMonthDays() {
            if (everyWeek.isNotEmpty()) {
                say("on")
                add(list(everyWeek.map(::dayName), "or"), list(monthDays.map(::nth), "or"))
            } else {
                say(ON_THE)
                add(list(monthDays.map(::nth), "and"))
            }
        }

        private fun onWeekdays() {
            if (everyWeek.isNotEmpty() && !isWeekdays) { say("on"); add(everyWeek.joinToString(", ", transform = ::dayName)) }
            if (someWeeks.isNotEmpty()) {
                if (everyWeek.isNotEmpty()) say("and")
                say(ON_THE)
                add(list(someWeeks.map(::dayName), "and"))
            }
        }

        private fun nth(n: Int): String = if (n == -1) word("last") else if (n < 0) "${abs(n)} ${word("last")}" else "$n"

        private fun dayName(d: Weekday): String =
            (if (d.n != 0) nth(d.n) + " " else "") + (names("weekday")?.format(SUNDAY + (d.day + 1) % 7 * DAY_MS, UTC) ?: DAYS[d.day])

        private fun monthName(m: Int): String {
            require(m in 1..12)
            return names("month")?.format(utc(2023, m, 5), UTC) ?: "$m"
        }

        private fun names(format: String) = HaIntl.of(HaLocale.current.language).dateFormat(format)

        private fun list(all: List<String>, last: String): String =
            if (all.size < 2) all.joinToString("") else all.dropLast(1).joinToString(", ") + " " + word(last) + " " + all.last()

        /** `UNTIL`'s date, its day in UTC, in the user's long date format. */
        private fun date(until: String): String {
            val d = Regex("""^(\d{4})(\d{2})(\d{2})(T\d{6}Z?)?$""").matchEntire(until)?.destructured ?: throw IllegalArgumentException()
            val (y, m, day) = d
            return names("date")?.format(utc(y.toInt(), m.toInt(), day.toInt()), UTC) ?: HaFormat.formatDate(utc(y.toInt(), m.toInt(), day.toInt()))
        }
    }

    private val UTC: TimeZone = TimeZone.getTimeZone("UTC")
    private const val DAY_MS = 86_400_000L

    /** A Sunday, 1970-01-04 in UTC: the weekdays' names are written from it. */
    private const val SUNDAY = 3 * DAY_MS

    private fun utc(y: Int, m: Int, d: Int): Long =
        java.util.GregorianCalendar(TimeZone.getTimeZone("UTC")).apply { clear(); set(y, m - 1, d, 12, 0) }.timeInMillis
}
