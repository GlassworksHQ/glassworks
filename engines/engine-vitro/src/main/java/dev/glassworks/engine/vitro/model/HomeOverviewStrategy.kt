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
 * section strategy, or the favorites alone), its summaries (the home summaries each of HA's panels has, the weather,
 * the user's shortcuts and the administrator tiles) on a small screen's section and a large screen's sidebar, its
 * alerts, its empty state and its welcome header.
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
        /** `hass.panels`' url paths: a summary shows only where its panel is. */
        val panels: Set<String> = emptySet(),
        /** `energy/get_prefs`, or null (energy not loaded, or not read). */
        val energyPrefs: JSONObject? = null,
        /** `hass.user.is_admin`. */
        val isAdmin: Boolean = false,
        /** January's per-panel hidden lists. Null for the earlier strategy. */
        val hidden: Map<String, Set<String>>? = null,
    ) {
        fun visible(key: String, ids: List<String>): List<String> = hidden?.get(key)?.let { ids.filterNot(it::contains) } ?: ids
        private val stateIds = entityIds.toHashSet()
        fun hasState(id: String) = id in stateIds
        fun ui(key: String) = localize(key, emptyMap())
    }

    /** Whether the overview asks HA for its predicted common controls: unless the strategy hides the suggestions. */
    fun asksForPrediction(strategy: JSONObject, predictionsLoaded: Boolean): Boolean =
        predictionsLoaded && !jsTruthy(strategy.opt("hide_suggested_entities"))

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
        if (jsTruthy(pinned) && pinned !is JSONArray) throw ConfigError("favorite_entities isn't a list")
        val favorites = stringList(pinned).filter(inputs::hasState)
        val favoritesSection = favoritesSection(strategy, favorites, inputs)

        // `config.alert_entities ?? []`, filtered: anything but a list (or none) has no `filter`, and HA's view throws.
        val alertEntities = when (val a = strategy.opt("alert_entities")) {
            null, JSONObject.NULL -> JSONArray()
            is JSONArray -> a
            else -> throw ConfigError("alert_entities isn't a list")
        }
        val alertItems = (0 until alertEntities.length()).map { alertEntities.opt(it) }
        val alertSeverityEntities = alertItems.filter { severity(it, inputs::hasState, inputs.deviceClass) == "alert" }
        val alertActiveConditions = JSONArray().also { a ->
            alertSeverityEntities.forEach { e ->
                // `computeAlertActiveStates(undefined)`: an alert with no entity throws in HA's view.
                val entity = entityOf(e) ?: throw ConfigError("an alert entity has no entity")
                a.put(JSONObject().put("condition", "and").put("conditions", alertVisibility(entity)))
            }
        }

        val summaryCards = summaryCards(strategy, alertEntities, inputs)
        val hasVisibleSummaryCards = summaryCards.any { !(it.has("hide_empty") && jsTruthy(it.opt("hide_empty"))) }
        fun sized(card: JSONObject, columns: Int) = JSONObject(card.toString()).put("grid_options", JSONObject().put("columns", columns))
        val summaryHeading = JSONObject().put("type", "heading").put("heading", inputs.ui("ui.panel.lovelace.strategy.home.summaries"))
            .put("heading_style", "title")
        // January's card resolves implicit severities live. Only an explicit warning can never become an alert.
        val potential = if (inputs.hidden == null) alertSeverityEntities else alertItems.filter { (it as? JSONObject)?.opt("severity") != "warning" }
        val alertsCard = if (potential.isEmpty()) null else JSONObject().put("type", "home-summary").put("summary", "alerts")
            .put("alert_entities", JSONArray(potential))
            .put("tap_action", navigate("/security?historyBack=1")).apply {
                if (inputs.hidden != null) put("hide_empty", true)
                else put("visibility", JSONArray().put(JSONObject().put("condition", "or").put("conditions", alertActiveConditions)))
            }
        val mobileAlertsSection = alertsCard?.let {
            grid(listOf(sized(it, 6))).put("column_span", MAX_COLUMNS).put("visibility", JSONArray().put(smallScreen()))
        }
        val mobileSummarySection = if (summaryCards.isEmpty()) null else
            grid(listOf(summaryHeading) + summaryCards.map { sized(it, 6) }).put("column_span", MAX_COLUMNS).put("visibility", JSONArray().put(smallScreen()))
        val sidebarSection = if (summaryCards.isEmpty() && alertsCard == null) null else grid(
            listOf(JSONObject(summaryHeading.toString()).put("grid_options", JSONObject().put("rows", "auto"))) +
                listOfNotNull(alertsCard?.let { sized(it, 12) }) + summaryCards.map { sized(it, 12) },
        )

        val emptyState = emptyStateCard(strategy, inputs)
        // Nothing to show: the empty state, alone, in a panel view.
        if (floorsSections.isEmpty() && alertsCard == null && favoritesSection == null && !hasVisibleSummaryCards) {
            return JSONObject().put("type", "panel").put("cards", JSONArray().put(emptyState))
        }
        val emptyStateSection = if (floorsSections.isEmpty() && favoritesSection == null && !hasVisibleSummaryCards && alertsCard != null) {
            val notAlerting = JSONObject().put("condition", "not").put("conditions",
                JSONArray().put(JSONObject().put("condition", "or").put("conditions", alertActiveConditions)))
            val card = if (alertActiveConditions.length() == 0) emptyState else
                JSONObject().put("type", "conditional").put("conditions", JSONArray().put(notAlerting)).put("card", emptyState)
            grid(listOf(card)).put("column_span", MAX_COLUMNS)
        } else {
            null
        }

        val sections = JSONArray()
        listOfNotNull(emptyStateSection, mobileAlertsSection, favoritesSection, mobileSummarySection).forEach { sections.put(it) }
        floorsSections.forEach { sections.put(it) }
        val view = JSONObject().put("type", "sections").put("max_columns", MAX_COLUMNS).put("sections", sections)
        if (!jsTruthy(strategy.opt("hide_welcome_message"))) {
            val welcome = inputs.localize("ui.panel.lovelace.strategy.home.welcome_user", mapOf("user" to "{{ user }}"))
            view.put("header", JSONObject().put("layout", "responsive").put("card",
                JSONObject().put("type", "markdown").put("text_only", true).put("content", "## $welcome")))
        }
        sidebarSection?.let {
            view.put("sidebar", JSONObject().put("sections", JSONArray().put(it)).put("visibility", JSONArray().put(largeScreen())))
        }
        return view
    }

    /** `SMALL_SCREEN_CONDITION`. */
    private fun smallScreen() = JSONObject().put("condition", "view_columns").put("max", 1)

    private fun navigate(path: String) = JSONObject().put("action", "navigate").put("navigation_path", path)

    /** The `entity` of an `alert_entities` item: none for anything but an object. */
    private fun entityOf(item: Any?): String? = (item as? JSONObject)?.let { if (it.isNull("entity")) null else it.opt("entity") as? String }

    /**
     * `resolveSecurityAlertSeverity` (`security/strategies/security-alerts.ts`): the item's own `severity` (`??`: any
     * value but null), else `computeDefaultSecurityAlertSeverity` from its entity's state ([hasState], [deviceClass]).
     */
    internal fun severity(item: Any?, hasState: (String) -> Boolean, deviceClass: (String) -> Any?): String? {
        if (item == null || item == JSONObject.NULL) throw ConfigError("alert_entities item is null")
        val own = (item as? JSONObject)?.takeIf { it.has("severity") && !it.isNull("severity") }?.opt("severity")
        if (own != null) return own.toString().takeIf { own is String }
        val entity = entityOf(item)?.takeIf(hasState) ?: return "warning"
        return when (entity.substringBefore('.')) {
            "alarm_control_panel" -> "alert"
            "binary_sensor" -> if ((deviceClass(entity) as? String) in DANGER_CLASSES) "alert" else "warning"
            else -> "warning"
        }
    }

    /**
     * Each `alert_entities` item's resolved severity: what `HomeOverviewViewStrategy.shouldRegenerate` compares between
     * two `hass` (a change generates the view again). None for a config whose `alert_entities` isn't a list.
     */
    fun alertSeverities(strategy: JSONObject, hasState: (String) -> Boolean, deviceClass: (String) -> Any?): List<String?> =
        (strategy.opt("alert_entities") as? JSONArray)?.let { a -> (0 until a.length()).map { severity(a.opt(it), hasState, deviceClass) } }.orEmpty()

    /** The entities `alert_entities` names: the states [alertSeverities] read. */
    fun alertEntityIds(strategy: JSONObject): List<String> =
        (strategy.opt("alert_entities") as? JSONArray)?.let { a -> (0 until a.length()).mapNotNull { entityOf(a.opt(it)) } }.orEmpty().distinct()

    /** `DANGER_BINARY_SENSOR_DEVICE_CLASSES`. */
    private val DANGER_CLASSES = setOf("carbon_monoxide", "gas", "glass_break", "moisture", "safety", "smoke")

    /** `computeDefaultSecurityAlertVisibility`: shown while the entity is in an active state (`computeAlertActiveStates`). */
    internal fun alertVisibility(entity: String): JSONArray {
        val states = HomeSummaries.alertActiveStates(entity)
        val condition = JSONObject().put("condition", "state").put("entity", entity)
            .put("state", if (states.size == 1) states[0] else JSONArray().also { a -> states.forEach { a.put(it) } })
        return JSONArray().put(condition)
    }

    /** `DEFAULT_SUMMARY_KEYS` (`data/home_shortcuts.ts`). */
    private val DEFAULT_SUMMARY_KEYS = listOf("light", "climate", "security", "media_players", "maintenance", "weather", "energy")

    /**
     * `resolveShortcutItems`: the saved items (a summary of a key that isn't a default, or one already listed, dropped),
     * then each default summary the user didn't list. A truthy value that isn't a list is HA's error ([ConfigError]).
     */
    private fun shortcutItems(saved: Any?): List<Any?> {
        if (jsTruthy(saved) && saved !is JSONArray) throw ConfigError("shortcuts isn't a list")
        val out = ArrayList<Any?>()
        val seen = HashSet<String>()
        (saved as? JSONArray)?.let { a ->
            for (i in 0 until a.length()) {
                val item = a.opt(i)
                if (item == null || item == JSONObject.NULL) throw ConfigError("shortcuts item is null")
                if (item is JSONObject && item.opt("type") == "summary") {
                    val key = item.opt("key") as? String
                    if (key == null || key !in DEFAULT_SUMMARY_KEYS || key in seen) continue
                    seen += key
                }
                out += item
            }
        }
        for (key in DEFAULT_SUMMARY_KEYS) if (key !in seen) out += JSONObject().put("type", "summary").put("key", key)
        return out
    }

    /** The administrator tiles, then each shortcut: a summary HA's panel has entities for, or the user's own link. */
    private fun summaryCards(strategy: JSONObject, alertEntities: JSONArray, inputs: Inputs): List<JSONObject> {
        val cards = mutableListOf(
            JSONObject().put("type", "repairs").put("hide_empty", true).put("tap_action", navigate("/config/repairs?historyBack=1")),
            JSONObject().put("type", "updates").put("hide_empty", true).put("tap_action", navigate("/config/updates?historyBack=1")),
            JSONObject().put("type", "discovered-devices").put("hide_empty", true),
        )
        val builders = summaryBuilders(strategy, alertEntities, inputs)
        for (item in shortcutItems(strategy.opt("shortcuts"))) {
            val o = item as? JSONObject
            if (o != null && o.opt("type") == "summary") {
                if (jsTruthy(o.opt("hidden"))) continue
                builders[o.opt("key")]?.invoke()?.let { cards += it }
            } else {
                // `{label: item.label, icon: item.icon, color: item.color, …}`: a key the item lacks stays out.
                val card = JSONObject().put("type", "shortcut")
                for (key in listOf("label", "icon", "color")) o?.opt(key)?.let { card.put(key, it) }
                val action = JSONObject().put("action", "navigate")
                o?.opt("path")?.let { action.put("navigation_path", it) }
                cards += card.put("tap_action", action)
            }
        }
        return cards
    }

    /** The overview's `summaryCardBuilders`: each summary's card, where its panel and its entities are. */
    private fun summaryBuilders(strategy: JSONObject, alertEntities: JSONArray, inputs: Inputs): Map<String, () -> JSONObject?> {
        val reg = inputs.registries
        fun find(filters: List<HomeSummaries.Filter>) = HomeEntityFilters.findEntities(inputs.entityIds,
            filters.map { HomeEntityFilters.filter(it.entityFilter, reg, inputs.deviceClass, inputs::hasState) })
        val panels = inputs.panels
        val homePanel = jsTruthy(strategy.opt("home_panel"))
        fun summary(key: String, path: String) = JSONObject().put("type", "home-summary").put("summary", key).put("tap_action", navigate(path)).apply {
            inputs.hidden?.get(key)?.takeIf { it.isNotEmpty() }?.let { put("hidden_entities", JSONArray(it)) }
        }
        val maintenance = inputs.hidden?.let { HomeSummaries.Exclusions(it["maintenance"].orEmpty(), HomeSummaries.homeBatteries(inputs.energyPrefs)) }
        val weather = inputs.entityIds.filter(HomeEntityFilters.filter(
            HomeEntityFilters.EntityFilter(domains = setOf("weather"), categories = setOf("none")), reg, inputs.deviceClass, inputs::hasState,
        )).sorted().firstOrNull()
        // January describes the grid as an electricity meter in `sources`.
        val energySources = inputs.energyPrefs?.optJSONArray(if (inputs.hidden == null) "energy_sources" else "sources")
        val hasEnergy = "energy" in panels && energySources != null && (0 until energySources.length()).any { i ->
            val source = energySources.optJSONObject(i) ?: return@any false
            val grid = if (inputs.hidden == null) source.opt("type") == "grid" else
                source.opt("type") == "meter" && source.opt("resource") == "electricity"
            grid && jsTruthy(source.opt("stat_energy_from"))
        }
        return mapOf(
            "light" to {
                summary("light", "/light?historyBack=1").takeIf {
                    "light" in panels && inputs.visible("light", find(HomeSummaries.LIGHT)).isNotEmpty()
                }
            },
            "climate" to { summary("climate", "/climate?historyBack=1").takeIf { "climate" in panels && hasClimateEntities(inputs) } },
            "security" to {
                if ("security" in panels && inputs.visible("security", find(HomeSummaries.SECURITY)).isNotEmpty()) {
                    summary("security", "/security?historyBack=1").also { if (alertEntities.length() > 0) it.put("alert_entities", alertEntities) }
                } else {
                    null
                }
            },
            "media_players" to { summary("media_players", "media-players").takeIf { find(HomeSummaries.MEDIA_PLAYERS).isNotEmpty() } },
            "maintenance" to {
                summary("maintenance", if (homePanel) "/maintenance?historyBack=1&backPath=/home" else "/maintenance?historyBack=1")
                    .takeIf {
                        "maintenance" in panels && find(HomeSummaries.MAINTENANCE).any { id ->
                            maintenance == null || maintenance.allows(id, reg.entities[id]?.platform)
                        }
                    }
            },
            "weather" to {
                weather?.let {
                    JSONObject().put("type", "tile").put("entity", it).put("name", inputs.ui("ui.panel.lovelace.strategy.home.summary_list.weather"))
                        .put("state_content", JSONArray().put("temperature").put("state"))
                }
            },
            "energy" to {
                summary("energy", if (homePanel) "/energy?historyBack=1&backPath=/home" else "/energy?historyBack=1").takeIf { hasEnergy }
            },
        )
    }

    /** `climateEntityFilters` (`climate/strategies/climate-view-strategy.ts`). */
    internal val CLIMATE = listOf(
        HomeSummaries.Filter(setOf("climate"), categories = setOf("none")),
        HomeSummaries.Filter(setOf("humidifier"), categories = setOf("none")),
        HomeSummaries.Filter(setOf("fan"), categories = setOf("none")),
        HomeSummaries.Filter(setOf("water_heater"), categories = setOf("none")),
        HomeSummaries.Filter(setOf("cover"), setOf("awning", "blind", "curtain", "shade", "shutter", "window", "none"), setOf("none")),
        HomeSummaries.Filter(setOf("binary_sensor"), setOf("window"), setOf("none")),
    )

    /** `hasClimateEntities`: an area's temperature or humidity sensor that has a state, else any climate entity. */
    private fun hasClimateEntities(inputs: Inputs): Boolean {
        val reg = inputs.registries
        val hidden = inputs.hidden?.get("climate").orEmpty()
        fun has(id: String?) = id != null && id !in hidden && inputs.hasState(id)
        if (reg.areas.values.any { a -> has(a.temperatureEntityId) || has(a.humidityEntityId) }) return true
        return CLIMATE.any { f ->
            val matches = HomeEntityFilters.filter(f.entityFilter, reg, inputs.deviceClass, inputs::hasState)
            inputs.entityIds.any { it !in hidden && matches(it) }
        }
    }

    /** The empty state's card: HA's welcome, with its add-device and edit-areas buttons for an administrator on the Home panel. */
    private fun emptyStateCard(strategy: JSONObject, inputs: Inputs): JSONObject {
        val card = JSONObject().put("type", "empty-state").put("icon", "mdi:home-assistant").put("content_only", true)
            .put("title", inputs.ui("ui.panel.lovelace.strategy.home.welcome_title"))
            .put("content", inputs.ui("ui.panel.lovelace.strategy.home.welcome_content"))
        if (jsTruthy(strategy.opt("home_panel")) && inputs.isAdmin) {
            card.put("buttons", JSONArray()
                .put(JSONObject().put("icon", "mdi:plus").put("text", inputs.ui("ui.panel.lovelace.strategy.home.welcome_add_device"))
                    .put("appearance", "filled").put("variant", "brand")
                    .put("tap_action", JSONObject().put("action", "fire-dom-event").put("home_panel", JSONObject().put("type", "add_integration"))))
                .put(JSONObject().put("icon", "mdi:home-edit").put("text", inputs.ui("ui.panel.lovelace.strategy.home.welcome_edit_areas"))
                    .put("appearance", "plain").put("variant", "brand")
                    .put("tap_action", navigate("/config/areas/dashboard"))))
        }
        return card
    }

    /** The favorites' section: the `common-controls` section strategy's, or the favorites alone with the suggestions hidden. */
    private fun favoritesSection(strategy: JSONObject, favorites: List<String>, inputs: Inputs): JSONObject? {
        val heading = JSONObject().put("type", "heading")
            .put("heading", inputs.ui("ui.panel.lovelace.strategy.home.favorites"))
            .put("heading_style", "title")
            .put("visibility", JSONArray().put(largeScreen()))
            .put("grid_options", JSONObject().put("rows", "auto"))
        if (jsTruthy(strategy.opt("hide_suggested_entities"))) {
            if (favorites.isEmpty()) return null
            return grid(listOf(heading) + favorites.map(::favoriteCard)).put("column_span", MAX_COLUMNS)
        }
        val limit = maxOf(8, favoritesSize(favorites))
        val generated = commonControls(limit, favorites, heading, inputs)
        if (jsTruthy(generated.opt("disabled"))) return null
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

}
