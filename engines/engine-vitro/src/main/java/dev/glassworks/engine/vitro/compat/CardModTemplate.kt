/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

/** The variables card-mod 4.2.1 gives a style's template (`bind_template`, helpers/templates.ts). */
internal object CardModTemplate {
    /** From the first opening mark to the last closing one: a closing mark can be text or a dictionary's end. */
    private val JINJA = Regex("""\{[{%].*[}%]\}""", RegexOption.DOT_MATCHES_ALL)
    private val NAMES = Regex("""\b(config|user|browser|hash|panel)\b""")

    /** Another template that is handed them all: an include always is, an import when it says so. */
    private val HANDED_ON = Regex("""\binclude\b|\bwith\s+context\b""")

    /** The ones [template] may read: those its Jinja names, or every one when it hands them on. */
    fun named(template: String): Set<String> {
        val jinja = JINJA.find(template)?.value ?: return emptySet()
        val named = NAMES.findAll(jinja).mapTo(LinkedHashSet()) { it.value }
        if (HANDED_ON.containsMatchIn(jinja)) named += listOf("config", "user", "hash", "panel")
        return named
    }
}
