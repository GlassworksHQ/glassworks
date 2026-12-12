/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import org.json.JSONArray
import org.json.JSONObject

/** HA's @storage values on a fresh mount. Treat malformed items independently, as missing. */
internal class RecorderPreferences private constructor(private val history: Selection, private val logbook: Selection) {
    private data class Selection(val targets: Map<String, List<String>>, val filters: RecorderFilters)

    /** historyLogbookTargetsEqual compares each list in order. A deep link to other targets ignores saved filters. */
    fun applyTo(query: HistoryQuery): HistoryQuery {
        val selected = if (query.isLogbook) logbook else history
        if (query.targets.isNotEmpty() && query.targets != selected.targets) return query
        return query.copy(targets = selected.targets, filters = selected.filters)
    }

    companion object {
        fun parse(items: JSONObject): RecorderPreferences {
            fun item(key: String): JSONObject? = (items.opt(key) as? String)?.let { runCatching { JSONObject(it) }.getOrNull() }
            fun selection(panel: String): Selection {
                val picked = item(panel + "PickedValue")
                val filters = item(panel + "SourceFilters")
                val targets = HistoryQuery.TARGET_KEYS.mapNotNull { key ->
                    val raw = picked?.opt(key)
                    val ids = if (raw is String) listOfNotNull(raw.takeIf { it.isNotBlank() }) else strings(raw)
                    if (ids.isEmpty()) null else key to ids
                }.toMap()
                return Selection(targets, RecorderFilters(
                    types = strings(filters?.opt("types")),
                    integrations = strings(filters?.opt("integrations")),
                    causes = if (panel == "logbook") strings(filters?.opt("causes")) else emptyList(),
                ))
            }
            return RecorderPreferences(selection("history"), selection("logbook"))
        }

        private fun strings(raw: Any?): List<String> {
            if (raw !is JSONArray) return emptyList()
            return (0 until raw.length()).mapNotNull { (raw.opt(it) as? String)?.takeIf(String::isNotBlank) }
        }
    }
}

data class RecorderFilters(
    val types: List<String> = emptyList(),
    val integrations: List<String> = emptyList(),
    val causes: List<String> = emptyList(),
) {
    val filtersEntities get() = types.isNotEmpty() || integrations.isNotEmpty()
    val active get() = filtersEntities || causes.isNotEmpty()
    val count get() = listOf(types, integrations, causes).count { it.isNotEmpty() }
}
