/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.theme.splitCss
import java.util.Locale

/**
 * What a card-mod rule on the digital clock's date asks for that Vitro doesn't draw ([VitroSupport.CLOCK_DATE_UNDRAWN]).
 * The site's checker and the audit script read the same table, and `clock-date-style-cases.json` holds all three to it.
 * Each text is read once from start to end, so a long one takes no more than its length.
 */
internal object ClockDateStyles {
    private const val CONTAINER = ".date-container"
    private const val MARQUEE = "ha-marquee-text"
    private val PARTS = setOf(CONTAINER, ".date", ".date-line")
    private val SPACES = Regex("""\s+""")
    private val WIDE = setOf("initial", "unset", "revert", "revert-layer", "inherit")
    private val NO_WIDTH = setOf("0", "0px")
    private val NONE = NO_WIDTH + "auto"

    /** A length's sign, number and unit. */
    private val LENGTH = Regex("""(?<![\w.])(-?)(\d+(?:\.\d+)?|\.\d+)([a-z]+|%)?""")
    private val FUNCTION = Regex("""(?<![\w-])([a-z][\w-]*)\(""")

    /** The units `MdCascade.length` reads for the date's own margin, and `CssLength.parse` for the card's. */
    private val DATE_UNITS = setOf("px", "em", "rem", "pt")
    private val CARD_UNITS = setOf("px", "em", "rem")

    /** HA's marquee keeps a line whole and cuts it at its box, whatever these say. */
    private val NO_EFFECT = setOf("white-space", "text-overflow")

    /**
     * The part of the date [selector] styles, by its last compound; null when it styles something else. A date class in an
     * `:is()` or a `:where()` counts, whatever else is in it, and so does a selector with an escape, which isn't read here.
     */
    fun part(selector: String): String? {
        val s = selector.trim()
        if ('\\' in s) return ".date"
        var found: String? = null
        var depth = 0
        var picks = false
        var starts = true
        var i = 0
        while (i < s.length) {
            val c = s[i]
            var next = i + 1
            when {
                c == '"' || c == '\'' -> next = s.indexOf(c, next).let { if (it < 0) s.length else it + 1 }
                c == '(' || c == '[' -> if (depth++ == 0) picks = s.startsWith(":is", i - 3, true) || s.startsWith(":where", i - 6, true)
                c == ')' || c == ']' -> depth = maxOf(depth - 1, 0)
                depth > 0 && !(picks && c == '.') -> Unit
                c.isWhitespace() || c == '>' || c == '+' || c == '~' -> found = null
                c == '.' || starts && isName(c) -> {
                    while (next < s.length && isName(s[next])) next++
                    val name = s.substring(i, next)
                    if (name in PARTS) found = name else if (name.equals(MARQUEE, ignoreCase = true)) found = MARQUEE
                }
            }
            starts = depth == 0 && (c.isWhitespace() || c == '>' || c == '+' || c == '~')
            i = next
        }
        return found
    }

    private fun isName(c: Char) = c.isLetterOrDigit() || c == '-' || c == '_'

    /**
     * Whether the clock leaves out its card's own margin [value]: `CssLength.parseEdgeInsets` takes no length below zero, no
     * share of the page or the width, and no function, and drops the whole value for one.
     */
    fun marginUndrawn(value: String): Boolean {
        if (FUNCTION.containsMatchIn(value)) return true
        val lengths = LENGTH.findAll(value).toList()
        if (lengths.none { isSome(it) }) return false
        return lengths.any { it.groupValues[1].isNotEmpty() && isSome(it) || it.groupValues[3].let { unit -> unit.isNotEmpty() && unit !in CARD_UNITS } }
    }

    private fun isSome(length: MatchResult) = length.groupValues[2].any { it in '1'..'9' }

    /** Whether [undrawn] answers for [name], so the clock's general checks don't. */
    fun settles(name: String): Boolean = name in VitroSupport.CLOCK_DATE_UNDRAWN || name in NO_EFFECT

    /** Whether [name] is a border that shows nothing, as [rule] itself gives it no width. A style alone is 3 px wide. */
    fun hasNoWidth(name: String, value: String, rule: List<Pair<String, String>>): Boolean = when {
        !name.startsWith("border") -> false
        !name.endsWith("-style") -> value.trim().lowercase(Locale.ROOT).split(SPACES).any { it in NO_WIDTH }
        else -> rule.any { (n, v) -> (n == "border-width" || n == name.removeSuffix("style") + "width") && v.trim().lowercase(Locale.ROOT).split(SPACES).all { it in NO_WIDTH } }
    }

    /** [checkable]: [rawValue] has no `var()` and no template, whose length nobody knows here. */
    fun undrawn(part: String, name: String, rawValue: String, checkable: Boolean): Boolean {
        val harmless = VitroSupport.CLOCK_DATE_UNDRAWN[name] ?: return false
        val value = rawValue.trim().lowercase(Locale.ROOT).replace(SPACES, " ")
        val words = splitCss(value, ' ')
        if (words.all { it in harmless } || value in WIDE) return false
        if (part != CONTAINER) return true
        // The container's top is drawn. With a shorthand, the other sides have to be none.
        val top = when (name) {
            "margin-top", "margin-block-start" -> value
            // `margin: 12px 0` sets the bottom too.
            "margin", "margin-block" -> words.first().takeIf { words.size > (if (name == "margin") 2 else 1) && words.drop(1).all { side -> side in NONE } }
            else -> null
        } ?: return true
        return checkable && (FUNCTION.findAll(top).any { it.groupValues[1] != "calc" } ||
            LENGTH.findAll(top).any { isSome(it) && it.groupValues[3].isNotEmpty() && it.groupValues[3] !in DATE_UNITS })
    }
}
