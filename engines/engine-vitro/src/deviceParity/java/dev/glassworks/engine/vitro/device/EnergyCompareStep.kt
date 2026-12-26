/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import dev.glassworks.engine.vitro.energy.CompareMode
import dev.glassworks.engine.vitro.energy.EnergyCollection
import dev.glassworks.engine.vitro.energy.EnergyPart
import dev.glassworks.engine.vitro.ui.VitroSession
import org.json.JSONObject

/**
 * A case's `energy_compare` on Vitro's side (#4229): what the energy date picker's menu asks the cards' collections for,
 * asked once they have drawn without it. HA's page has the same step in tools/vitro-parity/lib/devicepage.mjs
 * (`energyComparePending`).
 */
class EnergyCompareStep(private val mode: CompareMode, private val collections: List<String>) {

    /** How many of the collections don't have the comparison yet. Each is asked once it has its first data. Main thread. */
    fun pending(session: VitroSession?): Int = pending { session?.energyCollection(it) }

    fun pending(collection: (String) -> EnergyCollection?): Int = collections.count { key ->
        val c = collection(key)
        if (c?.state != null && c.compare != mode) {
            c.setCompare(mode)
            c.refresh()
        }
        val data = c?.state
        // Home Assistant refused it: the cards have the rest, and the comparison isn't in.
        data == null || data.compareMode != mode || data.compared == null || EnergyPart.COMPARE in data.missing
    }

    companion object {
        /** `{mode, collections}`, as lib/casekeys.mjs's `screenCompare` writes it. */
        fun of(o: JSONObject): EnergyCompareStep {
            val mode = when (val m = o.getString("mode")) {
                "previous" -> CompareMode.PREVIOUS
                "yoy" -> CompareMode.YOY
                else -> error("no such comparison: $m")
            }
            val keys = o.getJSONArray("collections").let { a -> (0 until a.length()).map(a::getString) }
            require(keys.isNotEmpty()) { "a comparison of nothing" }
            return EnergyCompareStep(mode, keys)
        }
    }
}
