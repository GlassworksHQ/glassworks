/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * A CSS length that can follow the window: what [CssLength] reads, `vw` and `vh` (a hundredth of the whole window, whatever
 * the card's width), and `clamp()`, `min()` and `max()` of those. `calc()` isn't read.
 */
internal object CssFluidLength {
    private val WINDOW = Regex("""([+-]?(?:\d+(?:\.\d+)?|\.\d+))(vw|vh)""")
    private val FUNCTION = Regex("""(clamp|min|max)\((.*)\)""", RegexOption.DOT_MATCHES_ALL)

    /** [raw] in dp, with an em of [em] dp and a window of [windowWidth] by [windowHeight] dp; null when it isn't a length. */
    fun dp(
        raw: String,
        em: Float,
        windowWidth: Float,
        windowHeight: Float,
        onViewport: (() -> Unit)? = null,
    ): Float? {
        var usedViewport = false
        fun eval(text: String): Float? {
            val s = text.trim().lowercase(Locale.ROOT)
            FUNCTION.matchEntire(s)?.let { m ->
                val args = ThemeResolver.selectorList(m.groupValues[2]).map { eval(it) ?: return null }
                return when {
                    m.groupValues[1] == "min" -> args.minOrNull()
                    m.groupValues[1] == "max" -> args.maxOrNull()
                    args.size != 3 -> null
                    else -> max(args[0], min(args[1], args[2])) // The least wins over the most, as in CSS.
                }
            }
            WINDOW.matchEntire(s)?.let { m ->
                usedViewport = true
                return m.groupValues[1].toFloat() / 100f * if (m.groupValues[2] == "vw") windowWidth else windowHeight
            }
            return CssLength.parse(s, allowNegative = true)?.toDp(percentBasisDp = em, emFontDp = em)
        }
        return eval(raw)?.also { if (usedViewport) onViewport?.invoke() }
    }

    /** Whether [raw] is a length [dp] reads. */
    fun reads(raw: String): Boolean = dp(raw, 1f, 1f, 1f) != null
}
