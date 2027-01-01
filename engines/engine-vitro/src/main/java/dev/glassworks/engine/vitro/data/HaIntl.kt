/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import java.math.BigDecimal
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * The browser's `Intl`, as HA's frontend uses it. HA's page gets number marks, plural rules, relative-time phrases and
 * date patterns from the browser it runs in, not from Home Assistant; Vitro has no browser, so they come from a
 * [Source], one swappable class. The default, [TableIntlSource], is a copy of the answers of the Firefox the
 * panel's web view is made from (`tools/vitro-parity/locale-data.mjs`), so every language matches HA's page there; the
 * maintainer chose it over the panel's own ICU, whose older CLDR data differs in places (2026-11-25).
 *
 * [HaFormat] is HA's functions on top of [Data].
 */
object HaIntl {
    /** Where a locale's data comes from. */
    interface Source {
        fun data(tag: String): Data

        /** Whether `Intl` writes an amount in [code] without decimals when it has none: "¥1,234", not "¥1,234.00". */
        fun wholeCurrency(code: String): Boolean = false
    }

    @Volatile var source: Source = TableIntlSource
        set(value) { field = value; cache.clear() }

    private val cache = ConcurrentHashMap<String, Data>()

    /** The data for [tag] (`de`, `pt-BR`, `de-CH`), as `Intl` resolves it in the current [source]. */
    fun of(tag: String?): Data {
        val t = tag?.takeIf { it.isNotEmpty() } ?: "en"
        return cache.getOrPut(t) { source.data(t) }
    }

    /** One locale, as HA's frontend reads it from `Intl`. */
    interface Data {
        val decimal: String
        val group: String
        val minus: String

        /** `useAmPm`'s test: the locale writes "10" for 22:00. */
        val amPm: Boolean

        /** `Intl.Locale(...).weekInfo.firstDay % 7`: 0 is Sunday. */
        val firstDay: Int

        /** The locale's calendar system (`"gregory"`, `"persian"`, `"buddhist"`). */
        val calendar: String get() = "gregory"

        /**
         * `Intl.NumberFormat(locale, {minimumFractionDigits, maximumFractionDigits, useGrouping}).format(value)`,
         * rounding half away from zero (`halfExpand`). [negative] carries a negative zero's sign ("-0").
         */
        fun formatNumber(value: BigDecimal, minDigits: Int, maxDigits: Int, grouping: Boolean = true, negative: Boolean = value.signum() < 0): String

        /**
         * How `Intl.NumberFormat(locale, {style: "currency", currency: code})` writes an amount ([negative] or not), or
         * null when the source doesn't know. [code] is a currency code in capitals.
         */
        fun currency(code: String, negative: Boolean): Currency? = null

        /** [formatNumber] of an amount of money without its sign, which [currency]'s pattern holds: "1,234.50". */
        fun formatAmount(value: BigDecimal, minDigits: Int, maxDigits: Int, grouping: Boolean = true): String =
            formatNumber(value.abs(), minDigits, maxDigits, grouping, negative = false)

        /** An integer as `Intl.NumberFormat` writes it: grouped, in the locale's digits. */
        fun formatInteger(n: Long): String = formatNumber(BigDecimal.valueOf(n), 0, 0)

        /** `Intl.PluralRules(locale).select(n)` for an integer: z, 1, 2, f, m or o. */
        fun pluralOf(n: Long): Char

        /** `Intl.RelativeTimeFormat(locale, {numeric: "auto", style}).format(value, unit)`. */
        fun relativeTime(value: Long, unit: String, style: String = "long"): String

        /** `Intl.NumberFormat(locale, {style: "unit", unit, unitDisplay: style}).format(n)` for an integer. */
        fun unitAmount(n: Long, unit: String, style: String = "long"): String

        /** `Intl.NumberFormat(locale, {style: "unit", unit, unitDisplay: "narrow"}).format(n)` for an integer (day to second). */
        fun unitNarrow(n: Long, unit: String, negative: Boolean = n < 0): String = unitAmount(n, unit, "narrow")

        /** `Intl.ListFormat(locale, {type: "unit", style: "narrow"}).format([first, second])`. */
        fun listUnitNarrow(first: String, second: String): String = "$first $second"

        /** `Intl.ListFormat(locale, {type: "unit", style: "long"}).format(parts)`, for three at most. */
        fun listUnitLong(parts: List<String>): String = parts.joinToString(", ")

        /** The format HA's option set [name] gets (`time.h12`, `date`, …), or null when there is none. */
        fun dateFormat(name: String): DateTemplate?
    }

    /** An amount of money: its currency's [symbol] in [pattern]. */
    class Currency(val symbol: String, val pattern: CurrencyPattern)

    /** `-{c}{n}`: what's before the digits and the currency, between them and after them, and which comes first. */
    class CurrencyPattern(val before: String, val between: String, val after: String, val symbolFirst: Boolean)

    /**
     * One `Intl.DateTimeFormat`: its fields and literals. A field's [Token.Field.name] is what HA's code asks for
     * (`y`, `M`, `MM`, `Mt` for a month name, `d`, `dd`, `E`, `h`, `hh`, `H`, `HH`, `mm`, `ss`, `a`); how its text is
     * written is the source's.
     */
    abstract class DateTemplate(val tokens: List<Token>) {
        sealed class Token {
            data class Literal(val text: String) : Token()
            data class Field(val name: String, val pattern: String = name) : Token()
        }

        /** The text of [field] for the date in [c]. */
        protected abstract fun text(field: Token.Field, c: Calendar): String

        /**
         * The date at [ms] in [zone], as `format(date)`. Browsers write a plain space there for each of the locale's narrow
         * no-break ones (U+202F, before AM and PM), so a long time can wrap before its PM. GeckoView's `formatToParts` ([parts]) has a plain one as well.
         */
        fun format(ms: Long, zone: TimeZone): String {
            val c = calendar(ms, zone)
            val sb = StringBuilder()
            for (t in tokens) when (t) {
                is Token.Literal -> sb.append(t.text)
                is Token.Field -> sb.append(text(t, c))
            }
            return sb.toString().replace('\u202F', ' ')
        }

        /** The dates from [startMs] to [endMs] in a range's template: a field named ">…" is the end's, the others the start's. */
        fun formatRange(startMs: Long, endMs: Long, zone: TimeZone): String {
            val start = calendar(startMs, zone)
            val end = java.util.GregorianCalendar(zone).apply { timeInMillis = endMs }
            return tokens.joinToString("") { t ->
                when (t) {
                    is Token.Literal -> t.text
                    is Token.Field -> if (t.name.startsWith('>')) text(Token.Field(t.name.drop(1)), end) else text(t, start)
                }
            }
        }

        /** Each field's text, in order: `formatToParts` with the field names of the template. */
        fun parts(ms: Long, zone: TimeZone): List<Pair<String, String>> {
            val c = calendar(ms, zone)
            return tokens.map { t ->
                when (t) {
                    is Token.Literal -> "literal" to t.text
                    is Token.Field -> t.name to text(t, c)
                }
            }
        }

        /** One field ([name] as above) of the date at [ms] in [zone]: the template's own, else that field alone. */
        fun field(name: String, ms: Long, zone: TimeZone): String {
            val f = tokens.firstOrNull { it is Token.Field && it.name == name } as? Token.Field ?: Token.Field(name)
            return text(f, calendar(ms, zone))
        }

        // Gregorian whatever the panel's locale (a Thai one's default calendar is Buddhist): the table applies its
        // own calendar to the Gregorian date. Reuse one calendar per thread to avoid per-format allocations.
        private fun calendar(ms: Long, zone: TimeZone): Calendar {
            val c = threadCalendar.get() ?: java.util.GregorianCalendar(zone).also(threadCalendar::set)
            if (c.timeZone !== zone && c.timeZone != zone) c.timeZone = zone
            c.timeInMillis = ms
            return c
        }

        private companion object {
            val threadCalendar = ThreadLocal<java.util.GregorianCalendar>()
        }
    }
}
