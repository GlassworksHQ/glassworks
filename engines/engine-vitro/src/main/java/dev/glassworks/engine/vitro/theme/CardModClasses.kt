/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import dev.glassworks.engine.vitro.model.actionOf
import dev.glassworks.engine.vitro.model.text
import org.json.JSONArray
import org.json.JSONObject

/** card-mod 4.2.1, patch/hui-card.ts and patch/ha-card.ts. A standard card's classes
 * live on the host. The extra wrapper in button-card lets the inner ha-card patch run too. */
internal object CardModClasses {
    internal const val INLINE_CARD_SELECTOR = "ha-card[style]"
    internal const val CLASS_CARD_SELECTOR = "ha-card.class"
    private const val CLASSES = """(?:\.[\w-]+)+"""
    private val qualified = Regex("""(?i)(?::host\(($CLASSES)\)(?:(?:\s*>\s*|\s+)ha-card)?|ha-card($CLASSES))""")
    private val importantFlag = Regex("""!\s*important""", RegexOption.IGNORE_CASE)

    fun targetsCard(selector: String): Boolean = qualified.matches(selector)

    private fun classes(mod: JSONObject?, card: JSONObject?): Set<String> = buildSet {
        when (val names = mod?.opt("class")) {
            is String -> addAll(names.split(' '))
            is JSONArray -> for (i in 0 until names.length()) (names.opt(i) as? String)?.let(::add)
        }
        card?.optString("type")?.takeIf { it.isNotEmpty() }?.let { add("type-" + it.replaceFirst(':', '-')) }
    }

    // These are the classes the cards render on ha-card itself. HA's hui-stack-card.ts:88
    // wraps each child in hui-card, so stacking alone never copies the host's classes here.
    private fun inner(card: JSONObject?, host: Set<String>): Set<String> {
        if (card == null) return emptySet()
        val type = card.optString("type")
        return buildSet {
            when (type) {
                "custom:button-card" -> {
                    addAll(host)
                    if (card.optString("color_type") == "blank-card") {
                        add("disabled")
                    } else {
                        add("button-card-main")
                        if (card.optBoolean("section_mode")) add("section")
                        if (!buttonClickable(card)) add("disabled")
                    }
                }
                "custom:mini-graph-card" -> add("flex")
                "custom:mini-media-player" -> addMediaClasses(card)
                "custom:clock-weather-card" -> if (card.enabled("tap_action", true)) add("clickable")
                "custom:modern-circular-gauge" -> {
                    if (card.optString("header_position") == "top") add("flex-column-reverse")
                    if (card.hasAction()) add("action")
                    if (!card.optBoolean("show_state") && card.optBoolean("show_icon", true)) add("icon-center")
                }
                "custom:mushroom-title-card" -> {
                    add("header")
                    card.optString("alignment").takeIf { it.isNotEmpty() }?.let { add("align-$it") }
                }
                "custom:mushroom-chips-card", "custom:mushroom-empty-card", "custom:mushroom-template-card" -> Unit
                "markdown" -> {
                    if (card.optBoolean("text_only")) add("text-only")
                    if (card.optString("title").isNotEmpty()) add("with-header")
                    if (card.hasAction(defaultTap = false)) add("action")
                }
                "clock", "date" -> if (card.optBoolean("no_background")) add("no-background")
                "empty-state" -> if (card.optBoolean("content_only")) add("content-only")
                "entity", "gauge" -> if (card.hasAction()) add("action")
                "picture" -> if (card.hasAction()) add("clickable")
                "weather-forecast" -> if (!card.hasAction()) add("no-action")
                "home-summary" -> if (card.optString("summary") == "alerts") add("alert")
                "iframe" -> if (card.optBoolean("hide_background")) add("hide-background")
                "logbook" -> if (card.optString("title").isEmpty()) add("no-header")
                "todo-list", "shopping-list" -> if (card.has("title")) add("has-header")
                else -> if (type.startsWith("custom:mushroom-") && card.optBoolean("fill_container")) add("fill-container")
            }
        }
    }

    // HA's common/has-action.ts defaults the tap to more-info. Markdown requires an explicit action.
    private fun JSONObject.enabled(key: String, default: Boolean = false) =
        actionOf(key)?.let { it.text("action") != "none" } ?: default

    private fun JSONObject.hasAction(defaultTap: Boolean = true) =
        enabled("tap_action", defaultTap) || enabled("hold_action") || enabled("double_tap_action")

    private fun buttonClickable(card: JSONObject): Boolean {
        if (card.hasAction(defaultTap = card.optString("entity").isNotEmpty())) return true
        if (card.enabled("press_action") || card.enabled("release_action")) return true
        val fields = card.optJSONObject("custom_fields") ?: return false
        return fields.keys().asSequence().any { fields.optJSONObject(it)?.has("card") == true }
    }

    private fun MutableSet<String>.addMediaClasses(card: JSONObject) {
        if (card.optBoolean("group")) add("--group")
        if (card.optString("background").isNotEmpty()) add("--bg")
        if (card.enabled("tap_action", true)) add("--more-info")
        val hide = card.optJSONObject("hide") ?: return
        if (hide.optBoolean("controls") || hide.optBoolean("volume")) add("--collapse")
        if (hide.optBoolean("icon") && hide.optBoolean("name") && hide.optBoolean("info")) add("--flow")
    }

    // A class test can also follow an attribute or occur inside a pseudo-class. Never
    // let a compound we cannot evaluate fall through as an unconditional surface rule.
    private val classTest = Regex("""(?i)(?:ha-card|:host)(?=[.#:\[(])[^{}]*\.""")
    fun hasClassTest(css: String) = '.' in css && classTest.containsMatchIn(css)

    /**
     * What a theme's `card-mod-card` says about any card, as rules for `ha-card` in their order. card-mod 4.2.1 puts the sheet beside
     * each `ha-card`, in the same shadow root (patch/ha-card.ts, patch/hui-card.ts), so a rule counts here when it ends at the card
     * itself ([everyCard]): not one for a layer or a text in it, a touched card, or some cards only (#4385). `@supports` counts as if
     * the browser has it. `@media` queries Vitro reads are resolved beforehand ([CssMedia.resolveTheme]); any other stays skipped.
     */
    fun defaults(theme: String): String {
        if ('{' !in theme) return theme
        val rules = StringBuilder()
        fun read(css: String) {
            ThemeResolver.forEachRule(css) { selector, sheet, start, end ->
                val head = selector.trim()
                if (head.startsWith("@supports", ignoreCase = true)) { if (supported(head)) read(sheet.substring(start, end)) }
                else {
                    val targets = ThemeResolver.selectorList(head).filter(::everyCard).map {
                        if (it.trim().equals(":host", ignoreCase = true)) ":host" else "ha-card"
                    }.distinct()
                    if (targets.isNotEmpty()) rules.append(targets.joinToString(",")).append('{').append(ownLines(sheet.substring(start, end))).append("}\n")
                }
            }
        }
        read(ThemeResolver.stripCssComments(theme))
        return rules.toString()
    }

    /** Whether the browser takes the rules of [head], an `@supports`: it has what a theme asks for, so not what it asks for with `not`. */
    fun supported(head: String): Boolean = !SUPPORTS_NOT.containsMatchIn(head)

    private val SUPPORTS_NOT = Regex("""(?i)^@supports[\s(]+not\b""")

    /** [body] without the rules nested in it (`&:hover { … }`, `.content { … }`): they're for something else. */
    private fun ownLines(body: String): String {
        if ('{' !in body) return body
        val own = StringBuilder()
        var from = 0
        ThemeResolver.forEachRule(body) { selector, _, start, end ->
            // [selector] is all since the last `;`, up to its bracket.
            val head = start - 1 - body.substring(from, start - 1).run { length - trimEnd().length }
            own.append(body, from, head - selector.length).append(";\n")
            from = end + 1
        }
        return own.append(body, from, body.length).toString()
    }

    /**
     * Whether [selector] is the card's own for any card: `ha-card`, `:host` or `:host ha-card`. Of the conditions either can have only
     * `:not(…)` leaves it one: the rest (a class, an attribute, `:hover`, `:has(…)`, the element of a card type) pick some cards.
     */
    internal fun everyCard(selector: String): Boolean {
        var s = selector.trim().lowercase(java.util.Locale.ROOT)
        while (s.startsWith(":where(") || s.startsWith(":is(")) {
            if (closing(s, s.indexOf('(')) != s.length - 1) return false
            s = s.substring(s.indexOf('(') + 1, s.length - 1).trim()
            if (ThemeResolver.selectorList(s).size > 1) return ThemeResolver.selectorList(s).any(::everyCard)
        }
        if (s == ".") return true
        if (s.startsWith("ha-card")) return onlyNots(s.substring("ha-card".length))
        if (!s.startsWith(":host") || s.startsWith(":host-")) return false
        var rest = s.substring(":host".length)
        if (rest.startsWith("(")) {
            val end = closing(rest, 0)
            if (end < 0 || !onlyNots(rest.substring(1, end))) return false
            rest = rest.substring(end + 1)
        }
        if (rest.isEmpty()) return true
        val card = rest.trimStart().removePrefix(">").trimStart()
        return card.length < rest.length && card.startsWith("ha-card") && onlyNots(card.substring("ha-card".length))
    }

    /** Whether [conditions] is empty or one `:not(…)` after the other. */
    private fun onlyNots(conditions: String): Boolean {
        var rest = conditions
        while (rest.isNotEmpty()) {
            if (!rest.startsWith(":not(")) return false
            val end = closing(rest, 4)
            if (end < 0) return false
            rest = rest.substring(end + 1)
        }
        return true
    }

    /** Where the bracket [open] in [s] is closed, or -1. */
    private fun closing(s: String, open: Int): Int {
        var depth = 0
        for (i in open until s.length) when (s[i]) {
            '(' -> depth++
            ')' -> if (--depth == 0) return i
        }
        return -1
    }

    fun select(theme: String?, local: String?, mod: JSONObject?, card: JSONObject?, sheet: ThemeCardSheet? = null): String? {
        // Plain theme declarations still compete with matched rules and cards' own resets, including !important.
        if (theme?.let(::hasClassTest) != true && local?.let(::hasClassTest) != true &&
            theme?.contains('!') != true) return sheet?.withProperties(local) ?: local
        val result = collect(theme, local, mod, card)
        // An empty local result resets styles from a previous template render.
        return result.takeUnless { local == null && it.isEmpty() }
    }

    private fun collect(theme: String?, local: String?, mod: JSONObject?, card: JSONObject?): String {
        val host = classes(mod, card)
        val surface = inner(card, host)
        val rules = sortedMapOf<Int, StringBuilder>()
        fun append(css: String, fromTheme: Boolean) {
            ThemeResolver.forEachRule(ThemeResolver.stripCssComments(css)) { selector, sheet, start, end ->
                // As in [defaults]: the browser has what a theme asks for.
                if (fromTheme && selector.startsWith("@supports", ignoreCase = true)) {
                    if (supported(selector)) append(sheet.substring(start, end), true)
                    return@forEachRule
                }
                val selected = ThemeResolver.selectorList(selector).mapNotNull { raw ->
                    val part = raw.trim()
                    when {
                        !fromTheme && part.startsWith("ha-card.", ignoreCase = true) && ThemeResolver.hasCombinator(part) ->
                            0 to part // Markdown and Clock match the descendants against their own trees.
                        hasClassTest(part) -> match(part, host, surface)
                        // Not one with a condition only the page can judge, `[style*="…"]`: that isn't every card ([everyCard]).
                        fromTheme && !everyCard(part) -> null
                        else -> 0 to part
                    }
                }
                if (selected.isNotEmpty()) {
                    val group = rules.getOrPut(selected.maxOf { it.first }) { StringBuilder() }
                    group.append(selected.joinToString(",") { it.second }).append('{').append(sheet, start, end).append("}\n")
                }
            }
        }
        if (theme != null) append(theme, true)
        if (local != null) append(local, false)
        return rules.values.joinToString("")
    }

    /**
     * One card's declarations split into non-custom rules ([body]), winning `:host` custom properties ([hostCustom]),
     * winning `ha-card` / bare custom properties ([cardCustom]), and whether other selectors exist ([otherRules]).
     * Keeping `:host` and `ha-card` custom properties separate lets `:host` resolve `var()` references in the host's
     * own scope before `ha-card` overrides apply (#5642).
     */
    internal data class SplitDeclarations(
        val body: String,
        val hostCustom: Map<String, String>,
        val cardCustom: Map<String, String>,
        val otherRules: Boolean,
    )

    fun split(css: String): SplitDeclarations {
        val body = StringBuilder()
        val hostDecls = mutableListOf<Pair<String, String>>()
        val cardDecls = mutableListOf<Pair<String, String>>()
        var other = false
        ThemeResolver.forEachRule(css) { selector, sheet, start, end ->
            if (!ThemeResolver.isHostSelector(selector)) {
                other = true
            } else {
                val matched = ThemeResolver.selectorList(selector).filter(ThemeResolver::isHostSelector)
                val matchesHost = matched.any { it.trim().equals(":host", ignoreCase = true) }
                val matchesCard = matched.any { !it.trim().equals(":host", ignoreCase = true) }
                for (decl in ThemeResolver.splitDeclarations(sheet.substring(start, end))) {
                    val colon = decl.indexOf(':').takeIf { it > 0 }
                    val key = if (colon != null) decl.substring(0, colon).trim() else ""
                    if (colon != null && key.startsWith("--") && ThemeResolver.CUSTOM_PROPERTY_NAME.matches(key)) {
                        val name = key.removePrefix("--")
                        val raw = decl.substring(colon + 1)
                        if (matchesHost) hostDecls += name to raw
                        if (matchesCard) cardDecls += name to raw
                    } else {
                        body.append(decl).append(";\n")
                    }
                }
            }
        }
        return SplitDeclarations(body.toString(), cascadeRawCustom(hostDecls), cascadeRawCustom(cardDecls), other)
    }

    internal data class CascadedCustom(
        val custom: Map<String, String>,
        val scope: Map<String, String>,
        val rawAll: Map<String, String>,
    )

    /** Resolves `:host` custom properties in the host's own scope before `ha-card` overrides apply (#5642). */
    fun cascadeHostAndCard(vars: Map<String, String>, hostRaw: Map<String, String>, cardRaw: Map<String, String>): CascadedCustom {
        val hostResolved = CssVariables.cascade(vars, hostRaw)
        val hostScope = if (hostResolved.isEmpty()) vars else CssVariables(vars, hostResolved)
        val cardResolved = CssVariables.cascade(hostScope, cardRaw)
        val custom = when {
            hostResolved.isEmpty() -> cardResolved
            cardResolved.isEmpty() -> hostResolved
            else -> hostResolved + cardResolved
        }
        val scope = if (cardResolved.isEmpty()) hostScope else CssVariables(hostScope, cardResolved)
        val rawAll = when {
            hostRaw.isEmpty() -> cardRaw
            cardRaw.isEmpty() -> hostRaw
            else -> hostRaw + cardRaw
        }
        return CascadedCustom(custom, scope, rawAll)
    }

    private fun cascadeRawCustom(decls: List<Pair<String, String>>): Map<String, String> =
        if (decls.isEmpty()) emptyMap()
        else decls.groupBy({ it.first }, { it.second })
            .mapValues { (_, values) ->
                val winner = values.lastOrNull { ThemeResolver.IMPORTANT.containsMatchIn(it) } ?: values.last()
                winner.replace(ThemeResolver.IMPORTANT, "").trim()
            }
            .filterValues { !it.equals("inherit", true) && !it.equals("unset", true) }

    // A property specified on ha-card overrides an inherited value even when the
    // host declaration is important. Leave ordinary declarations in cascade order.
    fun declarations(css: String): Pair<String, Boolean> {
        val body = StringBuilder()
        val separate = "--" in css && css.contains(":host", ignoreCase = true)
        val inherited = mutableListOf<String>()
        val direct = mutableSetOf<String>()
        var other = false
        ThemeResolver.forEachRule(css) { selector, sheet, start, end ->
            if (!ThemeResolver.isHostSelector(selector)) {
                other = true
            } else if (!separate) {
                body.append(sheet, start, end).append(";\n")
            } else {
                val hostOnly = ThemeResolver.selectorList(selector).filter(ThemeResolver::isHostSelector)
                    .all { it.trim().equals(":host", ignoreCase = true) }
                for (decl in ThemeResolver.splitDeclarations(sheet.substring(start, end))) {
                    val key = decl.substringBefore(':').trim()
                    if (hostOnly && key.startsWith("--")) inherited += decl
                    else {
                        if (key.startsWith("--")) direct += key
                        body.append(decl).append(";\n")
                    }
                }
            }
        }
        for (decl in inherited) if (decl.substringBefore(':').trim() !in direct) body.append(decl).append(";\n")
        return body.toString() to other
    }

    private val INHERITED_WORDS = setOf("inherit", "unset", "revert", "revert-layer")

    internal data class ResolvedFontSize(
        val css: String?,
        val beatsCard: Boolean,
        val sizeDp: Float?,
        val resets: Boolean = false,
    )

    internal data class FontSizeDecl(
        val direct: String?,
        val directBeatsCard: Boolean,
        val host: String?,
        val directReset: Boolean = false,
    ) {
        /**
         * Resolves `var()` on `:host` and direct `ha-card` declarations. Relative `font-size` values on `ha-card`
         * (`100%`, `1em`, `120%`, `calc(100% + 2px)`) resolve against `:host`'s computed font size when `:host` sets
         * one, otherwise against [pageEm] (the font size inherited from the page). When a winning direct declaration
         * resets to inherited (`inherit`, `unset`, or a failed `var()`), [ResolvedFontSize.resets] is true so callers
         * inherit from `:host` / [pageEm] rather than falling back to a theme's `card-mod-card` `ha-card` size.
         */
        fun resolveSize(pageEm: Float, computed: (String) -> String? = { it }): ResolvedFontSize? {
            val hostCss = host?.let(computed)?.trim()?.takeIf { it.isNotEmpty() && it.lowercase(java.util.Locale.ROOT) !in INHERITED_WORDS }
            val hostPx = hostCss?.let { parseCardFontSizeDp(it, pageEm) }
            if (direct != null) {
                val directCss = computed(direct)?.trim()?.takeIf { it.isNotEmpty() && it.lowercase(java.util.Locale.ROOT) !in INHERITED_WORDS }
                if (directCss != null) {
                    return ResolvedFontSize(directCss, directBeatsCard, parseCardFontSizeDp(directCss, hostPx ?: pageEm))
                }
                return if (hostCss != null) ResolvedFontSize(hostCss, directBeatsCard, hostPx, resets = true)
                else ResolvedFontSize(null, directBeatsCard, null, resets = true)
            }
            if (directReset) {
                return if (hostCss != null) ResolvedFontSize(hostCss, directBeatsCard, hostPx, resets = true)
                else ResolvedFontSize(null, directBeatsCard, null, resets = true)
            }
            return hostCss?.let { ResolvedFontSize(it, false, hostPx) }
        }
    }

    /**
     * Reads the winning `font-size` declarations from [css] in CSS cascade order: direct `ha-card` rules override
     * inherited `:host` rules even when `:host` is `!important`; `inherit`/`unset`/`revert` on `ha-card` clears an
     * earlier direct declaration of equal or lower rank so `:host` (or the page) wins. `directBeatsCard` is true when
     * the winning direct declaration carries `!important`, comes from inline `styles.card` (`ha-card[style]`), or uses
     * a matched class selector (`ha-card.class` / `ha-card.button-card-main.wide`, specificity >= `(0,1,1)`).
     */
    fun cardFontSize(css: String, allowBare: Boolean = false): FontSizeDecl? {
        if (!css.contains("font-size", ignoreCase = true)) return null
        var directVal: String? = null
        var directReset = false
        var directRank = -1 // 0: plain ha-card, 1: class selector, 2: inline styles.card, 3: ha-card !important
        var hostVal: String? = null
        var hostImp = false
        fun scan(body: String, hostOnly: Boolean, baseRank: Int) {
            for (decl in ThemeResolver.splitDeclarations(body)) {
                val colon = decl.indexOf(':').takeIf { it > 0 } ?: continue
                if (!decl.substring(0, colon).trim().equals("font-size", ignoreCase = true)) continue
                val rawVal = decl.substring(colon + 1)
                val imp = importantFlag.containsMatchIn(rawVal)
                val value = rawVal.replace(importantFlag, "").trim()
                if (value.isEmpty() || !isValidFontSizeDecl(value)) continue
                val inherits = value.lowercase(java.util.Locale.ROOT) in INHERITED_WORDS
                if (hostOnly) {
                    if (imp || !hostImp) {
                        hostVal = if (inherits) null else value
                        hostImp = imp
                    }
                } else {
                    val rank = if (imp) 3 else baseRank
                    if (rank >= directRank) {
                        directVal = if (inherits) null else value
                        directReset = inherits
                        directRank = rank
                    }
                }
            }
        }
        if ('{' !in css) {
            if (allowBare) scan(css, hostOnly = false, baseRank = 0)
        } else {
            ThemeResolver.forEachRule(css) { selector, sheet, start, end ->
                if (!ThemeResolver.isHostSelector(selector)) return@forEachRule
                val parts = ThemeResolver.selectorList(selector).filter(ThemeResolver::isHostSelector)
                // A selector list can size both elements. The card then inherits the host's computed size.
                val body = sheet.substring(start, end)
                val hosts = parts.count { it.trim().equals(":host", ignoreCase = true) }
                if (hosts > 0) scan(body, hostOnly = true, baseRank = 0)
                if (hosts == parts.size) return@forEachRule
                val baseRank = when {
                    parts.any { it.trim().equals(INLINE_CARD_SELECTOR, ignoreCase = true) } -> 2
                    parts.any { val p = it.trim(); p.equals(CLASS_CARD_SELECTOR, ignoreCase = true) || targetsCard(p) } -> 1
                    else -> 0
                }
                scan(body, hostOnly = false, baseRank = baseRank)
            }
        }
        if (directVal == null && hostVal == null && !directReset) return null
        return FontSizeDecl(directVal, directRank >= 1, hostVal, directReset)
    }

    private fun match(part: String, host: Set<String>, surface: Set<String>): Pair<Int, String>? {
        val match = qualified.matchEntire(part) ?: return null
        val onHost = match.groups[1] != null
        val names = if (onHost) host else surface
        val required = (match.groups[1] ?: match.groups[2]!!).value.drop(1).split('.')
        if (!required.all { it in names }) return null
        val hostOnly = onHost && part.endsWith(')')
        val classes = required.size + if (onHost) 1 else 0
        return if (hostOnly) classes * 2 to ":host" else classes * 2 + 1 to CLASS_CARD_SELECTOR
    }
}
