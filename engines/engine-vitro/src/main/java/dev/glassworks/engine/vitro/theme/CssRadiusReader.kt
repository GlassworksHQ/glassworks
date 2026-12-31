/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import java.util.Locale

/**
 * Reads a `border-radius` as a browser does (CSS Values 4), all of it: what makes one part invalid makes the whole value so.
 * A value can be right and still say something Vitro doesn't work out: [unread].
 */
internal class CssRadiusReader(
    value: String,
    private val em: Float,
    private val vw: Float = Float.NaN,
    private val vh: Float = Float.NaN,
) {
    private val css = ThemeResolver.stripCssComments(value).lowercase(Locale.ROOT)
    private var at = 0
    private var depth = 0
    private var tooDeep = false
    private var sawPercent = false

    /** The heights after a slash, or null when the widths apply down the sides too. */
    var heights: List<CssLength.Value>? = null
        private set

    /** A unit or function that only the browser reads. Says nothing when [read] gives null. */
    var unread = false
        private set

    /** What a part of a calculation comes to. */
    private enum class Kind { NUMBER, LENGTH, ANY }

    /** [amount] in px for a [Kind.LENGTH]; [percent] for a value that is a plain percentage. */
    private class Part(val kind: Kind, val amount: Float, val percent: Boolean = false)

    /** Its one to four values, each in px or `%`; null when it's invalid. */
    fun read(): List<CssLength.Value>? {
        // A name nothing sets: the property is as if it weren't there.
        if (CssVarCalls.contains(css)) return onlyTheBrowser()
        val out = values()
        // No theme nests its functions this deep.
        return if (tooDeep) onlyTheBrowser() else out
    }

    private fun onlyTheBrowser() = listOf(CssLength.Value(0f, "px")).also { unread = true }

    private fun values(): List<CssLength.Value>? {
        val across = set() ?: return null
        if (at < css.length) {
            // `8px / 4px`: the corners' heights.
            if (css[at++] != '/') return null
            heights = set() ?: return null
        }
        return across.takeIf { at == css.length }
    }

    private fun set(): List<CssLength.Value>? {
        val out = ArrayList<CssLength.Value>(4)
        space()
        while (at < css.length && css[at] != '/') {
            val function = css[at].isLetter()
            val p = (if (function) function() else number()) ?: return null
            // A bare number is no length, but for zero. A calculation's result is never below zero, a written one may not be.
            if (p.kind == Kind.NUMBER && (function || p.amount != 0f) || !function && p.amount < 0f || out.size == 4) return null
            out.add(CssLength.Value(if (p.amount.isNaN()) 0f else p.amount.coerceIn(0f, HUGE), if (p.percent) "%" else "px"))
            space()
        }
        return out.takeIf { it.isNotEmpty() }
    }

    /** All of it as one length in px, of either sign: NaN for one Vitro doesn't work out, null when it's no length. */
    private fun length(): Float? {
        space()
        if (at == css.length) return null
        val function = css[at].isLetter()
        val p = (if (function) function() else number()) ?: return if (tooDeep) Float.NaN else null
        space()
        if (sawPercent || at < css.length || p.kind == Kind.NUMBER && (function || p.amount != 0f)) return null
        return if (unread || p.amount.isInfinite()) Float.NaN else p.amount
    }

    private fun space(): Boolean {
        val from = at
        while (at < css.length && css[at].isWhitespace()) at++
        return at > from
    }

    private fun digits(): Int {
        val from = at
        while (at < css.length && css[at] in '0'..'9') at++
        return at - from
    }

    private fun word(): String {
        val from = at
        while (at < css.length && (css[at].isLetterOrDigit() || css[at] == '-' || css[at] == '_')) at++
        return css.substring(from, at)
    }

    /** `+12.5e1px`: a number and its unit, with nothing between them. */
    private fun number(): Part? {
        val from = at
        if (css[at] == '+' || css[at] == '-') at++
        val whole = digits()
        if (at + 1 < css.length && css[at] == '.' && css[at + 1] in '0'..'9') {
            at++
            digits()
        } else if (whole == 0) {
            return null
        }
        if (at < css.length && css[at] == 'e') {
            val e = at++
            if (at < css.length && (css[at] == '+' || css[at] == '-')) at++
            if (digits() == 0) at = e
        }
        val n = css.substring(from, at).toFloatOrNull() ?: return null
        if (at < css.length && css[at] == '%') {
            at++
            sawPercent = true
            return Part(Kind.LENGTH, n, percent = true)
        }
        return when (val unit = word()) {
            "" -> Part(Kind.NUMBER, n)
            "px" -> Part(Kind.LENGTH, n)
            // CSS Values 4 §6.2: 1in = 96px = 72pt = 6pc = 2.54cm, and 1Q is a quarter millimetre.
            "in" -> Part(Kind.LENGTH, n * 96f)
            "pt" -> Part(Kind.LENGTH, n * (96f / 72f))
            "pc" -> Part(Kind.LENGTH, n * 16f)
            "cm" -> Part(Kind.LENGTH, n * (96f / 2.54f))
            "mm" -> Part(Kind.LENGTH, n * (96f / 25.4f))
            "q" -> Part(Kind.LENGTH, n * (96f / 101.6f))
            "em" -> Part(Kind.LENGTH, n * em)
            "rem" -> Part(Kind.LENGTH, n * CssLength.HA_ROOT_FONT_PX)
            else -> viewportUnit(unit)?.let { basis ->
                if (vw.isFinite() && vh.isFinite()) Part(Kind.LENGTH, n * basis / 100f)
                else Part(Kind.LENGTH, n).also { if (n != 0f) unread = true }
            } ?: if (unit in UNITS) Part(Kind.LENGTH, n).also { if (n != 0f) unread = true } else null
        }
    }

    private fun viewportUnit(unit: String): Float? {
        val base = if (unit.length >= 3 && (unit[0] == 's' || unit[0] == 'l' || unit[0] == 'd')) unit.substring(1) else unit
        return when (base) {
            "vw", "vi" -> vw
            "vh", "vb" -> vh
            "vmin" -> minOf(vw, vh)
            "vmax" -> maxOf(vw, vh)
            else -> null
        }
    }

    private fun deeper(): Boolean = (++depth > DEEPEST).also { if (it) tooDeep = true }

    private fun function(): Part? {
        val name = word()
        if (at == css.length || css[at] != '(') return null
        at++
        if (deeper()) return null
        val out = when (name) {
            "calc" -> sum().also { space() }
            in SAME_KIND, in NUMBERS -> arguments(name)
            // What the page itself gives; its fallback can be anything.
            "env" -> { unread = true; skip(); Part(Kind.ANY, 0f) }
            else -> null
        } ?: return null
        depth--
        return out.takeIf { at < css.length && css[at++] == ')' }
    }

    /** `min()`, `max()`, `clamp()` (evaluated when every argument is a known non-percent value) and the other math functions. */
    private fun arguments(name: String): Part? {
        val eval = name == "min" || name == "max" || name == "clamp"
        if (!eval) unread = true
        space()
        if (name == "round") {
            val from = at
            val how = word()
            if (how in ROUNDINGS) { space(); if (at == css.length || css[at++] != ',') return null } else at = from
        }
        var kind = Kind.ANY
        var count = 0
        val vals = if (eval) ArrayList<Float>(3) else null
        var anyPercent = false
        while (true) {
            val p = sum() ?: return null
            if (kind != Kind.ANY && p.kind != Kind.ANY && p.kind != kind) return null
            if (p.kind != Kind.ANY) kind = p.kind
            if (p.percent) anyPercent = true
            vals?.add(p.amount)
            count++
            space()
            if (at == css.length || css[at] != ',') break
            at++
        }
        if (name == "clamp" && count != 3) return null
        if (name in NUMBERS) return Part(Kind.NUMBER, 1f).takeIf { name == "sign" || kind != Kind.LENGTH }
        if (eval && !unread && !anyPercent && vals != null && vals.all { it.isFinite() }) {
            val amount = when (name) {
                "min" -> vals.min()
                "max" -> vals.max()
                else -> maxOf(vals[0], minOf(vals[1], vals[2]))
            }
            return Part(kind, amount)
        }
        unread = true
        return Part(kind, 1f)
    }

    /** To the end of the function that [at] is in. */
    private fun skip() {
        var open = 0
        while (at < css.length && (css[at] != ')' || open > 0)) {
            if (css[at] == '(') open++ else if (css[at] == ')') open--
            at++
        }
    }

    /** `+` and `-` need a space on both sides, and the same kind: `8px+4px` and `1 + 4px` are invalid. */
    private fun sum(): Part? {
        var v = product() ?: return null
        while (true) {
            val before = at
            val spaced = space()
            if (at == css.length || css[at] != '+' && css[at] != '-') { at = before; return v }
            val sign = if (css[at++] == '+') 1f else -1f
            if (!spaced || !space()) return null
            val r = product() ?: return null
            if (v.kind != r.kind && v.kind != Kind.ANY && r.kind != Kind.ANY) return null
            // A percentage and a length: known only with the box, and by the browser.
            if (v.percent != r.percent) unread = true
            v = Part(if (v.kind == Kind.ANY) r.kind else v.kind, v.amount + sign * r.amount, v.percent && r.percent)
        }
    }

    /** One side of a `*` is a number, and what a `/` divides by. */
    private fun product(): Part? {
        var v = term() ?: return null
        while (true) {
            val before = at
            space()
            if (at == css.length || css[at] != '*' && css[at] != '/') { at = before; return v }
            val times = css[at++] == '*'
            val r = term() ?: return null
            v = when {
                r.kind != Kind.LENGTH -> Part(if (v.kind == Kind.NUMBER) r.kind else v.kind, if (times) v.amount * r.amount else v.amount / r.amount, v.percent)
                !times || v.kind == Kind.LENGTH -> return null
                else -> Part(Kind.LENGTH, v.amount * r.amount, r.percent)
            }
        }
    }

    private fun term(): Part? {
        space()
        if (at == css.length) return null
        val c = css[at]
        if (c == '(') {
            at++
            if (deeper()) return null
            val v = sum() ?: return null
            space()
            depth--
            return v.takeIf { at < css.length && css[at++] == ')' }
        }
        if (!c.isLetter()) return number()
        val from = at
        CONSTANTS[word()]?.let { return Part(Kind.NUMBER, it) }
        at = from
        return function()
    }

    companion object {
        private val KEYWORDS = setOf("inherit", "initial", "unset", "revert", "revert-layer")

        // A bad declaration drops out before the cascade. A var() still competes, even when substitution
        // will make the winner invalid and leave square corners.
        fun validDeclaration(value: String): Boolean =
            value.lowercase(Locale.ROOT) in KEYWORDS || CssRadiusReader(value, CssLength.HA_ROOT_FONT_PX).read() != null

        /** Padding takes the same nonnegative lengths and percentages, without a second list after a slash. */
        fun validPadding(name: String, value: String): Boolean {
            if (value.lowercase(Locale.ROOT) in KEYWORDS) return true
            val reader = CssRadiusReader(value, CssLength.HA_ROOT_FONT_PX)
            val parts = reader.read() ?: return false
            return reader.heights == null && (name == "padding" || parts.size == 1)
        }

        /** [value] as one length in px, an em being [em] px: written out or a `calc()`, of either sign. NaN for one only the browser works out, null for anything else. */
        fun length(value: String, em: Float, vw: Float = Float.NaN, vh: Float = Float.NaN): Float? =
            CssRadiusReader(value, em, vw, vh).length()

        /** Only a fixed radius common to both axes can use the usual round rectangle. */
        fun fixed(value: String, fontScale: Float): Float? {
            val reader = CssRadiusReader(value, CssLength.HA_ROOT_FONT_PX * fontScale)
            val across = reader.read() ?: return 0f
            val first = across.first()
            if (reader.unread || first.isPercent || across.any { it != first } || reader.heights?.any { it != first } == true) return null
            return first.amount
        }

        private const val DEEPEST = 32

        /** Corners shrink to their box: any length past the largest one is the same. */
        private const val HUGE = 1e6f

        /** The lengths of CSS that Vitro doesn't work out: of the viewport, a container or a font's measures. */
        private val UNITS = HashSet<String>().apply {
            for (u in listOf("vw", "vh", "vi", "vb", "vmin", "vmax")) for (size in listOf("", "s", "l", "d")) add(size + u)
            for (u in listOf("ex", "ch", "cap", "ic", "lh")) { add(u); add("r$u") }
            addAll(listOf("cqw", "cqh", "cqi", "cqb", "cqmin", "cqmax"))
        }
        private val SAME_KIND = setOf("min", "max", "clamp", "round", "mod", "rem", "abs", "hypot")
        private val NUMBERS = setOf("sign", "sqrt", "pow", "exp", "log", "sin", "cos", "tan")
        private val ROUNDINGS = setOf("nearest", "up", "down", "to-zero")
        private val CONSTANTS = mapOf("pi" to Math.PI.toFloat(), "e" to Math.E.toFloat(), "infinity" to Float.POSITIVE_INFINITY, "nan" to Float.NaN)
    }
}
