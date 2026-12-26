/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * CSS Color Module Level 4 functional color parser:
 * - Legacy comma `rgb()` / `rgba()` (all numbers or all percentages, optional `, alpha`; mixed comma + `/` rejected).
 * - Modern space `rgb()` / `rgba()` (numbers, percentages, or `none`, optional `/ alpha`).
 * - Legacy comma `hsl()` / `hsla()` (angle in `deg`/`rad`/`grad`/`turn` or unitless deg, `%`, `%`, optional `, alpha`).
 * - Modern space `hsl()` / `hsla()` (angle or `none`, `%`/number/`none`, `%`/number/`none`, optional `/ alpha`).
 * - `rgb(from …)` and `hsl(from …)`: [CssColorFrom].
 * - `hwb()` (space-separated only: angle or `none`, `%`/number/`none`, `%`/number/`none`, optional `/ alpha`).
 *
 * Uses strict CSS ASCII whitespace (`[ \t\n\r\f]`) so non-breaking spaces (`\u00a0`) are rejected, and rejects
 * non-finite values (e.g. overflowing exponents or hues) and trailing dots (`1.`) as browsers do.
 */
internal object CssColor4 {
    /** Parses a trimmed, lowercased CSS color function (`rgb()`, `rgba()`, `hsl()`, `hsla()`, `hwb()`, `color-mix()`), or null. */
    fun parseFunction(s: String): Int? {
        val open = s.indexOf('(')
        if (open <= 0 || !s.endsWith(')')) return null
        val fn = s.substring(0, open)
        val inner = trimCss(s.substring(open + 1, s.length - 1))
        if (inner.isEmpty()) return null
        if (inner.startsWith(CssColorFrom.START) && inner.length > CssColorFrom.START.length && isCssSpace(inner[CssColorFrom.START.length])) {
            return if (fn in FROM_FUNCTIONS) CssColorFrom.parse(fn, inner) else null
        }
        return when (fn) {
            "rgb", "rgba" -> parseRgb(inner)
            "hsl", "hsla" -> parseHsl(inner)
            "hwb" -> parseHwb(inner)
            "color-mix" -> CssColorMix.parse(s)
            else -> null
        }
    }

    private val FROM_FUNCTIONS = setOf("rgb", "rgba", "hsl", "hsla")

    /** A CSS number, or null. */
    fun number(s: String): Double? = parseCssNumber(s)

    private fun parseRgb(inner: String): Int? {
        if (',' in inner) {
            // Legacy comma syntax: slash is forbidden with commas.
            if ('/' in inner) return null
            val parts = splitCommas(inner)
            if (parts.size != 3 && parts.size != 4) return null
            val isPct = parts[0].endsWith('%')
            // Legacy comma rgb() forbids mixing numbers and percentages.
            if (parts[1].endsWith('%') != isPct || parts[2].endsWith('%') != isPct) return null
            val r = parseRgbChannel(parts[0], allowNone = false) ?: return null
            val g = parseRgbChannel(parts[1], allowNone = false) ?: return null
            val b = parseRgbChannel(parts[2], allowNone = false) ?: return null
            val a = if (parts.size == 4) parseAlpha(parts[3], allowNone = false) ?: return null else 255
            return argb(a, r, g, b)
        }
        val (channels, alpha) = splitSpaceAndAlpha(inner) ?: return null
        if (channels.size != 3) return null
        val r = parseRgbChannel(channels[0], allowNone = true) ?: return null
        val g = parseRgbChannel(channels[1], allowNone = true) ?: return null
        val b = parseRgbChannel(channels[2], allowNone = true) ?: return null
        val a = if (alpha != null) parseAlpha(alpha, allowNone = true) ?: return null else 255
        return argb(a, r, g, b)
    }

    private fun parseHsl(inner: String): Int? {
        if (',' in inner) {
            if ('/' in inner) return null
            val parts = splitCommas(inner)
            if (parts.size != 3 && parts.size != 4) return null
            val h = parseHue(parts[0], allowNone = false) ?: return null
            val sat = parsePercent100(parts[1], requirePercent = true, allowNone = false) ?: return null
            val light = parsePercent100(parts[2], requirePercent = true, allowNone = false) ?: return null
            val a = if (parts.size == 4) parseAlpha(parts[3], allowNone = false) ?: return null else 255
            return hslToArgb(a, h, sat.coerceIn(0.0, 1.0), light.coerceIn(0.0, 1.0))
        }
        val (channels, alpha) = splitSpaceAndAlpha(inner) ?: return null
        if (channels.size != 3) return null
        val h = parseHue(channels[0], allowNone = true) ?: return null
        val sat = parsePercent100(channels[1], requirePercent = false, allowNone = true) ?: return null
        val light = parsePercent100(channels[2], requirePercent = false, allowNone = true) ?: return null
        val a = if (alpha != null) parseAlpha(alpha, allowNone = true) ?: return null else 255
        return hslToArgb(a, h, sat.coerceIn(0.0, 1.0), light.coerceIn(0.0, 1.0))
    }

    private fun parseHwb(inner: String): Int? {
        // CSS Color 4 §8: hwb() has no legacy comma syntax.
        if (',' in inner) return null
        val (channels, alpha) = splitSpaceAndAlpha(inner) ?: return null
        if (channels.size != 3) return null
        val h = parseHue(channels[0], allowNone = true) ?: return null
        val w = parsePercent100(channels[1], requirePercent = false, allowNone = true) ?: return null
        val b = parsePercent100(channels[2], requirePercent = false, allowNone = true) ?: return null
        val a = if (alpha != null) parseAlpha(alpha, allowNone = true) ?: return null else 255
        if (w + b >= 1.0) {
            val gray = (w / (w + b)).coerceIn(0.0, 1.0)
            val c = (gray * 255.0).roundToInt()
            return argb(a, c, c, c)
        }
        val (r0, g0, b0) = hslUnitRgb(h, 1.0, 0.5)
        val scale = 1.0 - w - b
        val r = ((r0 * scale + w).coerceIn(0.0, 1.0) * 255.0).roundToInt()
        val g = ((g0 * scale + w).coerceIn(0.0, 1.0) * 255.0).roundToInt()
        val bl = ((b0 * scale + w).coerceIn(0.0, 1.0) * 255.0).roundToInt()
        return argb(a, r, g, bl)
    }

    private fun parseRgbChannel(tok: String, allowNone: Boolean): Int? {
        if (allowNone && tok == "none") return 0
        val pct = tok.endsWith('%')
        val numStr = if (pct) tok.dropLast(1) else tok
        val v = parseCssNumber(numStr) ?: return null
        val scaled = if (pct) v * 255.0 / 100.0 else v
        return scaled.roundToInt().coerceIn(0, 255)
    }

    private fun parseHue(tok: String, allowNone: Boolean): Double? {
        if (allowNone && tok == "none") return 0.0
        val (numStr, mult) = when {
            tok.endsWith("grad") -> tok.dropLast(4) to 0.9
            tok.endsWith("turn") -> tok.dropLast(4) to 360.0
            tok.endsWith("deg") -> tok.dropLast(3) to 1.0
            tok.endsWith("rad") -> tok.dropLast(3) to (180.0 / PI)
            else -> tok to 1.0
        }
        val v = parseCssNumber(numStr) ?: return null
        val deg = v * mult
        if (!deg.isFinite()) return null
        return ((deg % 360.0) + 360.0) % 360.0
    }

    /** Parses a 0..100 channel (`S`, `L`, `W`, `B`) as a fraction `0.0..1.0` (unclamped for hwb sum check). */
    private fun parsePercent100(tok: String, requirePercent: Boolean, allowNone: Boolean): Double? {
        if (allowNone && tok == "none") return 0.0
        val pct = tok.endsWith('%')
        if (requirePercent && !pct) return null
        val numStr = if (pct) tok.dropLast(1) else tok
        val v = parseCssNumber(numStr) ?: return null
        return v / 100.0
    }

    private fun parseAlpha(tok: String, allowNone: Boolean): Int? {
        if (allowNone && tok == "none") return 0
        val pct = tok.endsWith('%')
        val numStr = if (pct) tok.dropLast(1) else tok
        val v = parseCssNumber(numStr) ?: return null
        val frac = if (pct) v / 100.0 else v
        return (frac.coerceIn(0.0, 1.0) * 255.0).roundToInt()
    }

    private val CSS_NUMBER = Regex("""^[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:e[+-]?\d+)?$""")

    private fun parseCssNumber(s: String): Double? {
        if (!CSS_NUMBER.matches(s)) return null
        return s.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    fun isCssSpace(c: Char): Boolean = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000c'

    fun trimCss(s: String): String {
        var start = 0
        var end = s.length
        while (start < end && isCssSpace(s[start])) start++
        while (end > start && isCssSpace(s[end - 1])) end--
        return s.substring(start, end)
    }

    private fun splitCommas(s: String): List<String> = s.split(',').map(::trimCss)

    private fun splitSpaceAndAlpha(s: String): Pair<List<String>, String?>? {
        val slash = s.indexOf('/')
        val mainPart: String
        val alphaPart: String?
        if (slash >= 0) {
            // Only one `/` allowed.
            if (s.indexOf('/', slash + 1) >= 0) return null
            mainPart = trimCss(s.substring(0, slash))
            alphaPart = trimCss(s.substring(slash + 1))
            if (alphaPart.isEmpty() || alphaPart.any(::isCssSpace)) return null
        } else {
            mainPart = s
            alphaPart = null
        }
        val channels = splitCssSpaces(mainPart)
        return channels to alphaPart
    }

    private fun splitCssSpaces(s: String): List<String> {
        val out = ArrayList<String>(4)
        var i = 0
        val n = s.length
        while (i < n) {
            while (i < n && isCssSpace(s[i])) i++
            if (i >= n) break
            val start = i
            while (i < n && !isCssSpace(s[i])) i++
            out += s.substring(start, i)
        }
        return out
    }

    private fun hslUnitRgb(h: Double, s: Double, l: Double): Triple<Double, Double, Double> {
        val c = (1.0 - abs(2.0 * l - 1.0)) * s
        val x = c * (1.0 - abs((h / 60.0) % 2.0 - 1.0))
        val m = l - c / 2.0
        val (r1, g1, b1) = when {
            h < 60.0 -> Triple(c, x, 0.0)
            h < 120.0 -> Triple(x, c, 0.0)
            h < 180.0 -> Triple(0.0, c, x)
            h < 240.0 -> Triple(0.0, x, c)
            h < 300.0 -> Triple(x, 0.0, c)
            else -> Triple(c, 0.0, x)
        }
        return Triple(r1 + m, g1 + m, b1 + m)
    }

    private fun hslToArgb(a: Int, h: Double, s: Double, l: Double): Int {
        val (r, g, b) = hslUnitRgb(h, s, l)
        return argb(a, (r * 255.0).roundToInt(), (g * 255.0).roundToInt(), (b * 255.0).roundToInt())
    }

    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
}
