/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HassRegistries
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the add-target picker lists ([TargetPickerItems.Inputs]), read from HA when it opens (#1736), as HA's page has
 * it in `hass`: every entity's state (`get_states`; Vitro's own store holds only the dashboard's), the four registries
 * (`HassRegistries`' commands), the label registry, the config entries (a device's integration) and the integrations'
 * titles (`frontend/get_translations`, category `title`: `domainToName`).
 */
internal object TargetPickerData {
    /** The commands, each one-shot, in the order they're asked. */
    fun requests(language: String): List<JSONObject> =
        HassRegistries.Kind.entries.map { JSONObject().put("type", it.command) } + listOf(
            JSONObject().put("type", "config/label_registry/list"),
            JSONObject().put("type", "config_entries/get"),
            JSONObject().put("type", "frontend/get_translations").put("language", language).put("category", "title"),
            JSONObject().put("type", "get_states"),
        )

    /**
     * Asks HA for the picker's lists with [ctx]'s session, then gives [done] the inputs for [picked] targets, on the main
     * thread; null when HA refused one or couldn't be reached (the picker is HA's frontend's then).
     */
    fun load(ctx: VitroCardContext, picked: Map<String, List<String>>, logbook: Boolean = false, done: (TargetPickerItems.Inputs?) -> Unit) {
        val language = HaLocale.current.language.ifEmpty { "en" }
        val reqs = requests(language)
        val results = arrayOfNulls<Any>(reqs.size)
        var left = reqs.size
        var failed = false
        reqs.forEachIndexed { i, msg ->
            ctx.callWs(msg) { ok, result, _ ->
                ctx.main.post {
                    if (failed) return@post
                    if (!ok) { failed = true; done(null); return@post }
                    results[i] = result
                    if (--left == 0) done(inputs(results.toList(), picked, ctx, logbook))
                }
            }
        }
    }

    /** The inputs from the answers to [requests], in its order. */
    internal fun inputs(results: List<Any?>, picked: Map<String, List<String>>, ctx: VitroCardContext?, logbook: Boolean = false): TargetPickerItems.Inputs {
        val kinds = HassRegistries.Kind.entries
        val registries = HassRegistries.build(kinds.withIndex().associate { (i, k) -> k to results[i] })
        val n = kinds.size
        val labels = results[n] as? JSONArray ?: JSONArray()
        val entries = results[n + 1] as? JSONArray ?: JSONArray()
        val titles = (results[n + 2] as? JSONObject)?.optJSONObject("resources") ?: JSONObject()
        val statesList = results[n + 3] as? JSONArray ?: JSONArray()
        val states = LinkedHashMap<String, JSONObject>()
        for (i in 0 until statesList.length()) {
            val s = statesList.optJSONObject(i) ?: continue
            states[s.optString("entity_id").ifEmpty { continue }] = s
        }
        val domains = (0 until entries.length()).mapNotNull { entries.optJSONObject(it) }
            .associate { it.optString("entry_id") to it.optString("domain") }
        return TargetPickerItems.Inputs(
            states = states,
            entities = registries.getJSONObject(HassRegistries.Kind.ENTITIES.key),
            devices = registries.getJSONObject(HassRegistries.Kind.DEVICES.key),
            areas = registries.getJSONObject(HassRegistries.Kind.AREAS.key),
            floors = registries.getJSONObject(HassRegistries.Kind.FLOORS.key),
            labels = labels,
            configEntryDomains = domains,
            // HA's `localize`: the integrations' titles from their backend translations, the rest from the frontend's.
            localize = { key, args -> if (titles.has(key)) titles.optString(key) else HaText.ui(key, args) },
            locale = HaLocale.current.let { java.util.Locale.forLanguageTag(it.language.ifEmpty { "en" }) },
            picked = picked,
            logbook = logbook,
        )
    }
}
