/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergyRequests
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

    /** A dropped connection is retried by the next generation. A refused or incomplete setup belongs to HA. */
    fun finish(config: JSONObject, answers: Map<String, JSONObject?>, done: (JSONObject?, String?) -> Unit) {
        if (answers.values.any { it == null || HaDashboardClient.isTransportError(it) }) return done(null, null)
        val dashboard = if (available(config)) generate(answers.getValue("preferences")!!, answers.getValue("settings")!!) else null
        done(dashboard, if (dashboard == null) HaDashboardClient.CONFIG_NOT_FOUND else null)
    }

    fun generate(preferences: JSONObject, settings: JSONObject): JSONObject? {
        val prefs = preferences.takeIf { it.optBoolean("success") }?.optJSONObject("result") ?: return null
        // A malformed answer mustn't become a smaller home when EnergyPrefs skips a bad entry.
        for (key in listOf("energy_sources", "device_consumption", "device_consumption_gas", "device_consumption_water")) {
            if (!prefs.has(key) && key.startsWith("device_consumption_")) continue
            val entries = prefs.optJSONArray(key) ?: return null
            if ((0 until entries.length()).any { entries.optJSONObject(it) == null }) return null
        }
        // ha-panel-energy.ts (20261125.5), _loadSystemData: both a null value and a rejected read set _config to {}.
        val value = settings.takeIf { it.optBoolean("success") }?.optJSONObject("result")?.optJSONObject("value")
        val hidden = value?.optJSONArray("hidden_cards")
        val keys = if (hidden == null) emptySet() else (0 until hidden.length()).mapNotNull { hidden.opt(it) as? String }.toSet()
        return EnergyPanel.dashboard(EnergyPrefs.parse(prefs), keys, HaDisplay::areaOf) { HaText.ui(it) }
    }
}
