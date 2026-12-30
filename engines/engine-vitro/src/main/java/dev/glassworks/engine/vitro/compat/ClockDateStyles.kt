/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.cards.CssSelector
import java.util.Locale

/**
 * What a card-mod rule on the digital clock's date asks for that Vitro doesn't draw ([VitroSupport.CLOCK_DATE_UNDRAWN]).
 * The site's checker and the audit script read the same table, and `clock-date-style-cases.json` holds all three to it.
 */
internal object ClockDateStyles {
    private val PART = Regex("""(?:^|[\s>+~])[^\s>+~]*(\.date-container|\.date-line|\.date(?![\w-])|ha-marquee-text)[^\s>+~]*$""")
    private val GROUP = Regex("""\([^()]*\)|\[[^\]]*]""")
    private val UNREAD_MARGIN = Regex("""(?:^|\s)(?:-[\d.]|[\d.]+%)""")
    private val SPACES = Regex("""\s+""")
    private val WIDE = setOf("initial", "unset", "revert", "revert-layer", "inherit")
    private val NONE = setOf("0", "0px", "auto")

    /** HA's marquee keeps a line whole and cuts it at its box, whatever these say. */
    private val NO_EFFECT = setOf("white-space", "text-overflow")

    /** The part of the date [selector] styles, or null when it styles something else. */
    fun part(selector: String): String? {
        var s = selector.trim()
        while (GROUP.containsMatchIn(s)) s = GROUP.replace(s, "")
        return PART.find(s)?.groupValues?.get(1)
    }

    /** Whether the clock leaves out its card's own margin [value]: one below zero or a share of the width (`CssLength.parseEdgeInsets`). */
    fun marginUndrawn(value: String): Boolean = UNREAD_MARGIN.containsMatchIn(value)

    /** Whether [undrawn] answers for [name], so the clock's general checks don't. */
    fun settles(name: String): Boolean = name in VitroSupport.CLOCK_DATE_UNDRAWN || name in NO_EFFECT

    fun undrawn(part: String, name: String, rawValue: String): Boolean {
        val harmless = VitroSupport.CLOCK_DATE_UNDRAWN[name] ?: return false
        val value = rawValue.trim().lowercase(Locale.ROOT).replace(SPACES, " ")
        val words = CssSelector.splitTopLevel(value, ' ')
        if (words.all { it in harmless } || value in WIDE) return false
        if (part != ".date-container") return true
        return when (name) {
            "margin-top", "margin-block-start" -> false
            // Its top is drawn: the other sides have to be none.
            "margin", "margin-block" -> words.drop(1).let { rest -> rest.isEmpty() || rest.any { it !in NONE } }
            else -> true
        }
    }
}
