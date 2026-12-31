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

    private val BG_KEYWORDS = setOf(
        "none", "transparent", "inherit", "initial", "unset", "revert", "revert-layer", "currentcolor",
        "left", "right", "top", "bottom", "center", "cover", "contain", "auto",
        "repeat", "repeat-x", "repeat-y", "space", "round", "no-repeat",
        "scroll", "fixed", "local", "border-box", "padding-box", "content-box", "text",
    )
    private val SYSTEM_COLORS = setOf(
        "accentcolor", "accentcolortext", "activetext", "buttonborder", "buttonface", "buttontext",
        "canvas", "canvastext", "field", "fieldtext", "graytext", "highlight", "highlighttext",
        "linktext", "mark", "marktext", "selecteditem", "selecteditemtext", "visitedtext",
        "activeborder", "activecaption", "appworkspace", "background", "buttonhighlight", "buttonshadow",
        "captiontext", "inactiveborder", "inactivecaption", "inactivecaptiontext", "infobackground",
        "infotext", "menu", "menutext", "scrollbar", "threeddarkshadow", "threedface", "threedhighlight",
        "threedlightshadow", "threedshadow", "window", "windowframe", "windowtext",
    )
    private val BG_IMAGE_FN = Regex("""^(?:url|image|image-set|-webkit-image-set|cross-fade|element|paint|(?:repeating-)?(?:linear|radial|conic)-gradient)\(""")
    private val BG_LENGTH = Regex("""[+-]?(?:0*\.?0+|\d*\.?\d+(?:%|px|r?em|pt|pc|cm|mm|in|q|[sld]?v[whib]|vmin|vmax|ch|ex|cap|ic|r?lh|cq[whib]|cqmin|cqmax))""")
    private val COLOR_FNS = setOf("oklch", "oklab", "lab", "lch", "color", "light-dark", "device-cmyk")
    private val RELATIVE_FNS = setOf("rgb", "rgba", "hsl", "hsla", "hwb")

    /**
     * True when [raw] is a valid CSS color expression that a browser evaluates even though [CssColors.parse]
     * cannot (system colors, CSS Color 4/5 spaces, `light-dark()`, relative color syntax, or `color-mix()` in
     * spaces or with `currentcolor` that [CssColorMix] does not compute). Only browser-invalid values may turn
     * transparent (#5642).
     */
    fun isBrowserReadableColor(raw: String): Boolean {
        val lower = raw.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return false
        if (lower in SYSTEM_COLORS) return true
        val open = lower.indexOf('(')
        if (open <= 0 || !lower.endsWith(')')) return false
        var depth = 0
        for (i in open until lower.length) {
            when (lower[i]) {
                '(' -> depth++
                ')' -> if (--depth == 0 && i != lower.length - 1) return false
            }
        }
        if (depth != 0) return false
        val fn = lower.substring(0, open)
        val inner = lower.substring(open + 1, lower.length - 1).trim()
        if (inner.isEmpty()) return false
        return when (fn) {
            in COLOR_FNS -> true
            in RELATIVE_FNS -> inner.startsWith("from ") || inner.startsWith("from\t") || inner.startsWith("from\n")
            "color-mix" -> inner.startsWith("in ") && CssBackground.splitTopLevel(inner, ',').size == 3
            else -> false
        }
    }

    /**
     * True only when [result] after `var()` substitution on `background` or `background-color` is certainly
     * invalid CSS (or a single non-color, non-function `background` token whose shorthand resets the fill to
     * transparent). Multi-part shorthands with functions or valid keywords stay with the usual parser.
     */
    fun certainlyInvalidBackground(name: String, result: String): Boolean {
        val lower = result.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return true
        if (CssVarCalls.contains(result) || lower in RESET || lower == "inherit" || lower == "revert-layer" || lower == "currentcolor") return false
        val tokens = ThemeResolver.splitTopLevelSpaces(lower)
        if (name == "background-color") {
            return tokens.size != 1 || BG_IMAGE_FN.containsMatchIn(tokens[0]) ||
                ('(' !in tokens[0] && CssColors.parse(tokens[0]) == null && tokens[0] !in SYSTEM_COLORS)
        }
        if (tokens.size == 1) return tokens[0] != "none" && '(' !in tokens[0] && CssColors.parse(tokens[0]) == null && tokens[0] !in SYSTEM_COLORS
        for (layer in CssBackground.splitTopLevel(lower, ',')) {
            val parts = ThemeResolver.splitTopLevelSpaces(layer.trim())
            if (parts.isEmpty()) return true
            for (raw in parts) {
                if (raw == "/") { if (parts.size == 1) return true; continue }
                for (part in CssBackground.splitTopLevel(raw, '/')) {
                    if (part.isEmpty() || '(' in part) continue
                    if (part in BG_KEYWORDS || part in SYSTEM_COLORS || CssColors.parse(part) != null || BG_LENGTH.matches(part)) continue
                    return true
                }
            }
        }
        return false
    }
}
