/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergyRequests
import dev.glassworks.engine.vitro.energy.EnergyResources
import dev.glassworks.engine.vitro.model.EnergyPanel
import dev.glassworks.engine.vitro.model.StrategyPanels
import org.json.JSONObject

/** ha-panel-energy's two inputs. Each generation owns its answers, including after a reconnect. */
internal object EnergyPanelRead {
    fun commands() = linkedMapOf(
        "preferences" to EnergyRequests.prefs(),
        "settings" to JSONObject().put("type", "frontend/get_system_data").put("key", EnergyPanel.PANEL),
    )

    fun hasWords() = HaText.ui("ui.panel.energy.title.electricity").isNotBlank()

    fun available(config: JSONObject?) =
        config != null && StrategyPanels.energySupported(config) && HomeOverviewRead.loaded(config, EnergyPanel.PANEL)

    /**
     * A dropped connection is retried by the next generation. A refused or incomplete setup belongs to HA. After an update of
     * Home Assistant the words can still be the last frontend's, without a new tab's: [loadWords] waits for the new ones, once.
     */
    fun finish(
        config: JSONObject,
        answers: Map<String, JSONObject?>,
        registries: JSONObject,
        onPrefs: (EnergyPrefs) -> Unit = {},
        loadWords: ((() -> Unit) -> Unit)? = null,
        done: (JSONObject?, String?) -> Unit,
    ) {
        if (answers.values.any { it == null || HaDashboardClient.isTransportError(it) }) return done(null, null)
        var wordless = false
        val built = if (!available(config)) null else build(answers.getValue("preferences")!!, answers.getValue("settings")!!, registries, config) { key ->
            HaText.ui(key).also { if (it.isEmpty()) wordless = true }
        }
        if (built == null && wordless && loadWords != null) return loadWords { finish(config, answers, registries, onPrefs, null, done) }
        if (built != null) onPrefs(built.second)
        done(built?.first, if (built == null) HaDashboardClient.CONFIG_NOT_FOUND else null)
    }

    // The panel feed already has every registry. The separate display cache can still be waiting for its first reply.
    private fun areaOf(registries: JSONObject, entityId: String): String? {
        fun JSONObject.id(key: String) = (opt(key) as? String)?.takeIf { it.isNotEmpty() }
        val entry = registries.optJSONObject("entities")?.optJSONObject(entityId) ?: return null
        entry.id("area_id")?.let { return it }
        val devices = registries.optJSONObject("devices") ?: return null
        val device = entry.id("device_id")?.let(devices::optJSONObject) ?: return null
        return device.id("area_id") ?: device.id("parent_device_id")?.let(devices::optJSONObject)?.id("area_id")
    }

    private fun co2Entities(registries: JSONObject): List<String> {
        val entities = registries.optJSONObject("entities") ?: return emptyList()
        return buildList {
            for (id in entities.keys()) if (entities.optJSONObject(id)?.optString("platform") == "co2signal") add(id)
        }
    }

    fun generate(preferences: JSONObject, settings: JSONObject, registries: JSONObject = JSONObject()): JSONObject? =
        build(preferences, settings, registries)?.first

    private fun build(preferences: JSONObject, settings: JSONObject, registries: JSONObject, config: JSONObject? = null, text: (String) -> String = { HaText.ui(it) }): Pair<JSONObject, EnergyPrefs>? {
        val prefs = preferences.takeIf { it.optBoolean("success") }?.optJSONObject("result") ?: return null
        // A malformed answer mustn't become a smaller home when EnergyPrefs skips a bad entry.
        val parsed = EnergyPrefs.parse(prefs, config)
        if (config != null && EnergyResources.check(config, parsed) != null) return null
        if (!parsed.byResource) for (key in listOf("energy_sources", "device_consumption", "device_consumption_gas", "device_consumption_water")) {
            if (!prefs.has(key) && key.startsWith("device_consumption_")) continue
            val entries = prefs.optJSONArray(key) ?: return null
            if ((0 until entries.length()).any { entries.optJSONObject(it) == null }) return null
        }
        // ha-panel-energy.ts (20261125.5), _loadSystemData: both a null value and a rejected read set _config to {}.
        val value = settings.takeIf { it.optBoolean("success") }?.optJSONObject("result")?.optJSONObject("value")
        val hidden = value?.optJSONArray("hidden_cards")
        val keys = if (hidden == null) emptySet() else (0 until hidden.length()).mapNotNull { hidden.opt(it) as? String }.toSet()
        val dashboard = EnergyPanel.dashboard(parsed, keys, { areaOf(registries, it) }, co2Entities(registries), text) ?: return null
        return dashboard to parsed
    }
}
