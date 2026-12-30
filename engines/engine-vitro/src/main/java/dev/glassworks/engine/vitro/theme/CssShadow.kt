/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import java.util.Locale

/** One layer of a CSS `box-shadow`: two to four [lengths] in CSS px, its [color] (null: the text's), and whether it's `inset`. */
internal class CssShadow private constructor(val lengths: List<Float>, val color: Int?, val inset: Boolean) {
    /**
     * What a `box-shadow` is to Vitro: one it draws, one that only a browser works out (a viewport length, `oklch()`), or one no
     * browser takes: the declaration is dropped, as if it weren't there. The site's `shadowKind` and audit_vitro_dashboard.py's
     * `shadow_kind` say the same (box-shadow-cases.json).
     */
    enum class Kind { READ, BROWSER, INVALID }

    companion object {
        /** [css]'s kind. What a variable stands for shows only on the page: it counts as read. */
        fun kind(css: String): Kind = if (CssVarCalls.contains(css)) Kind.READ else parse(css, CssLength.HA_ROOT_FONT_PX).first

        /** The layers of [css], an em being [em] px (NaN: not known); null when it isn't one Vitro reads. */
        fun read(css: String?, em: Float = CssLength.HA_ROOT_FONT_PX): List<CssShadow>? = parse(css.orEmpty(), em).second

        private fun parse(css: String, em: Float): Pair<Kind, List<CssShadow>?> {
            val value = ThemeResolver.stripCssComments(css).trim().lowercase(Locale.ROOT)
            if (value in NONE) return Kind.READ to emptyList()
            if (value.endsWith(',')) return Kind.INVALID to null
            var kind = Kind.READ
            val layers = ThemeResolver.splitTopLevelCommas(value).map { layer(it, em) { k -> kind = maxOf(kind, k) } }
            return kind to if (kind == Kind.READ) layers.filterNotNull() else null
        }

        /** One layer, or null with the reason to [not]: the lengths stand together, the color and `inset` before or after them. */
        private fun layer(css: String, em: Float, not: (Kind) -> Unit): CssShadow? {
            val words = ThemeResolver.splitTopLevelSpaces(css)
            val lengths = words.map { w -> CssRadiusReader.length(w, em) }
            val at = lengths.indices.filter { lengths[it] != null }
            val insets = words.count { it == "inset" }
            val color = words.filterIndexed { i, w -> lengths[i] == null && w != "inset" }
            if (at.size !in 2..4 || at.last() - at.first() != at.size - 1 || insets > 1 || color.size > 1) return null.also { not(Kind.INVALID) }
            val px = at.map { lengths[it]!! }.toMutableList()
            // A blur can't be below zero; a calculation that comes to less counts as zero.
            if (px.size > 2 && px[2] < 0f) if (words[at[2]][0].isLetter()) px[2] = 0f else return null.also { not(Kind.INVALID) }
            val own = color.firstOrNull()?.takeUnless { it == "currentcolor" }
            val argb = own?.let(CssColors::parse)
            if (own != null && argb == null) not(browsersColor(own))
            if (px.any { it.isNaN() }) not(Kind.BROWSER)
            return CssShadow(px, argb, insets > 0)
        }

        /** Of a color [CssColors] doesn't read: whether a browser does. */
        private fun browsersColor(color: String): Kind {
            val open = color.indexOf('(')
            if (open < 0) return if (color in SYSTEM) Kind.BROWSER else Kind.INVALID
            val inner = color.substring(open + 1).removeSuffix(")").trim()
            val parts = ThemeResolver.splitTopLevelCommas(inner).map { it.trim() }
            val takes = when (color.substring(0, open)) {
                "rgb", "rgba", "hsl", "hsla", "hwb" -> WORKED_OUT.containsMatchIn(inner)
                "lab", "lch", "oklab", "oklch" -> parts.size == 1 && inner.split(CHANNELS).size >= 3
                "color" -> inner.split(CHANNELS).size >= 4
                "light-dark" -> parts.size == 2 && parts.all(::isColor)
                "color-mix" -> parts.filterNot { it.startsWith("in ") }.let { c -> c.size >= 2 && c.all { isColor(it.replace(SHARE, "").trim()) } }
                "contrast-color", "attr", "env", "if" -> inner.isNotEmpty()
                else -> false
            }
            return if (takes) Kind.BROWSER else Kind.INVALID
        }

        private fun isColor(css: String) = css == "currentcolor" || CssColors.parse(css) != null || browsersColor(css) != Kind.INVALID

        private val NONE = setOf("", "none", "initial", "inherit", "unset", "revert", "revert-layer")
        private val WORKED_OUT = Regex("""^from\s|\b(?:calc|min|max|clamp|round|abs|env|attr)\(""")
        private val CHANNELS = Regex("""[\s/]+""")
        private val SHARE = Regex("""^\d+(?:\.\d+)?%\s+|\s+\d+(?:\.\d+)?%$""")
        private val SYSTEM = setOf(
            "canvas", "canvastext", "linktext", "visitedtext", "activetext", "buttonface", "buttontext", "buttonborder", "field", "fieldtext",
            "highlight", "highlighttext", "selecteditem", "selecteditemtext", "mark", "marktext", "graytext", "accentcolor", "accentcolortext",
        )

        private val EM = Regex("""(?<![\w.])([+-]?(?:\d+(?:\.\d+)?|\.\d+))em\b""", RegexOption.IGNORE_CASE)

        /** [css] with its ems worked out, for one whose own font size isn't HA's. */
        fun withoutEms(css: String, em: Float): String = EM.replace(css) { m -> "${m.groupValues[1].toFloat() * em}px" }
    }
}
