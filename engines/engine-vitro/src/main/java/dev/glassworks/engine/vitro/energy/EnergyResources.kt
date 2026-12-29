/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.CardConfig
import org.json.JSONObject

/** Core 3ec1cf8f returns both representations. A valid legacy list can still omit a new kind of reading. */
internal class EnergyResources(prefs: EnergyPrefs) {
    private val unknown = !prefs.byResource
    private val heat = prefs.sources.any { it.type == "heat" }

    // January also adds two device graphs on each utility tab.
    private val needsPanel = unknown || heat || prefs.resourceDevices.orEmpty().any { it.resource != "electricity" }

    fun affects(card: CardConfig): Boolean {
        val type = card.type
        if (type == "home-summary") return unknown && card.raw.opt("summary") == "energy"
        if (type == "energy-compare" || type == "energy-date-selection") return false
        if (unknown) return type.startsWith("energy-") || type in otherCards
        if (!heat || type != "energy-sources-table") return false
        val types = card.raw.optJSONArray("types") ?: return true
        return (0 until types.length()).any { types.opt(it) == "heat" }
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
