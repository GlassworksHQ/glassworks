/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import java.util.Locale

/** One CSS `text-shadow` (#5427): its offsets and blur in CSS px. [color] null is `currentcolor`: each text's own. */
data class CssTextShadow(val dx: Float, val dy: Float, val blur: Float, val color: Int?) {
    /** What a text that inherits this has with [css] as its own: this still, when CSS drops [css]. */
    fun replacedBy(css: String, emPx: Float): CssTextShadow = read(css, emPx) ?: this

    companion object {
        /** `none`: a text inside a shadowed one can go without. */
        val NONE = CssTextShadow(0f, 0f, 0f, 0)

        private val LENGTH = Regex("""([+-]?(?:\d+(?:\.\d+)?|\.\d+))(px|em|rem)?""")
        private const val MOST_BLUR = 100f

        /**
         * [css] as one shadow for text of [emPx] CSS px, [NONE] for `none`. Null for what Vitro doesn't draw: several
         * shadows, a unit only the page knows, or a value CSS drops. The checkers read it the same (`text-shadow-cases.json`).
         */
        fun read(css: String, emPx: Float): CssTextShadow? {
            val value = css.trim().lowercase(Locale.ROOT)
            if (value == "none" || value == "initial") return NONE
            if (splitCss(value, ',').size > 1) return null
            val words = splitCss(value.replace(SPACES, " "), ' ').filter { it.isNotEmpty() }
            val lengths = words.map { length(it, emPx) }
            val first = lengths.indexOfFirst { it != null }
            val count = lengths.count { it != null }
            // Two or three lengths side by side, and at most one color before or after them.
            if (first < 0 || count !in 2..3 || words.size - count > 1 || lengths.subList(first, first + count).any { it == null }) return null
            val named = words.filterIndexed { i, _ -> lengths[i] == null }.firstOrNull()
            val color = if (named == null || named == "currentcolor") null else CssColors.parse(named) ?: return null
            val blur = if (count == 3) lengths[first + 2]!! else 0f
            if (blur < 0f || blur > MOST_BLUR) return null
            return CssTextShadow(lengths[first]!!, lengths[first + 1]!!, blur, color)
        }

        private val SPACES = Regex("""\s+""")

        private fun length(word: String, emPx: Float): Float? {
            val m = LENGTH.matchEntire(word) ?: return null
            val n = m.groupValues[1].toFloatOrNull() ?: return null
            return when (m.groupValues[2]) {
                "px" -> n
                "em" -> n * emPx
                "rem" -> n * CssLength.HA_ROOT_FONT_PX
                else -> if (n == 0f) 0f else null
            }
        }
    }
}
