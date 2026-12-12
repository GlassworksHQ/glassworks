/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * HA frontend 20261125.1 (Apache-2.0), `panels/maintenance/strategies/maintenance-view-strategy.ts`.
 * The Home summary counts low batteries and active problems. The page lists every matching sensor.
 */
object MaintenancePanel {
    const val PANEL = "maintenance"
    private const val COLUMNS = 2

    /** [attributes] preserves HA's state order within each filter. */
    fun dashboard(
        attributes: Map<String, JSONObject>,
        reg: HomeEntityFilters.Registries,
        localize: (String, Map<String, String>) -> String,
        homePanel: Boolean,
    ): JSONObject {
        fun text(key: String) = localize(key, emptyMap())
        fun deviceClass(id: String) = attributes[id]?.opt("device_class")
        val filters = HomeSummaries.MAINTENANCE.map {
            HomeEntityFilters.filter(it.entityFilter, reg, ::deviceClass, attributes::containsKey)
        }
        val byArea = HomeEntityFilters.findEntities(attributes.keys.toList(), filters).groupBy { reg.context(it).area?.id }
        val hierarchy = HomeEntityFilters.hierarchy(reg)
        val multiple = hierarchy.floors.size + (if (hierarchy.areas.isEmpty()) 0 else 1) > 1
        val sections = JSONArray()
        val areas = text("ui.panel.lovelace.strategy.home.areas")
        val other = text("ui.panel.lovelace.strategy.maintenance.other_devices")

        fun heading(label: String) = JSONObject().put("type", "heading").put("heading", label)
        fun tile(id: String): JSONObject {
            val entity = JSONObject().put("type", "entity")
            val device = JSONObject().put("type", "device")
            val name: Any = when {
                reg.entities[id]?.deviceId == null -> entity
                deviceClass(id) == "problem" -> JSONArray().put(device).put(entity)
                else -> device
            }
            return JSONObject().put("type", "tile").put("entity", id).put("name", name)
        }
        fun add(cards: JSONArray) {
            if (cards.length() > 1) {
                sections.put(JSONObject().put("type", "grid").put("column_span", COLUMNS).put("cards", cards))
            }
        }
        fun addAreas(title: JSONObject, areaIds: List<String>) {
            val cards = JSONArray().put(title)
            for (areaId in areaIds) {
                val ids = byArea[areaId] ?: continue
                val area = reg.areas.getValue(areaId)
                val subtitle = heading(area.name).put("heading_style", "subtitle")
                if (homePanel) {
                    subtitle.put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "/home/areas-${area.id}"))
                }
                cards.put(subtitle)
                ids.forEach { cards.put(tile(it)) }
            }
            add(cards)
        }
        for ((floorId, areaIds) in hierarchy.floors) {
            val floor = reg.floors.getValue(floorId)
            val icon = floor.icon ?: HomeOverviewStrategy.floorDefaultIcon(floor.level)
            addAreas(heading(if (multiple) floor.name else areas).put("icon", icon), areaIds)
        }
        if (hierarchy.areas.isNotEmpty()) addAreas(heading(if (multiple) other else areas), hierarchy.areas)
        byArea[null]?.let { ids ->
            val label = if (sections.length() > 0) other else text("ui.panel.lovelace.strategy.maintenance.devices")
            val cards = JSONArray().put(heading(label))
            ids.forEach { cards.put(tile(it)) }
            add(cards)
        }
        val view = JSONObject().put("type", "sections").put("max_columns", COLUMNS).put("sections", sections)
            .put("subview", true).put("title", text("panel.maintenance"))
        return JSONObject().put("views", JSONArray().put(view))
    }
}
