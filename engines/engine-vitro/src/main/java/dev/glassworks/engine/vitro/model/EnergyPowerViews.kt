/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.energy.EnergyPrefs
import org.json.JSONArray
import org.json.JSONObject

/** HA 20261125.5 energy-overview, gas, water and power view strategies. */
internal object EnergyPowerViews {
    private val titles = mapOf(
        "energy-distribution" to "ui.panel.energy.cards.energy_distribution_title",
        "energy-sources-table" to "ui.panel.energy.cards.energy_sources_table_title",
        "energy-usage-graph" to "ui.panel.energy.cards.energy_usage_graph_title",
        "energy-gas-graph" to "ui.panel.energy.cards.energy_gas_graph_title",
        "energy-water-graph" to "ui.panel.energy.cards.energy_water_graph_title",
        "gas-sankey" to "ui.panel.energy.cards.gas_sankey_title",
        "water-sankey" to "ui.panel.energy.cards.water_sankey_title",
        "power-sources-graph" to "ui.panel.energy.cards.power_sources_graph_title",
        "power-sankey" to "ui.panel.energy.cards.power_sankey_title",
        "water-flow-sankey" to "ui.panel.energy.cards.water_flow_sankey_title",
        "gas-flow-sankey" to "ui.panel.energy.cards.gas_flow_sankey_title",
    )

    private fun item(type: String, key: String) = JSONObject().put("type", type).put("collection_key", key)
    private fun grid(cards: JSONArray) = JSONObject().put("type", "grid").put("cards", cards)
    private fun width(columns: Int) = JSONObject().put("columns", columns)

    fun summary(prefs: EnergyPrefs, cards: List<String>, text: (String) -> String): JSONObject? {
        val title = text("ui.panel.energy.title.overview").ifEmpty { return null }
        val compare = item("energy-compare", EnergyPanel.DATED).put("grid_options", JSONObject().put("columns", "full"))
        val sections = JSONArray().put(grid(JSONArray().put(compare)).put("column_span", 3))
        for (type in cards) {
            val actual = when (type) {
                "energy-gas-graph" -> if (prefs.sources.any { it.type == "gas" }) type else "gas-sankey"
                "energy-water-graph" -> if (prefs.sources.any { it.type == "water" }) type else "water-sankey"
                else -> type
            }
            val label = text(titles[actual] ?: return null).ifEmpty { return null }
            val card = item(actual, EnergyPanel.DATED).put("title", label)
            when (actual) {
                "energy-sources-table" -> card.put("show_only_totals", true)
                "power-sources-graph" -> card.put("combine_sources", true).put("show_legend", false)
                "energy-usage-graph", "energy-gas-graph", "energy-water-graph" -> card.put("combine_sources", true)
            }
            sections.put(grid(JSONArray().put(card)))
        }
        return JSONObject().put("title", title).put("type", "sections").put("sections", sections)
            .put("dense_section_placement", true).put("max_columns", 3)
            .put("footer", JSONObject().put("card", ElectricityView.datePicker()))
    }

    fun utility(type: String, prefs: EnergyPrefs, cards: List<String>, areaOf: (String) -> String?, text: (String) -> String): JSONObject? {
        val gas = type == "gas"
        val title = text(if (gas) "ui.panel.energy.title.gas" else "ui.panel.energy.title.water").ifEmpty { return null }
        val sectionCards = JSONArray().put(item("energy-compare", EnergyPanel.DATED).put("grid_options", width(36)))
        val devices = if (gas) prefs.deviceConsumptionGas else prefs.deviceConsumptionWater
        for (cardType in cards) {
            val label = text(titles[cardType] ?: return null).ifEmpty { return null }
            val card = item(cardType, EnergyPanel.DATED).put("title", label)
            when (cardType) {
                "energy-gas-graph", "energy-water-graph" -> card.put("grid_options", width(24))
                "energy-sources-table" -> card.put("types", JSONArray(listOf(type))).put("grid_options", width(12))
                "gas-sankey", "water-sankey" -> {
                    val group = EnergyPanel.groupDevices(devices, areaOf) { it.statConsumption }
                    card.put("group_by_floor", group).put("group_by_area", group).put("grid_options", width(24))
                }
            }
            sectionCards.put(card)
        }
        val sections = JSONArray().put(grid(sectionCards).put("column_span", 3))
        return JSONObject().put("title", title).put("type", "sections").put("max_columns", 3)
            .put("sections", sections)
            .put("footer", JSONObject().put("card", ElectricityView.datePicker(prefs, listOf(type))))
    }

    fun now(prefs: EnergyPrefs, power: Boolean, cards: List<String>, areaOf: (String) -> String?, text: (String) -> String): JSONObject? {
        val title = text("ui.panel.energy.title.now").ifEmpty { return null }
        val charts = JSONArray()
        for (type in cards) {
            val label = text(titles[type] ?: return null).ifEmpty { return null }
            val card = item(type, EnergyPanel.NOW).put("title", label).put("grid_options", width(36))
            val flowDevices = when (type) {
                "power-sankey" -> prefs.deviceConsumption
                "water-flow-sankey" -> prefs.deviceConsumptionWater
                "gas-flow-sankey" -> prefs.deviceConsumptionGas
                else -> null
            }
            if (flowDevices != null) {
                val group = EnergyPanel.groupDevices(flowDevices, areaOf) { it.statRate }
                card.put("group_by_area", group).put("group_by_floor", group)
            }
            charts.put(card)
        }
        val view = JSONObject().put("title", title).put("type", "sections").put("sections", JSONArray().put(grid(charts)))
        val badges = JSONArray()
        if (power) badges.put(item("power-total", EnergyPanel.NOW))
        if (prefs.sources.any { it.type == "gas" && !it.stat("stat_rate").isNullOrEmpty() }) badges.put(item("gas-total", EnergyPanel.NOW))
        if (prefs.sources.any { it.type == "water" && !it.stat("stat_rate").isNullOrEmpty() }) badges.put(item("water-total", EnergyPanel.NOW))
        val charge = prefs.sources.filter { it.type == "battery" && !it.stat("stat_soc").isNullOrEmpty() }
        for (battery in charge) {
            val badge = JSONObject().put("type", "entity").put("entity", battery.stat("stat_soc"))
            if (charge.size > 1) badge.put("show_name", true).put("name", battery.stat("name"))
            badges.put(badge)
        }
        if (badges.length() > 0) view.put("badges", badges)
        return view
    }
}
