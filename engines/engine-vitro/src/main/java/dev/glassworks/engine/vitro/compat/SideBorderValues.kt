/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.cards.CssSelector
import dev.glassworks.engine.vitro.theme.CssColors

/**
 * Whether Vitro reads the width and the color in a declaration of one side's border ([VitroSupport.CARD_SIDE_BORDER_PROPERTIES]).
 * With `calc(2px + 2px)` or `4vw` it would draw another width than the browser. The site's checker (vitroSideBorders.ts) and
 * audit_vitro_dashboard.py have the same rule.
 */
internal object SideBorderValues {
    const val PROBLEM = "isn't drawn natively (a width or a color Vitro can't read)"

    private val SPACES = Regex("""\s+""")
    private val WIDTH = Regex("""thin|medium|thick|0*\.?0+|\d*\.?\d+(?:px|r?em)""")
    private val STYLES = setOf("solid", "none", "hidden")

    /** Keywords that leave a whole side without a border. */
    private val NO_BORDER = setOf("initial", "unset", "inherit", "revert", "revert-layer")

    fun readable(name: String, value: String): Boolean {
        val words = CssSelector.splitTopLevel(value.replace(SPACES, "\u0020"), ' ').filter { it.isNotBlank() }.map { it.trim() }
        return when {
            name.endsWith("-style") -> true
            name.endsWith("-width") -> words.all(WIDTH::matches)
            name.endsWith("-color") -> words.all(::color)
            else -> value in NO_BORDER || words.all { it in STYLES || WIDTH.matches(it) || color(it) }
        }
    }

    private fun color(word: String) = word == "currentcolor" || CssColors.parse(word) != null
}
