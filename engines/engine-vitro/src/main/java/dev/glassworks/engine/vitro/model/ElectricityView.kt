/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergyStatIds
import org.json.JSONArray
import org.json.JSONObject

/** HA 20261125.5 energy-view-strategy. The sidebar and its single-column copy share the visible card list. */
internal object ElectricityView {
    private val sourceTypes = listOf("grid", "solar", "battery", "home")

    private val titles = mapOf(
        "energy-distribution" to "ui.panel.energy.cards.energy_distribution_title",
        "energy-usage-graph" to "ui.panel.energy.cards.energy_usage_graph_title",
        "energy-solar-graph" to "ui.panel.energy.cards.energy_solar_graph_title",
        "energy-sources-table" to "ui.panel.energy.cards.energy_sources_table_title",
        "energy-devices-detail-graph" to "ui.panel.energy.cards.energy_devices_detail_graph_title",
        "energy-devices-graph" to "ui.panel.energy.cards.energy_devices_graph_title",
        "energy-sankey" to "ui.panel.energy.cards.energy_sankey_title",
    )
    private val gaugeTypes = setOf(
        "energy-grid-neutrality-gauge", "energy-solar-consumed-gauge", "energy-self-sufficiency-gauge", "energy-carbon-consumed-gauge",
    )

    private fun card(type: String) = JSONObject().put("type", type).put("collection_key", EnergyPanel.DATED)
    private fun grid(cards: JSONArray, span: Int) = JSONObject().put("type", "grid").put("cards", cards).put("column_span", span)
    private fun columns(bound: String, count: Int) = JSONArray().put(JSONObject().put("condition", "view_columns").put(bound, count))
    private fun width(count: Int) = JSONObject().put("columns", count)

    /** Home's grid import link. A missing statistic mustn't turn a malformed answer into a smaller setup. */
    private fun supported(prefs: EnergyPrefs): Boolean {
        if (prefs.sources.none { it.type == "grid" && !it.stat("stat_energy_from").isNullOrEmpty() }) return false
        if (prefs.deviceConsumption.any { it.statConsumption.isNullOrEmpty() }) return false
        return prefs.sources.all {
            when (it.type) {
                "grid" -> !it.stat("stat_energy_from").isNullOrEmpty() || !it.stat("stat_energy_to").isNullOrEmpty()
                "battery" -> EnergyStatIds.isBatteryDirections(it) ||
                    (!it.stat("stat_energy_to").isNullOrEmpty() && !it.stat("stat_energy_from").isNullOrEmpty())
                "home" -> !it.stat("stat_energy_to").isNullOrEmpty()
                "solar", "gas", "water" -> !it.stat("stat_energy_from").isNullOrEmpty()
                else -> false
            }
        }
    }

    fun generate(prefs: EnergyPrefs, cards: List<String>, areaOf: (String) -> String?, text: (String) -> String): JSONObject? {
        if (!supported(prefs)) return null
        val title = text("ui.panel.energy.title.electricity").ifEmpty { return null }
        val sections = JSONArray()
        val side = JSONArray()
        val gauges = mutableListOf<String>()
        val main = JSONArray().put(card("energy-compare").put("grid_options", width(36)))
        for (type in cards) {
            if (type in gaugeTypes) {
                gauges.add(type)
                continue
            }
            val item = card(type)
            if (type != "energy-grid-balance") {
                val key = titles[type] ?: return null
                item.put("title", text(key).ifEmpty { return null })
            }
            if (type == "energy-sources-table") item.put("types", JSONArray(sourceTypes))
            if (type == "energy-sankey") {
                val group = groupDevices(prefs.deviceConsumption, areaOf)
                item.put("group_by_floor", group).put("group_by_area", group)
            }
            if (type == "energy-distribution" || type == "energy-grid-balance") {
                side.put(item)
                sections.put(grid(JSONArray().put(item), 1).put("visibility", columns("max", 1)))
            } else main.put(item.put("grid_options", width(36)))
        }
        if (gauges.isNotEmpty()) {
            val paired = gauges.size > 1
            side.put(JSONObject().put("type", "grid").put("columns", if (paired) 2 else 1).put("cards", JSONArray(gauges.map(::card))))
            val narrow = gauges.map { if (paired) card(it).put("grid_options", width(6)) else card(it) }
            sections.put(grid(JSONArray(narrow), 1).put("visibility", columns("max", 1)))
        }
        val sidebar = JSONObject().put("sections", JSONArray().put(JSONObject().put("cards", side))).put("visibility", columns("min", 2))
        return JSONObject().put("title", title).put("type", "sections").put("sections", sections.put(grid(main, 3)))
            .put("sidebar", sidebar).put("footer", JSONObject().put("card", datePicker(prefs)))
    }

    private fun datePicker(prefs: EnergyPrefs): JSONObject {
        val picker = card("energy-date-selection").put("opening_direction", "right").put("vertical_opening_direction", "up")
        val sources = prefs.sources.filter { it.type == "grid" || it.type == "solar" || it.type == "battery" }
        if (sources.distinctBy { it.type }.size < sources.size) picker.put("show_combine_sources", true)
        return picker
    }

    /** HA's shouldShowFloorsAndAreas keeps nested devices together unless both rooms are known and differ. */
    private fun groupDevices(devices: List<EnergyPrefs.DeviceConsumption>, areaOf: (String) -> String?): Boolean {
        val meters = devices.mapNotNull { it.statConsumption }.toSet()
        for (device in devices) {
            val parent = device.raw.opt("included_in_stat") as? String ?: continue
            if (parent !in meters) continue
            val childArea = areaOf(device.statConsumption ?: continue) ?: continue
            val parentArea = areaOf(parent) ?: continue
            if (childArea != parentArea) return false
        }
        return true
    }
}
