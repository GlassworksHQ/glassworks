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
    private const val CLASSES = """(?:\.[\w-]+)+"""
    private val qualified = Regex("""(?i)(?::host\(($CLASSES)\)(?:(?:\s*>\s*|\s+)ha-card)?|ha-card($CLASSES))""")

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

    /** Qualified rules cannot become dashboard-wide defaults. */
    fun defaults(theme: String): String =
        if (!hasClassTest(theme)) theme else collect(theme, null, null, null, defaults = true)

    fun select(theme: String?, local: String?, mod: JSONObject?, card: JSONObject?): String? {
        // Plain theme declarations still compete with matched rules, including !important.
        if (theme?.let(::hasClassTest) != true && local?.let(::hasClassTest) != true &&
            (local == null || theme?.contains('!') != true)) return local
        val result = collect(theme, local, mod, card, defaults = false)
        // An empty local result resets styles from a previous template render.
        return result.takeUnless { local == null && it.isEmpty() }
    }

    private fun collect(theme: String?, local: String?, mod: JSONObject?, card: JSONObject?, defaults: Boolean): String {
        val host = classes(mod, card)
        val surface = inner(card, host)
        val rules = sortedMapOf<Int, StringBuilder>()
        fun append(css: String, fromTheme: Boolean) {
            ThemeResolver.forEachRule(ThemeResolver.stripCssComments(css)) { selector, sheet, start, end ->
                val selected = ThemeResolver.selectorList(selector).mapNotNull { raw ->
                    val part = raw.trim()
                    when {
                        !fromTheme && part.startsWith("ha-card.", ignoreCase = true) && ThemeResolver.hasCombinator(part) ->
                            0 to part // Markdown and Clock match the descendants against their own trees.
                        hasClassTest(part) -> if (defaults) null else match(part, host, surface)
                        fromTheme && !defaults && !ThemeResolver.isHostSelector(part) -> null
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

    private fun match(part: String, host: Set<String>, surface: Set<String>): Pair<Int, String>? {
        val match = qualified.matchEntire(part) ?: return null
        val onHost = match.groups[1] != null
        val names = if (onHost) host else surface
        val required = (match.groups[1] ?: match.groups[2]!!).value.drop(1).split('.')
        if (!required.all { it in names }) return null
        val hostOnly = onHost && part.endsWith(')')
        val classes = required.size + if (onHost) 1 else 0
        return if (hostOnly) classes * 2 to ":host" else classes * 2 + 1 to "ha-card"
    }
}
