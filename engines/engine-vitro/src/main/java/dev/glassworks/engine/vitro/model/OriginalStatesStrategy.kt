/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * HA's `original-states` strategy, ported from its frontend (Apache-2.0) at the build the parity harness pins
 * (20261125.1, HA 2026.12; 2026.11's 20261028.5 has the same files): the cards HA's frontend generates for a dashboard
 * or view saved as `strategy: {type: original-states}`. It's HA's old auto-generated Overview: a masonry view with a
 * card per area, then legacy groups, the energy card, the person card, one card per domain (helpers together) and one
 * per device without an area. Vitro draws the generated config as any other ([GeneratedDashboards] feeds it), so a
 * card it doesn't draw yet sends that view to HA's frontend, as for a saved view.
 *
 * Every function names the one it ports, in `src/panels/lovelace/common/generate-lovelace-config.ts` unless it says
 * otherwise. What HA reads from `hass` is in [Inputs], in the order HA's objects hold it: `hass.states` in the order
 * Home Assistant listed them, `hass.entities`, `hass.devices` and `hass.areas` in their registries' order.
 */
object OriginalStatesStrategy {
    /** `HIDE_DOMAIN`, with `ASSIST_ENTITIES` (`src/common/const.ts`). */
    private val HIDE_DOMAIN = setOf(
        "ai_task", "automation", "configurator", "device_tracker", "event", "geo_location", "notify",
        "persistent_notification", "script", "sun", "tag", "todo", "zone",
        "assist_satellite", "conversation", "stt", "tts",
    )

    /** `HIDE_PLATFORM`. */
    private val HIDE_PLATFORM = setOf("backup", "mobile_app")

    /** `SENSOR_ENTITIES` (`src/common/const.ts`): sorted after the controls in an entities card. */
    private val SENSOR_ENTITIES = setOf("sensor", "binary_sensor", "calendar", "camera", "device_tracker", "image", "weather")

    /** `HELPER_DOMAINS` (`src/panels/config/helpers/const.ts`), in its order. */
    private val HELPER_DOMAINS = listOf(
        "input_boolean", "input_button", "input_text", "input_number", "input_datetime", "input_select",
        "counter", "timer", "schedule",
    )

    /** One entity's state: its id and attributes (`hass.states[id]`). */
    class State(val entityId: String, val attributes: JSONObject)

    /** One `hass.entities` entry (the registry's display list). */
    class Entity(
        val entityId: String,
        val deviceId: String? = null,
        val areaId: String? = null,
        /** `entity_category`, set for a config or diagnostic entity. */
        val entityCategory: String? = null,
        val platform: String? = null,
        val hidden: Boolean = false,
        /** The entity's own name; null for a device's main entity. */
        val name: String? = null,
        val nextNamePart: String? = null,
    )

    /** One `hass.devices` entry. */
    class Device(
        val id: String,
        val name: String? = null,
        val nameByUser: String? = null,
        val areaId: String? = null,
        val entryType: String? = null,
        val parentDeviceId: String? = null,
        val nextNamePart: String? = null,
    )

    /** One `hass.areas` entry. */
    class Area(val id: String, val name: String)

    /** What the strategy reads from `hass`, and the functions HA's frontend gives it. */
    class Inputs(
        val states: List<State>,
        val entities: List<Entity>,
        val devices: List<Device>,
        val areas: List<Area>,
        /**
         * `hass.localize` for the `ui.*` keys, with the backend's `title` translations loaded
         * (`hass.loadBackendTranslation("title")`): `component.<domain>.title`. A key it lacks is "".
         */
        val localize: (key: String, args: Map<String, String>) -> String,
        /** `stringCompare` (`src/common/string/compare.ts`): `Intl.Collator(undefined, {numeric: true})`. */
        val compare: Comparator<String>,
        /** `hass.config.state` is RUNNING (not NOT_RUNNING: HA still starting). */
        val running: Boolean = true,
        val recoveryMode: Boolean = false,
        val isAdmin: Boolean = false,
        /** `getEnergyPreferences`' answer when the energy integration is loaded, else null (HA swallows its error). */
        val energyPrefs: JSONObject? = null,
        /** A CSS variable as `getComputedStyle(document.body)` reads it: for the initials of a person with no picture. */
        val cssVar: (name: String) -> String = { "" },
        /**
         * Whether `hass.localize` already has the `title` translations: false for a page's first generation. HA's
         * `generateViewConfig` names each domain's card with `hass.localize` (`const { localize } = hass`), the `hass`
         * from before the strategy awaited `loadBackendTranslation("title")`, so the first generation titles them with
         * the bare domain ("light") and only a later one, after a registry change, with the title ("Light").
         */
        val titlesInHass: Boolean = true,
        /** Keep the initials alongside the default SVG so a cached dashboard can follow the page's theme. */
        val themeInitialsOnPage: Boolean = false,
    ) {
        internal val stateById: Map<String, State> = LinkedHashMap<String, State>().apply { states.forEach { put(it.entityId, it) } }
        internal val entityById: Map<String, Entity> = LinkedHashMap<String, Entity>().apply { entities.forEach { put(it.entityId, it) } }
        internal val deviceById: Map<String, Device> = LinkedHashMap<String, Device>().apply { devices.forEach { put(it.id, it) } }
        internal val areaById: Map<String, Area> = LinkedHashMap<String, Area>().apply { areas.forEach { put(it.id, it) } }

        internal fun ui(key: String, vararg args: Pair<String, String>) = localize(key, args.toMap())
    }

    /** True when [raw] (a dashboard, view or section config) is generated by this strategy (`isStrategy…`). */
    fun isOriginalStates(raw: JSONObject?): Boolean = raw?.optJSONObject("strategy")?.optString("type") == TYPE

    /** True when [dashboard] (a `lovelace/config` answer) or one of its views is generated by this strategy. */
    fun uses(dashboard: JSONObject): Boolean {
        if (isOriginalStates(dashboard)) return true
        val views = dashboard.optJSONArray("views") ?: return false
        return (0 until views.length()).any { isOriginalStates(views.optJSONObject(it)) }
    }

    /**
     * [dashboard] with this strategy expanded, as `generateLovelaceDashboardStrategy` then `generateLovelaceViewStrategy`
     * (`strategies/get-strategy.ts`) give it to HA's view: the dashboard's strategy makes one view of the same strategy
     * (`OriginalStatesDashboardStrategy.generate`), and each view's strategy is replaced by its generated view. Other
     * strategies are left as they are (Vitro hands them to HA's frontend).
     */
    fun expand(dashboard: JSONObject, inputs: Inputs): JSONObject {
        val out = JSONObject(dashboard.toString())
        if (isOriginalStates(out)) {
            val strategy = out.getJSONObject("strategy")
            out.remove("strategy")
            // `{...base, ...generated}`: the generated views replace any the config held.
            out.put("views", JSONArray().put(JSONObject().put("strategy", JSONObject(strategy.toString()))))
        }
        val views = out.optJSONArray("views") ?: return out
        for (i in 0 until views.length()) {
            val view = views.optJSONObject(i) ?: continue
            if (!isOriginalStates(view)) continue
            val strategy = view.getJSONObject("strategy")
            // `generateLovelaceViewStrategy`: `{...base, ...generated}`, the view's own keys under the generated ones.
            val merged = JSONObject(view.toString()).apply { remove("strategy") }
            val generated = generateView(strategy, inputs)
            for (k in generated.keys()) merged.put(k, generated.get(k))
            // HA generates a view inside `hui-view` alone: its tabs and its routing (`hui-root`) keep reading the saved
            // view's `path` and `title`, so the generated `default_view` and "Home" never name it.
            for (k in ROUTED_KEYS) if (view.has(k)) merged.put(k, view.get(k)) else merged.remove(k)
            views.put(i, merged)
        }
        return out
    }

    /**
     * The config HA's frontend shows for a dashboard with no saved one (`ha-panel-lovelace.ts` `_generateDefaultConfig`,
     * `views/default-view.ts` and `views/default-section.ts`): one sections view, its one section headed "New section"
     * in the user's language. Since HA 2026.11 it no longer runs this strategy for it.
     */
    fun defaultConfig(localize: (String) -> String): JSONObject {
        val heading = JSONObject().put("type", "heading").put("heading", localize("ui.panel.lovelace.editor.section.default_section_title"))
        val section = JSONObject().put("type", "grid").put("cards", JSONArray().put(heading))
        val view = JSONObject().put("type", "sections").put("sections", JSONArray().put(section))
        return JSONObject().put("views", JSONArray().put(view))
    }

    /** `OriginalStatesViewStrategy.generate` (`strategies/original-states/original-states-view-strategy.ts`). */
    fun generateView(strategy: JSONObject, inputs: Inputs): JSONObject {
        if (!inputs.running) return JSONObject().put("cards", JSONArray().put(JSONObject().put("type", "starting")))
        if (inputs.recoveryMode) return JSONObject().put("cards", JSONArray().put(JSONObject().put("type", "recovery-mode")))
        val view = generateDefaultViewConfig(
            inputs,
            areasPrefs = strategy.optJSONObject("areas"),
            hideEntitiesWithoutAreas = strategy.optBoolean("hide_entities_without_area", false),
            hideEnergy = strategy.optBoolean("hide_energy", false),
        )
        val cards = view.getJSONArray("cards")
        // Add map of geo locations if any exist.
        if (inputs.states.any { domainOf(it.entityId) == "geo_location" }) {
            cards.put(JSONObject().put("type", "map").put("geo_location_sources", JSONArray().put("all")))
        }
        // User has no entities.
        if (cards.length() == 0) {
            val empty = JSONObject()
                .put("type", "empty-state")
                .put("icon", "mdi:home-assistant")
                .put("content_only", true)
                .put("title", inputs.ui("ui.panel.lovelace.strategy.original-states.empty_state_title"))
                .put("content", inputs.ui("ui.panel.lovelace.strategy.original-states.empty_state_content"))
            if (inputs.isAdmin) {
                val action = JSONObject().put("action", "navigate").put("navigation_path", "/config/integrations/dashboard")
                empty.put("buttons", JSONArray().put(JSONObject()
                    .put("text", inputs.ui("ui.panel.lovelace.strategy.original-states.empty_state_action"))
                    .put("appearance", "filled")
                    .put("variant", "brand")
                    .put("tap_action", action)))
            }
            return JSONObject().put("type", "panel").put("cards", JSONArray().put(empty))
        }
        return view
    }

    /** `computeDefaultViewStates`: the states the view shows, in `hass.states`' order. */
    internal fun defaultViewStates(inputs: Inputs): List<State> {
        val hidden = inputs.entities.filter { e ->
            !e.entityCategory.isNullOrEmpty() || (!e.platform.isNullOrEmpty() && e.platform in HIDE_PLATFORM) || e.hidden
        }.mapTo(HashSet()) { it.entityId }
        return inputs.states.filter { domainOf(it.entityId) !in HIDE_DOMAIN && it.entityId !in hidden }
    }

    /** `splitByAreaDevice`'s answer: the maps keep JS objects' insertion order. */
    internal class Split(
        val areasWithEntities: LinkedHashMap<String, MutableList<State>>,
        var devicesWithEntities: LinkedHashMap<String, MutableList<State>>,
        var otherEntities: LinkedHashMap<String, State>,
    )

    /** `splitByAreaDevice`. */
    internal fun splitByAreaDevice(inputs: Inputs, states: List<State>): Split {
        val all = LinkedHashMap<String, State>().apply { states.forEach { put(it.entityId, it) } }
        val areas = LinkedHashMap<String, MutableList<State>>()
        val devices = LinkedHashMap<String, MutableList<State>>()
        for (entity in inputs.entities) {
            val areaId = entity.areaId?.ifEmpty { null }
                ?: entity.deviceId?.ifEmpty { null }?.let { inputs.deviceById[it]?.areaId?.ifEmpty { null } }
            val state = all[entity.entityId]
            if (areaId != null && areaId in inputs.areaById && state != null) {
                areas.getOrPut(areaId) { ArrayList() } += state
                all.remove(entity.entityId)
            } else if (!entity.deviceId.isNullOrEmpty() && entity.deviceId in inputs.deviceById && state != null) {
                devices.getOrPut(entity.deviceId) { ArrayList() } += state
                all.remove(entity.entityId)
            }
        }
        // A device with one entity shows it among the others: put back last, as a deleted key put back in JS.
        for ((deviceId, list) in devices.entries.toList()) {
            if (list.size == 1) {
                all[list[0].entityId] = list[0]
                devices.remove(deviceId)
            }
        }
        return Split(areas, devices, all)
    }

    /** `splitByGroups` (`src/common/entity/split_by_groups.ts`): the legacy groups, and the rest without their members. */
    internal fun splitByGroups(entities: Map<String, State>): Pair<List<State>, LinkedHashMap<String, State>> {
        val groups = ArrayList<State>()
        val ungrouped = LinkedHashMap<String, State>()
        for ((id, state) in entities) if (domainOf(id) == "group") groups += state else ungrouped[id] = state
        // A legacy group without `entity_id` is read as empty, on purpose: HA's generator throws on it (iterating
        // undefined) and the view goes blank; Vitro draws the rest of the dashboard and an empty group (#1604).
        for (group in groups) group.attributes.optJSONArray("entity_id")?.let { ids ->
            for (i in 0 until ids.length()) ungrouped.remove(ids.optString(i))
        }
        return groups to ungrouped
    }

    /** `generateDefaultViewConfig`. */
    internal fun generateDefaultViewConfig(
        inputs: Inputs,
        areasPrefs: JSONObject? = null,
        hideEntitiesWithoutAreas: Boolean = false,
        hideEnergy: Boolean = false,
    ): JSONObject {
        val states = defaultViewStates(inputs)
        // In the case of a default view, we want to use the group order attribute (a falsy `order`, 0 too, is left out).
        val groupOrders = HashMap<String, Double>()
        for (s in states) jsTruthyNumber(s.attributes.opt("order"))?.let { groupOrders[s.entityId] = it }

        val split = splitByAreaDevice(inputs, states)
        areasPrefs?.optJSONArray("hidden")?.let { hidden -> for (i in 0 until hidden.length()) split.areasWithEntities.remove(hidden.optString(i)) }
        if (hideEntitiesWithoutAreas) {
            split.devicesWithEntities = LinkedHashMap()
            split.otherEntities = LinkedHashMap()
        }

        val (groupList, ungrouped) = splitByGroups(split.otherEntities)
        // `groupOrders[a] - groupOrders[b]`: NaN (an order left out) compares as equal, as V8's sort takes it.
        val groups = JsSort.sorted(groupList) { a, b ->
            val oa = groupOrders[a.entityId]
            val ob = groupOrders[b.entityId]
            if (oa == null || ob == null) 0.0 else oa - ob
        }
        val groupCards = ArrayList<JSONObject>()
        for (group in groups) {
            // No `entity_id`: no members, where HA's generator throws ([splitByGroups]; a difference kept on purpose).
            val members = group.attributes.optJSONArray("entity_id")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            val options = JSONObject()
                .put("title", formatEntityName(inputs, group))
                .put("show_header_toggle", group.attributes.opt("control") != "hidden")
            groupCards += computeCards(inputs, members, options)
        }

        val config = generateViewConfig(inputs, "default_view", "Home", ungrouped)

        val areaCards = ArrayList<JSONObject>()
        var areaIds = inputs.areas.map { it.id }
        areasPrefs?.optJSONArray("order")?.let { order ->
            val o = (0 until order.length()).map { order.optString(it) }
            areaIds = JsSort.sorted(areaIds) { a, b -> orderCompare(o, a, b).toDouble() }
        }
        for (areaId in areaIds) {
            // Skip areas with no entities.
            val areaEntities = split.areasWithEntities[areaId] ?: continue
            val area = inputs.areaById.getValue(areaId)
            areaCards += computeCards(inputs, areaEntities.map { it.entityId }, JSONObject().put("title", area.name))
        }

        val deviceCards = ArrayList<JSONObject>()
        val sortedDevices = JsSort.sorted(split.devicesWithEntities.entries.toList()) { a, b ->
            val da = inputs.deviceById.getValue(a.key)
            val db = inputs.deviceById.getValue(b.key)
            inputs.compare.compare(jsOr(da.nameByUser, da.name) ?: "", jsOr(db.nameByUser, db.name) ?: "").toDouble()
        }
        for ((deviceId, deviceEntities) in sortedDevices) {
            val device = inputs.deviceById.getValue(deviceId)
            val title = jsOr(device.nameByUser, device.name) ?: inputs.ui(
                "ui.panel.config.devices.unnamed_device",
                "type" to inputs.ui("ui.panel.config.devices.type.${device.entryType?.ifEmpty { null } ?: "device"}"),
            )
            deviceCards += computeCards(
                inputs, deviceEntities.map { it.entityId }, JSONObject().put("title", title),
                entityName = JSONObject().put("type", "entity"),
            )
        }

        var energyCard: JSONObject? = null
        if (inputs.energyPrefs != null && !hideEnergy) {
            // Distribution card requires the grid to be configured.
            val sources = inputs.energyPrefs.optJSONArray("energy_sources")
            val grid = sources?.let { s -> (0 until s.length()).mapNotNull { s.optJSONObject(it) }.firstOrNull { it.optString("type") == "grid" } }
            if (grid != null && jsTruthy(grid.opt("stat_energy_from"))) {
                energyCard = JSONObject()
                    .put("title", inputs.ui("ui.panel.lovelace.cards.energy.energy_distribution.title_today"))
                    .put("type", "energy-distribution")
                    .put("link_dashboard", true)
            }
        }

        val cards = config.getJSONArray("cards")
        val all = JSONArray()
        (areaCards + groupCards + listOfNotNull(energyCard)).forEach { all.put(it) }
        for (i in 0 until cards.length()) all.put(cards.get(i))
        deviceCards.forEach { all.put(it) }
        return config.put("cards", all)
    }

    /** `generateViewConfig`, for the default view (no icon, no `show_icon_and_title`). */
    internal fun generateViewConfig(inputs: Inputs, path: String, title: String, entities: Map<String, State>): JSONObject {
        val ungrouped = LinkedHashMap<String, MutableList<String>>()
        // Organize ungrouped entities in ungrouped things.
        for ((id, _) in entities) ungrouped.getOrPut(domainOf(id)) { ArrayList() } += id

        val cards = JSONArray()
        ungrouped.remove("person")?.let { persons ->
            if (persons.size == 1) {
                cards.put(JSONObject().put("type", "entities").put("entities", JSONArray(persons)))
            } else {
                cards.put(personGrid(inputs, persons, entities))
            }
        }

        // Group helper entities in a single card.
        val helpers = ArrayList<String>()
        for (domain in HELPER_DOMAINS) ungrouped.remove(domain)?.let { helpers += it }

        // Prepare translations for cards: `domainToName` (`src/data/integration.ts`).
        val translations = HashMap<String, String>()
        for (domain in ungrouped.keys) {
            translations[domain] = (if (inputs.titlesInHass) inputs.ui("component.$domain.title") else "").ifEmpty { domain }
        }
        if (helpers.isNotEmpty()) {
            ungrouped[HELPERS] = helpers
            translations[HELPERS] = inputs.ui("ui.panel.lovelace.strategy.original-states.helpers")
        }

        val domains = JsSort.sorted(ungrouped.keys.toList()) { a, b -> inputs.compare.compare(translations.getValue(a), translations.getValue(b)).toDouble() }
        for (domain in domains) {
            val ids = JsSort.sorted(ungrouped.getValue(domain)) { a, b ->
                inputs.compare.compare(formatEntityName(inputs, entities.getValue(a)), formatEntityName(inputs, entities.getValue(b))).toDouble()
            }
            computeCards(inputs, ids, JSONObject().put("title", translations.getValue(domain))).forEach { cards.put(it) }
        }
        return JSONObject().put("path", path).put("title", title).put("cards", cards)
    }

    /** `generateViewConfig`'s grid of pictures for more than one person, with initials for one who has no picture. */
    private fun personGrid(inputs: Inputs, persons: List<String>, entities: Map<String, State>): JSONObject {
        val personCards = JSONArray()
        for (id in persons) {
            val state = entities.getValue(id)
            var deferred: String? = null
            var image = state.attributes.opt("entity_picture").takeIf { jsTruthy(it) }?.toString()
            if (image == null) {
                val initials = computeUserInitials(formatEntityName(inputs, state))
                image = initialsImage(initials, inputs.cssVar)
                if (inputs.themeInitialsOnPage) deferred = initials
            }
            personCards.put(JSONObject()
                .put("type", "picture-entity")
                .put("entity", id)
                .put("aspect_ratio", "1")
                .put("show_name", false)
                .put("image", image)
                .put(PAGE_INITIALS, deferred))
        }
        return JSONObject().put("type", "grid").put("square", true).put("columns", 3).put("cards", personCards)
    }

    private const val PAGE_INITIALS = "_vitro_page_initials"

    /** Only the strategy's placeholders, never a person's own picture or a dashboard author's SVG. */
    internal fun pageInitials(card: JSONObject, cssVar: (String) -> String): String? =
        (card.opt(PAGE_INITIALS) as? String)?.let { initialsImage(it, cssVar) }

    private fun initialsImage(initials: String, cssVar: (String) -> String): String {
        val background = encodeURIComponent(cssVar("--light-primary-color").trim())
        val foreground = encodeURIComponent(cssVar("--text-light-primary-color").ifEmpty { cssVar("--primary-text-color") }.trim())
        return "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 50 50' width='50' height='50' " +
            "style='background-color:$background'%3E%3Cg%3E%3Ctext font-family='roboto' x='50%25' y='50%25' " +
            "text-anchor='middle' stroke='$foreground' font-size='1.3em' dy='.3em'%3E$initials%3C/text%3E%3C/g%3E%3C/svg%3E"
    }

    /**
     * `computeCards`: the cards for [entityIds], with [options] (`title`, `show_header_toggle`) on its entities card.
     * [entityName] names each entities row (a device's card names its rows by the entity alone).
     */
    internal fun computeCards(
        inputs: Inputs,
        entityIds: List<String>,
        options: JSONObject,
        renderFooterEntities: Boolean = true,
        entityName: JSONObject? = null,
    ): List<JSONObject> {
        val cards = ArrayList<JSONObject>()
        // For entity card: an entity id, or `{entity, name}`.
        val rows = ArrayList<Any>()
        val footer = JSONArray()
        for (id in entityIds) {
            when (val domain = domainOf(id)) {
                "alarm_control_panel" -> cards += JSONObject().put("type", "alarm-panel").put("entity", id)
                "camera" -> cards += JSONObject().put("type", "picture-entity").put("entity", id)
                "image" -> cards += JSONObject().put("type", "picture").put("image_entity", id)
                "climate" -> {
                    val card = JSONObject().put("type", "thermostat").put("entity", id)
                    val modes = inputs.stateById[id]?.attributes?.optJSONArray("hvac_modes")
                    if (modes != null && modes.length() > 1) {
                        card.put("features", JSONArray().put(JSONObject().put("type", "climate-hvac-modes").put("hvac_modes", JSONArray(modes.toString()))))
                    }
                    cards += card
                }
                "humidifier" -> cards += JSONObject().put("type", "humidifier").put("entity", id)
                    .put("features", JSONArray().put(JSONObject().put("type", "humidifier-toggle")))
                "media_player" -> cards += JSONObject().put("type", "media-control").put("entity", id)
                "plant" -> cards += JSONObject().put("type", "plant-status").put("entity", id)
                "weather" -> cards += JSONObject().put("type", "weather-forecast").put("entity", id).put("show_forecast", false)
                else -> if (renderFooterEntities && (domain == "scene" || domain == "script")) {
                    footer.put(JSONObject().put("entity", id).put("show_icon", true).put("show_name", true))
                } else {
                    rows += if (entityName != null) JSONObject().put("entity", id).put("name", JSONObject(entityName.toString())) else id
                }
            }
        }

        fun rowId(r: Any) = if (r is String) r else (r as JSONObject).getString("entity")
        fun rowName(r: Any): String {
            val state = inputs.stateById[rowId(r)] ?: return ""
            return if (r is String) formatEntityName(inputs, state) else formatEntityName(inputs, state, entityName)
        }
        val sortedRows = JsSort.sorted(rows) { a, b ->
            val sensorA = domainOf(rowId(a)) in SENSOR_ENTITIES
            val sensorB = domainOf(rowId(b)) in SENSOR_ENTITIES
            if (sensorA != sensorB) (if (sensorA) 1.0 else -1.0) else inputs.compare.compare(rowName(a), rowName(b)).toDouble()
        }

        // If we ended up with footer entities but no normal entities, render the footer entities as normal entities.
        if (sortedRows.isEmpty() && footer.length() > 0) {
            return computeCards(inputs, entityIds, options, renderFooterEntities = false, entityName = entityName)
        }
        if (sortedRows.isNotEmpty() || footer.length() > 0) {
            val card = JSONObject().put("type", "entities").put("entities", JSONArray(sortedRows))
            for (k in options.keys()) card.put(k, options.get(k))
            if (footer.length() > 0) card.put("footer", JSONObject().put("type", "buttons").put("entities", footer))
            cards.add(0, card)
        }
        if (cards.size < 2) return cards
        return listOf(JSONObject().put("type", "grid").put("square", false).put("columns", 1).put("cards", JSONArray(cards)))
    }

    /**
     * `hass.formatEntityName` (`src/common/entity/compute_entity_name_display.ts`, `computeEntityNameDisplay`): with no
     * [name], the parent device, device and entity parts that follow the entity's `next_name_part`, else its state's
     * name; with a name-picker [name] (here only `{type: "entity"}`), those parts without following the context.
     */
    internal fun formatEntityName(inputs: Inputs, state: State, name: JSONObject? = null): String {
        val entry = inputs.entityById[state.entityId]
        val followContext = name == null
        val parts: Map<String, String?> = if (entry == null) {
            mapOf("entity" to computeStateName(state))
        } else {
            // `computeEntityEntryNameParts` with `getEntityEntryContext`.
            val device = entry.deviceId?.ifEmpty { null }?.let { inputs.deviceById[it] }
            val parent = device?.parentDeviceId?.ifEmpty { null }?.let { inputs.deviceById[it] }
            val entityName = entry.name?.ifEmpty { null }
            val nameDevice = device.takeIf { !followContext || entry.nextNamePart == "device" || entityName == null }
            val nameParent = parent.takeIf { !followContext || (entry.nextNamePart == "device" && device?.nextNamePart == "parent_device") }
            mapOf("entity" to entityName, "device" to nameDevice?.let(::computeDeviceName), "parent_device" to nameParent?.let(::computeDeviceName))
        }
        if (name == null) {
            return listOf("parent_device", "device", "entity").mapNotNull { parts[it]?.ifEmpty { null } }.joinToString(" ")
                .ifEmpty { computeStateName(state) }
        }
        val type = name.optString("type")
        // An entity without a name of its own is named after its device, unless the device is already part of the name.
        val useDevice = parts["entity"].isNullOrEmpty() && type != "device"
        return parts[if (type == "entity" && useDevice) "device" else type].orEmpty()
    }

    /** `computeDeviceName` (`src/common/entity/compute_device_name.ts`). */
    private fun computeDeviceName(device: Device): String? = jsOr(device.nameByUser, device.name)?.trim()

    /** `computeStateName` (`src/common/entity/compute_state_name.ts`). */
    internal fun computeStateName(state: State): String {
        val a = state.attributes
        if (!a.has("friendly_name")) return state.entityId.substring(state.entityId.indexOf('.') + 1).replace('_', ' ')
        val v = a.opt("friendly_name")
        return if (v == null || v == JSONObject.NULL) "" else jsString(v)
    }

    /** `computeUserInitials` (`src/data/user.ts`). */
    internal fun computeUserInitials(name: String): String {
        if (name.isEmpty()) return "?"
        return name.trim().split(" ").take(3).joinToString("") { it.take(1) }
    }

    /** `orderCompare` (`src/common/string/compare.ts`). */
    private fun orderCompare(order: List<String>, a: String, b: String): Int {
        val ia = order.indexOf(a)
        val ib = order.indexOf(b)
        return when {
            ia == ib -> 0
            ia == -1 -> 1
            ib == -1 -> -1
            else -> ia - ib
        }
    }

    /** JavaScript's `encodeURIComponent`. */
    internal fun encodeURIComponent(s: String): String {
        val sb = StringBuilder()
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            if (c < 0x80 && (c.toChar().isLetterOrDigit() || c.toChar() in "-_.!~*'()")) sb.append(c.toChar())
            else sb.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
        }
        return sb.toString()
    }

    private fun domainOf(entityId: String) = entityId.substring(0, entityId.indexOf('.').coerceAtLeast(0))

    /** JavaScript's `a || b` on two optional strings: the first that isn't empty. */
    private fun jsOr(a: String?, b: String?): String? = a?.ifEmpty { null } ?: b?.ifEmpty { null }

    private fun jsTruthy(v: Any?): Boolean = when (v) {
        null, JSONObject.NULL, false -> false
        is String -> v.isNotEmpty()
        is Number -> v.toDouble().let { it != 0.0 && !it.isNaN() }
        else -> true
    }

    /** A truthy `order` attribute as JavaScript subtracts it: a number, or a numeric string; null otherwise. */
    private fun jsTruthyNumber(v: Any?): Double? {
        if (!jsTruthy(v)) return null
        return when (v) {
            is Number -> v.toDouble()
            is String -> v.trim().toDoubleOrNull()
            else -> null
        }
    }

    /** A JSON value as JavaScript's `toString()` writes it (a whole number without `.0`). */
    private fun jsString(v: Any): String = when (v) {
        is Double -> if (v == Math.floor(v) && !v.isInfinite() && Math.abs(v) < 1e21) v.toLong().toString() else v.toString()
        is Float -> jsString(v.toDouble())
        else -> v.toString()
    }

    const val TYPE = "original-states"

    /** The saved view's keys HA's tabs and routing read, which the generated view doesn't replace. */
    private val ROUTED_KEYS = listOf("path", "title")

    /** The key `generateViewConfig` gives the helpers' card among the domains. */
    private const val HELPERS = "_helpers"
}
