/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.model.HomeEntityFilters.Area
import dev.glassworks.engine.vitro.model.HomeEntityFilters.EntityFilter
import org.json.JSONArray
import org.json.JSONObject

/** HA frontend 20261125.1 (Apache-2.0), `home-area-view-strategy.ts`, for a member of the Home panel. */
internal class HomeAreaStrategy(
    private val inputs: HomeOverviewStrategy.Inputs,
    private val attributes: (String) -> JSONObject?,
    private val deviceName: (String) -> String?,
) {
    private val reg = inputs.registries
    private fun filter(f: EntityFilter) = HomeEntityFilters.filter(f, reg, inputs.deviceClass, inputs::hasState)

    // One dashboard expands every room. Resolve area membership once, in HA state order, including inherited areas.
    private val byArea = inputs.entityIds.filter(filter(EntityFilter())).groupBy { reg.context(it).area?.id }
    private val primary = filter(EntityFilter(categories = setOf("none")))
    private val battery = filter(EntityFilter(domains = setOf("sensor"), deviceClasses = setOf("battery")))

    fun generate(area: Area): JSONObject {
        val ids = byArea[area.id].orEmpty()
        val sections = JSONArray()
        val used = HashSet<String>()
        fun summary(key: String, label: String, filters: List<HomeSummaries.Filter>) {
            // A window may appear in both Climate and Security. Exclude it only from the later device sections.
            val found = HomeEntityFilters.findEntities(ids, filters.map { filter(it.entityFilter) })
            if (found.isEmpty()) return
            used.addAll(found)
            val heading = heading(label).put("icon", HomeSummaries.ICONS.getValue(key))
            val panel = if (key == "media_players") "media-players" else if (key in inputs.panels) "/$key" else null
            if (panel != null) heading.put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "$panel?historyBack=1"))
            if (key == "light") heading.put("badges", LightPanel.powerBadges(area, found, inputs.localize, smallOnly = false))
            sections.put(grid(heading, found))
        }
        summary("light", inputs.ui("panel.light"), HomeSummaries.LIGHT)
        summary("climate", inputs.ui("panel.climate"), HomeOverviewStrategy.CLIMATE)
        summary("security", inputs.ui("panel.security"), HomeSummaries.SECURITY)
        summary("media_players", inputs.ui("ui.panel.lovelace.strategy.home.summary_list.media_players"), HomeSummaries.MEDIA_PLAYERS)

        fun actions(domain: String) = ids.filter(filter(EntityFilter(domains = setOf(domain), categories = setOf("none"))))
        val scenes = actions("scene")
        val automations = actions("automation")
        if (scenes.isNotEmpty()) sections.put(grid(heading(inputs.ui("ui.panel.lovelace.strategy.home.scenes")).put("icon", "mdi:palette"), scenes))
        used.addAll(scenes)
        used.addAll(automations)
        // HA excludes people but retains Maintenance entities, including batteries, for device groups.
        val remaining = ids.filterNot { it in used || it.startsWith("person.") }
        addDevices(sections, remaining)
        if (automations.isNotEmpty()) {
            sections.put(grid(heading(inputs.ui("ui.panel.lovelace.strategy.home.automations")).put("icon", "mdi:robot"), automations))
        }
        if (sections.length() == 0) return empty(area)
        if (sections.length() == 1) sections.getJSONObject(0).put("column_span", 2)
        val badges = JSONArray()
        fun sensor(id: String, color: String) = badges.put(JSONObject().put("entity", id).put("type", "entity").put("color", color))
        area.temperatureEntityId?.let { sensor(it, "red") }
        area.humidityEntityId?.let { sensor(it, "indigo") }
        return JSONObject().put("type", "sections").put("header", JSONObject().put("badges_position", "bottom"))
            .put("max_columns", sections.length().coerceIn(2, 3)).put("sections", sections).put("badges", badges)
    }

    private fun addDevices(sections: JSONArray, ids: List<String>) {
        val groups = ids.groupBy { reg.context(it).device }
        val devices = HomeEntityFilters.jsObjectOrder(groups.keys.filterNotNull()) { it.id }
        var first = true
        for (device in devices.values + listOf(null)) {
            val group = groups[device] ?: continue
            val tiles = group.filter { !battery(it) && primary(it) }
            if (tiles.isEmpty()) continue
            if (first) {
                sections.put(grid(heading("").put("heading_style", "subtitle"), emptyList()).put("column_span", 3))
                first = false
            }
            val name = if (device == null) inputs.ui("ui.panel.lovelace.strategy.home.others")
                else deviceName(device.id)?.trim().orEmpty().ifEmpty { inputs.ui("ui.panel.lovelace.strategy.home.unnamed_device") }
            val badges = JSONArray()
            group.firstOrNull(battery)?.let {
                badges.put(JSONObject().put("entity", it).put("type", "entity").put("tap_action", JSONObject().put("action", "more-info")))
            }
            sections.put(grid(heading(name).put("badges", badges), tiles, entityNames = true))
        }
    }

    private fun heading(text: String) = JSONObject().put("type", "heading").put("heading", text)

    private fun grid(heading: JSONObject, ids: List<String>, entityNames: Boolean = false): JSONObject {
        val cards = JSONArray().put(heading)
        for (id in ids) {
            val card = if (id.startsWith("camera.")) HomeOverviewStrategy.favoriteCard(id) else ClimatePanel.tile(id, attributes)
            if (entityNames) card.put("name", JSONObject().put("type", "entity"))
            cards.put(card)
        }
        return JSONObject().put("type", "grid").put("cards", cards)
    }

    private fun empty(area: Area): JSONObject {
        val card = JSONObject().put("type", "empty-state").put("icon", area.icon ?: "mdi:shape-square-rounded-plus").put("content_only", true)
            .put("title", inputs.ui("ui.panel.lovelace.strategy.home-area.no_devices_title"))
            .put("content", inputs.ui("ui.panel.lovelace.strategy.home-area.no_devices_content"))
        return JSONObject().put("type", "panel").put("cards", JSONArray().put(card))
    }
}
