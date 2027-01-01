/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import dev.glassworks.theme.CssColorMix
import java.util.Locale

/**
 * A color made from another, `hsl(from <color> h s calc(l - 20))` or `rgb(from <color> r g b / 0.2)` (CSS Color 5), as Gecko works it out,
 * checked against its own values (css-color-from-cases.json). Each number is one of the other color's by its letter (also in another's
 * place), a number, a percentage, or a `calc()` with those letters and numbers. Null for anything else: `hwb()` and the newer spaces,
 * `currentcolor`, a unit in a `calc()`, `min()` and the like.
 *
 * Only a theme's own values are read for these ([fillIn], as the theme is resolved). A card's own CSS isn't: [CssColors] doesn't know them,
 * nor do the site and the audit script, which go by the same rules.
 */
internal object CssColorFrom {
    private const val START = "from"

    /** One color from another from another: no theme goes further. */
    private const val DEEPEST = 4
    private const val LONGEST = 1000
    private val CALL = Regex("""(rgba?|hsla?)\(\s*(from\s.*)\)""", RegexOption.DOT_MATCHES_ALL)
    private val FROM = Regex("""\(\s*from\s""", RegexOption.IGNORE_CASE)
    private val COLOR = Regex("""(?<![\w-])(?:rgba?|hsla?|color-mix|url)\(""", RegexOption.IGNORE_CASE)
    private val TURNED = Regex("""(hsla?|hwb)\((.*)\)""", RegexOption.DOT_MATCHES_ALL)
    private val BETWEEN = Regex("""[,/\s]+""")

    /** How many times [fillIn] ran its [FROM] regex (tests and benchmarks). */
    @Volatile internal var fillInRegexCalls = 0
        private set

    /** [css] with each color made from another, and each `color-mix()` with one in it, as `#rrggbbaa`. What isn't read stays as it stands, and so does what's quoted or in a `url()`. The comments go first: one can have half a color in it, or an apostrophe ("don't"). */
    fun fillIn(css: String): String {
        val open = css.indexOf('(')
        if (open < 0 || css.indexOf(START, open + 1, ignoreCase = true) < 0) return css
        fillInRegexCalls++
        if (!FROM.containsMatchIn(css)) return css
        val value = ThemeResolver.stripCssComments(css)
        val quoted = ThemeResolver.quotedChars(value)
        val out = StringBuilder()
        var at = 0
        for (call in COLOR.findAll(value)) {
            if (call.range.first < at || quoted[call.range.first]) continue
            val end = closing(value, call.range.last, quoted)
            if (end < 0) break
            val color = value.substring(call.range.first, end + 1)
            val argb = if (FROM.containsMatchIn(color)) CssColorMix.unclipped(color.lowercase(Locale.ROOT), ::unclipped)?.argb() else null
            // An unread one is passed over whole: what it's made of is no color of its own.
            out.append(value, at, call.range.first)
            if (argb == null) out.append(color) else out.append("#%06x%02x".format(Locale.ROOT, argb and 0xFFFFFF, argb ushr 24))
            at = end + 1
        }
        return out.append(value, at, value.length).toString()
    }

    /** Where the bracket [open] in [s] is closed, or -1. */
    private fun closing(s: String, open: Int, quoted: BooleanArray): Int {
        var depth = 0
        for (i in open until s.length) if (!quoted[i]) when (s[i]) {
            '(' -> depth++
            ')' -> if (--depth == 0) return i
        }
        return -1
    }

    /**
     * [css] as another color starts from it: unclipped when it's made from one itself, and in fractions when it's `hsl()` or `hwb()`. The
     * browser rounds an `rgb()` to whole numbers first. Null for any other.
     */
    fun unclipped(css: String): CssColorMix.Mixed? {
        CALL.matchEntire(css)?.let { m -> return read(m.groupValues[1], CssColor4.trimCss(m.groupValues[2])) }
        val m = TURNED.matchEntire(css)?.takeIf { CssColors.parse(css) != null } ?: return null
        val parts = m.groupValues[2].split(BETWEEN).filter { it.isNotEmpty() }
        fun share(word: String?, whole: Double) = when {
            word == null || word == "none" -> 0.0
            word.endsWith('%') -> (CssColor4.number(word.dropLast(1)) ?: 0.0) / 100
            else -> (CssColor4.number(word) ?: 0.0) / whole
        }
        val hwb = m.groupValues[1] == "hwb"
        // White and black count as they are, also over 100% or below 0; nothing else goes past those.
        fun part(at: Int) = share(parts.getOrNull(at), 100.0).let { if (hwb) it else it.coerceIn(0.0, 1.0) }
        val space = if (hwb) CssColorMix.Space.HWB else CssColorMix.Space.HSL
        return space.back(
            doubleArrayOf(CssColor4.parseHue(parts[0], allowNone = true) ?: 0.0, part(1), part(2)),
            if (parts.size > 3) share(parts[3], 1.0).coerceIn(0.0, 1.0) else 1.0,
        )
    }

    private fun read(fn: String, inner: String): CssColorMix.Mixed? {
        if (inner.length > LONGEST || FROM.findAll(inner).count() >= DEEPEST) return null
        val words = words(inner.substring(START.length)) ?: return null
        // The color, three numbers, and maybe a slash and an opacity.
        if (words.size != 4 && (words.size != 6 || words[4] != "/")) return null
        val from = CssColorMix.unclipped(words[0], ::unclipped) ?: return null
        val hsl = fn.startsWith("hsl")
        val letters = HashMap<String, Double>(4)
        letters["alpha"] = from.a
        if (hsl) {
            val v = CssColorMix.Space.HSL.of(from)
            letters["h"] = if (v[0].isNaN()) 0.0 else v[0]
            letters["s"] = v[1] * 100
            letters["l"] = v[2] * 100
        } else {
            letters["r"] = from.r * 255
            letters["g"] = from.g * 255
            letters["b"] = from.b * 255
        }
        val whole = if (hsl) 100.0 else 255.0
        val v = DoubleArray(3) { i -> value(words[i + 1], letters, whole.takeUnless { hsl && i == 0 }) ?: return null }
        val a = (if (words.size == 6) value(words[5], letters, 1.0) ?: return null else from.a).coerceIn(0.0, 1.0)
        // What lies outside is only clipped once it's drawn: a lightness of 110 is white, whatever its hue.
        return if (hsl) CssColorMix.Space.HSL.back(doubleArrayOf(v[0], v[1] / 100, v[2] / 100), a) else CssColorMix.Mixed(v[0] / 255, v[1] / 255, v[2] / 255, a)
    }

    /** One number: [whole] is what 100% is, null where there's no percentage (a hue). */
    private fun value(word: String, letters: Map<String, Double>, whole: Double?): Double? {
        val v = when {
            word == "none" -> 0.0
            word.endsWith('%') -> whole?.let { w -> CssColor4.number(word.dropLast(1))?.let { it * w / 100 } }
            else -> letters[word] ?: CssNumber.read(word, letters)
        }
        return v?.takeIf { it.isFinite() }
    }

    /** [text] in words, brackets kept whole and a slash outside them a word of its own. Null for brackets that don't match. */
    private fun words(text: String): List<String>? {
        val out = ArrayList<String>(6)
        val word = StringBuilder()
        var depth = 0
        fun end() { if (word.isNotEmpty()) out += word.toString(); word.clear() }
        for (c in text) {
            if (c == '(') depth++
            if (c == ')' && --depth < 0) return null
            when {
                depth > 0 -> word.append(c)
                CssColor4.isCssSpace(c) -> end()
                c == '/' -> { end(); out += "/" }
                c == ',' -> return null
                else -> word.append(c)
            }
        }
        end()
        return if (depth == 0) out else null
    }
}

/** Unitless CSS numbers, including expressions in font scales and relative color channels. */
internal object CssNumber {
    fun read(text: String, letters: Map<String, Double> = emptyMap()): Double? =
        if (text.startsWith("calc(")) Calc(text, letters).read() else CssColor4.number(text)

    /** `calc()` over numbers and [letters]: `+ - * /` and brackets, with the space CSS wants round a plus and a minus. */
    private class Calc(private val text: String, private val letters: Map<String, Double>) {
        private var at = 0
        private var depth = 0

        fun read(): Double? = factor()?.takeIf { at == text.length }

        private fun space(): Boolean { val from = at; while (at < text.length && CssColor4.isCssSpace(text[at])) at++; return at > from }

        private fun sum(): Double? {
            var v = product() ?: return null
            while (true) {
                val back = at
                val spaced = space()
                val sign = text.getOrNull(at)
                if (sign != '+' && sign != '-') { at = back; return v }
                at++
                if (!spaced || !space()) return null
                val next = product() ?: return null
                if (sign == '+') v += next else v -= next
            }
        }

        private fun product(): Double? {
            var v = factor() ?: return null
            while (true) {
                val back = at
                space()
                val by = text.getOrNull(at)
                if (by != '*' && by != '/') { at = back; return v }
                at++
                space()
                val next = factor() ?: return null
                if (by == '*') v *= next else v /= next
            }
        }

        private fun factor(): Double? {
            if (text.startsWith("calc(", at)) at += 4
            if (text.getOrNull(at) == '(') {
                if (++depth > MOST_BRACKETS) return null
                at++
                space()
                val v = sum() ?: return null
                space()
                if (text.getOrNull(at++) != ')') return null
                depth--
                return v
            }
            val from = at
            if (text.getOrNull(at) == '-' || text.getOrNull(at) == '+') at++
            while (at < text.length && (text[at].isLetterOrDigit() || text[at] == '.' || text[at] == '%' || text[at] == '_' || text[at] == '-' || text[at] == '+' && text[at - 1] == 'e' && at > from + 1 && text[from].let { it.isDigit() || it == '.' || it == '-' || it == '+' })) at++
            val word = text.substring(from, at)
            return letters[word] ?: CssColor4.number(word)
        }
    }

    private const val MOST_BRACKETS = 8
}
