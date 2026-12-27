/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import java.util.Locale

/**
 * A card_mod declaration whose `var()` has neither a value nor a fallback (#4293): invalid at computed-value time, which in
 * CSS is `unset`. So `background: var(--not-there)` is a see-through card, not a line that isn't there.
 */
internal object CardModUnset {
    /** The card_mod properties a card takes from what's around it: `unset` is that, no value of the card's own. */
    private val INHERITED = setOf("color", "font-size", "font-weight", "font-family", "letter-spacing", "text-align")

    /** What `unset` and `initial` make of the others, where it isn't the keyword itself. */
    private val INITIAL: Map<String, String> = buildMap {
        for (n in listOf("padding", "margin")) for (side in listOf("", "-top", "-right", "-bottom", "-left")) put(n + side, "0px")
        for (n in listOf("border-radius", "gap", "grid-gap", "row-gap")) put(n, "0px")
        for (n in listOf("background", "background-color", "background-image", "box-shadow", "backdrop-filter", "transition", "transform")) put(n, "none")
        put("opacity", "1")
        put("position", "static")
    }
    private val RESET = setOf("unset", "initial", "revert")

    /**
     * Names the cards set on themselves, Home Assistant's (`--tile-color`) and the custom ones Vitro draws (Mushroom's `--rgb-red` and
     * `--icon-color`, Bubble's `--bubble-*`, read in the sources tools/vitro-parity/cards.json pins): on the page they have a
     * value, which Vitro may not know. A line that names one is left out, as one Vitro can't read. `--mush-*` isn't here: only
     * a theme sets those.
     */
    private val SET_BY_CARDS = Regex(
        "(accent|action|alarm-state|bg|ha-alert|main|main-outline|text)-color(-disabled|-inactive)?|color|bg-gradient|spacing|" +
            "(badge|bar|bt|bubble|button-card|calendar-card|card-primary|card-secondary|chip|control|cwc|default|feature|gauge|icon|mcg|mmp|rgb|" +
            "shape|slider|state|subtitle|tile|title)-.+",
    )

    /**
     * [value], a declaration of [name] that won, with [scope]'s variables. Unset, it's the property's initial value, or null
     * for one a card inherits. With [knowsAll], a name [scope] doesn't have is missing.
     */
    fun computed(name: String, value: String, scope: Map<String, String>, knowsAll: Boolean): String? {
        if (knowsAll && ThemeResolver.needsMissing(value) { it in scope || SET_BY_CARDS.matches(it) }) return if (name in INHERITED) null else INITIAL[name] ?: "unset"
        val resolved = ThemeResolver.resolveValue(value, scope, 0)
        return if (resolved.lowercase(Locale.ROOT) in RESET) INITIAL[name] ?: resolved else resolved
    }

    private val SHEET_LINE = Regex("""(?<=[;\n{]|^)(\s*)([\w-]+)(\s*:\s*)([^;\n}]+)""")
    private val SHEET_NAME = Regex("""--([\w-]+)\s*:""")

    /** What a theme's sheet for every card says in place of a line whose variable is missing. */
    private val IN_A_SHEET = mapOf(
        "background" to "transparent", "background-color" to "transparent", "border" to "0", "border-width" to "3px",
        "border-color" to "var(--primary-text-color)", "border-radius" to "0px", "opacity" to "1", "backdrop-filter" to "none",
    )

    /**
     * [sheet], a theme's `card-mod-card`, with the lines that need a variable the page doesn't have ([has]) as the browser
     * works them out. A name the sheet sets somewhere, or a card may set itself, isn't missing.
     */
    fun inSheet(sheet: String, has: (String) -> Boolean): String {
        if (!CssVarCalls.contains(sheet) || "{{" in sheet || "{%" in sheet) return sheet
        val own = SHEET_NAME.findAll(sheet).mapTo(HashSet()) { it.groupValues[1] }
        return SHEET_LINE.replace(sheet) { m ->
            val (space, name, colon, value) = m.destructured
            val unset = IN_A_SHEET[name.lowercase(Locale.ROOT)]
            if (unset == null || !ThemeResolver.needsMissing(value) { has(it) || it in own || SET_BY_CARDS.matches(it) }) m.value
            else space + name + colon + unset + if ("!important" in value) " !important" else ""
        }
    }

    /**
     * [vars] without the defaults Vitro gives names Home Assistant's page declares nowhere ([ThemeDefaults.ownNames], such as
     * `--ha-card-background`), where neither the theme nor a card around sets them: a [css] that names one finds nothing.
     */
    fun declaredVars(css: String, vars: Map<String, String>, theme: ResolvedTheme): Map<String, String> {
        val filled = ThemeDefaults.ownNames.filter { it in css && it !in theme.themeDeclared && it in vars && vars[it] == theme.vars[it] }
        return if (filled.isEmpty()) vars else vars - filled.toSet()
    }
}
