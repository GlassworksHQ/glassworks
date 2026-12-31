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
 * An element has the variables of the one around it: the card's host (`--button-card-color` and the like), `ha-card`, `#container`
 * (`grid`), then `#name`, `#state`, `#label` and each custom field, or `#img-cell` and the icon or picture in it. The lock is beside
 * `ha-card`, in the host.
 *
 * A list with no variable in it, as most are, is handed back as it is: nothing is copied, and no variables are worked out.
 */
internal object ButtonCardVars {
    /** What `unset` is where [CardModUnset] leaves the keyword. */
    private val UNSET: Map<String, String> = buildMap {
        for (n in listOf("width", "height", "min-width", "min-height", "top", "right", "bottom", "left", "align-self", "justify-self")) put(n, "auto")
        for (n in listOf("max-width", "max-height")) put(n, "none")
        for (n in listOf("column-gap", "grid-column-gap", "grid-row-gap")) put(n, "0px")
        put("justify-content", "flex-start")
        put("justify-items", "stretch")
    }

    /** The properties an element takes from the one around it, and the first value of each, which `initial` asks for. */
    private val INHERITED: Map<String, String> = mapOf(
        "color" to "initial", "font-size" to "medium", "font-weight" to "normal", "font-family" to "initial", "font-style" to "normal",
        "letter-spacing" to "normal", "line-height" to "normal", "text-align" to "start", "text-transform" to "none", "white-space" to "normal",
    )

    /**
     * Names button-card sets on its elements itself (`styles.ts`, `button-card.ts`), whose value Vitro may not know. Any other name
     * the page doesn't have is missing: what Mushroom or a tile sets on itself (`--icon-color`) isn't on a button-card.
     */
    private val SET_BY_BUTTON_CARD = Regex("(button-card|ha-ripple|md-ripple|wa-tooltip|iron-icon)-.+|mdc-icon-size|ha-icon-display")
    val mayBeSet: (String) -> Boolean = SET_BY_BUTTON_CARD::matches

    /** The custom properties among [decls]. `inherit` and `unset` leave a name what it is around the element. */
    fun own(decls: Map<String, ButtonCardCss.Decl>): Map<String, String> {
        var out: LinkedHashMap<String, String>? = null
        for (d in decls.values) {
            if (!d.name.startsWith("--") || d.value.lowercase(Locale.ROOT) in KEPT) continue
            (out ?: LinkedHashMap<String, String>().also { out = it })[d.name.removePrefix("--")] = d.value
        }
        return out ?: emptyMap()
    }

    /** What an element with the list [decls] has, in [around]. */
    fun inside(decls: Map<String, ButtonCardCss.Decl>, around: Lazy<Map<String, String>>): Lazy<Map<String, String>> {
        val own = own(decls)
        return if (own.isEmpty()) around else lazy(LazyThreadSafetyMode.NONE) { CssVariables(around.value, CssVariables.cascade(around.value, own)) }
    }

    /** [decls] on an element that has [vars], filled in. [alignItems]: what `align-items` comes to there when nothing says it. */
    fun filled(decls: Map<String, ButtonCardCss.Decl>, vars: Lazy<Map<String, String>>, alignItems: String = "flex-start"): Map<String, ButtonCardCss.Decl> {
        if (!named(decls)) return decls
        val out = LinkedHashMap<String, ButtonCardCss.Decl>()
        for ((key, d) in decls) {
            if (d.name.startsWith("--") || !CssVarCalls.contains(d.value)) { out[key] = d; continue }
            val name = d.name.lowercase(Locale.ROOT)
            val v = CardModUnset.computed(name, d.value, vars.value, knowsAll = true, mayBeSet)
            val value = when (v?.lowercase(Locale.ROOT)) {
                null, "unset", "revert", "revert-layer" -> if (name in INHERITED) around(name) else if (name == "align-items") alignItems else UNSET[name] ?: v
                "inherit" -> if (name in INHERITED) around(name) else v
                "initial" -> INHERITED[name] ?: if (name == "align-items") alignItems else UNSET[name] ?: v
                else -> v
            }
            if (value != null) out[key] = d.copy(value = value)
        }
        return out
    }

    /** Whether a line of [decls] names a variable. */
    fun named(decls: Map<String, ButtonCardCss.Decl>): Boolean {
        for (d in decls.values) if (CssVarCalls.contains(d.value) && !d.name.startsWith("--")) return true
        return false
    }

    /**
     * The value around the element. Color and size are asked for by name, for one that has its own without a line, and `white-space` is
     * `normal` there, under the `nowrap` of `.ellipsis`. Null for the others: no line gives it too.
     */
    private fun around(name: String): String? = when (name) {
        "color" -> "inherit"
        "font-size" -> "100%"
        "white-space" -> "normal"
        else -> null
    }

    /** The declaration of [names], a shorthand and its longhand in any spelling, that counts: an important one, then the last. */
    fun winner(decls: Map<String, ButtonCardCss.Decl>, vararg names: String): ButtonCardCss.Decl? {
        var best: ButtonCardCss.Decl? = null
        for (d in decls.values) if (d.name in names && (d.important || best?.important != true)) best = d
        return best
    }

    private val KEPT = setOf("inherit", "unset", "revert", "revert-layer")
}
