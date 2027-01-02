/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.VitroClock
import java.math.BigDecimal
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * HA frontend 2026.11's formatting functions, read from its build (common/number/format_number.ts,
 * common/translations/blank_before_unit.ts, common/datetime, common/util/select-unit.ts), on [HaIntl]'s
 * tables instead of the browser's `Intl`. Every function takes the user's [FrontendLocale] ([HaLocale.current] by
 * default) and, for dates, the time zone HA would use ([HaLocale.timeZone]).
 */
object HaFormat {
    /** `Intl.NumberFormatOptions` as HA passes them: fraction digits and grouping. */
    data class NumberOptions(val minimumFractionDigits: Int? = null, val maximumFractionDigits: Int? = null, val useGrouping: Boolean? = null)

    /** HA's `numberFormatToLocale`: the locale a `number_format` formats with; null is the browser's (system). */
    fun numberLocale(locale: FrontendLocale): String? = when (locale.numberFormat) {
        "comma_decimal" -> "en-US"
        "decimal_comma" -> "de"
        "space_comma" -> "fr"
        "quote_decimal" -> "de-CH"
        "system" -> null
        else -> locale.language
    }

    /** What `Intl` uses for `undefined`: the browser's locale, the panel's here. */
    fun systemTag(): String = HaLocale.browserTag(HaLocale.deviceLocale())

    private fun numberData(locale: FrontendLocale) = HaIntl.of(numberLocale(locale) ?: systemTag())

    /**
     * HA's `formatNumber(num, localeOptions, options)`: `none` writes en-US digits without grouping, a value that
     * isn't a number comes back as it is, and a string keeps the decimals it carries unless [options] set them.
     */
    fun formatNumber(num: Any?, locale: FrontendLocale = HaLocale.current, options: NumberOptions? = null): String {
        val raw = num as? String
        val value: Double? = when (num) {
            is String -> jsNumber(num)
            is Number -> num.toDouble()
            else -> null
        }
        val none = locale.numberFormat == "none"
        if (none || value == null || value.isNaN()) {
            if (value == null || value.isNaN() || raw == "" || !none) return raw ?: (value?.toString() ?: num.toString())
            return format(HaIntl.of("en-US"), num, value, options?.copy(useGrouping = false) ?: NumberOptions(useGrouping = false))
        }
        return format(numberData(locale), num, value, options)
    }

    /** The decimal mark formatNumber writes in the user's number format. */
    fun decimalMark(locale: FrontendLocale = HaLocale.current): String =
        if (locale.numberFormat == "none") "." else numberData(locale).decimal

    /** `formatNumber` then the unit, with HA's `blankBeforeUnit` between. */
    fun formatNumberWithUnit(num: Any?, unit: String?, locale: FrontendLocale = HaLocale.current, options: NumberOptions? = null): String {
        val n = formatNumber(num, locale, options)
        return if (unit.isNullOrEmpty()) n else "$n${blankBeforeUnit(unit, locale)}$unit"
    }

    /**
     * A monetary state as HA's `computeStateToParts` writes it: `formatNumberToParts` with `style: "currency"`, two
     * decimals unless [options] say otherwise, in the user's number format ("$12.50", "12,50 €"). A state that isn't a
     * number is shown alone. Null where `Intl` throws and HA writes the number and unit instead: [unit] isn't a currency
     * code, or [options] hold fewer decimals than the two (a whole state with a whole `step`).
     */
    fun moneyParts(state: String, unit: String?, options: NumberOptions? = null, locale: FrontendLocale = HaLocale.current): StateParts? {
        val value = jsNumber(state)
        if (value == null || (locale.numberFormat == "none" && state.isEmpty())) return StateParts(state)
        return money(value, state, unit ?: return null, options?.minimumFractionDigits ?: 2, options?.maximumFractionDigits ?: 2, locale)
    }

    /**
     * `formatNumber(value, locale, {style: "currency", currency})`: at most two decimals, and as few as the currency has
     * ("¥1,234", "$1,234.00"). Null for a [code] that isn't a currency code, where `Intl` throws.
     */
    fun formatCurrency(value: Double, code: String, locale: FrontendLocale = HaLocale.current): String? =
        money(value, value, code, if (HaIntl.source.wholeCurrency(code.uppercase(java.util.Locale.ROOT))) 0 else 2, 2, locale, infinity = "∞")?.text

    /** Money as the locale tables write it: [num] is [value] as it came. Infinity's digits are [infinity]: a state has none. */
    private fun money(value: Double, num: Any, code: String, min: Int, max: Int, locale: FrontendLocale, infinity: String = ""): StateParts? {
        if (!isCurrencyCode(code) || min > max || value.isNaN()) return null
        val none = locale.numberFormat == "none"
        val data = if (none) HaIntl.of("en-US") else numberData(locale)
        val negative = value < 0 || (value == 0.0 && 1.0 / value < 0)
        val money = data.currency(code.uppercase(java.util.Locale.ROOT), negative) ?: return null
        val amount = if (value.isInfinite()) infinity else data.formatAmount(decimalOf(num, value), min, max, grouping = !none)
        val p = money.pattern
        val first = if (p.symbolFirst) money.symbol else amount
        val second = if (p.symbolFirst) amount else money.symbol
        return StateParts(
            value = jsTrim(if (p.symbolFirst) p.before + p.between + amount + p.after else p.before + amount + p.between + p.after),
            unit = money.symbol,
            unitFirst = p.symbolFirst,
            text = p.before + first + p.between + second + p.after,
        )
    }

    /** `Intl`'s test of a currency code: three ASCII letters of either case. */
    private fun isCurrencyCode(s: String): Boolean = s.length == 3 && s.all { it in 'a'..'z' || it in 'A'..'Z' }

    /** HA's `getDefaultFormatOptions` and `Intl.NumberFormat`'s format. */
    private fun format(data: HaIntl.Data, num: Any?, value: Double, options: NumberOptions?): String {
        var max = options?.maximumFractionDigits ?: 2
        var min = options?.minimumFractionDigits ?: 0
        if (num is String && (options == null || (options.minimumFractionDigits == null && options.maximumFractionDigits == null))) {
            val digits = if ('.' in num) num.split('.')[1].length else 0
            min = digits
            max = digits
        }
        if (min > max) max = min
        if (value.isInfinite()) return (if (value < 0) data.minus else "") + "∞"
        val bd = decimalOf(num, value)
        val negative = value < 0 || (value == 0.0 && 1.0 / value < 0)
        return data.formatNumber(bd, min, max, grouping = options?.useGrouping ?: true, negative = negative)
    }

    /**
     * The decimal `Intl` formats for [value]. HA hands it `Number(num)`, whose shortest digits a decimal of up to 15 has
     * itself; a longer one is the double's: `12345678901234567890` is 12,345,678,901,234,567,000.
     */
    private fun decimalOf(num: Any?, value: Double): BigDecimal {
        if (num is String) {
            val t = jsTrim(num)
            if (t.length <= EXACT_DIGITS && isPlainDecimal(t)) runCatching { return BigDecimal(t).abs() }
        }
        return BigDecimal(value.toString()).abs()
    }

    /** A double keeps every decimal of this many digits. */
    private const val EXACT_DIGITS = 15

    /**
     * [t] is a decimal as JavaScript writes one: `[+-]?([0-9]+\.?[0-9]*|\.[0-9]+)([eE][+-]?[0-9]+)?`, read by hand. Every number
     * shown asks this several times, and as a regular expression it was 12% of the S1's main thread with states coming in.
     */
    internal fun isPlainDecimal(t: String): Boolean = decimalEnd(t, 0) == t.length

    /** End of the longest decimal prefix starting at [start], or -1 when there are no digits. */
    private fun decimalEnd(t: String, start: Int): Int {
        var i = start
        if (i < t.length && (t[i] == '+' || t[i] == '-')) i++
        val whole = digitsEnd(t, i)
        var digits = whole - i
        i = whole
        if (i < t.length && t[i] == '.') {
            val end = digitsEnd(t, i + 1)
            digits += end - i - 1
            i = end
        }
        if (digits == 0) return -1
        if (i == t.length || (t[i] != 'e' && t[i] != 'E')) return i
        val exponent = i++
        if (i < t.length && (t[i] == '+' || t[i] == '-')) i++
        val end = digitsEnd(t, i)
        return if (end == i) exponent else end
    }

    /** Where the ASCII digits of [t] from [from] on end. */
    private fun digitsEnd(t: String, from: Int): Int {
        var i = from
        while (i < t.length && t[i] in '0'..'9') i++
        return i
    }

    /** ECMAScript `StrWhiteSpace`: WhiteSpace (including BOM, NBSP, Space_Separator) and LineTerminator, not ASCII controls. */
    internal fun isJsWhitespace(c: Char): Boolean = when (c) {
        '\t', '\n', '\u000B', '\u000C', '\r', ' ', '\u00A0', '\u2028', '\u2029', '\uFEFF' -> true
        else -> c > '\u007f' && Character.getType(c) == Character.SPACE_SEPARATOR.toInt()
    }

    /** JavaScript's `String.prototype.trim()`: strips ECMAScript WhiteSpace and LineTerminator characters. */
    fun jsTrim(s: String): String = s.trim(::isJsWhitespace)

    /** JavaScript's `parseFloat` stops at the first non-number, including an unfinished exponent. */
    internal fun jsParseFloat(s: String): Double {
        var start = 0
        while (start < s.length && isJsWhitespace(s[start])) start++
        val end = decimalEnd(s, start)
        if (end >= 0) return s.substring(start, end).toDouble()
        return when {
            s.startsWith("Infinity", start) || s.startsWith("+Infinity", start) -> Double.POSITIVE_INFINITY
            s.startsWith("-Infinity", start) -> Double.NEGATIVE_INFINITY
            else -> Double.NaN
        }
    }

    /** JavaScript's `Number(string)`: null for NaN. */
    fun jsNumber(s: String): Double? = jsNumberOrNaN(s).takeUnless { it.isNaN() }

    /** The primitive result for charts that read every point in a state's history. */
    internal fun jsNumberOrNaN(s: String): Double {
        if (isPlainDecimal(s)) return s.toDouble()
        val t = jsTrim(s)
        if (t.isEmpty()) return 0.0
        if (t.length != s.length && isPlainDecimal(t)) return t.toDouble()
        when (t) { "Infinity", "+Infinity" -> return Double.POSITIVE_INFINITY; "-Infinity" -> return Double.NEGATIVE_INFINITY }
        if (t.length > 2 && t[0] == '0') {
            val radix = when (t[1]) { 'x', 'X' -> 16; 'o', 'O' -> 8; 'b', 'B' -> 2; else -> 0 }
            // ASCII digits below the radix only: Number("0x-10") and Number("0x١") are NaN, where toBigIntegerOrNull
            // would read the sign and Character.digit any Unicode digit.
            if (radix != 0) return t.substring(2).takeIf { d -> d.all { asciiDigit(it) in 0 until radix } }?.toBigIntegerOrNull(radix)?.toDouble() ?: Double.NaN
        }
        return Double.NaN
    }

    /** An ASCII digit or letter's value as a digit (`a`/`A` is 10), else -1. */
    private fun asciiDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'z' -> c - 'a' + 10
        in 'A'..'Z' -> c - 'A' + 10
        else -> -1
    }

    /**
     * HA's `getNumberFormatOptions(entityState, entity)`: the registry's display precision, else no decimals when the
     * step and the state are whole, else none (the string's own decimals).
     */
    fun numberOptions(state: String?, step: Any?, displayPrecision: Int?): NumberOptions? {
        if (displayPrecision != null) return NumberOptions(displayPrecision, displayPrecision)
        val stepN = when (step) { is Number -> step.toDouble(); is String -> jsNumber(step); null -> Double.NaN; else -> jsNumber(step.toString()) }
        val stateN = state?.let { jsNumber(it) }
        if (stepN != null && isInteger(stepN) && stateN != null && isInteger(stateN)) return NumberOptions(maximumFractionDigits = 0)
        return null
    }

    private fun isInteger(d: Double) = d.isFinite() && d == Math.floor(d)

    /** HA's `blankBeforePercent`: a no-break space (U+00A0) for cs, de, fi, fr, sk and sv, none elsewhere. */
    fun blankBeforePercent(locale: FrontendLocale): String = when (locale.language) {
        "cs", "de", "fi", "fr", "sk", "sv" -> "\u00A0"
        else -> ""
    }

    /**
     * `formatNumber(value / 100, locale, {style: "percent"})` with up to [digits] decimals: the sign's side, its space and
     * its shape are the number format's language's own (`Intl`, ICU 78.3), not [blankBeforePercent]'s.
     */
    fun formatPercent(value: Double, digits: Int, locale: FrontendLocale = HaLocale.current): String {
        val n = formatNumber(value, locale, NumberOptions(0, digits))
        val tag = if (locale.numberFormat == "none") "en-US" else numberLocale(locale) ?: systemTag()
        val language = tag.substringBefore('-')
        return when {
            language == "tr" -> "%$n"
            language == "eu" -> "%\u00A0$n"
            language == "fa" -> "$n\u066A"
            language == "ar" -> "$n\u200E%\u200E"
            // Swiss German and the Spanish of the Americas have none.
            tag == "de-CH" || language == "es" && '-' in tag && tag != "es-ES" -> "$n%"
            language in SPACED_PERCENT -> "$n\u00A0%"
            else -> "$n%"
        }
    }

    private val SPACED_PERCENT = setOf("ca", "cs", "da", "de", "es", "fi", "fr", "gl", "gsw", "hr", "lb", "lt", "mk", "nb", "nn", "no", "ro", "ru", "sk", "sl", "sv")

    /** HA's `blankBeforeUnit`: none before "°", the language's before "%", a no-break space (U+00A0) before anything else. */
    fun blankBeforeUnit(unit: String, locale: FrontendLocale? = HaLocale.current): String = when {
        unit == "°" -> ""
        locale != null && unit == "%" -> blankBeforePercent(locale)
        else -> "\u00A0"
    }

    /** HA's `useAmPm`: the language's (or the browser's, for `system`) 12-hour test, or the user's choice. */
    fun useAmPm(locale: FrontendLocale = HaLocale.current): Boolean = when (locale.timeFormat) {
        "language" -> HaIntl.of(locale.language).amPm
        "system" -> HaIntl.of(systemTag()).amPm
        else -> locale.timeFormat == "12"
    }

    private val WEEKDAYS = listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")

    /** HA's `firstWeekdayIndex`: 0 is Sunday. */
    fun firstWeekdayIndex(locale: FrontendLocale = HaLocale.current): Int =
        if (locale.firstWeekday == "language") HaIntl.of(locale.language).firstDay
        else WEEKDAYS.indexOf(locale.firstWeekday).takeIf { it >= 0 } ?: 1

    // --- Dates and times ---------------------------------------------------------------------------------------

    private fun dateData(locale: FrontendLocale) = HaIntl.of(locale.language)

    private fun hc(locale: FrontendLocale) = if (useAmPm(locale)) "h12" else "h23"

    private fun fmt(name: String, ms: Long, locale: FrontendLocale, tag: String = locale.language, tz: TimeZone = HaLocale.timeZone(locale)): String {
        val t = HaIntl.of(tag).dateFormat(name) ?: HaIntl.of("en").dateFormat(name) ?: return ""
        return t.format(ms, tz)
    }

    /** `formatDateWeekdayDay`: "Thursday, January 5". */
    fun formatDateWeekdayDay(ms: Long, locale: FrontendLocale = HaLocale.current, tz: TimeZone = HaLocale.timeZone(locale)) =
        fmt("weekdayMonthDay", ms, locale, tz = tz)
    /** `formatDate`: "January 5, 2023". */
    fun formatDate(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("date", ms, locale)
    /** `formatDateShort`: "Jan 5, 2023". */
    fun formatDateShort(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("dateShort", ms, locale)
    /** `formatDateVeryShort`: "Jan 5". */
    fun formatDateVeryShort(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("dateVeryShort", ms, locale)
    /** `formatDateMonthYear`: "January 2023". */
    fun formatDateMonthYear(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("monthYear", ms, locale)
    /** `formatDateMonth`: "January". */
    fun formatDateMonth(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("month", ms, locale)
    /** `formatDateMonthShort`: "Jan". */
    fun formatDateMonthShort(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("monthShort", ms, locale)
    /** `formatDateYear`: "2023". */
    fun formatDateYear(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("year", ms, locale)
    /** `formatDateWeekday`: "Thursday". */
    fun formatDateWeekday(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("weekday", ms, locale)
    /** `formatDateWeekdayShort`: "Thu". */
    fun formatDateWeekdayShort(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("weekdayShort", ms, locale)
    /** `formatDateWeekdayVeryShortDate`: "Thu, Jan 5". */
    fun formatDateWeekdayShortDate(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("weekdayShortDate", ms, locale)
    /** `formatDateWeekdayShortDateYear`: "Thu, Jan 5, 2023". */
    fun formatDateWeekdayShortDateYear(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("weekdayShortDateYear", ms, locale)

    /** `formatDateNumeric`: "1/5/2023", or the user's `date_format` order with the language's separator. */
    fun formatDateNumeric(ms: Long, locale: FrontendLocale = HaLocale.current): String =
        numericDate(ms, locale, HaLocale.timeZone(locale))

    /** Calendar days are encoded as midnight UTC. Never shift them into yesterday in the panel's zone. */
    internal fun calendarDate(ms: Long, short: Boolean): String {
        val utc = TimeZone.getTimeZone("UTC")
        return if (short) numericDate(ms, HaLocale.current, utc) else fmt("date", ms, HaLocale.current, tz = utc)
    }

    private fun numericDate(ms: Long, locale: FrontendLocale, zone: TimeZone): String {
        val tag = if (locale.dateFormat == "system") systemTag() else locale.language
        val t = HaIntl.of(tag).dateFormat("dateNumeric") ?: return fmt("dateNumeric", ms, locale, tz = zone)
        if (locale.dateFormat == "language" || locale.dateFormat == "system") return t.format(ms, zone)
        val parts = t.parts(ms, zone)
        val sep = parts.firstOrNull { it.first == "literal" }?.second.orEmpty()
        val day = parts.firstOrNull { it.first == "d" || it.first == "dd" }?.second.orEmpty()
        val month = parts.firstOrNull { it.first == "M" || it.first == "MM" }?.second.orEmpty()
        val year = parts.firstOrNull { it.first == "y" || it.first == "yy" }?.second.orEmpty()
        var suffix = parts.lastOrNull()?.takeIf { it.first == "literal" }?.second.orEmpty()
        if (locale.language == "bg" && locale.dateFormat == "YMD") suffix = ""
        return when (locale.dateFormat) {
            "DMY" -> "$day$sep$month$sep$year$suffix"
            "MDY" -> "$month$sep$day$sep$year$suffix"
            "YMD" -> "$year$sep$month$sep$day$suffix"
            else -> t.format(ms, zone)
        }
    }

    /** `formatTime`: "9:07 AM" or "09:07", by `useAmPm`. */
    fun formatTime(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("time.${hc(locale)}", ms, locale)
    /** `formatTimeWithSeconds`. */
    fun formatTimeWithSeconds(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("timeSeconds.${hc(locale)}", ms, locale)
    /** `formatTimeWithMilliseconds`: "9:15:24.123 PM", "21:15:24,123". */
    fun formatTimeWithMilliseconds(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("timeMillis.${hc(locale)}", ms, locale)
    /** `formatTimeWeekday`: "Thursday 9:07 AM". */
    fun formatTimeWeekday(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("weekdayTime.${hc(locale)}", ms, locale)
    /** `formatTime24h`: en-GB's "09:07", whatever the language. */
    fun formatTime24h(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("time.h23", ms, locale, "en-GB")
    /** The hour alone (`{hour: "numeric"}`), as HA's charts label an axis. */
    fun formatHour(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("hour.${hc(locale)}", ms, locale)
    /** `formatDateTime`: "January 5, 2023 at 9:07 AM". */
    fun formatDateTime(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("dateTime.${hc(locale)}", ms, locale)
    /** `formatShortDateTimeWithYear`: "Jan 5, 2023, 9:07 AM". */
    fun formatShortDateTimeWithYear(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("dateTimeShortYear.${hc(locale)}", ms, locale)
    /** `formatShortDateTime`: "Jan 5, 9:07 AM". */
    fun formatShortDateTime(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("shortDateTime.${hc(locale)}", ms, locale)
    /** `formatShortDateTimeWithSeconds`. */
    fun formatShortDateTimeWithSeconds(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("shortDateTimeSeconds.${hc(locale)}", ms, locale)
    /** `formatDateTimeWithSeconds`. */
    fun formatDateTimeWithSeconds(ms: Long, locale: FrontendLocale = HaLocale.current) = fmt("dateTimeSeconds.${hc(locale)}", ms, locale)
    /** `formatDateTimeNumeric`: `formatDateNumeric`, a comma, `formatTime`. */
    fun formatDateTimeNumeric(ms: Long, locale: FrontendLocale = HaLocale.current) = "${formatDateNumeric(ms, locale)}, ${formatTime(ms, locale)}"

    /** `formatShortDateTimeWithConditionalYear`: no year within this year (the browser's clock and zone). */
    fun formatShortDateTimeWithConditionalYear(ms: Long, nowMs: Long = VitroClock.now(), locale: FrontendLocale = HaLocale.current): String {
        val zone = HaLocale.deviceTimeZone()
        val y = java.util.GregorianCalendar(zone).apply { timeInMillis = ms }.get(Calendar.YEAR)
        val now = java.util.GregorianCalendar(zone).apply { timeInMillis = nowMs }.get(Calendar.YEAR)
        return if (y == now) formatShortDateTime(ms, locale) else formatShortDateTimeWithYear(ms, locale)
    }

    // --- Relative time -----------------------------------------------------------------------------------------

    /**
     * HA's `selectUnit(from, to, locale)`: the value and unit for the distance from [toMs] to [fromMs]. Days and weeks
     * count in the browser's own zone (the panel's), weeks from the user's first weekday.
     */
    fun selectUnit(fromMs: Long, toMs: Long, locale: FrontendLocale = HaLocale.current, zone: TimeZone = HaLocale.deviceTimeZone()): Pair<Long, String> {
        val secs = (fromMs - toMs) / 1000.0
        if (abs(secs) < 59) return jsRound(secs) to "second"
        val mins = secs / 60
        if (abs(mins) < 59) return jsRound(mins) to "minute"
        val hours = secs / 3600
        if (abs(hours) < 22) return jsRound(hours) to "hour"
        val fromDay = epochDay(fromMs, zone)
        val toDay = epochDay(toMs, zone)
        val days = fromDay - toDay
        if (days == 0L) return jsRound(hours) to "hour"
        if (abs(days) < 5) return days to "day"
        val first = firstWeekdayIndex(locale)
        val weeks = (weekStart(fromDay, first) - weekStart(toDay, first)) / 7
        if (weeks == 0L) return days to "day"
        if (abs(weeks) < 4) return weeks to "week"
        val from = java.util.GregorianCalendar(zone).apply { timeInMillis = fromMs }
        val to = java.util.GregorianCalendar(zone).apply { timeInMillis = toMs }
        val years = (from.get(Calendar.YEAR) - to.get(Calendar.YEAR)).toLong()
        val months = years * 12 + from.get(Calendar.MONTH) - to.get(Calendar.MONTH)
        if (months == 0L) return weeks to "week"
        if (abs(months) < 11 || years == 0L) return months to "month"
        return years to "year"
    }

    /**
     * HA's `relativeTime(from, locale, to, includeTense, style)`: "in 3 hours", "yesterday" (`Intl.RelativeTimeFormat`
     * with `numeric: "auto"`), or without the tense the amount alone ("3 hours").
     */
    fun relativeTime(fromMs: Long, toMs: Long, locale: FrontendLocale = HaLocale.current, includeTense: Boolean = true, style: String = "long", zone: TimeZone = HaLocale.deviceTimeZone()): String {
        val (value, unit) = selectUnit(fromMs, toMs, locale, zone)
        val data = HaIntl.of(locale.language)
        return if (includeTense) data.relativeTime(value, unit, style) else data.unitAmount(abs(value), unit, style)
    }

    /** HA's `capitalizeFirstLetter`. */
    fun capitalize(s: String): String = if (s.isEmpty()) s else s.substring(0, 1).uppercase(java.util.Locale.ROOT) + s.substring(1)

    /** JavaScript's `Math.round`: halves go up. */
    private fun jsRound(v: Double): Long = Math.floor(v + 0.5).roundToLong()

    // Kotlin's floorDiv and mod: java.lang.Math's long overloads need API 24, and Vitro runs on Android 6.
    private fun epochDay(ms: Long, tz: TimeZone): Long = (ms + tz.getOffset(ms)).floorDiv(86_400_000L)

    /** date-fns `startOfWeek` with `weekStartsOn` [first] (0 Sunday); epoch day 0 (1970-01-01) was a Thursday. */
    private fun weekStart(epochDay: Long, first: Int): Long = epochDay - (epochDay + 4 - first).mod(7L)
}
