/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthy
import org.json.JSONObject

/** Core 3ec1cf8f returns both representations. A valid legacy list can still omit a new kind of reading. */
internal class EnergyResources(prefs: EnergyPrefs) {
    private val unknown = !hasLegacyReadings(prefs.raw)
    private val heat = prefs.sources.any { it.type == "heat" }
    // Until January's cost calculation is in place, HA owns any table or graph that would show money.
    private val costTypes = buildSet {
        for (cost in prefs.raw.entries("fixed_costs").orEmpty()) {
            val resource = cost.opt("resource") as? String ?: continue
            add(if (resource == "electricity") "grid" else resource)
        }
        for (source in prefs.sources) {
            val type = source.type ?: continue
            if (source.hasPrice("stat_cost", "entity_energy_price", "number_energy_price") ||
                source.hasPrice("stat_compensation", "entity_energy_price_export", "number_energy_price_export")
            ) add(type)
        }
    }

    private fun EnergyPrefs.Source.hasPrice(cost: String, entity: String, number: String) =
        !stat(cost).isNullOrEmpty() || !stat(entity).isNullOrEmpty() || raw.opt(number) is Number

    // January also adds two device graphs on each utility tab.
    private val needsPanel = unknown || heat || costTypes.isNotEmpty() ||
        prefs.raw.entries("devices").orEmpty().any { it.opt("resource") != "electricity" }

    fun affects(card: CardConfig): Boolean {
        val type = card.type
        if (type == "home-summary") return unknown && card.raw.opt("summary") == "energy"
        if (type == "energy-compare" || type == "energy-date-selection") return false
        if (unknown) return type.startsWith("energy-") || type in otherCards
        if (type == "energy-sources-table") {
            val types = card.raw.optJSONArray("types")
            fun shows(kind: String) = types == null || (0 until types.length()).any { types.opt(it) == kind }
            return heat && shows("heat") || costTypes.any(::shows)
        }
        if (!truthy(card.raw.opt("title"))) return false
        return when (type) {
            "energy-usage-graph" -> "grid" in costTypes
            "energy-gas-graph" -> "gas" in costTypes
            "energy-water-graph" -> "water" in costTypes
            else -> false
        }
    }

    companion object {
        private val otherCards = setOf(
            "power-sources-graph", "power-total", "gas-total", "water-total",
            "power-sankey", "gas-sankey", "water-sankey", "gas-flow-sankey", "water-flow-sankey",
        )
        private val deviceKeys = mapOf(
            "electricity" to "device_consumption", "gas" to "device_consumption_gas",
            "water" to "device_consumption_water", "heat" to "device_consumption_heat",
        )

        fun check(config: JSONObject, prefs: EnergyPrefs): EnergyResources? =
            if (HaRelease.hasReported(HaChange.ENERGY_RESOURCES, config)) prefs.resources.takeIf { it.needsPanel } else null

        // Match Core's source_to_legacy and _legacy_devices. Equal counts alone can hide a different meter.
        private fun hasLegacyReadings(raw: JSONObject): Boolean {
            val sources = raw.entries("sources") ?: return false
            val legacy = raw.entries("energy_sources") ?: return false
            if (sources.size != legacy.size) return false
            for ((i, source) in sources.withIndex()) {
                val type = legacySource(source) ?: return false
                val expected = source.withoutResource().put("type", type)
                if (expected.has("rate_config")) expected.put("power_config", expected.remove("rate_config"))
                if (!EnergyPrefs.sameJson(expected, legacy[i])) return false
            }
            val devices = raw.entries("devices") ?: return false
            if (devices.any { it.has("type") || it.opt("resource") !in deviceKeys.keys }) return false
            for ((resource, key) in deviceKeys) {
                val old = raw.entries(key) ?: return false
                val current = devices.filter { it.opt("resource") == resource }
                if (current.size != old.size || current.indices.any { !EnergyPrefs.sameJson(current[it].withoutResource(), old[it]) }) return false
            }
            return raw.entries("fixed_costs")?.all { it.opt("resource") in deviceKeys.keys } == true
        }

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
}
