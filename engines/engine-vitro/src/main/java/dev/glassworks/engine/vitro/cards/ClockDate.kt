/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaIntl
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * HA's clock and date `date_format` (`clock-date-format.ts`): a preset (`short`, `medium`, `long`, `full`: the
 * locale's `Intl.DateTimeFormat` date styles; `iso`: `YYYY-MM-DD`), or a list of parts. Value parts are the locale's
 * field forms, separator parts are written as they are (`separator-new-line` starts a line), and adjacent values get
 * one space between them. Presets and `separator-comma` arrived in HA 2026.12 (`HaChange.CLOCK_DATE_PRESETS`).
 */
internal class ClockDate private constructor(private val preset: String?, private val parts: List<String>) {
    /** How many lines the date has (one per `separator-new-line`, plus one). */
    val lineCount: Int get() = if (preset != null) 1 else parts.count { it == "separator-new-line" } + 1

    /** HA's `isLongDate` (`hui-clock-card-analog.ts`): shrinks the small analog dial's date box. */
    val isLong: Boolean
        get() = preset == "long" || preset == "full" || "month-long" in parts || "weekday-long" in parts

    // Formatters for the last locale and zone, and the last minute's text: the clock ticks every few seconds and the
    // date only changes with the minute (HA formats it once per minute too).
    private var formatsFor: Pair<String, TimeZone>? = null
    private var formats: List<((Date) -> String)?> = emptyList()
    private var lastMinute = Long.MIN_VALUE
    private var last = ""

    /** The date line for [date] in [language]'s forms, in [zone]. */
    fun format(date: Date, language: String, zone: TimeZone): String {
        val minute = date.time / 60_000L
        if (formatsFor == language to zone && minute == lastMinute) return last
        if (formatsFor != language to zone) {
            formatsFor = language to zone
            formats = if (preset != null) listOf(presetFormat(preset, language, zone)) else parts.map { p ->
                PATTERNS[p]?.let { name ->
                    val t = HaIntl.of(language).dateFormat(name) ?: HaIntl.of("en").dateFormat(name)
                    t?.let { f -> { d: Date -> f.format(d.time, zone) } }
                }
            }
        }
        lastMinute = minute
        last = if (preset != null) formats[0]?.invoke(date).orEmpty() else buildString {
            var lastWasValue = false
            parts.forEachIndexed { i, part ->
                val separator = SEPARATORS[part]
                if (separator != null) {
                    append(separator)
                    lastWasValue = false
                } else {
                    val value = formats[i]?.invoke(date).orEmpty()
                    if (value.isNotEmpty()) {
                        if (lastWasValue) append(' ')
                        append(value)
                        lastWasValue = true
                    }
                }
            }
        }
        return last
    }

    /**
     * HA 2026.12's `date_format` presets (`clock-date-format.ts`): `iso` writes Gregorian `YYYY-MM-DD` with Latin
     * digits; `short`/`medium`/`long`/`full` use `Intl.DateTimeFormat(locale, { dateStyle, timeZone })` from Vitro's
     * locale tables ([HaIntl]), falling back to Java's [java.text.DateFormat] only if a custom source has no template.
     */
    private fun presetFormat(preset: String, language: String, zone: TimeZone): (Date) -> String {
        if (preset == "iso") {
            val f = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = zone }
            return { d -> f.format(d) }
        }
        val key = PRESET_KEYS[preset]
        val template = key?.let { HaIntl.of(language).dateFormat(it) ?: HaIntl.of("en").dateFormat(it) }
        if (template != null) return { d -> template.format(d.time, zone) }
        val style = when (preset) {
            "short" -> java.text.DateFormat.SHORT
            "medium" -> java.text.DateFormat.MEDIUM
            "long" -> java.text.DateFormat.LONG
            else -> java.text.DateFormat.FULL
        }
        val f = java.text.DateFormat.getDateInstance(style, Locale.forLanguageTag(language)).apply { timeZone = zone }
        return { d -> f.format(d) }
    }

    companion object {
        private val PRESET_KEYS = mapOf(
            "short" to "dateStyleShort",
            "medium" to "dateStyleMedium",
            "long" to "dateStyleLong",
            "full" to "dateStyleFull",
        )
        private val PRESETS = PRESET_KEYS.keys + "iso"

        /** Each part's own `Intl.DateTimeFormat` options, by the name of their captured template ([HaIntl]). */
        private val PATTERNS = mapOf(
            "weekday-short" to "weekdayShort", "weekday-long" to "weekday",
            "day-numeric" to "dayNumeric", "day-2-digit" to "day2",
            "month-short" to "monthShort", "month-long" to "month",
            "month-numeric" to "monthNumeric", "month-2-digit" to "month2",
            "year-2-digit" to "year2", "year-numeric" to "year",
        )
        private val SEPARATORS = mapOf(
            "separator-dash" to "-", "separator-slash" to "/", "separator-dot" to ".",
            "separator-comma" to ", ", "separator-new-line" to "\n",
        )

        /**
         * The card's `date_format`, or null when it shows no date (none, an empty list, an unknown value).
         * With [allowPresetsAndComma] false (HA 2026.11 and earlier), preset strings and `separator-comma` are ignored.
         * Intended difference on HA 2026.10 / 2026.11: HA's own analog clock fails when given a preset string on those
         * releases, whereas Vitro draws the clock without a date.
         */
        fun of(value: Any?, allowPresetsAndComma: Boolean = true): ClockDate? = when (value) {
            is String -> if (allowPresetsAndComma && value in PRESETS) ClockDate(value, emptyList()) else null
            is JSONArray -> (0 until value.length())
                .mapNotNull { value.opt(it) as? String }
                .filter { it in PATTERNS || (it in SEPARATORS && (allowPresetsAndComma || it != "separator-comma")) }
                .takeIf { it.isNotEmpty() }
                ?.let { ClockDate(null, it) }
            else -> null
        }
    }
}
