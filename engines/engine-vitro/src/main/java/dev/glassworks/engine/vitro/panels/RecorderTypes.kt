/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import dev.glassworks.engine.vitro.model.HaStringCompare
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** entity_type.ts and ha-filter-entity-types.ts. Search changes the visible rows, never the sibling set. */
internal class RecorderTypes(
    private val classes: Map<String, Set<String>>,
    private val locale: Locale = Locale.getDefault(),
    titles: JSONObject? = null,
    components: JSONObject? = null,
) {
    data class Row(val key: String, val label: String, val expandable: Boolean = false, val last: Boolean = false,
        val expanded: Boolean = false)

    private val compare = HaStringCompare(locale)
    constructor(states: JSONArray, locale: Locale = Locale.getDefault(), titles: JSONObject? = null, components: JSONObject? = null) :
        this(classesOf(states), locale, titles, components)

    private val names = mutableMapOf<String, String>()

    companion object {
        /** Retain only domains and distinct classes, never the full get_states response. */
        fun classesOf(states: JSONArray): Map<String, Set<String>> {
            val classes = linkedMapOf<String, MutableSet<String>>()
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
            return classes
        }
    }

    init {
        // Keep just the names used by the list, not the complete HA translation tables or states.
        for ((domain, buckets) in classes) {
            (titles?.opt("component.$domain.title") as? String)?.let { names[domain] = it }
            for (dc in buckets) {
                if (dc == "none") continue
                (components?.opt("component.$domain.entity_component.$dc.name") as? String)?.let { names["$domain/$dc"] = it }
            }
        }
    }

    fun rows(search: String, expanded: Set<String>, fallback: (String) -> String): List<Row> {
        fun label(key: String) = names[key] ?: fallback(key)
        val term = search.lowercase()
        fun matches(row: Row) = row.key.substringAfter('/').lowercase().contains(term) || row.label.lowercase().contains(term)
        val sorted = compareBy<Row, String>(compare) { it.label }
        return buildList {
            for (parent in classes.keys.map { Row(it, label(it)) }.sortedWith(sorted)) {
                val domain = parent.key
                val reveal = !matches(parent)
                val open = reveal || domain in expanded
                // A sole class has no child row, but can still be the surviving target of a tap
                // made before a sibling disappeared. Keep its membership for hasClass and toggle.
                val siblings = classes.getValue(domain).takeIf { it.size > 1 }.orEmpty()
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

    /** Rebuild the sibling sets from HA without retaining the state objects or reloading all translations. */
    fun refreshed(states: JSONArray) = RecorderTypes(states, locale).also { it.names.putAll(names) }

    fun hasClass(key: String): Boolean =
        key.substringAfter('/') in classes[key.substringBefore('/')].orEmpty()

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
        } else if (!selected.remove(key)) {
            selected += key
            if (siblings.size > 1 && selected.containsAll(siblings)) selectDomain()
        }
        return selected.toList()
    }
}
