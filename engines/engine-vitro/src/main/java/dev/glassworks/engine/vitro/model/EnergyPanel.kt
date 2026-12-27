/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.energy.EnergyPrefs
import org.json.JSONArray
import org.json.JSONObject

/** HA frontend 20261125.5, panels/energy/strategies. Decide every tab before claiming the panel. */
internal object EnergyPanel {
    const val PANEL = "energy"
    const val NOW = "energy_dashboard_now"
    const val DATED = "energy_dashboard"

    /** The catalog keys are also HA's hidden_cards tokens, including the graph keys for device-only summaries. */
    internal class Catalog(prefs: EnergyPrefs, private val hidden: Set<String>) {
        private val sources = prefs.sources
        private fun has(type: String) = sources.any { it.type == type }
        private val grid = sources.any { it.type == "grid" && (!it.stat("stat_energy_from").isNullOrEmpty() || !it.stat("stat_energy_to").isNullOrEmpty()) }
        private val export = sources.any { it.type == "grid" && !it.stat("stat_energy_to").isNullOrEmpty() }
        private val solar = has("solar")
        private val distribution = grid || solar || has("battery")
        private val usage = grid || has("battery") || has("home")
        private val electricity = distribution || usage
        val power = sources.any {
            when (it.type) {
                "grid" -> it.raw.optJSONObject("power_config") != null || !it.stat("stat_rate").isNullOrEmpty()
                "battery", "solar", "home" -> !it.stat("stat_rate").isNullOrEmpty()
                else -> false
            }
        }
        private val devices = prefs.deviceConsumption
        private val gas = has("gas") || prefs.deviceConsumptionGas.isNotEmpty()
        private val water = has("water") || prefs.deviceConsumptionWater.isNotEmpty()
        private val live = power || sources.any { (it.type == "water" || it.type == "gas") && !it.stat("stat_rate").isNullOrEmpty() } ||
            listOf(devices, prefs.deviceConsumptionWater, prefs.deviceConsumptionGas).any { group -> group.any { !it.statRate.isNullOrEmpty() } }

        private val candidates = buildMap<String, List<String>> {
            if (power || listOf(electricity, gas, water).count { it } > 1) put("overview", buildList {
                if (distribution) add("energy-distribution")
                if (sources.isNotEmpty()) add("energy-sources-table")
                if (power) add("power-sources-graph")
                if (usage) add("energy-usage-graph")
                if (gas) add("energy-gas-graph")
                if (water) add("energy-water-graph")
            })
            if (electricity || devices.isNotEmpty()) put("electricity", buildList {
                if (distribution) add("energy-distribution")
                if (export) {
                    add("energy-grid-balance")
                    add("energy-grid-neutrality-gauge")
                    if (solar) add("energy-solar-consumed-gauge")
                }
                if (solar && grid) add("energy-self-sufficiency-gauge")
                if (grid) add("energy-carbon-consumed-gauge")
                if (usage) add("energy-usage-graph")
                if (solar) add("energy-solar-graph")
                if (electricity) add("energy-sources-table")
                if (devices.isNotEmpty()) {
                    add("energy-devices-detail-graph")
                    add("energy-devices-graph")
                    add("energy-sankey")
                }
            })
            if (gas) put("gas", utility("gas", prefs.deviceConsumptionGas))
            if (water) put("water", utility("water", prefs.deviceConsumptionWater))
            if (live) put("now", buildList {
                if (power) add("power-sources-graph")
                if (devices.any { !it.statRate.isNullOrEmpty() }) add("power-sankey")
                if (prefs.deviceConsumptionWater.any { !it.statRate.isNullOrEmpty() }) add("water-flow-sankey")
                if (prefs.deviceConsumptionGas.any { !it.statRate.isNullOrEmpty() }) add("gas-flow-sankey")
            })
        }

        private fun utility(type: String, devices: List<EnergyPrefs.DeviceConsumption>) = buildList {
            if (has(type)) {
                add(if (type == "gas") "energy-gas-graph" else "energy-water-graph")
                add("energy-sources-table")
            }
            if (devices.isNotEmpty()) add(if (type == "gas") "gas-sankey" else "water-sankey")
        }

        // A badge-only Now has no catalog cards. HA keeps it, and restores the candidates if all tabs were hidden.
        val views = candidates.mapValues { (path, cards) -> cards.filterNot { "$path.$it" in hidden } }.let { all ->
            all.filter { (path, cards) -> cards.isNotEmpty() || candidates.getValue(path).isEmpty() }.ifEmpty { all }
        }
    }

    /** Null gives the entire page to HA, including setup, unimplemented tabs and missing translations. */
    fun dashboard(prefs: EnergyPrefs, hidden: Set<String>, areaOf: (String) -> String?, text: (String) -> String): JSONObject? {
        if (!ElectricityView.supported(prefs)) return null
        val catalog = Catalog(prefs, hidden)
        val tabs = catalog.views
        val views = JSONArray()
        for ((path, cards) in tabs) {
            val view = when (path) {
                "overview" -> EnergyPowerViews.summary(cards, text)
                "now" -> EnergyPowerViews.now(prefs, catalog.power, cards, areaOf, text)
                "electricity" -> ElectricityView.generate(prefs, cards, areaOf, text)
                else -> null
            } ?: return null
            views.put(view.put("path", path))
        }
        return if (views.length() == 0) null else JSONObject().put("views", views)
    }

    /** HA's shouldShowFloorsAndAreas keeps nested devices together unless both rooms are known and differ. */
    fun groupDevices(
        devices: List<EnergyPrefs.DeviceConsumption>,
        areaOf: (String) -> String?,
        entity: (EnergyPrefs.DeviceConsumption) -> String?,
    ): Boolean {
        val meters = devices.associateBy { it.statConsumption }
        for (device in devices) {
            val parent = (device.raw.opt("included_in_stat") as? String)?.takeIf { it.isNotEmpty() } ?: continue
            val meter = meters[parent] ?: continue
            val childArea = areaOf(entity(device) ?: continue) ?: continue
            val parentArea = areaOf(entity(meter) ?: continue) ?: continue
            if (childArea != parentArea) return false
        }
        return true
    }
}
