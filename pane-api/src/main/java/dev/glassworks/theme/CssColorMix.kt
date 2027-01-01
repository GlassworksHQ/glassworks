/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.theme

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

/**
 * `color-mix(in <space> [<way> hue], <color> [<%>], <color> [<%>])` (CSS Color 5) as Gecko works it out, checked against
 * its own values (css-color-mix-cases.json): `srgb`, `srgb-linear`, `oklab`, `oklch`, `hsl` and `hwb`, one mix inside
 * another too. Null for anything else: another space, `currentcolor`, or a form only the newest browsers take.
 */
object CssColorMix {
    /** A color on its way: sRGB from 0 to 1, or past that until it's drawn, and its opacity. */
    class Mixed(val r: Double, val g: Double, val b: Double, val a: Double) {
        /** Gecko clips what lies outside sRGB. */
        fun argb(): Int = (byte(a) shl 24) or (byte(r) shl 16) or (byte(g) shl 8) or byte(b)
        /** Numbers of 300 digits can leave none behind, and then there's nothing to draw. */
        val isColor: Boolean get() = r.isFinite() && g.isFinite() && b.isFinite() && a.isFinite()
        private fun byte(v: Double) = (v.coerceIn(0.0, 1.0) * 255.0).roundToInt()
    }

    /** How a mix is made; [way] is null but where a hue is mixed. */
    class How(val space: Space, val way: Way?)

    enum class Way { SHORTER, LONGER, INCREASING, DECREASING }

    enum class Space(val css: String, /** Which of its three numbers is the hue, or -1. */ val hue: Int) {
        SRGB("srgb", -1), LINEAR("srgb-linear", -1), OKLAB("oklab", -1), OKLCH("oklch", 2), HSL("hsl", 0), HWB("hwb", 0);

        fun of(c: Mixed): DoubleArray = when (this) {
            SRGB -> doubleArrayOf(c.r, c.g, c.b)
            LINEAR -> doubleArrayOf(linear(c.r), linear(c.g), linear(c.b))
            OKLAB -> oklab(c)
            OKLCH -> oklab(c).let { (l, a, b) ->
                val chroma = hypot(a, b)
                doubleArrayOf(l, chroma, if (chroma < NO_CHROMA) Double.NaN else turn(atan2(b, a) * 180.0 / PI))
            }
            HSL -> hsl(c)
            HWB -> doubleArrayOf(hsl(c)[0], min(c.r, min(c.g, c.b)), 1 - max(c.r, max(c.g, c.b)))
        }

        fun back(v: DoubleArray, a: Double): Mixed = when (this) {
            SRGB -> Mixed(v[0], v[1], v[2], a)
            LINEAR -> Mixed(gamma(v[0]), gamma(v[1]), gamma(v[2]), a)
            OKLAB -> fromOklab(v[0], v[1], v[2], a)
            OKLCH -> (v[2].orZero() * PI / 180.0).let { h -> fromOklab(v[0], v[1] * cos(h), v[1] * sin(h), a) }
            HSL -> fromHsl(v[0].orZero(), v[1], v[2], a)
            HWB -> if (v[1] + v[2] >= 1) (v[1] / (v[1] + v[2])).let { Mixed(it, it, it, a) } else {
                val c = fromHsl(v[0].orZero(), 1.0, 0.5, 1.0)
                val left = 1 - v[1] - v[2]
                Mixed(c.r * left + v[1], c.g * left + v[1], c.b * left + v[1], a)
            }
        }
    }

    /** Mixes by their text: a theme names the same few in many places. Null isn't kept. */
    private val known = ConcurrentHashMap<String, Int>()
    private const val KEPT = 256

    /** [s], trimmed and in lower case, as ARGB, or null. */
    fun parse(s: String): Int? {
        known[s]?.let { return it }
        val argb = read(s, 0, NO_FROM)?.argb() ?: return null
        if (known.size >= KEPT) known.clear()
        known[s] = argb
        return argb
    }

    /** A theme's color [s], trimmed and in lower case, on its way: not clipped yet. [from] resolves relative colors (`from ...`). */
    fun unclipped(s: String, from: (String) -> Mixed? = NO_FROM): Mixed? = read(s, 0, from)?.takeIf { it.isColor }

    private val NO_FROM: (String) -> Mixed? = { null }

    private fun read(s: String, depth: Int, from: (String) -> Mixed?): Mixed? {
        if (!s.startsWith(START)) return from(s) ?: CssColors.parse(s)?.let(::of)
        if (depth > DEEPEST || !s.endsWith(')')) return null
        val parts = commas(s.substring(START.length, s.length - 1)) ?: return null
        if (parts.size != 3) return null
        val how = how(parts[0]) ?: return null
        val (one, first) = share(parts[1]) ?: return null
        val (two, second) = share(parts[2]) ?: return null
        return mix(how, read(one, depth + 1, from) ?: return null, first, read(two, depth + 1, from) ?: return null, second)
    }

    fun of(argb: Int) = Mixed((argb shr 16 and 255) / 255.0, (argb shr 8 and 255) / 255.0, (argb and 255) / 255.0, (argb ushr 24) / 255.0)

    /** `in oklch longer hue`. */
    fun how(text: String): How? {
        val words = text.split(' ', '\t', '\n', '\r', '\u000c').filter { it.isNotEmpty() }
        if (words.size != 2 && words.size != 4 || words[0] != "in") return null
        val space = Space.entries.firstOrNull { it.css == words[1] } ?: return null
        if (space.hue < 0) return if (words.size == 2) How(space, null) else null
        val way = if (words.size == 2) Way.SHORTER else Way.entries.firstOrNull { it.name.equals(words[2], ignoreCase = true) && words[3] == "hue" }
        return way?.let { How(space, it) }
    }

    /** A color and its share in percent, before or after it: null where it has none. Null for what's neither. */
    private fun share(text: String): Pair<String, Double?>? {
        val s = CssColor4.trimCss(text)
        LAST.matchEntire(s)?.let { m -> return percent(m.groupValues[2])?.let { CssColor4.trimCss(m.groupValues[1]) to it } }
        FIRST.matchEntire(s)?.let { m -> return percent(m.groupValues[1])?.let { m.groupValues[2] to it } }
        return if (s.isEmpty()) null else s to null
    }

    private fun percent(text: String): Double? = text.toDoubleOrNull()?.takeIf { it in 0.0..100.0 }

    /** [first] and [second]: the shares, null for one that isn't there. Less than 100 together leaves the rest see-through. */
    fun mix(how: How, one: Mixed, first: Double?, two: Mixed, second: Double?): Mixed? {
        val p1 = first ?: if (second == null) 50.0 else 100.0 - second
        val p2 = second ?: 100.0 - p1
        val all = p1 + p2
        if (all <= 0) return null
        val s1 = p1 / all
        val s2 = p2 / all
        val x = how.space.of(one)
        val y = how.space.of(two)
        how.way?.let { hues(it, x, y, how.space.hue) }
        val a = one.a * s1 + two.a * s2
        val out = DoubleArray(3) { i ->
            if (i == how.space.hue) x[i] * s1 + y[i] * s2 else if (a == 0.0) 0.0 else (x[i] * one.a * s1 + y[i] * two.a * s2) / a
        }
        return how.space.back(out, a * min(1.0, all / 100.0))
    }

    /** A gray has no hue and takes the other's; then the two are turned to lie the [way] asked for apart. */
    private fun hues(way: Way, x: DoubleArray, y: DoubleArray, i: Int) {
        if (x[i].isNaN()) x[i] = y[i]
        if (y[i].isNaN()) y[i] = x[i]
        val d = y[i] - x[i]
        when (way) {
            Way.SHORTER -> if (d > 180) y[i] -= 360.0 else if (d < -180) y[i] += 360.0
            Way.LONGER -> if (d > 0 && d < 180) y[i] -= 360.0 else if (d > -180 && d <= 0) y[i] += 360.0
            Way.INCREASING -> if (d < 0) y[i] += 360.0
            Way.DECREASING -> if (d > 0) y[i] -= 360.0
        }
    }

    /** [text]'s parts between the commas that stand in no brackets of their own. Null for brackets that don't match. */
    private fun commas(text: String): List<String>? {
        val out = ArrayList<String>(3)
        var depth = 0
        var from = 0
        for ((i, c) in text.withIndex()) when (c) {
            '(' -> depth++
            ')' -> if (--depth < 0) return null
            ',' -> if (depth == 0) { out += text.substring(from, i); from = i + 1 }
        }
        return if (depth == 0) out.apply { add(text.substring(from)) } else null
    }

    // ---- between the spaces, each number as CSS Color 4 has it

    private fun Double.orZero() = if (isNaN()) 0.0 else this
    private fun turn(degrees: Double) = ((degrees % 360.0) + 360.0) % 360.0
    private fun linear(v: Double) = if (abs(v) <= 0.04045) v / 12.92 else sign(v) * ((abs(v) + 0.055) / 1.055).pow(2.4)
    private fun gamma(v: Double) = if (abs(v) <= 0.0031308) v * 12.92 else sign(v) * (1.055 * abs(v).pow(1 / 2.4) - 0.055)

    private fun oklab(c: Mixed): DoubleArray {
        val r = linear(c.r)
        val g = linear(c.g)
        val b = linear(c.b)
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        return doubleArrayOf(
            // No lighter than white, whatever a color made from another is.
            (0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s).coerceIn(0.0, 1.0),
            1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
        )
    }

    private fun fromOklab(lightness: Double, a: Double, b: Double, alpha: Double): Mixed {
        val l = (lightness + 0.3963377774 * a + 0.2158037573 * b).pow(3)
        val m = (lightness - 0.1055613458 * a - 0.0638541728 * b).pow(3)
        val s = (lightness - 0.0894841775 * a - 1.2914855480 * b).pow(3)
        return Mixed(
            gamma(4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s),
            gamma(-1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s),
            gamma(-0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s),
            alpha,
        )
    }

    private fun hsl(c: Mixed): DoubleArray {
        val high = max(c.r, max(c.g, c.b))
        val low = min(c.r, min(c.g, c.b))
        val d = high - low
        val light = (high + low) / 2
        if (d < 1e-9) return doubleArrayOf(Double.NaN, 0.0, light)
        val sixth = when (high) {
            c.r -> (c.g - c.b) / d
            c.g -> (c.b - c.r) / d + 2
            else -> (c.r - c.g) / d + 4
        }
        return doubleArrayOf(turn(sixth * 60), d / (1 - abs(2 * light - 1)), light)
    }

    private fun fromHsl(hue: Double, saturation: Double, light: Double, alpha: Double): Mixed {
        val a = saturation * min(light, 1 - light)
        fun channel(n: Int): Double { val k = (n + turn(hue) / 30) % 12; return light - a * max(-1.0, min(k - 3, min(9 - k, 1.0))) }
        return Mixed(channel(0), channel(8), channel(4), alpha)
    }

    const val START = "color-mix("

    /** Less chroma than this is a gray's rounding: it has no hue. */
    private const val NO_CHROMA = 4e-5
    private const val DEEPEST = 4
    private const val NUMBER = """\+?(?:[0-9]{1,6}(?:\.[0-9]{1,6})?|\.[0-9]{1,6})"""

    // A theme can write a mix over several lines.
    private val LAST = Regex("^(.*(?:[ \t\n\r\u000c]|\\)))($NUMBER)%$", RegexOption.DOT_MATCHES_ALL)
    private val FIRST = Regex("^($NUMBER)%[ \t\n\r\u000c]+(.*)$", RegexOption.DOT_MATCHES_ALL)
}
