/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.model.HomeEntityFilters.Area
import dev.glassworks.engine.vitro.model.HomeEntityFilters.EntityFilter
import org.json.JSONArray
import org.json.JSONObject

/** HA frontend 20260930.5–20261125.5 (Apache-2.0), `home-area-view-strategy.ts`. */
internal class HomeAreaStrategy(
    private val inputs: HomeOverviewStrategy.Inputs,
    private val attributes: (String) -> JSONObject?,
    private val modernNames: Boolean = true,
    private val lights: RoomLights = RoomLights.WholeArea,
) {
    private val reg = inputs.registries
    private fun filter(f: EntityFilter) = HomeEntityFilters.filter(f, reg, inputs.deviceClass, inputs::hasState)

    // One dashboard expands every room. Resolve area membership once, in HA state order, including inherited areas.
    private val byArea = inputs.entityIds.filter(filter(EntityFilter())).groupBy { reg.context(it).area?.id }
    private val primary = filter(EntityFilter(categories = setOf("none")))
    private val battery = filter(EntityFilter(domains = setOf("sensor"), deviceClasses = setOf("battery")))

    fun generate(area: Area, homePanel: Boolean = true): JSONObject {
        val ids = byArea[area.id].orEmpty()
        val sections = JSONArray()
        val used = HashSet<String>()
        fun summary(key: String, label: String, filters: List<HomeSummaries.Filter>) {
            // A window may appear in both Climate and Security. Exclude it only from the later device sections.
            val matches = HomeEntityFilters.findEntities(ids, filters.map { filter(it.entityFilter) })
            val found = if (key == "light") lights.filter(matches) else matches
            if (key == "light" && matches.isNotEmpty() && lights == RoomLights.Unavailable) {
                used.addAll(matches)
                val warning = RoomLights.warning(label, inputs.ui("state.default.unavailable"))
                sections.put(JSONObject().put("type", "grid").put("cards", JSONArray().put(warning)))
            }
            if (found.isEmpty()) return
            used.addAll(found)
            val heading = heading(label).put("icon", HomeSummaries.ICONS.getValue(key))
            val panel = if (key == "media_players") "media-players" else if (key in inputs.panels) "/$key" else null
            if (panel != null) heading.put("tap_action", navigate("$panel?historyBack=1"))
            if (key == "light") {
                val badges = LightPanel.powerBadges(area, found, inputs.localize, lights, smallOnly = false)
                if (!modernNames) for (i in 0 until badges.length()) badges.getJSONObject(i).remove("label")
                heading.put("badges", badges)
            }
            sections.put(grid(heading, found, area))
        }
        summary("light", inputs.ui("panel.light"), HomeSummaries.LIGHT)
        summary("climate", inputs.ui("panel.climate"), HomeOverviewStrategy.CLIMATE)
        summary("security", inputs.ui("panel.security"), HomeSummaries.SECURITY)
        summary("media_players", inputs.ui("ui.panel.lovelace.strategy.home.summary_list.media_players"), HomeSummaries.MEDIA_PLAYERS)

        fun actions(domain: String) = ids.filter(filter(EntityFilter(domains = setOf(domain), categories = setOf("none"))))
        val scenes = actions("scene")
        val automations = actions("automation")
        if (scenes.isNotEmpty()) {
            val scenesHeading = heading(inputs.ui("ui.panel.lovelace.strategy.home.scenes"), "/config/scene/dashboard")
            sections.put(grid(scenesHeading.put("icon", "mdi:palette"), scenes, area))
        }
        used.addAll(scenes)
        used.addAll(automations)
        // HA excludes people but retains Maintenance entities, including batteries, for device groups.
        val remaining = ids.filterNot { it in used || it.startsWith("person.") }
        addDevices(sections, remaining)
        if (automations.isNotEmpty()) {
            val automationsHeading = heading(inputs.ui("ui.panel.lovelace.strategy.home.automations"), "/config/automation/dashboard")
            sections.put(grid(automationsHeading.put("icon", "mdi:robot"), automations, area))
        }
        if (sections.length() == 0) return empty(area, homePanel)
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
                else device.name.ifEmpty { inputs.ui("ui.panel.lovelace.strategy.home.unnamed_device") }
            val badges = JSONArray()
            group.firstOrNull(battery)?.let {
                badges.put(JSONObject().put("entity", it).put("type", "entity").put("tap_action", JSONObject().put("action", "more-info")))
            }
            val deviceHeading = heading(name, device?.let { "/config/devices/device/${it.id}" })
            sections.put(grid(deviceHeading.put("badges", badges), tiles))
        }
    }

    private fun heading(text: String, adminPath: String? = null) = JSONObject().put("type", "heading").put("heading", text).apply {
        if (inputs.isAdmin && adminPath != null) put("tap_action", navigate(adminPath))
    }

    private fun navigate(path: String) = JSONObject().put("action", "navigate").put("navigation_path", path)

    private fun grid(heading: JSONObject, ids: List<String>, area: Area? = null): JSONObject {
        val cards = JSONArray().put(heading)
        for (id in ids) {
            val card = if (id.startsWith("camera.")) HomeOverviewStrategy.favoriteCard(id) else ClimatePanel.tile(id, attributes)
            if (area == null) card.put("name", JSONObject().put("type", "entity"))
            else if (!modernNames && card.text("type") == "tile") shortName(id, area.name)?.let { card.put("name", it) }
            cards.put(card)
        }
        return JSONObject().put("type", "grid").put("cards", cards)
    }

    // October's computeAreaTileCardConfig calls stripPrefixFromEntityName, including its separator order.
    private fun shortName(id: String, prefix: String): String? {
        if (prefix.isBlank()) return null
        val attrs = attributes(id)
        val name = if (attrs?.has("friendly_name") == true) attrs.text("friendly_name") ?: return null
            else id.substringAfter('.').replace('_', ' ')
        for (separator in listOf(" ", ": ", " - ")) {
            val start = prefix + separator
            if (!name.startsWith(start, ignoreCase = true) || name.length == start.length) continue
            val rest = name.substring(start.length)
            val word = rest.substringBefore(' ')
            return if (word.lowercase() != word) rest else rest.replaceFirstChar { it.uppercase() }
        }
        return null
    }

    private fun empty(area: Area, homePanel: Boolean): JSONObject {
        val card = JSONObject().put("type", "empty-state").put("icon", area.icon ?: "mdi:shape-square-rounded-plus").put("content_only", true)
            .put("title", inputs.ui("ui.panel.lovelace.strategy.home-area.no_devices_title"))
            .put("content", inputs.ui("ui.panel.lovelace.strategy.home-area.no_devices_content"))
        if (homePanel && inputs.isAdmin) {
            fun button(icon: String, key: String, action: JSONObject) = JSONObject().put("icon", icon)
                .put("text", inputs.ui("ui.panel.lovelace.strategy.home-area.no_devices_$key"))
                .put("appearance", "plain").put("variant", "brand").put("tap_action", action)
            val add = JSONObject().put("action", "fire-dom-event").put("home_panel", JSONObject().put("type", "add_integration"))
            card.put("buttons", JSONArray().put(button("mdi:plus", "add_device", add))
                .put(button("mdi:home-plus", "assign_device", navigate("/home/other-devices"))))
        }
        return JSONObject().put("type", "panel").put("cards", JSONArray().put(card))
    }
}
