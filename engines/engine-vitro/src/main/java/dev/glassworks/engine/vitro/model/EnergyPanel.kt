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
        private val power = sources.any {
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
    fun dashboard(prefs: EnergyPrefs, hidden: Set<String>, text: (String) -> String): JSONObject? {
        val tabs = Catalog(prefs, hidden).views
        val views = JSONArray()
        for ((path, cards) in tabs) {
            val view = when (path) {
                "electricity" -> electricity(prefs, cards, text)
                else -> null
            } ?: return null
            views.put(view.put("path", path))
        }
        return if (views.length() == 0) null else JSONObject().put("views", views)
    }

    private fun card(type: String) = JSONObject().put("type", type).put("collection_key", DATED)
    private fun grid(cards: JSONArray, span: Int) = JSONObject().put("type", "grid").put("cards", cards).put("column_span", span)
    private fun columns(bound: String, count: Int) = JSONArray().put(JSONObject().put("condition", "view_columns").put(bound, count))

    private fun electricity(prefs: EnergyPrefs, cards: List<String>, text: (String) -> String): JSONObject? {
        val source = prefs.sources.singleOrNull() ?: return null
        if (source.type != "grid" || source.stat("stat_energy_from").isNullOrEmpty() || !source.stat("stat_energy_to").isNullOrEmpty() ||
            prefs.deviceConsumption.isNotEmpty() || prefs.deviceConsumptionWater.isNotEmpty() || prefs.deviceConsumptionGas.isNotEmpty()) return null
        val title = text("ui.panel.energy.title.electricity").ifEmpty { return null }
        val sections = JSONArray()
        val side = JSONArray()
        val main = JSONArray()
        val wide = JSONObject().put("columns", 36)
        main.put(card("energy-compare").put("grid_options", wide))
        for (type in cards) {
            val item = card(type)
            val key = when (type) {
                "energy-distribution" -> "ui.panel.energy.cards.energy_distribution_title"
                "energy-usage-graph" -> "ui.panel.energy.cards.energy_usage_graph_title"
                "energy-sources-table" -> "ui.panel.energy.cards.energy_sources_table_title"
                "energy-carbon-consumed-gauge" -> null
                else -> return null
            }
            if (key != null) item.put("title", text(key).ifEmpty { return null })
            if (type == "energy-sources-table") item.put("types", JSONArray(listOf("grid", "solar", "battery", "home")))
            if (type == "energy-distribution" || type == "energy-carbon-consumed-gauge") {
                val group = JSONArray().put(item)
                side.put(if (type == "energy-distribution") item else JSONObject().put("type", "grid").put("columns", 1).put("cards", group))
                sections.put(grid(group, 1).put("visibility", columns("max", 1)))
            } else main.put(item.put("grid_options", wide))
        }
        val sidebar = JSONObject().put("sections", JSONArray().put(JSONObject().put("cards", side))).put("visibility", columns("min", 2))
        val picker = card("energy-date-selection").put("opening_direction", "right").put("vertical_opening_direction", "up")
        return JSONObject().put("title", title).put("type", "sections").put("sections", sections.put(grid(main, 3)))
            .put("sidebar", sidebar).put("footer", JSONObject().put("card", picker))
    }
}
