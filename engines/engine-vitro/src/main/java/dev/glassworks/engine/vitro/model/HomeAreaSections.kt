/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * The two-column grids shared by HA's Maintenance and Home Media players strategies (frontend 20261125.1).
 * All floors count towards the heading choice, even those skipped because they have no matching cards.
 */
internal class HomeAreaSections(
    private val areas: String,
    private val otherAreas: String,
    private val devices: String,
    private val otherDevices: String,
) {
    fun view(
        reg: HomeEntityFilters.Registries,
        entityIds: List<String>,
        areaPath: (String) -> String?,
        card: (String) -> JSONObject,
    ): JSONObject {
        val byArea = entityIds.groupBy { reg.context(it).area?.id }
        val hierarchy = HomeEntityFilters.hierarchy(reg)
        val multiple = hierarchy.floors.size + (if (hierarchy.areas.isEmpty()) 0 else 1) > 1
        val sections = JSONArray()

        fun heading(label: String) = JSONObject().put("type", "heading").put("heading", label)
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
                areaPath(area.id)?.let { path ->
                    subtitle.put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", path))
                }
                cards.put(subtitle)
                ids.forEach { cards.put(card(it)) }
            }
            add(cards)
        }
        for ((floorId, areaIds) in hierarchy.floors) {
            val floor = reg.floors.getValue(floorId)
            val icon = floor.icon ?: HomeOverviewStrategy.floorDefaultIcon(floor.level)
            addAreas(heading(if (multiple) floor.name else areas).put("icon", icon), areaIds)
        }
        if (hierarchy.areas.isNotEmpty()) addAreas(heading(if (multiple) otherAreas else areas), hierarchy.areas)
        byArea[null]?.let { ids ->
            val label = if (sections.length() > 0) otherDevices else devices
            val cards = JSONArray().put(heading(label))
            ids.forEach { cards.put(card(it)) }
            add(cards)
        }
        return JSONObject().put("type", "sections").put("max_columns", COLUMNS).put("sections", sections)
    }

    private companion object {
        const val COLUMNS = 2
    }
}
