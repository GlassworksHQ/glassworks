/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * What HA's Home overview strategy (`home-overview-view-strategy.ts`) builds its sections from, ported from the frontend
 * (Apache-2.0) at the build the parity harness pins (20261125.1):
 *
 * - [Registries]: `hass.entities`, `hass.devices`, `hass.areas` and `hass.floors`, and [context], `getEntityContext`
 *   (`common/entity/context/get_entity_context.ts`, with `getDeviceAreaId`).
 * - [EntityFilter], [filter] and [findEntities]: `generateEntityFilter` and `findEntities`
 *   (`common/entity/entity_filter.ts`), every key it reads.
 * - [hierarchy]: `getAreasFloorHierarchy`, `getAreasOrder` and `getFloorOrder` (`common/areas/areas-floor-hierarchy.ts`).
 * - [OTHER_DEVICES_FILTERS] and [hasOtherDevices]: the other devices' filters (`home/helpers/other-devices-filters.ts`)
 *   and whether the overview shows its devices tile.
 *
 * JavaScript's falsy values keep their meaning: an empty `domain` is no filter, an empty `device_class` is `"none"`.
 */
object HomeEntityFilters {
    /** One `hass.entities` entry (the registry's display list, as [dev.glassworks.engine.vitro.data.HassRegistries] expands it). */
    class Entity(
        val entityId: String,
        val deviceId: String? = null,
        val areaId: String? = null,
        val hidden: Boolean = false,
        val category: String? = null,
        val platform: String? = null,
        val labels: List<String> = emptyList(),
    )

    /** One `hass.devices` entry. */
    class Device(val id: String, val areaId: String? = null, val parentDeviceId: String? = null, val name: String = "")

    /**
     * One `hass.areas` entry: its floor, the sensors it shows its temperature and humidity from (the overview's area card
     * reads them), and its name (the Lights panel's headings read it).
     */
    class Area(
        val id: String,
        val floorId: String? = null,
        val temperatureEntityId: String? = null,
        val humidityEntityId: String? = null,
        val name: String = "",
        val icon: String? = null,
    )

    /** One `hass.floors` entry: its name, icon and level (the overview's floor heading reads them). */
    class Floor(val id: String, val name: String = "", val icon: String? = null, val level: Int? = null)

    /** `getEntityContext`'s answer: each null when there's none (or it isn't in its registry). */
    class Context(val entity: Entity?, val device: Device?, val parentDevice: Device?, val area: Area?, val floor: Floor?)

    /**
     * `hass.entities`, `hass.devices`, `hass.areas` and `hass.floors`, each by id. [areas] and [floors] keep
     * `Object.values`' order ([jsObjectOrder]).
     */
    class Registries(
        val entities: Map<String, Entity>,
        val devices: Map<String, Device>,
        areas: List<Area>,
        floors: List<Floor>,
    ) {
        val areas: Map<String, Area> = jsObjectOrder(areas) { it.id }
        val floors: Map<String, Floor> = jsObjectOrder(floors) { it.id }

        /** `getDeviceAreaId`: the device's own area, else its parent device's. */
        fun deviceAreaId(device: Device): String? =
            device.areaId ?: device.parentDeviceId?.let { devices[it]?.areaId }

        /** `getEntityContext` for [entityId]: nothing for an entity with no registry entry. */
        fun context(entityId: String): Context {
            val entry = entities[entityId] ?: return Context(null, null, null, null, null)
            val device = entry.deviceId?.let { devices[it] }
            val parent = device?.parentDeviceId?.let { devices[it] }
            val area = (entry.areaId ?: device?.let(::deviceAreaId))?.let { areas[it] }
            val floor = area?.floorId?.let { floors[it] }
            return Context(entry, device, parent, area, floor)
        }

        companion object {
            /**
             * From `hass`-shaped registries: [entities] and [devices] each an object by id, as
             * [dev.glassworks.engine.vitro.data.HassRegistries.build] makes them, and [areas] and [floors] each their
             * registry's entries in the registry's order (a list: Android's org.json keeps an object's order, a JVM's
             * doesn't, so the order comes from the list, then [jsObjectOrder]). A JSON null (which Android's `optString`
             * reads as "null"), and an empty string where HA tests the value for truth, is none.
             */
            fun of(entities: JSONObject?, devices: JSONObject?, areas: List<JSONObject>, floors: List<JSONObject>): Registries {
                fun JSONObject.each(): List<Pair<String, JSONObject>> = keys().asSequence().toList().mapNotNull { k -> optJSONObject(k)?.let { k to it } }
                return Registries(
                    entities = entities?.each().orEmpty().associate { (id, e) ->
                        id to Entity(
                            entityId = id,
                            deviceId = e.text("device_id"),
                            areaId = e.text("area_id"),
                            hidden = e.optBoolean("hidden", false),
                            category = e.text("entity_category"),
                            platform = e.text("platform"),
                            labels = e.optJSONArray("labels")?.let { a -> (0 until a.length()).mapNotNull { a.optString(it, "").ifEmpty { null } } }.orEmpty(),
                        )
                    },
                    devices = devices?.each().orEmpty().associate { (id, d) ->
                        // computeDeviceName picks the user name before trimming it.
                        val name = (d.text("name_by_user") ?: d.text("name")).orEmpty().trim()
                        id to Device(id, d.text("area_id"), d.text("parent_device_id"), name)
                    },
                    areas = areas.mapNotNull { a ->
                        a.text("area_id")?.let {
                            Area(it, a.text("floor_id"), a.text("temperature_entity_id"), a.text("humidity_entity_id"), a.text("name").orEmpty(), a.text("icon"))
                        }
                    },
                    floors = floors.mapNotNull { f ->
                        f.text("floor_id")?.let {
                            // A level is a whole number HA's `switch` can match; any other (none, a fraction, one past
                            // an Int) matches no case there, as none matches none here.
                            val level = if (f.isNull("level")) null else (f.opt("level") as? Number)?.toDouble()
                                ?.takeIf { it == Math.floor(it) && it >= Int.MIN_VALUE && it <= Int.MAX_VALUE }?.toInt()
                            Floor(it, if (f.isNull("name")) "" else f.optString("name", ""), f.text("icon"), level)
                        }
                    },
                )
            }
        }
    }

    /**
     * A JavaScript object built from [items] keyed by [key], as `Object.values` lists it: its integer-like keys first,
     * ascending, then the others in the order they were added. A later item of the same key takes the first one's place.
     */
    fun <T> jsObjectOrder(items: List<T>, key: (T) -> String): Map<String, T> {
        val byKey = LinkedHashMap<String, T>()
        for (item in items) byKey[key(item)] = item
        val (indices, others) = byKey.keys.partition(::isArrayIndex)
        val out = LinkedHashMap<String, T>()
        for (k in indices.sortedBy { it.toLong() } + others) out[k] = byKey.getValue(k)
        return out
    }

    /** A JavaScript array index: a canonical non-negative integer below 2³² − 1. */
    private fun isArrayIndex(key: String): Boolean =
        key.isNotEmpty() && key.length <= 10 && key.all { it in '0'..'9' } && (key == "0" || key[0] != '0') && key.toLong() < 4294967295L

    /**
     * An `EntityFilter`. Each null is a key the filter doesn't set. [devices], [areas] and [floors] may hold null, which
     * matches an entity with none.
     */
    data class EntityFilter(
        val domains: Set<String>? = null,
        val deviceClasses: Set<String>? = null,
        val devices: Set<String?>? = null,
        val areas: Set<String?>? = null,
        val floors: Set<String?>? = null,
        val labels: Set<String>? = null,
        val categories: Set<String>? = null,
        val hiddenPlatforms: Set<String>? = null,
        val hiddenDomains: Set<String>? = null,
    ) {
        companion object {
            /** From an `EntityFilter`'s JSON, as `generateEntityFilter` reads each key. */
            fun of(json: JSONObject): EntityFilter {
                /** `ensureArray`'s values, for a key HA tests for truth first (`filter.domain ? … : undefined`). */
                fun truthy(key: String): Set<String>? {
                    val v = if (json.isNull(key)) return null else json.opt(key)
                    // A Set's `has` is strict: only a string equals an id, a domain or a class. Any other item (a number,
                    // a boolean, null, an object) matches nothing, and a truthy value that isn't a string or a list is a
                    // filter that matches nothing.
                    return when (v) {
                        is JSONArray -> (0 until v.length()).mapNotNull { i -> v.opt(i) as? String }.toSet()
                        is String -> v.ifEmpty { null }?.let { setOf(it) }
                        is Boolean -> if (v) emptySet() else null
                        is Number -> if (v.toDouble() == 0.0 || v.toDouble().isNaN()) null else emptySet()
                        null -> null
                        else -> emptySet()
                    }
                }
                /**
                 * `normalizeFilterArray`: absent is no filter, null is `{null}`, else `ensureArray`'s values, of which only a
                 * string (an id) or null (none) can match: a number 1 never equals the id "1".
                 */
                fun normalized(key: String): Set<String?>? = when {
                    !json.has(key) -> null
                    json.isNull(key) -> setOf(null)
                    else -> when (val v = json.opt(key)) {
                        is JSONArray -> (0 until v.length()).filter { v.isNull(it) || v.opt(it) is String }
                            .map { if (v.isNull(it)) null else v.opt(it) as String }.toSet()
                        is String -> setOf(v)
                        else -> emptySet()
                    }
                }
                return EntityFilter(
                    domains = truthy("domain"),
                    deviceClasses = truthy("device_class"),
                    devices = normalized("device"),
                    areas = normalized("area"),
                    floors = normalized("floor"),
                    labels = truthy("label"),
                    categories = truthy("entity_category"),
                    hiddenPlatforms = truthy("hidden_platform"),
                    hiddenDomains = truthy("hidden_domains"),
                )
            }
        }
    }

    /**
     * `generateEntityFilter(states, entities, devices, areas, floors, filter)`: whether an entity passes [f]. [deviceClass]
     * gives an entity's `attributes.device_class`, or null when it has no state (`hass.states` lacks it): never a match.
     */
    fun filter(f: EntityFilter, reg: Registries, deviceClass: (String) -> Any?, hasState: (String) -> Boolean): (String) -> Boolean = { id ->
        matches(f, reg, id, deviceClass, hasState)
    }

    private fun matches(f: EntityFilter, reg: Registries, id: String, deviceClass: (String) -> Any?, hasState: (String) -> Boolean): Boolean {
        if (!hasState(id)) return false
        if (f.domains != null || f.hiddenDomains != null) {
            val domain = id.substringBefore('.')
            if (f.domains != null && domain !in f.domains) return false
            if (f.hiddenDomains != null && domain in f.hiddenDomains) return false
        }
        if (f.deviceClasses != null) {
            // `stateObj.attributes.device_class || "none"`.
            val dc = deviceClass(id).let { v -> if (jsTruthy(v)) v.toString() else "none" }
            if (dc !in f.deviceClasses) return false
        }
        val ctx = reg.context(id)
        val entity = ctx.entity
        if (entity != null && entity.hidden) return false
        if (f.floors != null && ctx.floor?.id !in f.floors) return false
        if (f.areas != null && ctx.area?.id !in f.areas) return false
        if (f.devices != null && ctx.device?.id !in f.devices) return false
        if (f.labels != null) {
            if (entity == null || entity.labels.none { it in f.labels }) return false
        }
        if (f.categories != null && (entity?.category ?: "none") !in f.categories) return false
        if (f.hiddenPlatforms != null) {
            if (entity == null) return false
            if (entity.platform != null && entity.platform in f.hiddenPlatforms) return false
        }
        return true
    }


    /** `findEntities`: each filter's matches among [entities] in their order, an entity once. */
    fun findEntities(entities: List<String>, filters: List<(String) -> Boolean>): List<String> {
        val out = LinkedHashSet<String>()
        for (f in filters) for (e in entities) if (e !in out && f(e)) out += e
        return out.toList()
    }

    /** `AreasFloorHierarchy`: each floor's areas in the registry's order, then the areas on no floor. */
    data class Hierarchy(val floors: List<Pair<String, List<String>>>, val areas: List<String>) {
        /** `getAreasOrder`. */
        val areasOrder: List<String> get() = floors.flatMap { it.second } + areas

        /** `getFloorOrder`. */
        val floorOrder: List<String> get() = floors.map { it.first }
    }

    /**
     * `getAreasFloorHierarchy(Object.values(hass.floors), Object.values(hass.areas))`. An area on a floor that isn't in
     * the floor registry is in no floor's list, nor among the areas on none, as in HA.
     */
    fun hierarchy(reg: Registries): Hierarchy {
        val byFloor = LinkedHashMap<String, MutableList<String>>()
        val none = ArrayList<String>()
        for (area in reg.areas.values) {
            val floor = area.floorId
            if (floor != null) byFloor.getOrPut(floor) { ArrayList() } += area.id else none += area.id
        }
        return Hierarchy(reg.floors.values.map { it.id to byFloor[it.id].orEmpty().toList() }, none)
    }

    /** `ASSIST_ENTITIES` (`common/const.ts`). */
    private val ASSIST_ENTITIES = listOf("assist_satellite", "conversation", "stt", "tts")

    /** `OTHER_DEVICES_FILTERS`: the entities in no area, but those of HA's own platforms and domains. */
    val OTHER_DEVICES_FILTERS: List<EntityFilter> = listOf(
        EntityFilter(
            areas = setOf(null),
            hiddenPlatforms = setOf("automation", "script", "hassio", "backup", "mobile_app", "zone", "person"),
            hiddenDomains = setOf(
                "ai_task", "automation", "configurator", "device_tracker", "event", "geo_location", "notify",
                "persistent_notification", "script", "sun", "tag", "todo", "zone",
            ) + ASSIST_ENTITIES,
        ),
    )

    /**
     * `HomeOverviewViewStrategy.generate`'s `hasOtherDevices`: whether the overview shows its devices tile, the other
     * devices view having content (an entity in no area that passes [OTHER_DEVICES_FILTERS] and `entity_category:
     * "none"`, and belongs to a device). [entityIds]: `Object.keys(hass.states)`.
     */
    fun hasOtherDevices(entityIds: List<String>, reg: Registries, deviceClass: (String) -> Any?, hasState: (String) -> Boolean): Boolean {
        val others = OTHER_DEVICES_FILTERS.map { filter(it, reg, deviceClass, hasState) }
        val primary = filter(EntityFilter(categories = setOf("none")), reg, deviceClass, hasState)
        return entityIds.any { id -> others.any { it(id) } && primary(id) && reg.context(id).device != null }
    }
}
