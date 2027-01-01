/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

/**
 * [HaIntl]'s bundled source: what Firefox's `Intl` (GeckoView's) answers for every language HA's frontend ships, captured by
 * `tools/vitro-parity/locale-data.mjs` into `resources/dev/glassworks/engine/vitro/locale/<tag>.json` (number marks
 * and grouping, plural categories of 0-199, long relative-time phrases and unit amounts, narrow unit amounts and the
 * narrow unit list (HA's formatDuration, [HaDuration]), and a template per
 * `Intl.DateTimeFormat` option set HA's datetime functions use, with the month, weekday and day-period names they
 * take, and how money is written). `languages.json` lists the tags. A tag with no table falls back the way `Intl` does: to a shorter tag, then
 * to English.
 */
object TableIntlSource : HaIntl.Source {
    private const val ROOT = "/dev/glassworks/engine/vitro/locale"

    private val tags: Set<String> by lazy {
        val arr = readJson("$ROOT/languages.json")?.optJSONArray("tags") ?: return@lazy setOf("en")
        HashSet<String>().apply { for (i in 0 until arr.length()) add(arr.optString(i)) }
    }

    /** The languages the pinned frontend had when the tables were captured (its `translationMetadata`). */
    val languages: List<String> by lazy {
        val arr = readJson("$ROOT/languages.json")?.optJSONArray("languages")
        if (arr == null) listOf("en") else List(arr.length()) { arr.optString(it) }
    }

    private val whole: Set<String> by lazy { readJson("$ROOT/languages.json")?.optJSONArray("wholeCurrencies").strings().toHashSet() }

    override fun wholeCurrency(code: String): Boolean = code in whole

    override fun data(tag: String): HaIntl.Data = Table(readJson("$ROOT/${resolve(tag)}.json") ?: JSONObject())

    /** The table [tag] uses: the tag itself, then shorter tags, then English (`Intl`'s lookup). */
    fun resolve(tag: String?): String {
        var t = tag?.takeIf { it.isNotEmpty() } ?: return "en"
        // A regional Chinese tag (a system locale's zh-CN, zh-TW) is a script table: zh-Hans or zh-Hant.
        HaLocale.CHINESE[t.lowercase(java.util.Locale.ROOT)]?.let { if (it in tags) return it }
        while (true) {
            if (t in tags) return t
            tags.firstOrNull { it.equals(t, ignoreCase = true) }?.let { return it }
            if ('-' !in t) return "en"
            t = t.substringBeforeLast('-')
        }
    }

    private fun readJson(path: String): JSONObject? = runCatching {
        TableIntlSource::class.java.getResourceAsStream(path)?.use { JSONObject(it.readBytes().toString(Charsets.UTF_8)) }
    }.getOrNull()

    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else List(length()) { optString(it) }

    private class Table(json: JSONObject) : HaIntl.Data {
        private val number = json.optJSONObject("number") ?: JSONObject()
        override val decimal: String = number.optString("decimal", ".")
        override val group: String = number.optString("group", ",")
        override val minus: String = number.optString("minus", "-")
        private val minusPrefix: String = number.optString("prefix", "")
        private val primary: Int = number.optInt("primary", 3).coerceAtLeast(1)
        private val secondary: Int = number.optInt("secondary", 3).coerceAtLeast(1)
        private val minGrouping: Int = number.optInt("minGrouping", 1).coerceAtLeast(1)
        private val zero: Int = number.optString("zero", "0").ifEmpty { "0" }.codePointAt(0)
        private val plural: String = json.optString("plural", "")
        private val relative = json.optJSONObject("relative") ?: JSONObject()
        private val unit = json.optJSONObject("unit") ?: JSONObject()
        private val narrow = json.optJSONObject("unitNarrow") ?: JSONObject()

        /** The units the short style writes in another way than the long one. */
        private val relativeShort = json.optJSONObject("relativeShort") ?: JSONObject()
        private val unitShort = json.optJSONObject("unitShort") ?: JSONObject()
        private val listNarrow = json.optString("listUnitNarrow").takeIf { "{0}" in it && "{1}" in it } ?: "{0} {1}"
        private val listLong = json.optJSONArray("listUnitLong").strings()
        private val date = json.optJSONObject("date") ?: JSONObject()
        private val names: List<List<String>> = json.optJSONArray("names")?.let { a -> List(a.length()) { a.optJSONArray(it).strings() } }.orEmpty()
        override val amPm: Boolean = json.optBoolean("amPm", false)
        override val firstDay: Int = json.optInt("firstDay", 1)
        override val calendar: String = json.optString("calendar", "gregory").ifEmpty { "gregory" }
        private val dateZero: Int = json.optString("dateZero", "0").ifEmpty { "0" }.codePointAt(0)

        private val currency = json.optJSONObject("currency") ?: JSONObject()
        private val symbols = currency.optJSONObject("sym") ?: JSONObject()

        /** An amount, a negative one, then both again where a currency's letters would touch the digits ("CHF 5"). */
        private val patterns: List<HaIntl.CurrencyPattern> = currency.optJSONArray("t").strings().map(::currencyPattern)
        private val moneySecondary: Int = currency.optInt("secondary", secondary)

        override fun currency(code: String, negative: Boolean): HaIntl.Currency? {
            if (patterns.size < 2) return null
            val symbol = symbols.optString(code).ifEmpty { code }
            val letters = patterns.size == 4 && touchesDigits(symbol, patterns[0].symbolFirst)
            return HaIntl.Currency(symbol, patterns[(if (letters) 2 else 0) + (if (negative) 1 else 0)])
        }

        override fun formatAmount(value: BigDecimal, minDigits: Int, maxDigits: Int, grouping: Boolean): String =
            write(value, minDigits, maxDigits, grouping, negative = false, second = moneySecondary)

        override fun formatNumber(value: BigDecimal, minDigits: Int, maxDigits: Int, grouping: Boolean, negative: Boolean): String =
            write(value, minDigits, maxDigits, grouping, negative, secondary)

        private fun write(value: BigDecimal, minDigits: Int, maxDigits: Int, grouping: Boolean, negative: Boolean, second: Int): String {
            val max = maxDigits.coerceIn(0, 20)
            val min = minDigits.coerceIn(0, max)
            val r = value.abs().setScale(max, RoundingMode.HALF_UP)
            val plain = r.toPlainString()
            val dot = plain.indexOf('.')
            val intEnd = if (dot >= 0) dot else plain.length
            var fracEnd = plain.length
            if (dot >= 0) {
                val minEnd = dot + 1 + min
                while (fracEnd > minEnd && plain[fracEnd - 1] == '0') fracEnd--
            }
            val sb = StringBuilder(plain.length + 6)
            if (negative) sb.append(minusPrefix).append(minus)
            appendGroupedDigits(sb, plain, intEnd, grouping, second)
            if (dot >= 0 && fracEnd > dot + 1) {
                sb.append(decimal)
                appendDigits(sb, plain, dot + 1, fracEnd)
            }
            return sb.toString()
        }

        private fun appendGroupedDigits(sb: StringBuilder, plain: String, intEnd: Int, grouping: Boolean, second: Int) {
            if (!grouping || intEnd < primary + minGrouping) {
                appendDigits(sb, plain, 0, intEnd)
                return
            }
            val tail = intEnd - primary
            var first = tail % second
            if (first == 0) first = second
            var pos = 0
            while (pos < tail) {
                val next = (pos + first).coerceAtMost(tail)
                appendDigits(sb, plain, pos, next)
                sb.append(group)
                pos = next
                first = second
            }
            appendDigits(sb, plain, tail, intEnd)
        }

        private fun appendDigits(sb: StringBuilder, s: String, start: Int, end: Int) {
            if (zero == '0'.code) {
                sb.append(s, start, end)
                return
            }
            for (i in start until end) {
                val c = s[i]
                if (c in '0'..'9') sb.appendCodePoint(zero + (c - '0')) else sb.append(c)
            }
        }

        override fun pluralOf(n: Long): Char {
            if (plural.isEmpty()) return if (n == 1L) '1' else 'o'
            val a = kotlin.math.abs(n)
            val i = if (a < plural.length) a.toInt() else 100 + (a % 100).toInt()
            return plural.getOrElse(i) { 'o' }
        }

        // The long style, HA's default, holds every unit; the short one only those it writes in another way.
        override fun relativeTime(value: Long, unit: String, style: String): String {
            val u = (if (style == "short") relativeShort.optJSONObject(unit) else null) ?: relative.optJSONObject(unit) ?: return "$value $unit"
            u.optJSONObject("special")?.optString(value.toString())?.takeIf { it.isNotEmpty() }?.let { return it }
            val side = u.optJSONObject(if (value < 0) "past" else "future") ?: return "$value $unit"
            val pattern = side.optString(pluralOf(value).toString()).ifEmpty { side.optString("o") }
            return pattern.replace("{0}", formatInteger(kotlin.math.abs(value)))
        }

        override fun unitNarrow(n: Long, unit: String, negative: Boolean): String {
            val u = narrow.optJSONObject(unit) ?: return "$n $unit"
            val pattern = u.optString(pluralOf(kotlin.math.abs(n)).toString()).ifEmpty { u.optString("o") }
            return pattern.replace("{0}", formatNumber(BigDecimal.valueOf(n), 0, 0, negative = negative))
        }

        override fun listUnitLong(parts: List<String>): String {
            val pattern = listLong.getOrNull(parts.size - 2) ?: return super.listUnitLong(parts)
            return parts.foldIndexed(pattern) { i, text, part -> text.replace("{$i}", part) }
        }

        override fun listUnitNarrow(first: String, second: String): String = listNarrow.replace("{0}", first).replace("{1}", second)

        override fun unitAmount(n: Long, unit: String, style: String): String {
            val u = (if (style == "short") unitShort.optJSONObject(unit) else null) ?: this.unit.optJSONObject(unit) ?: return "$n $unit"
            val pattern = u.optString(pluralOf(n).toString()).ifEmpty { u.optString("o") }
            return pattern.replace("{0}", formatInteger(n))
        }

        private val templates = ConcurrentHashMap<String, Any>()

        override fun dateFormat(name: String): HaIntl.DateTemplate? {
            val t = templates.getOrPut(name) {
                date.optJSONObject(name)?.let { o ->
                    fun list(key: String) = if (o.has(key)) names.getOrElse(o.optInt(key, -1)) { emptyList() } else emptyList()
                    Template(parse(o.optString("t")), list("months"), list("weekdays"), list("dayPeriods"), dateZero, calendar)
                } ?: NONE
            }
            return t as? HaIntl.DateTemplate
        }
    }

    /** `-{c}{n}` read once per table. */
    private fun currencyPattern(t: String): HaIntl.CurrencyPattern {
        val c = t.indexOf("{c}")
        val n = t.indexOf("{n}")
        val first = minOf(c, n)
        val last = maxOf(c, n)
        return HaIntl.CurrencyPattern(t.substring(0, first), t.substring(first + 3, last), t.substring(last + 3), symbolFirst = c < n)
    }

    /**
     * CLDR's `currencySpacing`: a currency gets a space where its character beside the digits is neither a symbol nor a
     * space ("CHF 5" and "R$5").
     */
    private fun touchesDigits(symbol: String, symbolFirst: Boolean): Boolean {
        if (symbol.isEmpty()) return false
        val beside = if (symbolFirst) symbol.codePointBefore(symbol.length) else symbol.codePointAt(0)
        return when (Character.getType(beside).toByte()) {
            Character.CURRENCY_SYMBOL, Character.MATH_SYMBOL, Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL,
            Character.SPACE_SEPARATOR, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> false
            else -> true
        }
    }

    /** A captured template: `{d}. {Mt} {y}`, its fields written from the names captured with it. */
    private class Template(
        tokens: List<HaIntl.DateTemplate.Token>,
        private val months: List<String>,
        private val weekdays: List<String>,
        private val dayPeriods: List<String>,
        private val zero: Int,
        private val calendar: String,
    ) : HaIntl.DateTemplate(tokens) {
        override fun text(field: HaIntl.DateTemplate.Token.Field, c: Calendar): String {
            val hour = c.get(Calendar.HOUR_OF_DAY)
            return when (field.name) {
                "y" -> num(datePart(0, c), 1)
                "yy" -> num(datePart(0, c) % 100, 2)
                "M" -> num(datePart(1, c), 1)
                "MM" -> num(datePart(1, c), 2)
                "Mt" -> months.getOrElse(datePart(1, c) - 1) { "" }
                "d" -> num(datePart(2, c), 1)
                "dd" -> num(datePart(2, c), 2)
                "E" -> weekdays.getOrElse(c.get(Calendar.DAY_OF_WEEK) - 1) { "" }
                "H" -> num(hour, 1)
                "HH" -> num(hour, 2)
                "h" -> num(if (hour % 12 == 0) 12 else hour % 12, 1)
                "hh" -> num(if (hour % 12 == 0) 12 else hour % 12, 2)
                "K" -> num(hour % 12, 1)
                "mm" -> num(c.get(Calendar.MINUTE), 2)
                "ss" -> num(c.get(Calendar.SECOND), 2)
                "SSS" -> num(c.get(Calendar.MILLISECOND), 3)
                "a" -> dayPeriods.getOrElse(if (hour < 12) 0 else 1) { "" }
                else -> ""
            }
        }

        // The locale's calendar: Gregorian, Buddhist (the same months, the year 543 on), or Persian.
        private fun datePart(part: Int, c: Calendar): Int = when {
            calendar == "persian" -> persian(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))[part]
            part == 0 -> c.get(Calendar.YEAR) + if (calendar == "buddhist") 543 else 0
            part == 1 -> c.get(Calendar.MONTH) + 1
            else -> c.get(Calendar.DAY_OF_MONTH)
        }

        private fun num(v: Int, width: Int): String {
            val s = v.toString().padStart(width, '0')
            if (zero == '0'.code) return s
            val sb = StringBuilder()
            for (ch in s) sb.appendCodePoint(zero + (ch - '0'))
            return sb.toString()
        }
    }

    /**
     * The Persian (Solar Hijri) date of the Gregorian [gy]-[gm]-[gd]: year, month (1-12) and day, by the arithmetic
     * ICU's Persian calendar uses for the years a panel shows (33-year cycle, as in jdf's gregorian_to_jalali).
     */
    internal fun persian(gy: Int, gm: Int, gd: Int): IntArray {
        val before = intArrayOf(0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334)
        val gy2 = if (gm > 2) gy + 1 else gy
        var days = 355666 + 365 * gy + (gy2 + 3) / 4 - (gy2 + 99) / 100 + (gy2 + 399) / 400 + gd + before[gm - 1]
        var jy = -1595 + 33 * (days / 12053)
        days %= 12053
        jy += 4 * (days / 1461)
        days %= 1461
        if (days > 365) {
            jy += (days - 1) / 365
            days = (days - 1) % 365
        }
        val jm = if (days < 186) 1 + days / 31 else 7 + (days - 186) / 30
        val jd = 1 + if (days < 186) days % 31 else (days - 186) % 30
        return intArrayOf(jy, jm, jd)
    }

    /** `{name}` fields and literals (`{{` is a literal brace). */
    private fun parse(t: String): List<HaIntl.DateTemplate.Token> {
        val out = ArrayList<HaIntl.DateTemplate.Token>()
        val lit = StringBuilder()
        var i = 0
        while (i < t.length) {
            val c = t[i]
            if (c == '{' && i + 1 < t.length && t[i + 1] == '{') { lit.append('{'); i += 2; continue }
            if (c == '{') {
                val end = t.indexOf('}', i)
                if (end > i) {
                    if (lit.isNotEmpty()) { out += HaIntl.DateTemplate.Token.Literal(lit.toString()); lit.clear() }
                    out += HaIntl.DateTemplate.Token.Field(t.substring(i + 1, end))
                    i = end + 1
                    continue
                }
            }
            lit.append(c)
            i++
        }
        if (lit.isNotEmpty()) out += HaIntl.DateTemplate.Token.Literal(lit.toString())
        return out
    }

    private val NONE = Any()
}
