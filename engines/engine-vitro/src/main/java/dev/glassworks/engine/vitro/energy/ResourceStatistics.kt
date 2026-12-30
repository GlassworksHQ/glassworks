/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import org.json.JSONObject

/** HA 20261223.0, getResourceUnit and getEnergyStatisticsBatches in data/energy.ts. */
internal object ResourceStatistics {
    private val resources = linkedMapOf(
        "electricity" to listOf("grid", "solar", "home", "battery", "device"),
        "gas" to listOf("gas"), "water" to listOf("water"), "heat" to listOf("heat"),
    )

    // Only usage IDs decide the unit. Price, compensation and standing-charge sensors never do.
    private fun usage(prefs: EnergyPrefs, resource: String): List<String> = buildList {
        val types = resources.getValue(resource)
        for (source in prefs.sources) {
            if (source.type !in types) continue
            if (source.type == "battery") {
                val (charge, discharge) = EnergyStatIds.batteryEnergyStatIds(source)
                addAll(discharge.filterNotNull())
                addAll(charge.filterNotNull())
            } else {
                source.stat("stat_energy_from")?.takeIf(String::isNotEmpty)?.let(::add)
                source.stat("stat_energy_to")?.takeIf(String::isNotEmpty)?.let(::add)
            }
        }
        for (device in prefs.resourceDevices.orEmpty()) {
            if (device.resource == resource) device.statConsumption?.let(::add)
        }
    }

    fun unit(resource: String, prefs: EnergyPrefs, meta: Map<String, JSONObject>, state: (String) -> String?, metric: Boolean): String {
        if (resource == "electricity" || resource == "heat") return "kWh"
        val ids = usage(prefs, resource)
        val energy = resource == "gas" && ids.firstNotNullOfOrNull { id ->
            meta[id]?.opt("unit_class")?.takeIf { it == "volume" || it == "energy" }
        } == "energy"
        val shared = resources.keys.filter { it != resource && usage(prefs, it).any(ids::contains) }
        if (shared.isEmpty()) {
            val own = ids.map { EnergyRequests.displayUnit(state, it, meta[it]) }.distinct().singleOrNull()
            if (own != null && own in (if (energy) EnergyRequests.ENERGY_UNITS else EnergyRequests.VOLUME_UNITS)) return own
        }
        if (energy) return "kWh"
        if (resource == "water" && "gas" !in shared) return if (metric) "L" else "gal"
        return if (metric) "m³" else "ft³"
    }

    class Batch {
        /** Water's alone while it holds nothing else: refused, any other resource in it is missing too, whichever came first. */
        var part = EnergyPart.WATER
            private set
        val ids = linkedSetOf<String>()
        val units = mutableMapOf<String, String>()

        fun add(resource: String, statistics: List<String>) {
            ids.addAll(statistics)
            if (resource != "water") part = EnergyPart.ENERGY
        }
    }

    fun batches(prefs: EnergyPrefs, info: EnergyInfo, gas: String, water: String?): List<Batch> {
        val batches = mutableListOf<Batch>()
        for ((resource, types) in resources) {
            val unit = when (resource) {
                "gas" -> gas
                "water" -> water ?: continue
                else -> "kWh"
            }
            val ids = EnergyStatIds.referencedStatisticIds(prefs, info, types).filterNotNull()
            if (ids.isEmpty()) continue
            val key = if (unit in EnergyRequests.ENERGY_UNITS) "energy" else "volume"
            val batch = batches.firstOrNull { it.units[key] == null || it.units[key] == unit }
                ?: Batch().also { batches.add(it) }
            batch.units[key] = unit
            batch.add(resource, ids)
        }
        return batches
    }
}
