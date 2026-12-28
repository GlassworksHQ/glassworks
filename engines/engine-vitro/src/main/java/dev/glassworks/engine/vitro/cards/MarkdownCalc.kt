/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/** A fixed CSS pixel term plus an optional percentage of the containing block. */
data class CssLen(val value: Float, val percentage: Float? = null) {
    val relative: Boolean get() = percentage != null

    internal fun pixelsAt(base: Float): Float = if (percentage == null) value else value + base * percentage / 100f

    // A size cannot be negative, but either term and intermediate calc() results can be.
    fun resolve(base: Float): Float = pixelsAt(base).coerceAtLeast(0f)

    /** Gecko lays out percentage widths in whole app units (60 per CSS px) before snapping to device pixels. */
    internal fun blockWidthPx(available: Int, dp: Float): Double {
        val percent = percentage ?: return value.coerceAtLeast(0f).toDouble() * dp
        val baseAu = Math.round(available * 60.0 / dp)
        // Match Gecko's CSS float arithmetic, including normalizing the percentage before multiplying.
        // For example 50% + 48px in 175 device px at 1.5x gives 6379 app units, just below 159.5 px.
        val css = value + (baseAu / 60f) * (percent / 100f)
        val widthAu = (css * 60f).toInt().coerceAtLeast(0)
        return widthAu * dp.toDouble() / 60
    }
}

/** Shared by literal lengths, calc() tokens and box declaration validation after lowercasing. */
internal const val MD_CSS_NUMBER = """[+-]?(?:[0-9]*\.)?[0-9]+(?:e[+-]?[0-9]+)?"""

/** Fold calc() once during the cascade. Measurement only supplies the missing percentage base. */
internal class MarkdownCalc(expression: String, private val em: Float, private val numbersOnly: Boolean = false) {
    private val tokens = tokenize(expression)
    private var pos = 0

    private fun term(): CssLen? {
        val t = tokens.getOrNull(pos++) ?: return null
        if (t == "(" || t == "calc(") {
            val v = sum() ?: return null
            if (tokens.getOrNull(pos++) != ")") return null
            return v
        }
        if (numbersOnly) return t.toFloatOrNull()?.let { CssLen(it) }
        if (t.endsWith('%')) return t.dropLast(1).toFloatOrNull()?.let { CssLen(0f, it) }
        return CssLen(t.toFloatOrNull() ?: MdCascade.length(t, em, 0f) ?: return null)
    }

    private fun CssLen.scaled(factor: Float) = CssLen(value * factor, percentage?.times(factor))

    private fun product(): CssLen? {
        var v = term() ?: return null
        while (tokens.getOrNull(pos) == "*" || tokens.getOrNull(pos) == "/") {
            val op = tokens[pos++]
            val r = term() ?: return null
            v = when {
                op == "/" -> if (r.relative || r.value == 0f) return null else v.scaled(1f / r.value)
                !r.relative -> v.scaled(r.value)
                !v.relative -> r.scaled(v.value)
                else -> return null
            }
        }
        return v
    }

    private fun sum(): CssLen? {
        var v = product() ?: return null
        while (tokens.getOrNull(pos) == "+" || tokens.getOrNull(pos) == "-") {
            val sign = if (tokens[pos++] == "+") 1f else -1f
            val r = product() ?: return null
            val pct = if (v.relative || r.relative) (v.percentage ?: 0f) + sign * (r.percentage ?: 0f) else null
            v = CssLen(v.value + sign * r.value, pct)
        }
        return v
    }

    fun parse(): CssLen? = sum()?.takeIf { pos == tokens.size }

    private companion object {
        const val MAX_NESTING = 32
        val TOKEN = Regex("""calc\(|[()*/]|""" + MD_CSS_NUMBER + """(?:px|em|rem|%|pt)?|[+]|-(?=\s)""")

        /** Only CSS whitespace may separate tokens. Skipping an unknown unit would turn 2vw into 2. */
        fun tokenize(expression: String): List<String> {
            val result = ArrayList<String>()
            // The caller stripped the outer calc(). Bound recursion before descending into any group.
            var depth = 1
            var at = 0
            while (at < expression.length) {
                if (expression[at] in " \t\r\n\u000c") {
                    at++
                    continue
                }
                val token = TOKEN.matchAt(expression, at) ?: return emptyList()
                when (token.value) {
                    "calc(", "(" -> if (++depth > MAX_NESTING) return emptyList()
                    ")" -> if (--depth < 1) return emptyList()
                }
                result.add(token.value)
                at = token.range.last + 1
            }
            return result
        }
    }
}

// Syntactically valid lengths can still lack a basis here (e.g. viewport or font metrics).
// Keep those declarations in the cascade even though Markdown cannot evaluate them.
private val boxDimension = Regex("""(""" + MD_CSS_NUMBER + """)(%|[a-z]+)?""")
private val lengthUnit = Regex("""px|r?(?:em|ex|ch|cap|ic|lh)|[sld]?v(?:w|h|i|b|min|max)|cq(?:w|h|i|b|min|max)|cm|mm|q|in|pt|pc""")

/** Check the entire shorthand before expanding it, so one bad side discards all sides. */
internal fun invalidBoxLength(name: String, raw: String): Boolean {
    val count = when (name) {
        "margin", "padding", "border-radius" -> 4
        "margin-inline", "margin-block", "padding-inline", "padding-block", "border-spacing" -> 2
        else -> if (name.startsWith("margin-") || name.startsWith("padding-")) 1 else return false
    }
    val value = raw.trim().lowercase()
    when (value) {
        "initial", "inherit", "unset", "revert", "revert-layer" -> return false
    }
    val margin = name.startsWith("margin")
    val groups = if (name == "border-radius") CssSelector.splitTopLevel(value, '/') else listOf(value)
    return groups.size > 2 || groups.any { group ->
        val sides = CssSelector.splitTopLevel(group, ' ').filter(String::isNotBlank)
        sides.size !in 1..count || sides.any { side ->
            when {
                margin && side == "auto" -> false
                name == "border-spacing" && '%' in side -> true
                side.startsWith("calc(") -> invalidCalculation(side)
                '(' in side -> false // Leave other CSS functions to the value reader.
                else -> {
                    val m = boxDimension.matchEntire(side) ?: return true
                    val n = m.groupValues[1].toFloatOrNull() ?: return true
                    val unit = m.groupValues[2]
                    !margin && n < 0f || if (unit.isEmpty()) n != 0f else unit != "%" && !lengthUnit.matches(unit)
                }
            }
        }
    }
}

private fun invalidCalculation(side: String): Boolean {
    if (!side.endsWith(')')) return true
    // The value reader handles nested calc(). Other CSS math functions need their own grammar.
    if (otherFunction.containsMatchIn(side)) return false
    val check = boxDimension.replace(side) { m ->
        val unit = m.groupValues[2]
        if (lengthUnit.matches(unit)) m.groupValues[1] + "px" else m.value
    }
    return MdCascade.length(check, 1f, 0f) == null
}

private val otherFunction = Regex("""\b(?!calc\()[a-z-]+\(""")
