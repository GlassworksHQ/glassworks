/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONArray
import org.json.JSONObject

/** Home Assistant's `target`: entities, and the devices, areas, floors and labels that stand for theirs. */
internal data class HaTarget(
    val entities: List<String> = emptyList(),
    val devices: List<String> = emptyList(),
    val areas: List<String> = emptyList(),
    val floors: List<String> = emptyList(),
    val labels: List<String> = emptyList(),
) {
    /** Whether it takes the registries to say which entities it means. */
    val needsRegistries: Boolean get() = devices.isNotEmpty() || areas.isNotEmpty() || floors.isNotEmpty() || labels.isNotEmpty()

    /** The registries a target is resolved with, as they were at one moment. */
    class Registries(
        val entities: Map<String, HaDisplay.Entry>,
        val deviceRegistry: HaDisplay.Devices,
        val areas: Map<String, HaDisplay.Area>,
    ) {
        val devices: Set<String> get() = deviceRegistry.ids

        /** Whether Home Assistant sent its devices: without the list, none can be said to be gone. */
        val devicesKnown: Boolean get() = deviceRegistry !== HaDisplay.Devices.NONE

        /** Whether [o] is the same reading of them. */
        fun same(o: Registries?): Boolean =
            o != null && entities === o.entities && deviceRegistry === o.deviceRegistry && areas === o.areas
    }

    /** The devices it names that Home Assistant doesn't have (`_getMissingDeviceIds`); none while its list isn't in. */
    fun missingDevices(r: Registries): List<String> = if (r.devicesKnown) devices.filter { it !in r.devices } else emptyList()

    /**
     * `_getMemoizedTarget`: a device Home Assistant split into one per integration stands for those it was split into
     * ([splits], `config/device_registry/list_composite_splits`).
     */
    fun withSplits(splits: JSONObject, r: Registries): HaTarget {
        if (devices.isEmpty()) return this
        val out = LinkedHashSet<String>()
        for (id in devices) {
            val ids = if (id in r.devices) null else splits.optJSONObject(id)?.optJSONArray("split_ids")
            val now = strings(ids).filter { it in r.devices }
            if (now.isEmpty()) out += id else out += now
        }
        return copy(devices = out.toList())
    }

    /**
     * `resolveEntityIDs` (`src/data/selector.ts`, frontend 20261125.5), which the card asks the logbook with. Core resolves a
     * service's target in another way: it leaves hidden entities out, and a labeled device brings its child devices. Here a
     * label stands for the areas, devices and entities that have it, a floor for its areas, an area for its devices (a
     * child device without an area is in its parent's) and entities, and a device named here for its child devices too. A
     * device that's only here through its area brings no entity of another area. The entities named come first, then the
     * registry's in its order.
     *
     * The frontend leaves out an entity of the registry that has no state (a disabled integration's, say). Vitro follows
     * only the states it shows and can't tell, so it asks for those too. One can have rows from before it lost its state,
     * and it counts where the card picks how much of a name to show.
     */
    fun resolve(r: Registries): List<String> {
        val out = LinkedHashSet(entities)
        if (!needsRegistries) return out.toList()
        val byLabel = labels.toHashSet()
        fun labeled(l: List<String>) = byLabel.isNotEmpty() && l.any { it in byLabel }

        val inAreas = areas.toHashSet()
        for ((id, a) in r.areas) if (a.floorId in floors || labeled(a.labels)) inAreas += id

        val named = devices.toHashSet()
        val whole = HashSet(named)
        val reg = r.deviceRegistry
        val viaArea = HashSet<String>()
        for (id in r.devices) {
            val parent = reg.parents[id]
            if (parent in named || labeled(reg.labels[id].orEmpty())) whole += id
            if ((reg.areas[id] ?: parent?.let { reg.areas[it] }) in inAreas) viaArea += id
        }
        for ((id, e) in r.entities) {
            if (labeled(e.labels) || e.areaId in inAreas || e.deviceId in whole || (e.areaId == null && e.deviceId in viaArea)) out += id
        }
        return out.toList()
    }

    companion object {
        /** A card's `target`, its [entities] read by the card (each an id, or an `{entity}` of its own). */
        fun of(raw: JSONObject?, entities: List<String>): HaTarget = HaTarget(
            entities, ids(raw, "device_id"), ids(raw, "area_id"), ids(raw, "floor_id"), ids(raw, "label_id"))

        /**
         * What `list_composite_splits` answered: none when Home Assistant turned it down (a version without that list), as the
         * card has it; null when the connection lost the call, which says nothing.
         */
        fun splitsAnswer(ok: Boolean, result: Any?, error: JSONObject?): JSONObject? = when {
            ok -> result as? JSONObject ?: JSONObject()
            HaDashboardClient.isTransportError(JSONObject().put("success", false).put("error", error)) -> null
            else -> JSONObject()
        }

        /** `ensureArray`: one id, or a list of them. */
        private fun ids(raw: JSONObject?, key: String): List<String> = when (val v = raw?.opt(key)) {
            is JSONArray -> strings(v)
            // An empty one is falsy to the card: it names nothing, and no missing device.
            is String -> if (v.isEmpty()) emptyList() else listOf(v)
            else -> emptyList()
        }

        private fun strings(a: JSONArray?): List<String> = (0 until (a?.length() ?: 0)).mapNotNull { a?.opt(it) as? String }
    }
}
