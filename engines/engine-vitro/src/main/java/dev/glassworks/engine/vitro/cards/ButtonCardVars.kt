/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.theme.CardModUnset
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.ThemeResolver
import java.util.Locale

/**
 * The variables in button-card's `styles:` lists for what's in the card (`name`, `icon`, `grid`, a custom field; the card's own are
 * [CustomButtonCardView]'s). button-card puts each list on its element (`styleMap`, v7.1.1 `button-card.ts` `_buttonContent` and
 * `_getIconHtml`), over the rule its sheet has for it. So one whose variable has neither a value nor a fallback is `unset` there: an
 * icon has the color of the text around it, not its state's, and its own width, not `size` (#4293).
 */
internal object ButtonCardVars {
    /** What `unset` is where [CardModUnset] leaves the keyword. Null: the value of the element around it, which no line gives. */
    private val UNSET: Map<String, String?> = buildMap {
        for (n in listOf("width", "height", "min-width", "min-height", "top", "right", "bottom", "left", "align-self", "justify-self")) put(n, "auto")
        for (n in listOf("max-width", "max-height")) put(n, "none")
        for (n in listOf("column-gap", "grid-column-gap", "grid-row-gap")) put(n, "0px")
        // Inherited, but `.ellipsis` has a `nowrap` that the element's own style goes over.
        put("white-space", "normal")
        for (n in listOf("text-transform", "font-style", "line-height")) put(n, null)
    }

    /** [decls] with their variables filled in: [page] has the card's and the page's, asked for only when one names a variable. */
    fun settled(decls: Map<String, ButtonCardCss.Decl>, page: () -> Map<String, String>): Map<String, ButtonCardCss.Decl> {
        if (decls.values.none { CssVarCalls.contains(it.value) }) return decls
        val around = page()
        val own = decls.values.filter { it.name.startsWith("--") }
        val scope = if (own.isEmpty()) around else around + own.associate { it.name.removePrefix("--") to ThemeResolver.resolveValue(it.value, around, 0) }
        val out = LinkedHashMap<String, ButtonCardCss.Decl>()
        for ((key, d) in decls) {
            if (d.name.startsWith("--") || !CssVarCalls.contains(d.value)) { out[key] = d; continue }
            val name = d.name.lowercase(Locale.ROOT)
            val value = when (val v = CardModUnset.computed(name, d.value, scope, knowsAll = true)) {
                // An inherited one. Color and size are asked for by name, for an element that has its own without a line.
                null -> if (name == "color") "inherit" else if (name == "font-size") "100%" else null
                "unset" -> if (name in UNSET) UNSET[name] else v
                else -> v
            }
            if (value != null) out[key] = d.copy(value = value)
        }
        return out
    }
}
