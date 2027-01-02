/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * HA's Climate panel (`/climate`, `src/panels/climate/ha-panel-climate.ts`) and its `climate` view strategy
 * (`src/panels/climate/strategies/climate-view-strategy.ts`), ported from its frontend (Apache-2.0) at the build the
 * parity harness pins (20261125.1). The panel's shell is the summaries' panels' ([StrategyPanels]), as the Lights
 * panel's ([LightPanel]); this is its view, titled `panel.climate`.
 *
 * Per floor (then the areas on none), each area with a climate device: a heading, the area's own temperature and
 * humidity sensors as tiles with a trend graph, and a tile for each of its climate devices, each with the feature HA's
 * `computeAreaTileCardConfig(hass, true)` picks for it ([feature]). Then the climate devices in no area.
 */
object ClimatePanel {
    /** The panel's url path and its `get_panels` `component_name`. */
    const val PANEL = "climate"

    /** `climateEntityFilters`. */
    private val FILTERS = listOf(
        HomeEntityFilters.EntityFilter(domains = setOf("climate"), categories = setOf("none")),
        HomeEntityFilters.EntityFilter(domains = setOf("humidifier"), categories = setOf("none")),
        HomeEntityFilters.EntityFilter(domains = setOf("fan"), categories = setOf("none")),
        HomeEntityFilters.EntityFilter(domains = setOf("water_heater"), categories = setOf("none")),
        HomeEntityFilters.EntityFilter(
            domains = setOf("cover"),
            deviceClasses = setOf("awning", "blind", "curtain", "shade", "shutter", "window", "none"),
            categories = setOf("none"),
        ),
        HomeEntityFilters.EntityFilter(domains = setOf("binary_sensor"), deviceClasses = setOf("window"), categories = setOf("none")),
    )

    private const val MAX_COLUMNS = 2

    /**
     * The panel's dashboard: its one view generated ([generate]), under the panel's header (a subview titled
     * `panel.climate`, as [LightPanel.dashboard]).
     */
    fun dashboard(
        entityIds: List<String>,
        attributes: (String) -> JSONObject?,
        reg: HomeEntityFilters.Registries,
        localize: (String, Map<String, String>) -> String,
        homePanel: Boolean,
        hidden: Set<String>? = null,
    ): JSONObject {
        val view = generate(entityIds, attributes, reg, localize, homePanel, hidden).put("subview", true).put("title", localize("panel.climate", emptyMap()))
        return JSONObject().put("views", JSONArray().put(view))
    }

    /**
     * `ClimateViewStrategy.generate` over `Object.keys(hass.states)` ([entityIds]) and each state's attributes
     * ([attributes]; null: no state), the registries, `hass.localize` and `hass.panels.home` ([homePanel]).
     * [hidden]: the devices and area sensors hidden on the panel, null before the 2027.1 settings feed.
     */
    fun generate(
        entityIds: List<String>,
        attributes: (String) -> JSONObject?,
        reg: HomeEntityFilters.Registries,
        localize: (String, Map<String, String>) -> String,
        homePanel: Boolean,
        hidden: Set<String>? = null,
    ): JSONObject {
        val has: (String) -> Boolean = { attributes(it) != null }
        val deviceClass: (String) -> Any? = { attributes(it)?.let { a -> if (a.isNull("device_class")) null else a.opt("device_class") } }
        val hierarchy = HomeEntityFilters.hierarchy(reg)
        val entities = HomeEntityFilters.findEntities(entityIds, FILTERS.map { HomeEntityFilters.filter(it, reg, deviceClass, has) }).filterNot(hidden.orEmpty()::contains)
        // January's findClimateAreaSensors identifies trend tiles by their assigned slot.
        val sensors = buildMap {
            for (area in reg.areas.values) {
                area.temperatureEntityId?.takeIf { has(it) && it !in hidden.orEmpty() }?.let { put(it, "temperature") }
                area.humidityEntityId?.takeIf { has(it) && it !in hidden.orEmpty() }?.let { put(it, "humidity") }
            }
        }
        fun card(id: String, slot: String?): JSONObject {
            val result = tile(id, attributes)
            val kind = (if (hidden == null) slot else sensors[id]) ?: return result
            val name = localize("component.sensor.entity_component." + kind + ".name", emptyMap())
            if (name.isNotEmpty()) result.put("name", name)
            else if (hidden == null) result.put("name", if (kind == "temperature") "Temperature" else "Humidity")
            return result.put("features", trendGraph())
        }
        val floorCount = hierarchy.floors.size + if (hierarchy.areas.isNotEmpty()) 1 else 0
        val sections = JSONArray()
        fun add(heading: JSONObject, cards: List<JSONObject>) {
            if (cards.isEmpty()) return
            val section = JSONArray().put(heading)
            cards.forEach { section.put(it) }
            sections.put(JSONObject().put("type", "grid").put("column_span", MAX_COLUMNS).put("cards", section))
        }
        fun heading(text: String) = JSONObject().put("type", "heading").put("heading", text)
        val areasKey = "ui.panel.lovelace.strategy.home.areas"
        val areaCards = { areaIds: List<String> -> areaCards(areaIds, entities, reg, deviceClass, has, homePanel, sensors, hidden == null, ::card) }

        for ((floorId, areaIds) in hierarchy.floors) {
            val floor = reg.floors.getValue(floorId)
            add(
                heading(if (floorCount > 1) floor.name else localize(areasKey, emptyMap())).put("icon", floor.icon ?: HomeOverviewStrategy.floorDefaultIcon(floor.level)),
                areaCards(areaIds),
            )
        }
        if (hierarchy.areas.isNotEmpty()) {
            add(heading(localize(if (floorCount > 1) "ui.panel.lovelace.strategy.home.other_areas" else areasKey, emptyMap())), areaCards(hierarchy.areas))
        }
        val unassigned = entities.filter(HomeEntityFilters.filter(HomeEntityFilters.EntityFilter(areas = setOf(null)), reg, deviceClass, has))
            .map { card(it, null) }
        add(heading(localize(if (sections.length() > 0) "ui.panel.lovelace.strategy.climate.other_devices" else "ui.panel.lovelace.strategy.climate.devices", emptyMap())), unassigned)

        return JSONObject().put("type", "sections").put("max_columns", MAX_COLUMNS).put("sections", sections)
    }

    /** `processAreasForClimate`: each area's heading, its temperature and humidity sensors' trend graphs, and its devices. */
    private fun areaCards(
        areaIds: List<String>,
        entities: List<String>,
        reg: HomeEntityFilters.Registries,
        deviceClass: (String) -> Any?,
        has: (String) -> Boolean,
        homePanel: Boolean,
        sensors: Map<String, String>,
        legacy: Boolean,
        card: (String, String?) -> JSONObject,
    ): List<JSONObject> {
        val cards = ArrayList<JSONObject>()
        for (areaId in areaIds) {
            val area = reg.areas[areaId] ?: continue
            val inArea = entities.filter(HomeEntityFilters.filter(HomeEntityFilters.EntityFilter(areas = setOf(area.id)), reg, deviceClass, has))
            val areaCards = ArrayList<JSONObject>()
            area.temperatureEntityId?.takeIf { it in sensors }?.let { areaCards += card(it, "temperature") }
            area.humidityEntityId?.takeIf { it in sensors }?.let { areaCards += card(it, "humidity") }
            for (id in inArea) {
                if (id == area.temperatureEntityId || id == area.humidityEntityId) continue
                val tile = card(id, null)
                val dc = deviceClass(id)
                if (legacy && (dc == "temperature" || dc == "humidity")) tile.put("features", trendGraph())
                areaCards += tile
            }
            if (areaCards.isEmpty()) continue
            val heading = JSONObject().put("heading_style", "subtitle").put("type", "heading").put("heading", area.name)
            // `tap_action: hass.panels.home ? {...} : undefined`: no key at all without the Home panel.
            if (homePanel) heading.put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "/home/areas-${area.id}"))
            cards += heading
            cards += areaCards
        }
        return cards
    }

    private fun trendGraph() = JSONArray().put(JSONObject().put("type", "trend-graph"))

    /**
     * `computeAreaTileCardConfig(hass, true)` for [entityId]: a tile with the first feature its entity supports
     * ([feature]), or none. (A camera's picture-entity card is never reached here: no climate filter takes a camera.)
     */
    internal fun tile(entityId: String, attributes: (String) -> JSONObject?): JSONObject {
        val tile = JSONObject().put("type", "tile").put("entity", entityId)
        feature(entityId, attributes(entityId))?.let { tile.put("features", JSONArray().put(JSONObject().put("type", it))) }
        return tile
    }

    /**
     * The feature `computeAreaTileCardConfig` gives a tile, in its order: a light that dims, a cover that opens or closes,
     * a climate or water heater with a target temperature, a fan with speeds, an alarm panel, a lock. Null without a
     * state (`if (!stateObj) return false` in each).
     */
    fun feature(entityId: String, attrs: JSONObject?): String? =
        attrs?.let { feature(entityId, it.opt("supported_features"), it.optJSONArray("supported_color_modes")) }

    /** Map overload for live [dev.glassworks.engine.vitro.data.EntityState] attributes (avoids allocating a JSONObject). */
    fun feature(entityId: String, attrs: Map<String, Any?>): String? =
        feature(entityId, attrs["supported_features"], attrs["supported_color_modes"])

    private fun feature(entityId: String, supportedFeatures: Any?, colorModes: Any?): String? {
        val dot = entityId.indexOf('.')
        val end = if (dot < 0) entityId.length else dot
        return when {
            end == 5 && entityId.startsWith("light") -> if (lightSupportsBrightness(colorModes)) "light-brightness" else null
            end == 5 && entityId.startsWith("cover") -> if (supportsAny(supportedFeatures, 1 or 2)) "cover-open-close" else null
            end == 7 && entityId.startsWith("climate") -> if (supportsAny(supportedFeatures, 1 or 2)) "target-temperature" else null
            end == 12 && entityId.startsWith("water_heater") -> if (supportsAny(supportedFeatures, 1)) "target-temperature" else null
            end == 3 && entityId.startsWith("fan") -> if (supportsAny(supportedFeatures, 1)) "fan-speed" else null
            end == 19 && entityId.startsWith("alarm_control_panel") -> "alarm-modes"
            end == 4 && entityId.startsWith("lock") -> "lock-commands"
            else -> null
        }
    }

    // `(attributes.supported_features & feature) !== 0`: JS's ToInt32 of a number (or a numeric string), else 0.
    private fun supportsAny(v: Any?, mask: Int): Boolean {
        val features = when (v) {
            is Number -> v.toDouble()
            is String -> v.trim().toDoubleOrNull()
            else -> null
        }?.takeIf { it.isFinite() }?.toLong()?.toInt() ?: 0
        return features and mask != 0
    }

    /** `lightSupportsBrightness` (`data/light.ts`): a color mode that dims. */
    private fun lightSupportsBrightness(modes: Any?): Boolean = when (modes) {
        is JSONArray -> (0 until modes.length()).any { modes.opt(it) in BRIGHTNESS_MODES }
        is List<*> -> modes.any { it in BRIGHTNESS_MODES }
        else -> false
    }

    /** `modesSupportingBrightness`. */
    private val BRIGHTNESS_MODES = setOf("brightness", "color_temp", "hs", "xy", "rgb", "rgbw", "rgbww", "white")
}
