/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONArray
import org.json.JSONObject

/** HA frontend 20261125.1 (Apache-2.0), `strategies/home/home-other-devices-view-strategy.ts`. */
internal object HomeOtherDevicesStrategy {
    /** [homePanel]: the strategy's `home_panel`, whose page answers the "Assign area" button. */
    fun generate(inputs: HomeOverviewStrategy.Inputs, homePanel: Boolean = true): JSONObject {
        val reg = inputs.registries
        fun filter(f: HomeEntityFilters.EntityFilter) = HomeEntityFilters.filter(f, reg, inputs.deviceClass, inputs::hasState)
        val ids = HomeEntityFilters.findEntities(inputs.entityIds, HomeEntityFilters.OTHER_DEVICES_FILTERS.map(::filter))
        // HA groups before filtering primary entities. Even a diagnostic entity can set its device's position.
        val groups = ids.groupBy { reg.context(it).device }
        val devices = HomeEntityFilters.jsObjectOrder(groups.keys.filterNotNull()) { it.id }
        val primary = filter(HomeEntityFilters.EntityFilter(categories = setOf("none")))
        val sections = JSONArray()
        for (device in devices.values) {
            val entities = groups.getValue(device).filter(primary)
            if (entities.isEmpty()) continue
            val name = device.name.ifEmpty { inputs.ui("ui.panel.lovelace.strategy.home.unnamed_device") }
            sections.put(section(inputs, device.id.takeIf { inputs.isAdmin }, homePanel, name, entities))
        }
        if (sections.length() == 0) return organized(inputs)
        if (sections.length() == 1) sections.getJSONObject(0).put("column_span", 2)
        return JSONObject().put("type", "sections").put("header", JSONObject().put("badges_position", "bottom"))
            .put("max_columns", sections.length().coerceIn(2, 3)).put("sections", sections)
    }

    /** [managed]: the device an administrator can open and give an area; null for anyone else. */
    private fun section(
        inputs: HomeOverviewStrategy.Inputs, managed: String?, homePanel: Boolean, name: String, entities: List<String>,
    ): JSONObject {
        val open = if (managed == null) JSONObject().put("action", "none")
            else JSONObject().put("action", "navigate").put("navigation_path", "/config/devices/device/$managed")
        val badges = JSONArray()
        if (managed != null && homePanel) {
            val assign = JSONObject().put("type", HomeDashboardStrategy.ASSIGN_AREA).put("device_id", managed)
            badges.put(JSONObject().put("type", "button").put("icon", "mdi:home-plus")
                .put("text", inputs.ui("ui.panel.lovelace.strategy.home-other-devices.assign_area"))
                .put("tap_action", JSONObject().put("action", "fire-dom-event").put("home_panel", assign)))
        }
        val heading = JSONObject().put("type", "heading").put("heading", name).put("tap_action", open).put("badges", badges)
        val rows = JSONArray()
        for (id in entities) rows.put(JSONObject().put("entity", id).put("name", JSONObject().put("type", "entity")))
        val card = JSONObject().put("type", "entities").put("entities", rows)
        return JSONObject().put("type", "grid").put("cards", JSONArray().put(heading).put(card))
    }

    private fun organized(inputs: HomeOverviewStrategy.Inputs): JSONObject {
        val card = JSONObject().put("type", "empty-state").put("icon", "mdi:check-all").put("content_only", true)
            .put("title", inputs.ui("ui.panel.lovelace.strategy.home-other-devices.all_organized_title"))
            .put("content", inputs.ui("ui.panel.lovelace.strategy.home-other-devices.all_organized_content"))
        return JSONObject().put("type", "panel").put("cards", JSONArray().put(card))
    }
}
