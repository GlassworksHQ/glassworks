/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import dev.glassworks.engine.vitro.model.HaStringCompare
import java.util.Locale
import org.json.JSONArray

/** entity_type.ts and ha-filter-entity-types.ts. Search changes the visible rows, never the sibling set. */
internal class RecorderTypes(states: JSONArray, locale: Locale = Locale.getDefault()) {
    data class Row(val key: String, val label: String, val expandable: Boolean = false, val last: Boolean = false,
        val expanded: Boolean = false)

    private val compare = HaStringCompare(locale)
    private val classes = linkedMapOf<String, MutableSet<String>>()

    init {
        for (i in 0 until states.length()) {
            val state = states.optJSONObject(i) ?: continue
            val domain = state.optString("entity_id").substringBefore('.')
            if (domain.isEmpty()) continue
            val buckets = classes.getOrPut(domain) { linkedSetOf() }
            if (domain in RecorderSources.classDomains) {
                val dc = state.optJSONObject("attributes")?.opt("device_class") as? String
                buckets += dc?.takeIf { it.isNotEmpty() } ?: "none"
            }
        }
        classes.values.filter { it.size == 1 }.forEach { it.clear() }
    }

    fun rows(search: String, expanded: Set<String>, label: (String) -> String): List<Row> {
        val term = search.lowercase()
        fun matches(row: Row) = row.key.substringAfter('/').lowercase().contains(term) || row.label.lowercase().contains(term)
        val sorted = compareBy<Row, String>(compare) { it.label }
        return buildList {
            for (parent in classes.keys.map { Row(it, label(it)) }.sortedWith(sorted)) {
                val domain = parent.key
                val reveal = !matches(parent)
                val open = reveal || domain in expanded
                val siblings = classes.getValue(domain)
                val children = if (!open) emptyList() else siblings.map { dc ->
                    val key = "$domain/$dc"
                    Row(key, label(key))
                }.filter { !reveal || matches(it) }.sortedWith(compareBy<Row> { it.key.endsWith("/none") }.then(sorted))
                if (reveal && children.isEmpty()) continue
                add(parent.copy(expandable = siblings.isNotEmpty(), expanded = open))
                children.forEachIndexed { index, child -> add(child.copy(last = index == children.lastIndex)) }
            }
        }
    }

    fun toggle(value: List<String>, key: String): List<String> {
        val domain = key.substringBefore('/')
        val selected = value.toMutableSet()
        val siblings = classes[domain].orEmpty().map { "$domain/$it" }
        fun selectDomain() {
            selected.removeAll { it.substringBefore('/') == domain }
            selected += domain
        }
        if (domain == key) {
            if (!selected.remove(domain)) selectDomain()
        } else if (selected.remove(domain)) {
            selected += siblings.filter { it != key }
        } else if (selected.add(key) && siblings.isNotEmpty() && selected.containsAll(siblings)) {
            selectDomain()
        }
        return selected.toList()
    }
}
