/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import java.util.Locale

/**
 * The page environment a CSS media query reads: viewport width and height in CSS px, whether the primary pointer
 * hovers (`BrowserPointer.hover`), and whether the system prefers dark color schemes (`GeckoSystemStateListener`).
 */
internal class MediaEnv(
    val widthDp: Float,
    val heightDp: Float? = null,
    private val hover: () -> Boolean? = { null },
    private val dark: () -> Boolean? = { null },
) {
    constructor(widthDp: Float, heightDp: Float? = null, canHover: Boolean?, prefersDark: Boolean? = null) :
        this(widthDp, heightDp, { canHover }, { prefersDark })

    fun matches(query: String): Boolean? = MediaQuery.evaluate(query, widthDp, heightDp, hover, dark)
    fun holds(query: String): Boolean = matches(query) == true
}

/**
 * Evaluates the CSS Media Queries Level 4 subset Vitro supports across `card_mod`, theme `card-mod-card`, `screen`
 * visibility conditions, and `layout-card` `mediaquery`:
 * - `width` / `height` with `min-`/`max-`/exact syntax and range comparisons (`<`, `<=`, `>`, `>=`, `=`, reversed,
 *   and same-direction double-bounded intervals like `400px <= width <= 800px`) in `px`, `em`, `rem` (16 px initial
 *   font-size per MQ4 §1.3), or unitless `0`.
 * - `orientation: portrait | landscape` (square is portrait per MQ4 §4.3).
 * - `hover: hover | none` and boolean `(hover)` (MQ4 §7.2).
 * - `prefers-color-scheme: dark | light` (MQ5 §11.5).
 * - Optional `[only] screen and` / `[only] all and` prefix, `and` conjunctions, and comma-separated lists.
 *
 * Returns null for anything unrecognized or when a queried input is unavailable, so callers keep unrecognized queries
 * out of native styling and route them to HA's own page where needed. An empty query is false, as in HA.
 */
internal object MediaQuery {
    /** Browser initial font-size in CSS px; `em` and `rem` in `@media` always use this, never `html { font-size }`. */
    const val ROOT_EM_PX = 16f

    private const val LEN = """(?:(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)(?:px|em|rem)|0+(?:\.0+)?|\.0+)"""
    private val MEDIA_AND = Regex("""\s+and\s+""")
    private val TYPE_PREFIX = Regex("""^(?:only\s+)?(?:screen|all)$""")
    private val CLASSIC_SIZE = Regex("^\\(\\s*(?:(min|max)-)?(width|height)\\s*:\\s*(" + LEN + ")\\s*\\)$")
    private val RANGE_RIGHT = Regex("^\\(\\s*(width|height)\\s*(<=|>=|<|>|=)\\s*(" + LEN + ")\\s*\\)$")
    private val RANGE_LEFT = Regex("^\\(\\s*(" + LEN + ")\\s*(<=|>=|<|>|=)\\s*(width|height)\\s*\\)$")
    private val RANGE_BETWEEN = Regex("^\\(\\s*(" + LEN + ")\\s*(<=|<|>=|>)\\s*(width|height)\\s*(<=|<|>=|>)\\s*(" + LEN + ")\\s*\\)$")
    private val ORIENTATION = Regex("""^\(\s*orientation\s*:\s*(portrait|landscape)\s*\)$""")
    private val HOVER = Regex("""^\(\s*hover(?:\s*:\s*(hover|none))?\s*\)$""")
    private val COLOR_SCHEME = Regex("""^\(\s*prefers-color-scheme\s*:\s*(dark|light)\s*\)$""")

    fun evaluate(
        q: String,
        widthDp: Float,
        heightDp: Float?,
        canHover: Boolean? = null,
        prefersDark: Boolean? = null,
    ): Boolean? = evaluate(q, widthDp, heightDp, { canHover }, { prefersDark })

    fun evaluate(
        q: String,
        widthDp: Float,
        heightDp: Float?,
        hover: () -> Boolean?,
        dark: () -> Boolean?,
    ): Boolean? {
        if (q.isEmpty()) return false
        val each = q.lowercase(Locale.ROOT).split(',').map {
            evaluateOne(it.trim(), widthDp, heightDp, hover, dark)
        }
        return if (null in each) null else true in each
    }

    private fun evaluateOne(
        query: String,
        widthDp: Float,
        heightDp: Float?,
        hover: () -> Boolean?,
        dark: () -> Boolean?,
    ): Boolean? {
        val parts = query.split(MEDIA_AND).toMutableList()
        if (TYPE_PREFIX.matches(parts.first())) parts.removeAt(0)
        if (parts.isEmpty()) return null
        var ok = true
        for (part in parts) {
            val matched = evaluateCondition(part, widthDp, heightDp, hover, dark) ?: return null
            ok = ok && matched
        }
        return ok
    }

    private fun evaluateCondition(
        part: String,
        widthDp: Float,
        heightDp: Float?,
        hover: () -> Boolean?,
        dark: () -> Boolean?,
    ): Boolean? {
        CLASSIC_SIZE.matchEntire(part)?.let { m ->
            val (side, axis, raw) = m.destructured
            val at = axisValue(axis, widthDp, heightDp) ?: return null
            val v = lengthPx(raw) ?: return null
            return when (side) {
                "min" -> at >= v
                "max" -> at <= v
                else -> at == v
            }
        }
        RANGE_RIGHT.matchEntire(part)?.let { m ->
            val (axis, op, raw) = m.destructured
            val at = axisValue(axis, widthDp, heightDp) ?: return null
            val v = lengthPx(raw) ?: return null
            return compare(at, op, v)
        }
        RANGE_LEFT.matchEntire(part)?.let { m ->
            val (raw, op, axis) = m.destructured
            val at = axisValue(axis, widthDp, heightDp) ?: return null
            val v = lengthPx(raw) ?: return null
            return compare(v, op, at)
        }
        RANGE_BETWEEN.matchEntire(part)?.let { m ->
            val (raw1, op1, axis, op2, raw2) = m.destructured
            if (isLess(op1) != isLess(op2)) return null
            val at = axisValue(axis, widthDp, heightDp) ?: return null
            val v1 = lengthPx(raw1) ?: return null
            val v2 = lengthPx(raw2) ?: return null
            return compare(v1, op1, at) && compare(at, op2, v2)
        }
        ORIENTATION.matchEntire(part)?.let { m ->
            val h = heightDp ?: return null
            return m.groupValues[1] == if (h >= widthDp) "portrait" else "landscape"
        }
        HOVER.matchEntire(part)?.let { m ->
            val h = hover() ?: return null
            return if (m.groupValues[1] == "none") !h else h
        }
        COLOR_SCHEME.matchEntire(part)?.let { m ->
            val d = dark() ?: return null
            return if (m.groupValues[1] == "dark") d else !d
        }
        return null
    }

    private fun axisValue(axis: String, widthDp: Float, heightDp: Float?): Float? =
        if (axis == "width") widthDp else heightDp

    private fun lengthPx(raw: String): Float? = when {
        raw.endsWith("rem") -> raw.dropLast(3).toFloatOrNull()?.times(ROOT_EM_PX)
        raw.endsWith("em") -> raw.dropLast(2).toFloatOrNull()?.times(ROOT_EM_PX)
        raw.endsWith("px") -> raw.dropLast(2).toFloatOrNull()
        else -> raw.toFloatOrNull()?.takeIf { it == 0f }
    }?.takeIf { it.isFinite() }

    private fun isLess(op: String): Boolean = op == "<" || op == "<="

    private fun compare(a: Float, op: String, b: Float): Boolean = when (op) {
        "<" -> a < b
        "<=" -> a <= b
        ">" -> a > b
        ">=" -> a >= b
        else -> a == b
    }
}
