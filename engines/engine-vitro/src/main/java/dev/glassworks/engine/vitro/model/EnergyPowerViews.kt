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
    private val tabs = mapOf("gas" to "ui.panel.energy.title.gas", "water" to "ui.panel.energy.title.water")

    /**
     * The title of a card by its key: the resources' device charts are called as electricity's. Heat's words came with 2027.1, and
     * the frontend the tests' words are from doesn't have them yet: they're put together, as `localize`'s own callers do.
     */
    private fun titleOf(key: String): String? = titles[key] ?: when {
        key == "energy-heat-graph" || key == "heat-sankey" || key == "heat-flow-sankey" -> CARDS + key.replace('-', '_') + "_title"
        key.endsWith("-devices-detail-graph") -> "ui.panel.energy.cards.energy_devices_detail_graph_title"
        key.endsWith("-devices-graph") -> "ui.panel.energy.cards.energy_devices_graph_title"
        else -> null
    }

    /**
     * The card [resource]'s [key] makes: its own type, and since 2027.1 the one all resources share, which names it
     * (`energy-resource-view-strategy.ts`). `hidden_cards` keeps the older names.
     */
    private fun metered(prefs: EnergyPrefs, resource: String, key: String, collection: String): JSONObject {
        if (!prefs.byResource) return item(key, collection)
        val type = when (key) {
            EnergyPanel.graphOf(resource) -> "energy-resource-graph"
            "$resource-sankey" -> "energy-resource-sankey"
            "$resource-flow-sankey" -> "energy-resource-flow-sankey"
            "$resource-devices-graph" -> "energy-devices-graph"
            else -> "energy-devices-detail-graph"
        }
        return item(type, collection).put("resource", resource)
    }

    private const val CARDS = "ui.panel.energy.cards."

    private fun item(type: String, key: String) = JSONObject().put("type", type).put("collection_key", key)
    private fun grid(cards: JSONArray) = JSONObject().put("type", "grid").put("cards", cards)
    private fun width(columns: Int) = JSONObject().put("columns", columns)

    fun summary(prefs: EnergyPrefs, cards: List<String>, text: (String) -> String): JSONObject? {
        val title = text("ui.panel.energy.title.overview").ifEmpty { return null }
        val compare = item("energy-compare", EnergyPanel.DATED).put("grid_options", JSONObject().put("columns", "full"))
        val sections = JSONArray().put(grid(JSONArray().put(compare)).put("column_span", 3))
        for (type in cards) {
            val resource = EnergyPanel.METERED.firstOrNull { type == EnergyPanel.graphOf(it) }
            val graph = resource == null || prefs.sources.any { it.type == resource }
            val actual = if (graph) type else "$resource-sankey"
            val label = text(titleOf(actual) ?: return null).ifEmpty { return null }
            val card = (if (resource == null) item(actual, EnergyPanel.DATED) else metered(prefs, resource, actual, EnergyPanel.DATED)).put("title", label)
            when {
                type == "energy-sources-table" -> card.put("show_only_totals", true)
                type == "power-sources-graph" -> card.put("combine_sources", true).put("show_legend", false)
                type == "energy-usage-graph" || resource != null && graph -> card.put("combine_sources", true)
            }
            sections.put(grid(JSONArray().put(card)))
        }
        return JSONObject().put("title", title).put("type", "sections").put("sections", sections)
            .put("dense_section_placement", true).put("max_columns", 3)
            .put("footer", JSONObject().put("card", ElectricityView.datePicker()))
    }

    fun utility(type: String, prefs: EnergyPrefs, cards: List<String>, areaOf: (String) -> String?, text: (String) -> String): JSONObject? {
        val title = text(tabs[type] ?: "ui.panel.energy.title.$type").ifEmpty { return null }
        val sectionCards = JSONArray().put(item("energy-compare", EnergyPanel.DATED).put("grid_options", width(36)))
        val devices = prefs.devicesOf(type)
        for (cardType in cards) {
            val label = text(titleOf(cardType) ?: return null).ifEmpty { return null }
            val shared = cardType == "energy-sources-table"
            val card = (if (shared) item(cardType, EnergyPanel.DATED) else metered(prefs, type, cardType, EnergyPanel.DATED)).put("title", label)
            when (cardType) {
                EnergyPanel.graphOf(type) -> card.put("grid_options", width(24))
                "$type-devices-detail-graph" -> card.put("grid_options", width(36))
                "$type-devices-graph" -> card.put("grid_options", width(12))
                "energy-sources-table" -> card.put("types", JSONArray(listOf(type))).put("grid_options", width(12))
                "$type-sankey" -> {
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
            val label = text(titleOf(type) ?: return null).ifEmpty { return null }
            val resource = EnergyPanel.METERED.firstOrNull { type == "$it-flow-sankey" }
            val card = (if (resource == null) item(type, EnergyPanel.NOW) else metered(prefs, resource, type, EnergyPanel.NOW))
                .put("title", label).put("grid_options", width(36))
            val flowDevices = if (type == "power-sankey") prefs.deviceConsumption else resource?.let(prefs::devicesOf)
            if (flowDevices != null) {
                val group = EnergyPanel.groupDevices(flowDevices, areaOf) { it.statRate }
                card.put("group_by_area", group).put("group_by_floor", group)
            }
            charts.put(card)
        }
        val view = JSONObject().put("title", title).put("type", "sections").put("sections", JSONArray().put(grid(charts)))
        val badges = JSONArray()
        if (power) badges.put(item("power-total", EnergyPanel.NOW))
        for (resource in EnergyPanel.METERED) if (prefs.sources.any { it.type == resource && !it.stat("stat_rate").isNullOrEmpty() }) {
            badges.put(if (prefs.byResource) item("energy-rate-total", EnergyPanel.NOW).put("resource", resource) else item("$resource-total", EnergyPanel.NOW))
        }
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
