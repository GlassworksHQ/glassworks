/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import android.graphics.Color
import java.util.Locale
import kotlin.math.abs

/**
 * A CSS `text-shadow` as Vitro draws it (#5427): on `ha-card`, inherited by all its text, in a color of its own. Offsets and
 * blur are CSS px. [under] is the next one of a comma list, which lies under this one.
 */
data class CssTextShadow(val dx: Float, val dy: Float, val blur: Float, val color: Int, val under: CssTextShadow? = null) {
    /** This one and all under it, the top one first. */
    fun all(): List<CssTextShadow> = generateSequence(this) { it.under }.toList()

    companion object {
        val NONE = CssTextShadow(0f, 0f, 0f, Color.TRANSPARENT)

        private val LENGTH = Regex("""([+-]?(?:\d+(?:\.\d+)?|\.\d+))(px|em|rem)?""")
        /**
         * The most a shadow is moved or blurred, CSS px: past it, it's no shadow to read a text by. An `em` counts as the
         * checkers read it, of the card's usual 14 px. In a larger text one past it is drawn at it, and the others stay.
         */
        private const val MOST = 100f
        /** The most of them in a list: an outline takes four or eight, and each is the text drawn once more. */
        private const val MOST_SHADOWS = 8

        /**
         * [css] for text of [emPx] CSS px, without the shadows nobody sees; [NONE] for `none` or when that leaves none. Null
         * for what the browser has to draw: more than [MOST_SHADOWS], `currentcolor` (each word's own), a unit only the page
         * knows, or what an outer card would hand down (`inherit`). The checkers read it the same (`text-shadow-cases.json`).
         */
        fun read(css: String, emPx: Float): CssTextShadow? {
            val value = css.lowercase(Locale.ROOT).replace(SPACES, " ").trim(' ')
            if (value == "none" || value == "initial") return NONE
            // A non-breaking space is none in CSS, but one to what reads the color.
            if (value.any { it > '\u007f' }) return null
            val list = splitCss(value, ',')
            if (list.size > MOST_SHADOWS) return null
            val seen = list.map { one(it, emPx) ?: return null }.filter { it != NONE }
            return seen.foldRight(null as CssTextShadow?) { shadow, under -> shadow.copy(under = under) } ?: NONE
        }

        private fun one(value: String, emPx: Float): CssTextShadow? {
            val words = splitCss(value, ' ').filter { it.isNotEmpty() }
            val lengths = words.map { length(it, CssLength.HA_ROOT_FONT_PX) }
            val first = lengths.indexOfFirst { it != null }
            val count = lengths.count { it != null }
            // Two or three lengths side by side, and a color before or after them.
            if (first < 0 || count !in 2..3 || words.size != count + 1 || lengths.subList(first, first + count).any { it == null }) return null
            val color = CssColors.parse(words[lengths.indexOf(null)]) ?: return null
            val sizes = lengths.filterNotNull()
            if (sizes.any { abs(it) > MOST } || sizes.size == 3 && sizes[2] < 0f) return null
            val (dx, dy, blur) = words.mapNotNull { length(it, emPx)?.coerceIn(-MOST, MOST) } + 0f
            return if (color ushr 24 == 0) NONE else CssTextShadow(dx, dy, blur, color)
        }

        private val SPACES = Regex("""[ \t\r\n\u000c]+""")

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

        private val TEMPLATES = Regex("""\{%[\s\S]*?%\}|\{\{[\s\S]*?\}\}|\{#[\s\S]*?#\}""")
        private val CAST = Regex("""text-shadow\s*:(?!\s*(?:none|initial)\b)""", RegexOption.IGNORE_CASE)
        private val CARD_RULE = Regex("""(?:ha-card|:host)\s*\{[^{}]*\}""", RegexOption.IGNORE_CASE)
        private val APART = Regex("""(?:^|[\s;{])(?:text-shadow|opacity|visibility)\s*:""", RegexOption.IGNORE_CASE)

        /**
         * Whether a card with [styles] has a shadow and, inside it, a text apart: with a shadow of its own or none, faded or
         * hidden. The browser draws that card.
         */
        fun textApart(styles: Iterable<String>): Boolean {
            val css = styles.joinToString("\n").takeIf { "text-shadow" in it.lowercase(Locale.ROOT) }?.replace(TEMPLATES, "") ?: return false
            return CAST.containsMatchIn(css) && APART.containsMatchIn(css.replace(CARD_RULE, " "))
        }
    }
}
