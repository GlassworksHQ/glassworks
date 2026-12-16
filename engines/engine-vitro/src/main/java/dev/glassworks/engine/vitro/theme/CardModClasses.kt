/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import org.json.JSONArray
import org.json.JSONObject

/** card-mod 4.2.1, patch/hui-card.ts and patch/ha-card.ts. A standard card's classes
 * live on the host. The extra wrapper in button-card lets the inner ha-card patch run too. */
internal object CardModClasses {
    private const val CLASSES = """(?:\.[\w-]+)+"""
    private val qualified = Regex("""(?i)(?::host\(($CLASSES)\)(?:\s+(?:>\s*)?ha-card)?|ha-card($CLASSES))""")

    fun targetsCard(selector: String): Boolean = qualified.matches(selector)

    private fun classes(mod: JSONObject?, card: JSONObject?): Set<String> = buildSet {
        when (val names = mod?.opt("class")) {
            is String -> addAll(names.split(' '))
            is JSONArray -> for (i in 0 until names.length()) (names.opt(i) as? String)?.let(::add)
        }
        card?.optString("type")?.takeIf { it.isNotEmpty() }?.let { add("type-" + it.replaceFirst(':', '-')) }
    }

    private fun inner(card: JSONObject?, host: Set<String>): Set<String> = when (card?.optString("type")) {
        "custom:button-card" -> host
        "markdown" -> when {
            card.optBoolean("text_only") -> setOf("text-only")
            card.has("title") -> setOf("with-header")
            else -> emptySet()
        }
        "clock" -> if (card.optBoolean("no_background")) setOf("no-background") else emptySet()
        else -> emptySet()
    }

    enum class Mode { LOCAL, THEME, DEFAULTS }

    /** Theme defaults apply once to the dashboard. Qualified theme rules and the card's local
     * rules are selected per card. Keep the common case free of selector parsing. */
    fun select(css: String, mod: JSONObject?, card: JSONObject?, mode: Mode = Mode.LOCAL): String {
        if (!css.contains(":host(", true) && !css.contains("ha-card.", true)) return if (mode == Mode.THEME) "" else css
        val host = classes(mod, card)
        val surface = inner(card, host)
        // Group by specificity before removing the class tests. Within a group, source order
        // wins. The declaration parser still gives !important precedence over every group.
        val rules = sortedMapOf<Int, StringBuilder>()
        ThemeResolver.forEachRule(ThemeResolver.stripCssComments(css)) { selector, sheet, start, end ->
            val selected = ThemeResolver.selectorList(selector).mapNotNull { raw ->
                match(raw.trim(), mode, host, surface)
            }
            if (selected.isNotEmpty()) {
                val group = rules.getOrPut(selected.maxOf { it.first }) { StringBuilder() }
                group.append(selected.joinToString(",") { it.second }).append('{').append(sheet, start, end).append("}\n")
            }
        }
        return rules.values.joinToString("")
    }

    private fun match(part: String, mode: Mode, host: Set<String>, surface: Set<String>): Pair<Int, String>? {
        val match = qualified.matchEntire(part) ?: return if (mode == Mode.THEME) null else 0 to part
        if (mode == Mode.DEFAULTS) return null
        val onHost = match.groups[1] != null
        val names = if (onHost) host else surface
        val required = (match.groups[1] ?: match.groups[2]!!).value.drop(1).split('.')
        if (!required.all { it in names }) return null
        val hostOnly = onHost && part.endsWith(')')
        val classes = required.size + if (onHost) 1 else 0
        return if (hostOnly) classes * 2 to ":host" else classes * 2 + 1 to "ha-card"
    }
}
