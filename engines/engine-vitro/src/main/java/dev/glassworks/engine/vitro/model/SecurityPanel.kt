/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * HA's Security panel (`/security`, `src/panels/security/ha-panel-security.ts`) and its `security` view strategy
 * (`strategies/security-view-strategy.ts`, `security-alerts.ts`), ported from its frontend (Apache-2.0) at the build the
 * parity harness pins (20261125.1). The panel's shell is the summaries' panels' ([StrategyPanels]); this is its view,
 * titled `panel.security`, generated with the panel's `security` system data ([Config]: the alerts and favorites an
 * admin picks in HA's editor, which the header's pencil opens on HA's page: [dev.glassworks.engine.vitro.ui.HeaderActions]).
 *
 * The view: the favorites first; then per floor (then the areas on none), each area with a security device, its
 * heading and a tile (a camera's picture) for each; then the devices in no area. Its sidebar, labelled "Devices" and
 * "Activity" (HA's tabs on a single column): the active alerts, each shown while its entity is in an alert state, and
 * the activity log of every security device and person, when the logbook is loaded.
 */
object SecurityPanel {
    /** The panel's url path and its `get_panels` `component_name`. */
    const val PANEL = "security"

    /** `ALERT_DOMAINS` (`common/entity/alert_active.ts`). */
    private val ALERT_DOMAINS = setOf("alarm_control_panel", "binary_sensor", "cover", "lock")

    private const val MAX_COLUMNS = 3

    /**
     * The panel's `security` system data (`SecurityFrontendSystemData`), as `_loadConfig` gives the strategy: each
     * alert's entity and its `severity` (null: by its entity), and the favorites. Missing lists mean none are configured.
     */
    class Config private constructor(val alertEntities: List<JSONObject>, val favoriteEntities: List<String>) {
        companion object {
            /** None: the system data unread or refused (`this._config` undefined). */
            val NONE = Config(emptyList(), emptyList())

            /**
             * From the system data's `value` ([value]; null: none). A list that isn't one throws, as the strategy's
             * `.filter` does on it: HA's error card, the panel left to HA.
             */
            fun of(value: JSONObject?): Config {
                value ?: return NONE
                fun list(key: String): JSONArray? = when (val v = value.opt(key)) {
                    null, JSONObject.NULL -> null
                    is JSONArray -> v
                    else -> throw IllegalArgumentException("$key isn't a list")
                }
                val alerts = list("alert_entities")?.let { a ->
                    (0 until a.length()).map { i ->
                        a.opt(i) as? JSONObject ?: throw IllegalArgumentException("alert_entities[$i] isn't an object")
                    }
                }
                val favorites = list("favorite_entities")?.let { f -> (0 until f.length()).mapNotNull { f.opt(it) as? String } }
                return Config(alerts.orEmpty(), favorites.orEmpty())
            }
        }
    }

    /** The panel's dashboard: its one view ([generate]), under the panel's header (a subview titled `panel.security`). */
    fun dashboard(
        entityIds: List<String>,
        attributes: (String) -> JSONObject?,
        reg: HomeEntityFilters.Registries,
        localize: (String, Map<String, String>) -> String,
        homePanel: Boolean,
        config: Config,
        logbook: Boolean,
        hidden: Set<String> = emptySet(),
    ): JSONObject {
        val view = generate(entityIds, attributes, reg, localize, homePanel, config, logbook, hidden)
            .put("subview", true).put("title", localize("panel.security", emptyMap()))
        return JSONObject().put("views", JSONArray().put(view))
    }

    /**
     * `SecurityViewStrategy.generate` over `Object.keys(hass.states)` ([entityIds]) and each state's attributes
     * ([attributes]; null: no state), the registries, `hass.localize`, `hass.panels.home` ([homePanel]), the panel's
     * [config] and whether the logbook is loaded ([logbook], `isComponentLoaded(hass.config, "logbook")`).
     * [hidden]: the devices an administrator hid on the panel (2027.1).
     */
    fun generate(
        entityIds: List<String>,
        attributes: (String) -> JSONObject?,
        reg: HomeEntityFilters.Registries,
        localize: (String, Map<String, String>) -> String,
        homePanel: Boolean,
        config: Config,
        logbook: Boolean,
        hidden: Set<String> = emptySet(),
    ): JSONObject {
        val has: (String) -> Boolean = { attributes(it) != null }
        val deviceClass: (String) -> Any? = { attributes(it)?.let { a -> if (a.isNull("device_class")) null else a.opt("device_class") } }
        val filters = HomeSummaries.SECURITY.map { HomeEntityFilters.filter(it.entityFilter, reg, deviceClass, has) }
        val hierarchy = HomeEntityFilters.hierarchy(reg)
        // `findSecurityEntities(hass, config.hidden)`: for the areas and the activity. Favorites and alerts aren't filtered.
        val entities = HomeEntityFilters.findEntities(entityIds, filters).filterNot(hidden::contains)
        val sections = JSONArray()
        fun text(key: String) = localize(key, emptyMap())
        fun heading(t: String) = JSONObject().put("type", "heading").put("heading", t)
        fun section(cards: List<JSONObject>) = JSONObject().put("type", "grid").put("column_span", 2).put("cards", JSONArray(cards))

        // `isSecurityPanelEntity` with a state: a favorite that isn't one of the panel's is left out.
        val favorites = config.favoriteEntities
            .filter { id -> has(id) && filters.any { f -> f(id) } }
        if (favorites.isNotEmpty()) {
            sections.put(section(listOf(heading(text("ui.panel.lovelace.strategy.security.favorites")).put("heading_style", "title")) + favorites.map(HomeOverviewStrategy::favoriteCard)))
        }

        val floorCount = hierarchy.floors.size + if (hierarchy.areas.isNotEmpty()) 1 else 0
        val areasKey = "ui.panel.lovelace.strategy.home.areas"
        fun areaCards(areaIds: List<String>) = areaIds.flatMap { areaId ->
            val area = reg.areas[areaId] ?: return@flatMap emptyList()
            val inArea = entities.filter(HomeEntityFilters.filter(HomeEntityFilters.EntityFilter(areas = setOf(area.id)), reg, deviceClass, has))
            if (inArea.isEmpty()) return@flatMap emptyList()
            val h = JSONObject().put("heading_style", "subtitle").put("type", "heading").put("heading", area.name)
            // `tap_action: hass.panels.home ? {...} : undefined`: no key at all without the Home panel.
            if (homePanel) h.put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "/home/areas-${area.id}"))
            listOf(h) + inArea.map(::areaTile)
        }
        for ((floorId, areaIds) in hierarchy.floors) {
            val floor = reg.floors.getValue(floorId)
            val cards = areaCards(areaIds)
            if (cards.isEmpty()) continue
            val h = heading(if (floorCount > 1) floor.name else text(areasKey)).put("icon", floor.icon ?: HomeOverviewStrategy.floorDefaultIcon(floor.level))
            sections.put(section(listOf(h) + cards))
        }
        if (hierarchy.areas.isNotEmpty()) {
            val cards = areaCards(hierarchy.areas)
            if (cards.isNotEmpty()) sections.put(section(listOf(heading(text(if (floorCount > 1) "ui.panel.lovelace.strategy.home.other_areas" else areasKey))) + cards))
        }
        val unassigned = entities.filter(HomeEntityFilters.filter(HomeEntityFilters.EntityFilter(areas = setOf(null)), reg, deviceClass, has))
        if (unassigned.isNotEmpty()) {
            val key = if (sections.length() > 0) "ui.panel.lovelace.strategy.security.other_devices" else "ui.panel.lovelace.strategy.security.devices"
            sections.put(section(listOf(heading(text(key))) + unassigned.map(::areaTile)))
        }

        val view = JSONObject().put("type", "sections").put("max_columns", MAX_COLUMNS).put("sections", sections)
        val sidebar = sidebar(entityIds, entities, has, deviceClass, config, logbook, ::text) ?: return view
        return view.put("sidebar", sidebar)
    }

    /** The view's sidebar: the active alerts and the activity, or null with neither. */
    private fun sidebar(
        entityIds: List<String>,
        entities: List<String>,
        has: (String) -> Boolean,
        deviceClass: (String) -> Any?,
        config: Config,
        logbook: Boolean,
        text: (String) -> String,
    ): JSONObject? {
        val alerts = config.alertEntities.mapNotNull { item ->
            val entity = item.opt("entity") as? String ?: throw IllegalArgumentException("an alert needs an entity id")
            if (entity.substringBefore('.') !in ALERT_DOMAINS) return@mapNotNull null
            val severity = HomeOverviewStrategy.severity(item, has, deviceClass)
            JSONObject().put("type", "alert").put("entity", entity)
                .put("alert_color", if (severity == "alert") "red" else "amber")
                .put("visibility", HomeOverviewStrategy.alertVisibility(entity))
                .put("grid_options", JSONObject().put("columns", 12))
        }
        // Shown while any alert is (each alert's own conditions, all of them).
        fun anyActive() = JSONArray().put(JSONObject().put("condition", "or").put("conditions", JSONArray().apply {
            alerts.forEach { put(JSONObject().put("condition", "and").put("conditions", it.getJSONArray("visibility"))) }
        }))
        val sections = JSONArray()
        if (alerts.isNotEmpty()) {
            val cards = JSONArray().put(JSONObject().put("type", "heading").put("heading", text("ui.panel.lovelace.strategy.security.active_alerts")).put("heading_style", "title"))
            alerts.forEach { cards.put(it) }
            sections.put(JSONObject().put("type", "grid").put("visibility", anyActive()).put("cards", cards))
        }
        // The security devices', then every person's (`computeStateDomain(...) === "person"`, in `hass.states`' order).
        val logged = entities + entityIds.filter { it.substringBefore('.') == "person" }
        val withLog = logbook && logged.isNotEmpty()
        if (withLog) {
            val log = JSONObject().put("type", "logbook").put("target", JSONObject().put("entity_id", JSONArray(logged)))
                .put("hours_to_show", 24).put("grid_options", JSONObject().put("columns", 12))
            sections.put(JSONObject().put("type", "grid").put("cards", JSONArray()
                .put(JSONObject().put("type", "heading").put("heading", text("ui.panel.lovelace.strategy.security.activity")).put("heading_style", "title"))
                .put(log)))
        }
        if (sections.length() == 0) return null
        val sidebar = JSONObject().put("sections", sections)
        // The alerts alone: the whole sidebar shows only while one is active.
        if (!withLog && alerts.isNotEmpty()) sidebar.put("visibility", anyActive())
        return sidebar.put("content_label", text("ui.panel.lovelace.strategy.security.devices"))
            .put("sidebar_label", text("ui.panel.lovelace.strategy.security.activity"))
    }

    /** `computeAreaTileCardConfig(hass, false)`: a camera's picture, any other a plain tile. */
    private fun areaTile(entity: String): JSONObject =
        if (entity.substringBefore('.') == "camera") {
            HomeOverviewStrategy.favoriteCard(entity)
        } else {
            JSONObject().put("type", "tile").put("entity", entity)
        }
}
