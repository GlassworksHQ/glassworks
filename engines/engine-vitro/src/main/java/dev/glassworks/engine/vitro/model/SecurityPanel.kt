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
 * admin picks in its editor).
 *
 * The view: the favorites first; then per floor (then the areas on none), each area with a security device, its
 * heading and a tile (a camera's picture) for each; then the devices in no area. Its sidebar, labelled "Devices" and
 * "Activity" (HA's tabs on a single column): the active alerts, each shown while its entity is in an alert state, and
 * the activity log of every security device and person, when the logbook is loaded.
 */
object SecurityPanel {
    /** The panel's url path and its `get_panels` `component_name`. */
    const val PANEL = "security"

    /**
     * The reason an admin's panel is HA's page: HA's header has a pencil for them that opens HA's editor of the panel's
     * alerts and favorites, which Vitro doesn't draw.
     */
    const val ADMIN_EDITS = "admin_edits"

    /** `securityEntityFilters`. */
    private val FILTERS = listOf(
        HomeEntityFilters.EntityFilter(domains = setOf("camera"), categories = setOf("none")),
        HomeEntityFilters.EntityFilter(domains = setOf("alarm_control_panel"), categories = setOf("none")),
        HomeEntityFilters.EntityFilter(domains = setOf("lock"), categories = setOf("none")),
        HomeEntityFilters.EntityFilter(domains = setOf("cover"), deviceClasses = setOf("door", "garage", "gate", "window"), categories = setOf("none")),
        HomeEntityFilters.EntityFilter(
            domains = setOf("binary_sensor"),
            deviceClasses = setOf(
                "lock", "door", "window", "garage_door", "opening",
                "carbon_monoxide", "gas", "glass_break", "moisture", "safety", "smoke", "tamper",
            ),
            categories = setOf("none"),
        ),
        // The tamper sensors also when they're diagnostic.
        HomeEntityFilters.EntityFilter(domains = setOf("binary_sensor"), deviceClasses = setOf("tamper"), categories = setOf("diagnostic")),
    )

    /** `ALERT_DOMAINS` (`common/entity/alert_active.ts`). */
    private val ALERT_DOMAINS = setOf("alarm_control_panel", "binary_sensor", "cover", "lock")

    /** `DANGER_BINARY_SENSOR_DEVICE_CLASSES`: an alert of theirs is red, not amber. */
    private val DANGER_CLASSES = setOf("carbon_monoxide", "gas", "glass_break", "moisture", "safety", "smoke")

    private const val MAX_COLUMNS = 3

    /**
     * The panel's `security` system data (`SecurityFrontendSystemData`), as `_loadConfig` gives the strategy: each
     * alert's entity and its `severity` (null: by its entity), and the favorites. Null lists: none configured.
     */
    class Config(val alertEntities: List<Pair<Any?, Any?>>?, val favoriteEntities: List<Any?>?) {
        companion object {
            /** None: the system data unread or refused (`this._config` undefined). */
            val NONE = Config(null, null)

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
                        val o = a.opt(i) as? JSONObject ?: throw IllegalArgumentException("alert_entities[$i] isn't an object")
                        o.opt("entity") to (if (o.isNull("severity")) null else o.opt("severity"))
                    }
                }
                return Config(alerts, list("favorite_entities")?.let { f -> (0 until f.length()).map { f.opt(it) } })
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
    ): JSONObject {
        val view = generate(entityIds, attributes, reg, localize, homePanel, config, logbook)
            .put("subview", true).put("title", localize("panel.security", emptyMap()))
        return JSONObject().put("views", JSONArray().put(view))
    }

    /**
     * `SecurityViewStrategy.generate` over `Object.keys(hass.states)` ([entityIds]) and each state's attributes
     * ([attributes]; null: no state), the registries, `hass.localize`, `hass.panels.home` ([homePanel]), the panel's
     * [config] and whether the logbook is loaded ([logbook], `isComponentLoaded(hass.config, "logbook")`).
     */
    fun generate(
        entityIds: List<String>,
        attributes: (String) -> JSONObject?,
        reg: HomeEntityFilters.Registries,
        localize: (String, Map<String, String>) -> String,
        homePanel: Boolean,
        config: Config,
        logbook: Boolean,
    ): JSONObject {
        val has: (String) -> Boolean = { attributes(it) != null }
        val deviceClass: (String) -> Any? = { attributes(it)?.let { a -> if (a.isNull("device_class")) null else a.opt("device_class") } }
        val filters = FILTERS.map { HomeEntityFilters.filter(it, reg, deviceClass, has) }
        val hierarchy = HomeEntityFilters.hierarchy(reg)
        val entities = HomeEntityFilters.findEntities(entityIds, filters)
        val sections = JSONArray()
        fun text(key: String) = localize(key, emptyMap())
        fun heading(t: String) = JSONObject().put("type", "heading").put("heading", t)
        fun section(cards: List<JSONObject>) = JSONObject().put("type", "grid").put("column_span", 2).put("cards", JSONArray(cards))

        // `isSecurityPanelEntity` with a state: a favorite that isn't one of the panel's is left out.
        val favorites = config.favoriteEntities.orEmpty().mapNotNull { it as? String }
            .filter { id -> has(id) && filters.any { f -> f(id) } }
        if (favorites.isNotEmpty()) {
            sections.put(section(listOf(heading(text("ui.panel.lovelace.strategy.security.favorites")).put("heading_style", "title")) + favorites.map(::favoriteCard)))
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
        val sidebar = sidebar(entityIds, entities, attributes, config, logbook, ::text) ?: return view
        return view.put("sidebar", sidebar)
    }

    /** The view's sidebar: the active alerts and the activity, or null with neither. */
    private fun sidebar(
        entityIds: List<String>,
        entities: List<String>,
        attributes: (String) -> JSONObject?,
        config: Config,
        logbook: Boolean,
        text: (String) -> String,
    ): JSONObject? {
        val alerts = config.alertEntities?.filter { (entity, _) -> domain(entity) in ALERT_DOMAINS }?.map { (entity, severity) ->
            alertCard(entity as String, severity, attributes(entity))
        }
        // Shown while any alert is (each alert's own conditions, all of them).
        fun anyActive() = JSONArray().put(JSONObject().put("condition", "or").put("conditions", JSONArray().apply {
            alerts!!.forEach { put(JSONObject().put("condition", "and").put("conditions", JSONArray(it.getJSONArray("visibility").toString()))) }
        }))
        val sections = JSONArray()
        if (!alerts.isNullOrEmpty()) {
            val cards = JSONArray().put(JSONObject().put("type", "heading").put("heading", text("ui.panel.lovelace.strategy.security.active_alerts")).put("heading_style", "title"))
            alerts.forEach { cards.put(JSONObject(it.toString()).put("grid_options", JSONObject().put("columns", 12))) }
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
        if (!withLog && !alerts.isNullOrEmpty()) sidebar.put("visibility", anyActive())
        return sidebar.put("content_label", text("ui.panel.lovelace.strategy.security.devices"))
            .put("sidebar_label", text("ui.panel.lovelace.strategy.security.activity"))
    }

    /** `computeDomain(alertEntity.entity)`: an entity id that isn't a string throws, as HA's `.split` does. */
    private fun domain(entity: Any?): String {
        val id = entity as? String ?: throw IllegalArgumentException("an alert's entity isn't an entity id")
        return id.substringBefore('.')
    }

    /** `computeSecurityAlertCardConfig`: red for an alert, amber for a warning, shown while its entity is alerting. */
    private fun alertCard(entity: String, severity: Any?, attrs: JSONObject?): JSONObject {
        val resolved = severity ?: defaultSeverity(entity, attrs)
        val states = alertActiveStates(entity)
        val state: Any = if (states.size == 1) states[0] else JSONArray(states)
        return JSONObject().put("type", "alert").put("entity", entity).put("alert_color", if (resolved == "alert") "red" else "amber")
            .put("visibility", JSONArray().put(JSONObject().put("condition", "state").put("entity", entity).put("state", state)))
    }

    /** `computeDefaultSecurityAlertSeverity`: an alarm panel's, a dangerous binary sensor's alerts; the rest warn. */
    private fun defaultSeverity(entity: String, attrs: JSONObject?): String {
        attrs ?: return "warning"
        return when (entity.substringBefore('.')) {
            "alarm_control_panel" -> "alert"
            "binary_sensor" -> if ((attrs.opt("device_class") as? String) in DANGER_CLASSES) "alert" else "warning"
            else -> "warning"
        }
    }

    /** `computeAlertActiveStates`. */
    private fun alertActiveStates(entity: String): List<String> = when (entity.substringBefore('.')) {
        "alarm_control_panel" -> listOf("triggered")
        "cover" -> listOf("open")
        "lock" -> listOf("jammed", "unlocked", "open")
        else -> listOf("on")
    }

    /** `computeFavoriteCardConfig`: a camera's picture, two tiles' room; any other a tile naming its area. */
    private fun favoriteCard(entity: String): JSONObject =
        if (entity.substringBefore('.') == "camera") {
            JSONObject().put("type", "picture-entity").put("entity", entity).put("show_name", false).put("show_state", false)
                .put("grid_options", JSONObject().put("columns", 6).put("rows", 2))
        } else {
            JSONObject().put("type", "tile").put("entity", entity).put("state_content", JSONArray().put("state").put("area_name"))
                .put("show_entity_picture", true)
        }

    /** `computeAreaTileCardConfig(hass, false)`: a camera's picture, any other a plain tile. */
    private fun areaTile(entity: String): JSONObject =
        if (entity.substringBefore('.') == "camera") {
            JSONObject().put("type", "picture-entity").put("entity", entity).put("show_state", false).put("show_name", false)
                .put("grid_options", JSONObject().put("columns", 6).put("rows", 2))
        } else {
            JSONObject().put("type", "tile").put("entity", entity)
        }
}
