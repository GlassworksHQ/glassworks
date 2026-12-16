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
}

/** Fold calc() once during the cascade. Measurement only supplies the missing percentage base. */
internal class MarkdownCalc(expression: String, private val em: Float) {
    private val tokens = TOKEN.findAll(expression).map { it.value }.toList()
    private var pos = 0

    private fun term(): CssLen? {
        val t = tokens.getOrNull(pos++) ?: return null
        if (t == "(") {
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
        val TOKEN = Regex("""[()*/+]|-(?=\s)|[+-]?(?:\d+\.?\d*|\.\d+)(?:px|em|rem|%|pt)?""")
    }
}
