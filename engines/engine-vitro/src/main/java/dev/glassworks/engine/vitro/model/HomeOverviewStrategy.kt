/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * HA's Home overview (`home-overview-view-strategy.ts`), ported from its frontend (Apache-2.0) at the build the parity
 * harness pins (20261125.1): the view HA's Home panel generates from the `home-overview` view strategy. This part makes
 * its areas (a section per floor, then the other areas and the devices tile), its favorites (the `common-controls`
 * section strategy, or the favorites alone) and its welcome header. The summaries, alerts, shortcuts and administrator
 * tiles, the screen-size sections and the empty state come in the next part; until then the view isn't drawn natively
 * ([HomeDashboardStrategy]'s native views don't list it), so no part of it shows without the rest.
 */
object HomeOverviewStrategy {
    /** The overview's columns (`maxColumns`). */
    private const val MAX_COLUMNS = 3

    /** `LARGE_SCREEN_CONDITION` (`helpers/view-columns-conditions.ts`). */
    private fun largeScreen() = JSONObject().put("condition", "view_columns").put("min", 2)

    /** `usage_prediction/common_control`'s answer: the entities, or the error HA's page renders instead. */
    sealed class Prediction {
        data class Entities(val ids: List<String>) : Prediction()

        /** The call failed: `generateStrategy` renders the error (a WebSocket error object reads `[object Object]`). */
        object Failed : Prediction()
    }

    /**
     * The `home-overview` config HA's view strategy throws on (`generateStrategy` then shows its error card instead of the
     * view): Vitro doesn't make that card, so the view goes to HA's frontend.
     */
    class ConfigError(message: String) : IllegalArgumentException(message)

    /** What the overview reads from `hass`. */
    class Inputs(
        /** `Object.keys(hass.states)`. */
        val entityIds: List<String>,
        /** An entity's `attributes.device_class`. */
        val deviceClass: (String) -> Any?,
        val registries: HomeEntityFilters.Registries,
        /** `hass.localize`, with its placeholders. */
        val localize: (String, Map<String, String>) -> String,
        /** `isComponentLoaded(hass.config, "usage_prediction")`. */
        val predictionsLoaded: Boolean,
        /** `getCommonControlsUsagePrediction`'s answer, when it was asked for (null: not asked). */
        val prediction: Prediction?,
    ) {
        private val stateIds = entityIds.toHashSet()
        fun hasState(id: String) = id in stateIds
        fun ui(key: String) = localize(key, emptyMap())
    }

    /** Whether the overview asks HA for its predicted common controls: unless the strategy hides the suggestions. */
    fun asksForPrediction(strategy: JSONObject, predictionsLoaded: Boolean): Boolean =
        predictionsLoaded && !isTruthy(strategy.opt("hide_suggested_entities"))

    /** `HomeOverviewViewStrategy.generate` for the `home-overview` [strategy], this part's sections. Throws [ConfigError] where HA's throws. */
    fun generate(strategy: JSONObject, inputs: Inputs): JSONObject {
        val reg = inputs.registries
        val home = HomeEntityFilters.hierarchy(reg)
        val floorCount = home.floors.size + if (home.areas.isNotEmpty()) 1 else 0
        val hasOtherDevices = HomeEntityFilters.hasOtherDevices(inputs.entityIds, reg, inputs.deviceClass, inputs::hasState)

        val floorsSections = ArrayList<JSONObject>()
        for ((floorId, areaIds) in home.floors) {
            val floor = reg.floors.getValue(floorId)
            val cards = areaIds.map { areaCard(it, reg) }
            if (cards.isEmpty()) continue
            val heading = JSONObject().put("type", "heading")
                .put("heading", if (floorCount > 1) floor.name else inputs.ui("ui.panel.lovelace.strategy.home.areas"))
                .put("heading_style", "title")
                .put("icon", floor.icon ?: floorDefaultIcon(floor.level))
            floorsSections += grid(listOf(heading) + cards).put("column_span", MAX_COLUMNS)
        }
        if (home.areas.isNotEmpty() || hasOtherDevices) {
            val cards = home.areas.map { areaCard(it, reg) }.toMutableList()
            if (hasOtherDevices) cards += devicesTile(inputs)
            val noOtherAreas = home.areas.isEmpty()
            val noFloor = home.floors.isEmpty()
            val heading = when {
                noFloor && noOtherAreas -> null
                noFloor -> inputs.ui("ui.panel.lovelace.strategy.home.areas")
                noOtherAreas -> inputs.ui("ui.panel.lovelace.strategy.home.devices")
                else -> inputs.ui("ui.panel.lovelace.strategy.home.other_areas")
            }
            val headingCards = heading?.let { listOf(JSONObject().put("type", "heading").put("heading", it).put("heading_style", "title")) }.orEmpty()
            floorsSections += grid(headingCards + cards).put("column_span", MAX_COLUMNS)
        }

        // `(config.favorite_entities || []).filter(…)`: a truthy value that isn't a list has no `filter`, and HA's view throws.
        val pinned = strategy.opt("favorite_entities")
        if (isTruthy(pinned) && pinned !is JSONArray) throw ConfigError("favorite_entities isn't a list")
        val favorites = stringList(pinned).filter(inputs::hasState)
        val favoritesSection = favoritesSection(strategy, favorites, inputs)

        val sections = JSONArray()
        favoritesSection?.let { sections.put(it) }
        floorsSections.forEach { sections.put(it) }
        val view = JSONObject().put("type", "sections").put("max_columns", MAX_COLUMNS).put("sections", sections)
        if (!isTruthy(strategy.opt("hide_welcome_message"))) {
            val welcome = inputs.localize("ui.panel.lovelace.strategy.home.welcome_user", mapOf("user" to "{{ user }}"))
            view.put("header", JSONObject().put("layout", "responsive").put("card",
                JSONObject().put("type", "markdown").put("text_only", true).put("content", "## $welcome")))
        }
        return view
    }

    /** The favorites' section: the `common-controls` section strategy's, or the favorites alone with the suggestions hidden. */
    private fun favoritesSection(strategy: JSONObject, favorites: List<String>, inputs: Inputs): JSONObject? {
        val heading = JSONObject().put("type", "heading")
            .put("heading", inputs.ui("ui.panel.lovelace.strategy.home.favorites"))
            .put("heading_style", "title")
            .put("visibility", JSONArray().put(largeScreen()))
            .put("grid_options", JSONObject().put("rows", "auto"))
        if (isTruthy(strategy.opt("hide_suggested_entities"))) {
            if (favorites.isEmpty()) return null
            return grid(listOf(heading) + favorites.map(::favoriteCard)).put("column_span", MAX_COLUMNS)
        }
        val limit = maxOf(8, favoritesSize(favorites))
        val generated = commonControls(limit, favorites, heading, inputs)
        if (isTruthy(generated.opt("disabled"))) return null
        return generated.put("column_span", MAX_COLUMNS)
    }

    /**
     * `CommonControlsSectionStrategy.generate` (`usage_prediction/common-controls-section-strategy.ts`) with the
     * overview's config: [limit], [included] (the favorites with a state), `hide_empty` and [heading]. A failed
     * prediction is `generateLovelaceSectionStrategy`'s error section.
     */
    private fun commonControls(limit: Int, included: List<String>, heading: JSONObject, inputs: Inputs): JSONObject {
        val cards = mutableListOf(heading)
        val freeSlots = limit - favoritesSize(included)
        if (included.isNotEmpty() && (freeSlots <= 0 || !inputs.predictionsLoaded)) return grid(cards + included.map(::favoriteCard))
        if (!inputs.predictionsLoaded) {
            cards += markdown(inputs.ui("ui.panel.lovelace.strategy.common_controls.not_loaded"))
            return grid(cards).put("disabled", true)
        }
        val predicted = when (val p = inputs.prediction) {
            is Prediction.Entities -> p.ids
            // The section strategy threw: `generateStrategy`'s error card, the section's own keys (its `disabled`) gone.
            Prediction.Failed, null -> return JSONObject().put("cards", JSONArray().put(markdown("Error loading the section strategy:\n> [object Object]")))
        }.filter { id -> inputs.hasState(id) && inputs.registries.entities[id]?.hidden != true && id !in included }
        val entities = included + fitToLimit(predicted, freeSlots)
        if (entities.isEmpty()) {
            cards += markdown(inputs.ui("ui.panel.lovelace.strategy.common_controls.no_data"))
            return grid(cards).put("disabled", true)
        }
        return grid(cards + entities.map(::favoriteCard))
    }

    /** `fitToLimit`: the predictions that fit the free slots, in order (a camera takes two). */
    private fun fitToLimit(entities: List<String>, limit: Int): List<String> {
        val out = ArrayList<String>()
        var size = 0
        for (e in entities) {
            val s = favoriteSize(e)
            if (size + s > limit) continue
            out += e
            size += s
        }
        return out
    }

    /** `computeFavoriteCardSize` (`helpers/favorite-cards.ts`): a camera takes the room of two tiles. */
    private fun favoriteSize(entityId: String) = if (entityId.substringBefore('.') == "camera") 2 else 1

    /** `computeFavoriteCardsSize`. */
    private fun favoritesSize(entityIds: List<String>) = entityIds.sumOf(::favoriteSize)

    /** `computeFavoriteCardConfig`: a camera's picture, else a tile naming its area. */
    fun favoriteCard(entityId: String): JSONObject =
        if (entityId.substringBefore('.') == "camera") {
            JSONObject().put("type", "picture-entity").put("entity", entityId).put("show_name", false).put("show_state", false)
                .put("grid_options", JSONObject().put("columns", 6).put("rows", 2))
        } else {
            JSONObject().put("type", "tile").put("entity", entityId)
                .put("state_content", JSONArray().put("state").put("area_name")).put("show_entity_picture", true)
        }

    /** `computeAreaCard`: the area's compact vertical card, its temperature when the area names a sensor for it. */
    private fun areaCard(areaId: String, reg: HomeEntityFilters.Registries): JSONObject {
        val area = reg.areas[areaId]
        val sensorClasses = JSONArray().apply { if (area?.temperatureEntityId != null) put("temperature") }
        return JSONObject().put("type", "area").put("area", areaId).put("display_type", "compact").put("sensor_classes", sensorClasses)
            .put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "areas-$areaId"))
            .put("vertical", true).put("grid_options", JSONObject().put("rows", 2).put("columns", 4))
    }

    /** The devices tile: `zone.home`, which always exists, standing for the entities in no area. */
    private fun devicesTile(inputs: Inputs): JSONObject =
        JSONObject().put("type", "tile").put("entity", "zone.home").put("vertical", true)
            .put("name", inputs.ui("ui.panel.lovelace.strategy.home.devices")).put("icon", "mdi:devices").put("hide_state", true)
            .put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "other-devices"))
            .put("grid_options", JSONObject().put("rows", 2).put("columns", 4))

    /** `floorDefaultIcon` (`components/ha-floor-icon.ts`). */
    fun floorDefaultIcon(level: Int?): String = when (level) {
        0 -> "mdi:home-floor-0"
        1 -> "mdi:home-floor-1"
        2 -> "mdi:home-floor-2"
        3 -> "mdi:home-floor-3"
        -1 -> "mdi:home-floor-negative-1"
        else -> "mdi:home"
    }

    private fun grid(cards: List<JSONObject>) = JSONObject().put("type", "grid").put("cards", JSONArray().also { a -> cards.forEach { a.put(it) } })

    private fun markdown(content: String) = JSONObject().put("type", "markdown").put("content", content)

    /** A list of strings from a JSON array (other values, and a non-array, are none). */
    private fun stringList(v: Any?): List<String> =
        (v as? JSONArray)?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String } }.orEmpty()

    /** JavaScript's truthiness of a config value. */
    private fun isTruthy(v: Any?): Boolean = when (v) {
        null, JSONObject.NULL -> false
        is Boolean -> v
        is String -> v.isNotEmpty()
        is Number -> v.toDouble().let { it != 0.0 && !it.isNaN() }
        else -> true
    }
}
