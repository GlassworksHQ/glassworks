/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONObject

/**
 * What a vacuum's clean-areas view (HA's `ha-more-info-view-vacuum-clean-areas`, frontend 20261125.5) reads from HA's
 * registries: the areas mapped to the vacuum's segments, and the floors they're grouped by (#1907).
 */
internal object VacuumAreas {
    /** One floor of `config/floor_registry/list`: what `ha-floor-icon` and the section's label draw. */
    data class Floor(val id: String, val name: String, val icon: String?, val level: Int?)

    /** A section of the view: a floor and its areas, or (null) the areas on no floor, HA's "Other areas". */
    data class Section(val floor: Floor?, val areaIds: List<String>)

    /** The area ids the vacuum's registry entry maps segments to: its `options.vacuum.area_mapping`'s keys. */
    fun mappedAreaIds(entry: JSONObject?): Set<String> {
        val mapping = entry?.optJSONObject("options")?.optJSONObject("vacuum")?.optJSONObject("area_mapping") ?: return emptySet()
        return mapping.keys().asSequence().toSet()
    }

    /** The floors HA's registry has (`hass.floors`), in its order ([HaDisplay.floorEntries]). */
    fun floors(entries: Map<String, HaDisplay.Floor> = HaDisplay.floorEntries): List<Floor> =
        entries.map { (id, f) -> Floor(id, f.name, f.icon, f.level) }

    /**
     * `getAreasFloorHierarchy` over the mapped areas, then `_getMappedSections`: each floor with mapped areas in
     * [floors]' order, its areas in [areas]' order (the area registry's), then the mapped areas on no floor, or on a
     * floor the registry doesn't list. An area the registry doesn't have isn't there (HA's `hass.areas` filter).
     */
    fun sections(mapped: Set<String>, areas: Map<String, HaDisplay.Area>, floors: List<Floor>): List<Section> {
        val byFloor = LinkedHashMap<String, MutableList<String>>()
        val noFloor = ArrayList<String>()
        for ((id, area) in areas) {
            if (id !in mapped) continue
            val floor = area.floorId
            if (floor != null) byFloor.getOrPut(floor) { ArrayList() } += id else noFloor += id
        }
        val out = floors.mapNotNull { f -> byFloor[f.id]?.takeIf { it.isNotEmpty() }?.let { Section(f, it) } }.toMutableList()
        // HA's hierarchy keeps an area whose floor_id names no listed floor under that floor, which it never shows:
        // those areas don't show either.
        if (noFloor.isNotEmpty()) out += Section(null, noFloor)
        return out
    }

    /** What a refused WebSocket call says (`error.message`), or null. */
    fun errorMessage(error: JSONObject?): String? = error?.optString("message")?.takeIf { it.isNotEmpty() && !error.isNull("message") }

    /** `floorDefaultIcon`: the floor's own icon, else one by its level, else a house. */
    fun floorIcon(floor: Floor): String = floor.icon ?: when (floor.level) {
        0 -> "mdi:home-floor-0"
        1 -> "mdi:home-floor-1"
        2 -> "mdi:home-floor-2"
        3 -> "mdi:home-floor-3"
        -1 -> "mdi:home-floor-negative-1"
        else -> "mdi:home"
    }
}
