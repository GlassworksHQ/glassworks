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
    private val unknown = !prefs.byResource
    private val heat = prefs.sources.any { it.type == "heat" }
    // Until January's cost calculation is in place, HA owns any table or graph that would show money.
    private val costTypes = buildSet {
        for (cost in prefs.fixedCosts) add(cost.sourceType)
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
        prefs.resourceDevices.orEmpty().any { it.resource != "electricity" }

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
        fun check(config: JSONObject, prefs: EnergyPrefs): EnergyResources? =
            if (HaRelease.hasReported(HaChange.ENERGY_RESOURCES, config)) prefs.resources.takeIf { it.needsPanel } else null
    }
}
