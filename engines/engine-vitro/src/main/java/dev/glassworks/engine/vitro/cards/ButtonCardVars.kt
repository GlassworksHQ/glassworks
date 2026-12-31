/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.theme.CardModUnset
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.CssVariables
import java.util.Locale

/**
 * The variables in button-card's `styles:` lists. button-card puts each list on its element (`styleMap`, v7.1.1 `button-card.ts`
 * `_buttonContent` and `_getIconHtml`), over the rule its sheet has for it. So a line whose variable has neither a value nor a fallback
 * is `unset` there: an icon has the color of the text around it, not its state's, and its own width, not `size` (#4293).
 *
 * An element has the variables of the one around it: `ha-card`, `#container` (`grid`), then `#name`, `#state`, `#label` and each custom
 * field, or `#img-cell` and the icon or picture in it.
 */
internal object ButtonCardVars {
    /** An element's lines with their variables filled in, and the variables what's in it has. */
    class Level(val decls: Map<String, ButtonCardCss.Decl>, val vars: Lazy<Map<String, String>>)

    /** What `unset` is where [CardModUnset] leaves the keyword. Null: the value of the element around it, which no line gives. */
    private val UNSET: Map<String, String?> = buildMap {
        for (n in listOf("width", "height", "min-width", "min-height", "top", "right", "bottom", "left", "align-self", "justify-self")) put(n, "auto")
        for (n in listOf("max-width", "max-height")) put(n, "none")
        for (n in listOf("column-gap", "grid-column-gap", "grid-row-gap")) put(n, "0px")
        // Inherited, but `.ellipsis` has a `nowrap` that the element's own style goes over.
        put("white-space", "normal")
        for (n in listOf("text-transform", "font-style", "line-height")) put(n, null)
    }

    /**
     * Names button-card sets on its elements itself (`styles.ts`, `button-card.ts`), whose value Vitro may not know. Any other name
     * the page doesn't have is missing: what Mushroom or a tile sets on itself (`--icon-color`) isn't on a button-card.
     */
    private val SET_BY_BUTTON_CARD = Regex("(button-card|ha-ripple|md-ripple|wa-tooltip|iron-icon)-.+|mdc-icon-size|ha-icon-display")
    val mayBeSet: (String) -> Boolean = SET_BY_BUTTON_CARD::matches

    /** The custom properties among [decls]. `inherit` and `unset` leave a name what it is around the element. */
    fun own(decls: Map<String, ButtonCardCss.Decl>): Map<String, String> =
        decls.values.filter { it.name.startsWith("--") && it.value.lowercase(Locale.ROOT) !in KEPT }.associate { it.name.removePrefix("--") to it.value }

    /** [decls] on an element with [around]'s variables and [own] of its own: more than its list's for a picture, which has the icon's too. */
    fun level(decls: Map<String, ButtonCardCss.Decl>, around: Lazy<Map<String, String>>, own: Map<String, String> = own(decls)): Level {
        val vars = if (own.isEmpty()) around else lazy(LazyThreadSafetyMode.NONE) {
            CssVariables(around.value, CssVariables.cascade(around.value, own))
        }
        return Level(settled(decls, vars), vars)
    }

    private fun settled(decls: Map<String, ButtonCardCss.Decl>, vars: Lazy<Map<String, String>>): Map<String, ButtonCardCss.Decl> {
        if (decls.values.none { CssVarCalls.contains(it.value) }) return decls
        val out = LinkedHashMap<String, ButtonCardCss.Decl>()
        for ((key, d) in decls) {
            if (d.name.startsWith("--") || !CssVarCalls.contains(d.value)) { out[key] = d; continue }
            val name = d.name.lowercase(Locale.ROOT)
            val value = when (val v = CardModUnset.computed(name, d.value, vars.value, knowsAll = true, mayBeSet)) {
                // An inherited one. Color and size are asked for by name, for an element that has its own without a line.
                null -> if (name == "color") "inherit" else if (name == "font-size") "100%" else null
                "unset" -> if (name in UNSET) UNSET[name] else v
                else -> v
            }
            if (value != null) out[key] = d.copy(value = value)
        }
        return out
    }

    /** The declaration of [names], a shorthand and its longhand in any spelling, that counts: an important one, then the last. */
    fun winner(decls: Map<String, ButtonCardCss.Decl>, vararg names: String): ButtonCardCss.Decl? =
        decls.values.filter { it.name in names }.let { all -> all.lastOrNull { it.important } ?: all.lastOrNull() }

    private val KEPT = setOf("inherit", "unset", "revert", "revert-layer")
}
