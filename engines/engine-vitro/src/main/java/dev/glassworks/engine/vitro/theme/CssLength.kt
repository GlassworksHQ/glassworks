/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import java.util.Locale

/**
 * Strict CSS length and box-shorthand parser (`px`, `em`, `rem`, `%`, and unitless `0`).
 *
 * Unlike [ThemeResolver.parseDimensionDp] (which accepts bare numbers as px and maps `em`/`rem` to 16 px for legacy
 * theme variables), this follows CSS Values & Units:
 * - Unitless numbers are valid only when zero (`0`, `0.0`, `+0`, `-0`).
 * - `rem` resolves against Home Assistant's root `html { font-size: 14px }` ([HA_ROOT_FONT_PX]).
 * - `em` resolves against the element's own font size (defaulting to HA's body font, `14px`).
 * - `%` resolves against the caller's containing-block dimension (for CSS `padding` and `margin`, always the
 *   containing block's width, even for top and bottom; for `height`, the containing block's height when definite).
 * - Negative lengths are rejected when [allowNegative] is false (e.g. `padding`, `height`).
 */
internal object CssLength {
    /** Home Assistant's root `html { font-size: 14px }` (`typography.globals.ts`). */
    const val HA_ROOT_FONT_PX = 14f

    data class Value(val amount: Float, val unit: String) {
        val isPercent: Boolean get() = unit == "%"

        fun toDp(percentBasisDp: Float = Float.NaN, emFontDp: Float = HA_ROOT_FONT_PX): Float = when (unit) {
            "px" -> amount
            "em" -> amount * emFontDp
            "rem" -> amount * HA_ROOT_FONT_PX
            "%" -> if (percentBasisDp.isNaN()) Float.NaN else amount * percentBasisDp / 100f
            else -> Float.NaN
        }
    }

    /** Four-sided CSS shorthand in CSS order (top, right, bottom, left). */
    data class Box(val top: Value, val right: Value, val bottom: Value, val left: Value) {
        val hasPercent: Boolean get() = top.isPercent || right.isPercent || bottom.isPercent || left.isPercent
        val hasVerticalPercent: Boolean get() = top.isPercent || bottom.isPercent
        val hasNegative: Boolean get() = top.amount < 0f || right.amount < 0f || bottom.amount < 0f || left.amount < 0f

        fun toDp(percentBasisDp: Float = Float.NaN, emFontDp: Float = HA_ROOT_FONT_PX): FloatArray? {
            val t = top.toDp(percentBasisDp, emFontDp)
            val r = right.toDp(percentBasisDp, emFontDp)
            val b = bottom.toDp(percentBasisDp, emFontDp)
            val l = left.toDp(percentBasisDp, emFontDp)
            if (t.isNaN() || r.isNaN() || b.isNaN() || l.isNaN()) return null
            return floatArrayOf(t, r, b, l)
        }
    }

    private val TOKEN = Regex("""^([+-]?(?:\d+(?:\.\d+)?|\.\d+))(px|em|rem|%)?$""", RegexOption.IGNORE_CASE)
    private val CALC_PRODUCT = Regex(
        """^calc\(\s*([+-]?(?:\d+(?:\.\d+)?|\.\d+))(px|em|rem|%)?\s*\*\s*([+-]?(?:\d+(?:\.\d+)?|\.\d+))(px|em|rem|%)?\s*\)$""",
        RegexOption.IGNORE_CASE,
    )
    private val SPACES = Regex("""\s+""")

    /**
     * CSS `font-size` in dp (positive `px`, `rem`, `em`, `%`, or a single `calc(len * num)` product as in HA's
     * `--ha-font-size-*` tokens): `rem` resolves against [HA_ROOT_FONT_PX] (`14px`) and `em`/`%` against
     * [parentFontDp] (also `14px` on `ha-card` under HA's default root/view styles). Invalid or non-positive values
     * return null.
     */
    fun parseFontSizeDp(raw: String?, parentFontDp: Float = HA_ROOT_FONT_PX): Float? {
        val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        CALC_PRODUCT.matchEntire(s)?.let { m ->
            val a = m.groupValues[1].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
            val ua = m.groupValues[2].lowercase(Locale.ROOT)
            val b = m.groupValues[3].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
            val ub = m.groupValues[4].lowercase(Locale.ROOT)
            // Exactly one operand carries a length/percent unit; the other is a unitless scale factor.
            val (len, unit, factor) = when {
                ua.isNotEmpty() && ub.isEmpty() -> Triple(a, ua, b)
                ua.isEmpty() && ub.isNotEmpty() -> Triple(b, ub, a)
                else -> return null
            }
            val dp = Value(len * factor, unit).toDp(percentBasisDp = parentFontDp, emFontDp = parentFontDp)
            return dp.takeIf { it > 0f && it.isFinite() }
        }
        return parse(s, allowNegative = false, allowPercent = true)
            ?.toDp(percentBasisDp = parentFontDp, emFontDp = parentFontDp)
            ?.takeIf { it > 0f && it.isFinite() }
    }

    fun parse(raw: String?, allowNegative: Boolean = false, allowPercent: Boolean = true): Value? {
        val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val m = TOKEN.matchEntire(s) ?: return null
        val amount = m.groupValues[1].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
        val unit = m.groupValues[2].lowercase(Locale.ROOT)
        if (unit.isEmpty() && amount != 0f) return null
        if (!allowNegative && amount < 0f) return null
        if (!allowPercent && unit == "%") return null
        val normalized = if (amount == 0f) 0f else amount
        return Value(normalized, unit.ifEmpty { "px" })
    }

    fun parseBox(raw: String?, allowNegative: Boolean = false, allowPercent: Boolean = true): Box? {
        val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parts = s.split(SPACES)
        if (parts.isEmpty() || parts.size > 4) return null
        val v = parts.map { parse(it, allowNegative = allowNegative, allowPercent = allowPercent) ?: return null }
        return when (v.size) {
            1 -> Box(v[0], v[0], v[0], v[0])
            2 -> Box(v[0], v[1], v[0], v[1])
            3 -> Box(v[0], v[1], v[2], v[1])
            else -> Box(v[0], v[1], v[2], v[3])
        }
    }

    /**
     * Parses a CSS shorthand and optional per-side longhands (`padding` / `margin`) into [EdgeInsetsDp].
     * Non-zero unitless numbers, percentages and negatives are rejected; `auto` maps to 0 when [allowAuto] is true.
     */
    fun parseEdgeInsets(
        shorthand: String?,
        top: String?,
        right: String?,
        bottom: String?,
        left: String?,
        emFontDp: Float = HA_ROOT_FONT_PX,
        allowAuto: Boolean = false,
    ): EdgeInsetsDp? {
        fun single(raw: String?): Float? {
            val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (allowAuto && s.equals("auto", ignoreCase = true)) return 0f
            return parse(s, allowNegative = false, allowPercent = false)?.toDp(emFontDp = emFontDp)
        }
        val base = shorthand?.let { raw ->
            val parts = raw.trim().split(SPACES).filter { it.isNotEmpty() }
            if (parts.isEmpty() || parts.size > 4) return@let null
            val vals = parts.map { single(it) ?: return@let null }
            when (vals.size) {
                1 -> EdgeInsetsDp(vals[0], vals[0], vals[0], vals[0])
                2 -> EdgeInsetsDp(vals[1], vals[0], vals[1], vals[0])
                3 -> EdgeInsetsDp(vals[1], vals[0], vals[1], vals[2])
                else -> EdgeInsetsDp(vals[3], vals[0], vals[1], vals[2])
            }
        }
        val t = single(top)
        val r = single(right)
        val b = single(bottom)
        val l = single(left)
        if (base == null && t == null && r == null && b == null && l == null) return null
        return EdgeInsetsDp(
            left = l ?: base?.left ?: 0f,
            top = t ?: base?.top ?: 0f,
            right = r ?: base?.right ?: 0f,
            bottom = b ?: base?.bottom ?: 0f,
        )
    }

    /** CSS 2.2 §8.3.1 vertical margin collapsing between two adjacent block margins. */
    fun collapsedMargin(a: Float, b: Float): Float = when {
        a >= 0f && b >= 0f -> maxOf(a, b)
        a < 0f && b < 0f -> minOf(a, b)
        else -> a + b
    }
}
