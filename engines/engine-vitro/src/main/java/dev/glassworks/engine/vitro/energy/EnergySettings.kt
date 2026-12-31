/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import org.json.JSONObject

/** Core 3ec1cf8f, source_to_legacy and _legacy_devices. Read the resource lists once, never append the copies. */
internal object EnergySettings {
    private val deviceKeys = mapOf(
        "electricity" to "device_consumption", "gas" to "device_consumption_gas",
        "water" to "device_consumption_water", "heat" to "device_consumption_heat",
    )

    fun read(raw: JSONObject): EnergyPrefs? {
        val sources = raw.entries("sources") ?: return null
        val devices = raw.entries("devices") ?: return null
        val costs = raw.entries("fixed_costs") ?: return null
        val hasCopies = raw.has("energy_sources") || deviceKeys.values.any(raw::has)
        val meters = sources.map { source ->
            val type = legacySource(source) ?: return null
            val meter = source.withoutResource().put("type", type)
            if (meter.has("rate_config")) meter.put("power_config", meter.remove("rate_config"))
            EnergyPrefs.Source(meter)
        }
        if (devices.any { it.has("type") || it.opt("resource") !in deviceKeys.keys }) return null
        if (hasCopies && !matchesCopies(raw, meters, devices)) return null
        val all = devices.map { EnergyPrefs.DeviceConsumption(it) }
        if (all.any { it.statConsumption.isNullOrEmpty() }) return null
        val fixed = costs.map { cost ->
            val resource = cost.opt("resource") as? String ?: return null
            val id = cost.opt("id") as? String ?: return null
            val period = cost.opt("period") as? String ?: return null
            if (resource !in deviceKeys || id.isEmpty() || period !in periods) return null
            EnergyPrefs.FixedCost(id, resource, cost.opt("name") as? String, period)
        }
        fun group(resource: String) = all.filter { it.resource == resource }
        return EnergyPrefs(meters, group("electricity"), group("water"), group("gas"), raw, all, fixed)
    }

    // If Core sent both formats, a partial or inconsistent copy signals a change we do not understand.
    private fun matchesCopies(raw: JSONObject, sources: List<EnergyPrefs.Source>, devices: List<JSONObject>): Boolean {
        val oldSources = raw.entries("energy_sources") ?: return false
        if (sources.size != oldSources.size || sources.indices.any { !EnergyPrefs.sameJson(sources[it].raw, oldSources[it]) }) return false
        for ((resource, key) in deviceKeys) {
            val old = raw.entries(key) ?: return false
            val current = devices.filter { it.opt("resource") == resource }
            if (current.size != old.size || current.indices.any { !EnergyPrefs.sameJson(current[it].withoutResource(), old[it]) }) return false
        }
        return true
    }

    private val periods = setOf("day", "month", "year")

    private fun JSONObject.withoutResource() = JSONObject().also { copy ->
        for (key in keys()) if (key != "resource") copy.put(key, get(key))
    }

    private fun JSONObject.entries(key: String): List<JSONObject>? {
        val array = optJSONArray(key) ?: return null
        return (0 until array.length()).map { array.optJSONObject(it) ?: return null }
    }

    private val legacyTypes = mapOf(
        ("electricity" to "meter") to "grid",
        ("electricity" to "production") to "solar",
        ("electricity" to "storage") to "battery",
        ("electricity" to "home") to "home",
        ("gas" to "meter") to "gas",
        ("water" to "meter") to "water",
        ("heat" to "meter") to "heat",
    )

    private fun legacySource(source: JSONObject): String? {
        val resource = source.opt("resource") as? String ?: return null
        val type = source.opt("type") as? String ?: return null
        return legacyTypes[resource to type]
    }
}
