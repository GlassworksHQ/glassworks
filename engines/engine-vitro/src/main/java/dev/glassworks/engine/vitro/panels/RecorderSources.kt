/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HassRegistries
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject

/** ha-sources-picker's applySourceFilters. Keep the original picks for the URL and the pane. */
internal data class RecorderSources(
    val ids: List<String>, val typeCount: Int, val typeClasses: Map<String, Set<String>>? = null,
) {
    companion object {
        private val registry = HassRegistries.Kind.ENTITIES.command
        private const val SOURCES = "entity/source"
        private const val STATES = "get_states"

        /** Request only metadata the selected filters use. Never guess a broader scope on failure. */
        fun load(ctx: VitroCardContext, query: HistoryQuery, wide: Boolean, worker: java.util.concurrent.Executor, done: (RecorderSources?) -> Unit) {
            val filters = query.filters
            val requests = buildList {
                if ((query.isLogbook && query.targetCount == 0 && filters.filtersEntities) ||
                    filters.types.any { '/' in it } || (wide && filters.types.isNotEmpty())) add(STATES)
                if (filters.integrations.isNotEmpty()) {
                    add(registry)
                    add(SOURCES)
                }
            }
            val results = mutableMapOf<String, Any>()
            if (requests.isEmpty()) return done(resolve(query))
            var failed = false
            for (command in requests) ctx.callWs(JSONObject().put("type", command)) { ok, value, _ ->
                ctx.main.post {
                    if (failed) return@post
                    if (!ok || (if (command == STATES) value !is JSONArray else value !is JSONObject)) {
                        failed = true
                        done(null)
                        return@post
                    }
                    results[command] = value ?: return@post
                    if (results.size == requests.size) {
                        worker.execute {
                            val sources = resolve(query, results[STATES] as? JSONArray,
                                HassRegistries.entities(results[registry] as? JSONObject), results[SOURCES] as? JSONObject)
                            ctx.main.post { done(sources) }
                        }
                    }
                }
            }
        }

        fun resolve(query: HistoryQuery, states: JSONArray? = null, entities: JSONObject? = null, sources: JSONObject? = null): RecorderSources {
            val filters = query.filters
            val classes = mutableMapOf<String, String>()
            val home = query.isLogbook && query.targetCount == 0 && filters.filtersEntities
            val candidates = mutableListOf<String>()
            if (!home) candidates.addAll(query.entityIds)
            if (states != null) for (i in 0 until states.length()) {
                val state = states.optJSONObject(i) ?: continue
                val id = state.optString("entity_id")
                if (id.isBlank()) continue
                classes[id] = (state.optJSONObject("attributes")?.opt("device_class") as? String)?.takeIf { it.isNotEmpty() } ?: "none"
                if (home && HaLogbook.compatible(EntityStore.stateOf(id, state))) candidates.add(id)
            }
            val ids = candidates.filter { id ->
                val domain = id.substringBefore('.')
                val type = filters.types.isEmpty() || domain in filters.types ||
                    classes[id]?.let { "$domain/$it" in filters.types } == true
                val platform = entities?.optJSONObject(id)?.opt("platform") as? String
                    ?: sources?.optJSONObject(id)?.opt("domain") as? String
                type && (filters.integrations.isEmpty() || platform in filters.integrations)
            }
            // ha-filter-entity-types counts a selected domain once per available device class.
            val count = filters.types.sumOf { key ->
                if (key !in classDomains) 1 else classes.filterKeys { it.startsWith("$key.") }.values.toSet().size.coerceAtLeast(1)
            }
            return RecorderSources(ids, count, states?.let(RecorderTypes::classesOf))
        }

        // HA data/device_classes.ts, DOMAIN_DEVICE_CLASSES.
        internal val classDomains = setOf("binary_sensor", "button", "cover", "event", "humidifier", "infrared",
            "media_player", "number", "radio_frequency", "sensor", "switch", "update", "valve")
    }
}
