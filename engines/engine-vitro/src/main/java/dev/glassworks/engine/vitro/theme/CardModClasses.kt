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

    /** Resolve only class-qualified surface rules. Leave all other selectors to their existing
     * parsers. The theme's unqualified rules already supply the defaults for every card. */
    fun select(css: String, mod: JSONObject?, card: JSONObject?, theme: Boolean = false, defaults: Boolean = false): String {
        if (!css.contains(":host(", true) && !css.contains("ha-card.", true)) return if (theme) "" else css
        val host = classes(mod, card)
        val surface = inner(card, host)
        return buildString {
            ThemeResolver.forEachRule(ThemeResolver.stripCssComments(css)) { selector, sheet, start, end ->
                val selected = ThemeResolver.selectorList(selector).mapNotNull { raw ->
                    val part = raw.trim()
                    val match = qualified.matchEntire(part) ?: return@mapNotNull part.takeUnless { theme }
                    if (defaults) return@mapNotNull null
                    val onHost = match.groups[1] != null
                    val names = if (onHost) host else surface
                    val required = if (onHost) match.groupValues[1] else match.groupValues[2]
                    if (!required.drop(1).split('.').all { it in names }) return@mapNotNull null
                    if (onHost && part.endsWith(')')) ":host" else "ha-card"
                }
                if (selected.isNotEmpty()) append(selected.joinToString(",")).append('{').append(sheet, start, end).append("}\n")
            }
        }
    }
}
