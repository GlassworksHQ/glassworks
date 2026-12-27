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

/** Fold calc() once during the cascade. Measurement only supplies the missing percentage base. */
internal class MarkdownCalc(expression: String, private val em: Float) {
    private val tokens = tokenize(expression)
    private var pos = 0

    private fun term(): CssLen? {
        val t = tokens.getOrNull(pos++) ?: return null
        if (t == "(" || t == "calc(") {
            val v = sum() ?: return null
            if (tokens.getOrNull(pos++) != ")") return null
            return v
        }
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
        val TOKEN = Regex("""calc\(|[()*/+]|-(?=\s)|[+-]?(?:\d+\.?\d*|\.\d+)(?:px|em|rem|%|pt)?""")

        /** Only CSS whitespace may separate tokens. Skipping an unknown unit would turn 2vw into 2. */
        fun tokenize(expression: String): List<String> {
            val result = ArrayList<String>()
            var at = 0
            while (at < expression.length) {
                if (expression[at] in " \t\r\n\u000c") {
                    at++
                    continue
                }
                val token = TOKEN.matchAt(expression, at) ?: return emptyList()
                result.add(token.value)
                at = token.range.last + 1
            }
            return result
        }
    }
}
