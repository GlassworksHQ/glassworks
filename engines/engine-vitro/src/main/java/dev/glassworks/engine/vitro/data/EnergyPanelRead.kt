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
internal class EnergyPanelRead(private val transport: HaWsTransport) {
    fun read(config: JSONObject, done: (JSONObject?, String?) -> Unit) {
        if (!available(config)) return done(null, HaDashboardClient.CONFIG_NOT_FOUND)
        val preferences = EnergyRequests.prefs()
        val settings = JSONObject().put("type", "frontend/get_system_data").put("key", EnergyPanel.PANEL)
        val answers = arrayOfNulls<JSONObject>(2)
        val left = java.util.concurrent.atomic.AtomicInteger(answers.size)
        fun settle(index: Int, reply: JSONObject?) {
            answers[index] = reply
            if (left.decrementAndGet() != 0) return
            // Disconnected requests are answered on reconnect by a new generation.
            if (answers.any { it == null || HaDashboardClient.isTransportError(it) }) return done(null, null)
            val dashboard = generate(answers[0]!!, answers[1]!!)
            done(dashboard, if (dashboard == null) HaDashboardClient.CONFIG_NOT_FOUND else null)
        }
        listOf(preferences, settings).forEachIndexed { index, command ->
            if (transport.request(command) { settle(index, it) } < 0) settle(index, null)
        }
    }

    companion object {
        fun available(config: JSONObject): Boolean {
            val components = config.optJSONArray("components") ?: return false
            return StrategyPanels.energySupported(config) && (0 until components.length()).any { components.opt(it) == EnergyPanel.PANEL }
        }

        fun generate(preferences: JSONObject, settings: JSONObject): JSONObject? {
            val prefs = preferences.takeIf { it.optBoolean("success") }?.optJSONObject("result") ?: return null
            // A malformed answer mustn't become a smaller home when EnergyPrefs skips a bad entry.
            for (key in listOf("energy_sources", "device_consumption", "device_consumption_gas", "device_consumption_water")) {
                if (!prefs.has(key) && key.startsWith("device_consumption_")) continue
                val entries = prefs.optJSONArray(key) ?: return null
                if ((0 until entries.length()).any { entries.optJSONObject(it) == null }) return null
            }
            // HA treats a failed optional system-data read as no customizations.
            val value = settings.takeIf { it.optBoolean("success") }?.optJSONObject("result")?.optJSONObject("value")
            val hidden = value?.optJSONArray("hidden_cards")
            val keys = if (hidden == null) emptySet() else (0 until hidden.length()).mapNotNull { hidden.opt(it) as? String }.toSet()
            return EnergyPanel.dashboard(EnergyPrefs.parse(prefs), keys) { HaText.ui(it) }
        }
    }
}
