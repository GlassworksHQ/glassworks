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

    /** [attributes] preserves HA's state order within each filter. [exclusions]: what Home's summary leaves out too (2027.1). */
    fun dashboard(
        attributes: Map<String, JSONObject>,
        reg: HomeEntityFilters.Registries,
        localize: (String, Map<String, String>) -> String,
        homePanel: Boolean,
        exclusions: HomeSummaries.Exclusions? = null,
    ): JSONObject {
        fun text(key: String) = localize(key, emptyMap())
        fun deviceClass(id: String) = attributes[id]?.opt("device_class")
        val filters = HomeSummaries.MAINTENANCE.map {
            HomeEntityFilters.filter(it.entityFilter, reg, ::deviceClass, attributes::containsKey)
        }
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
        val other = text("ui.panel.lovelace.strategy.maintenance.other_devices")
        val view = HomeAreaSections(
            areas = text("ui.panel.lovelace.strategy.home.areas"),
            otherAreas = other,
            devices = text("ui.panel.lovelace.strategy.maintenance.devices"),
            otherDevices = other,
        ).view(reg, HomeEntityFilters.findEntities(attributes.keys.toList(), filters)
            .filter { exclusions == null || exclusions.allows(it, reg.entities[it]?.platform) },
            areaPath = { if (homePanel) "/home/areas-$it" else null }, card = ::tile)
            .put("subview", true).put("title", text("panel.maintenance"))
        return JSONObject().put("views", JSONArray().put(view))
    }
}
