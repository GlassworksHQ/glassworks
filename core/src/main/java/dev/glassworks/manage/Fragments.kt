/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.web.PageShell.esc

/**
 * A page's markup kept out of the code, in an HTML file among the app's resources: one fragment per line, each after
 * its `<!--@name-->` mark, with `{{key}}` slots. The words that fill them come from the catalogs, so the markup holds
 * none. Read on first use.
 */
internal class Fragments(private val resource: String) {
    private val parts: Map<String, String> by lazy {
        val text = Fragments::class.java.getResourceAsStream(resource)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: error("$resource is missing")
        text.lineSequence().mapNotNull { l -> MARK.find(l)?.takeIf { it.range.first == 0 }?.let { it.groupValues[1] to l.substring(it.range.last + 1) } }.toMap()
    }

    fun has(name: String) = name in parts

    /** Fragment [name] with each `{{key}}` set to its value: escaped, or as it is for a key that ends in `_html`. */
    fun fill(name: String, vararg values: Pair<String, String>): String {
        val template = parts[name] ?: error("no fragment $name in $resource")
        val given = values.toMap()
        // Every slot filled in one pass, so a value that holds `{{` (a publisher's name) is never read as a slot.
        return SLOT.replace(template) { m ->
            val k = m.groupValues[1]
            val v = given[k] ?: error("fragment $name in $resource: no value for $k")
            if (k.endsWith("_html")) v else esc(v)
        }
    }

    private companion object {
        val MARK = Regex("<!--@([a-z]+)-->")
        val SLOT = Regex("\\{\\{([A-Za-z_]+)\\}\\}")
    }
}
