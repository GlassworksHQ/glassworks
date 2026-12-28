/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.CssFluidLength
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.ThemeResolver
import java.util.Locale

/**
 * card_mod on Mushroom's title card (#4012): the rules for its `ha-card` (which is `.header` too) and its two texts, and how
 * they weigh against Mushroom's own. Those are in an adopted style sheet, which comes after card-mod's `<style>`: a rule of
 * the same specificity loses to them unless it's `!important`. Read by the checker and by the card.
 */
internal object MushroomTitleCss {
    enum class Part { CARD, TITLE, SUBTITLE }

    /** One declaration of the dashboard's: [weight] is its selector's specificity. */
    class Decl(val part: Part, val weight: Int, val name: String, val value: String, val important: Boolean)

    private val SPACE = Regex("""\s+""")
    private val HOLDERS = mapOf(":host" to (0 to 10), "ha-card" to (1 to 1), ".header" to (1 to 10), "ha-card.header" to (1 to 11), "div" to (2 to 1))
    private val TARGETS = mapOf(
        "ha-card" to (Part.CARD to 1), ".header" to (Part.CARD to 10), "ha-card.header" to (Part.CARD to 11),
        ".title" to (Part.TITLE to 10), "h1" to (Part.TITLE to 1), "h1.title" to (Part.TITLE to 11),
        ".subtitle" to (Part.SUBTITLE to 10), "h2" to (Part.SUBTITLE to 1), "h2.subtitle" to (Part.SUBTITLE to 11),
    )

    /** What [selector] styles and its specificity, or null for one that isn't these parts' (or is only `:host`). */
    fun target(selector: String): Pair<Part, Int>? {
        val steps = selector.trim().split(SPACE)
        val (part, own) = TARGETS[steps.last()] ?: return null
        var level = -1
        var weight = own
        for (step in steps.dropLast(1)) {
            val (at, w) = HOLDERS[step] ?: return null
            if (at <= level || part == Part.CARD && at > 0) return null
            level = at
            weight += w
        }
        return part to weight
    }

    /** Mushroom's own declarations: `.header`'s, and the texts' (a margin and `white-space` from `.header div *`). */
    private fun ownWeight(part: Part, name: String): Int = when {
        part == Part.CARD -> if (name.startsWith("padding") || name.startsWith("background") || name == "box-shadow" || name == "text-align" ||
            name == "display" || name.startsWith("border") && !name.endsWith("radius")) 10 else -1
        name.startsWith("margin") || name == "white-space" -> 11
        name in TEXT -> if (name == "font-family") -1 else 10
        else -> -1
    }

    fun loses(d: Decl): Boolean = !d.important && d.weight <= ownWeight(d.part, d.name)

    private val TEXT = setOf("color", "font-family", "font-size", "font-weight", "line-height", "letter-spacing")
    private val NONE = setOf("none", "0", "0px", "transparent")

    /** Splits [css] into the declarations for the three parts and the rest of the sheet, which is checked as any card's. */
    fun split(css: String): Pair<List<Decl>, String> {
        val own = ArrayList<Decl>()
        val rest = StringBuilder()
        ThemeResolver.forEachRule(css) { selector, sheet, start, end ->
            val body = sheet.substring(start, end)
            val left = ArrayList<String>()
            for (raw in if (selector.startsWith("@")) listOf(selector) else ThemeResolver.selectorList(selector)) {
                val (part, weight) = target(raw) ?: run { left += raw; null } ?: continue
                val others = StringBuilder()
                for ((name, value, important) in ThemeResolver.cssRulesImportant("x{$body}").flatMap { it.second }) {
                    // The rest of the card's own rule (a margin, a position, a variable) works as on any card.
                    if (part == Part.CARD && ownWeight(part, name) < 0 && name != "gap" && name != "border-radius") {
                        others.append("$name:$value${if (important) " !important" else ""};")
                    } else own += Decl(part, weight, name, value, important)
                }
                if (others.isNotEmpty()) rest.append("ha-card{").append(others).append("}\n")
            }
            if (left.isNotEmpty()) rest.append(left.joinToString(",")).append('{').append(body).append("}\n")
        }
        return own to rest.toString()
    }

    /** Whether Vitro draws [d] as the browser does (or it does nothing there). */
    fun draws(d: Decl): Boolean {
        val value = d.value.lowercase(Locale.ROOT)
        if (loses(d)) return true
        if (d.part == Part.CARD) return when {
            d.name == "gap" || d.name == "border-radius" -> true // The card is a block, with nothing to round.
            // A share is of the card's width: the web view works it out.
            d.name.startsWith("padding") -> '%' !in value && (open(value) || value.split(SPACE).let { it.size <= 4 && it.all(CssFluidLength::reads) } || CssFluidLength.reads(value))
            d.name.startsWith("background") || d.name.startsWith("border") || d.name == "box-shadow" -> value in NONE
            else -> false
        }
        return when (d.name) {
            "color" -> open(value) || inherits(value) || CssColors.parse(value) != null
            "font-family" -> value !in RESETS
            "font-size" -> open(value) || CssFluidLength.reads(value)
            "line-height" -> open(value) || value == "normal" || value.toFloatOrNull() != null || CssFluidLength.reads(value)
            "letter-spacing" -> open(value) || value == "normal" || '%' !in value && CssFluidLength.reads(value)
            "font-weight" -> open(value) || value == "normal" || value == "bold" || value.toIntOrNull() in 1..1000
            "margin" -> value == "0" || value == "0px"
            else -> d.name in VitroSupport.BENIGN_PROPERTIES || value in VitroSupport.BENIGN_VALUES[d.name].orEmpty()
        }
    }

    /** Whether [value] gives a text its card's color or font: Home Assistant's primary text color, and its font. */
    fun inherits(value: String): Boolean = value.trim().lowercase(Locale.ROOT) in INHERITS

    private val INHERITS = setOf("inherit", "unset", "currentcolor")
    private val RESETS = setOf("initial", "revert", "revert-layer")

    /** A value only the card knows: from a variable or a template. */
    private fun open(value: String) = CssVarCalls.contains(value) || "__vitro_tpl__" in value
}
