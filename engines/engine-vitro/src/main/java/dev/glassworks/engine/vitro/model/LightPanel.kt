/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * HA's Lights panel (`/light`, `src/panels/light/ha-panel-light.ts`) and its `light` view strategy
 * (`src/panels/light/strategies/light-view-strategy.ts`), ported from its frontend (Apache-2.0) at the build the parity
 * harness pins (20261125.1). The panel has no Lovelace config: it draws one view, generated from the `light` strategy,
 * under its own header (`ha-top-app-bar-fixed`): the title "Lights" and, opened with `?historyBack` (as the Home panel's
 * Lights summary opens it), a back arrow that goes Back (`goBack()`). Without `historyBack` the header holds the
 * sidebar's menu button, which Vitro doesn't draw: that page stays HA's ([webOnly]).
 *
 * Vitro draws the view as a subview, whose toolbar is the panel's header ([dev.glassworks.engine.vitro.ui.subviewBackRow]
 * draws it with the header's padding, [isPanelPath]), and whose Back goes the way `goBack()` does.
 */
object LightPanel {
    /** The panel's url path and its `get_panels` `component_name`. */
    const val PANEL = "light"

    /** The view strategy the panel generates its one view from (`LIGHT_LOVELACE_VIEW_CONFIG`). */
    const val TYPE = "light"

    /** `lightEntityFilters`: every light that isn't a config or diagnostic entity. */
    private val LIGHT_FILTER = HomeEntityFilters.EntityFilter(domains = setOf("light"), categories = setOf("none"))

    /** The sections view's columns (`max_columns`). */
    private const val MAX_COLUMNS = 2

    /**
     * The panel's config as Vitro reads it: `{views: [LIGHT_LOVELACE_VIEW_CONFIG]}`, the `rawConfig` HA's panel gives
     * its `hui-view`. [generates] knows it; [expand] makes its view.
     */
    fun config(): JSONObject = JSONObject().put("views", JSONArray().put(JSONObject().put("strategy", JSONObject().put("type", TYPE))))

    /** True when [dashboard], at [urlPath], is the panel's config ([config]). */
    fun uses(dashboard: JSONObject?, urlPath: String?): Boolean {
        if (urlPath != PANEL) return false
        val views = dashboard?.optJSONArray("views") ?: return false
        return views.length() == 1 && views.optJSONObject(0)?.optJSONObject("strategy")?.opt("type") == TYPE
    }

    /**
     * True when [urlPath] is the panel's and HA doesn't list it for this user ([panels], `get_panels`' url paths to
     * their `component_name`; null when HA refused them. A pending answer is the caller's to wait for): HA's page answers there, not Vitro.
     */
    fun unlisted(urlPath: String?, panels: Map<String, String>?): Boolean = urlPath == PANEL && panels?.get(PANEL) != PANEL

    /** True when [path] (`/light`, from [dev.glassworks.engine.vitro.ui.VitroView.dashboardRoot]) is the panel's. */
    fun isPanelPath(path: String?): Boolean = path == "/$PANEL"

    /**
     * True when [url] opens the panel without `historyBack`: its header then holds the sidebar's menu button, not a back
     * arrow, and the page is HA's to draw. With it, Vitro draws the panel.
     */
    fun webOnly(url: String): Boolean = LovelaceParser.parseRoute(url).first == PANEL && !historyBack(url)

    /** [url]'s query names `historyBack` (`URLSearchParams.has`: with a value or without). */
    fun historyBack(url: String): Boolean {
        val query = runCatching { java.net.URI(url).rawQuery }.getOrNull() ?: return false
        return query.split('&').any { it == "historyBack" || it.startsWith("historyBack=") }
    }

    /** What the strategy reads from `hass`. */
    class Inputs(
        /** `Object.keys(hass.states)`. */
        val entityIds: List<String>,
        val registries: HomeEntityFilters.Registries,
        /** `hass.localize`, with its placeholders. */
        val localize: (String, Map<String, String>) -> String,
        /** `hass.panels.home`: HA lists its Home panel for this user, so an area's heading opens its view there. */
        val homePanel: Boolean,
    ) {
        private val stateIds = entityIds.toHashSet()
        fun hasState(id: String) = id in stateIds
        fun ui(key: String) = localize(key, emptyMap())
    }

    /**
     * The panel's dashboard: its one view generated ([generate]), with the panel's header as the view's toolbar: a
     * subview titled `panel.light`.
     */
    fun dashboard(inputs: Inputs): JSONObject {
        val view = generate(inputs).put("subview", true).put("title", inputs.ui("panel.light"))
        return JSONObject().put("views", JSONArray().put(view))
    }

    /** `LightViewStrategy.generate`. */
    fun generate(inputs: Inputs): JSONObject {
        val reg = inputs.registries
        val hierarchy = HomeEntityFilters.hierarchy(reg)
        val lightFilter = HomeEntityFilters.filter(LIGHT_FILTER, reg, { null }, inputs::hasState)
        val entities = HomeEntityFilters.findEntities(inputs.entityIds, listOf(lightFilter))
        val floorCount = hierarchy.floors.size + if (hierarchy.areas.isNotEmpty()) 1 else 0
        val sections = ArrayList<JSONObject>()

        for ((floorId, areaIds) in hierarchy.floors) {
            val floor = reg.floors.getValue(floorId)
            val heading = JSONObject().put("type", "heading")
                .put("heading", if (floorCount > 1) floor.name else inputs.ui("ui.panel.lovelace.strategy.home.areas"))
                .put("icon", floor.icon ?: HomeOverviewStrategy.floorDefaultIcon(floor.level))
            val areaCards = areaCards(areaIds, entities, inputs)
            if (areaCards.isNotEmpty()) sections += section(listOf(heading) + areaCards)
        }

        if (hierarchy.areas.isNotEmpty()) {
            val heading = JSONObject().put("type", "heading").put(
                "heading",
                inputs.ui(if (floorCount > 1) "ui.panel.lovelace.strategy.home.other_areas" else "ui.panel.lovelace.strategy.home.areas"),
            )
            val areaCards = areaCards(hierarchy.areas, entities, inputs)
            if (areaCards.isNotEmpty()) sections += section(listOf(heading) + areaCards)
        }

        val unassignedFilter = HomeEntityFilters.filter(HomeEntityFilters.EntityFilter(areas = setOf(null)), reg, { null }, inputs::hasState)
        val unassigned = entities.filter(unassignedFilter).map(::tile)
        if (unassigned.isNotEmpty()) {
            val heading = JSONObject().put("type", "heading").put(
                "heading",
                inputs.ui(if (sections.isNotEmpty()) "ui.panel.lovelace.strategy.light.other_lights" else "ui.panel.lovelace.strategy.light.lights"),
            )
            sections += section(listOf(heading) + unassigned)
        }

        return JSONObject().put("type", "sections").put("max_columns", MAX_COLUMNS)
            .put("sections", JSONArray().also { a -> sections.forEach { a.put(it) } })
    }

    /** `processAreasForLight`: each area with a light, its heading, its desktop toggle group and its lights' tiles. */
    private fun areaCards(areaIds: List<String>, entities: List<String>, inputs: Inputs): List<JSONObject> {
        val reg = inputs.registries
        val cards = ArrayList<JSONObject>()
        for (areaId in areaIds) {
            val area = reg.areas[areaId] ?: continue
            val inArea = HomeEntityFilters.filter(HomeEntityFilters.EntityFilter(areas = setOf(area.id)), reg, { null }, inputs::hasState)
            val areaLights = entities.filter(inArea)
            if (areaLights.isEmpty()) continue
            val anyOn = JSONObject().put("condition", "or").put("conditions", JSONArray().also { a ->
                areaLights.forEach { a.put(JSONObject().put("condition", "state").put("entity", it).put("state", "on")) }
            })
            val target = JSONObject().put("area_id", area.id)
            val offBadge = JSONObject().put("type", "button").put("icon", "mdi:power")
                .put("text", inputs.ui("ui.panel.lovelace.strategy.light.off"))
                .put("label", inputs.localize("ui.panel.lovelace.strategy.light.turn_on_area", mapOf("area" to area.name)))
                .put("tap_action", JSONObject().put("action", "perform-action").put("perform_action", "light.turn_on").put("target", target))
                .put("visibility", JSONArray().put(smallScreen()).put(JSONObject().put("condition", "not").put("conditions", JSONArray().put(anyOn))))
            val onBadge = JSONObject().put("type", "button").put("icon", "mdi:power").put("color", "orange")
                .put("text", inputs.ui("ui.panel.lovelace.strategy.light.on"))
                .put("label", inputs.localize("ui.panel.lovelace.strategy.light.turn_off_area", mapOf("area" to area.name)))
                .put("tap_action", JSONObject().put("action", "perform-action").put("perform_action", "light.turn_off")
                    .put("target", JSONObject(target.toString())))
                .put("visibility", JSONArray().put(smallScreen()).put(JSONObject(anyOn.toString())))
            val heading = JSONObject().put("heading_style", "subtitle").put("type", "heading").put("heading", area.name)
            // `tap_action: hass.panels.home ? {...} : undefined`: no key at all without the Home panel.
            if (inputs.homePanel) {
                heading.put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "/home/areas-${area.id}"))
            }
            cards += heading.put("badges", JSONArray().put(offBadge).put(onBadge))
            cards += JSONObject().put("type", "toggle-group").put("color", "amber")
                .put("entities", JSONArray().also { a -> areaLights.forEach { a.put(it) } })
                .put("visibility", JSONArray().put(largeScreen())).put("grid_options", gridOptions())
            areaLights.forEachIndexed { i, id ->
                // A blank card before every third light, so the tiles line up under the toggle group on a large screen.
                if (i % 3 == 0 && i != 0) {
                    cards += JSONObject().put("type", "vertical-stack").put("cards", JSONArray())
                        .put("visibility", JSONArray().put(largeScreen())).put("grid_options", gridOptions())
                }
                cards += tile(id)
            }
        }
        return cards
    }

    /** `computeAreaTileCardConfig(hass, false)` for a light: a plain tile (only a camera gets another card). */
    private fun tile(entityId: String) = JSONObject().put("type", "tile").put("entity", entityId)

    private fun section(cards: List<JSONObject>) = JSONObject().put("type", "grid").put("column_span", MAX_COLUMNS)
        .put("cards", JSONArray().also { a -> cards.forEach { a.put(it) } })

    private fun gridOptions() = JSONObject().put("columns", 6).put("rows", 1)

    /** `LARGE_SCREEN_CONDITION` (`helpers/view-columns-conditions.ts`). */
    private fun largeScreen() = JSONObject().put("condition", "view_columns").put("min", 2)

    /** `SMALL_SCREEN_CONDITION`. */
    private fun smallScreen() = JSONObject().put("condition", "view_columns").put("max", 1)
}
