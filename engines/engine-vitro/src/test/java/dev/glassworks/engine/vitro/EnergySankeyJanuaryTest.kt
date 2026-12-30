/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyInfo
import dev.glassworks.engine.vitro.energy.EnergyNames
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergySankey
import dev.glassworks.engine.vitro.energy.Sankey
import dev.glassworks.engine.vitro.energy.SankeyInput
import dev.glassworks.engine.vitro.energy.StatisticValue
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Frontend 20261223.0, common/sankey.ts and the flow cards over it. Pure JVM. */
class EnergySankeyJanuaryTest {
    private val names = object : EnergyNames {
        override fun label(id: String) = id.removePrefix("sensor.")
        override fun device(id: String): String? = null
    }

    private fun meter(resource: String, id: String) =
        """{"resource":"$resource","type":"meter","stat_energy_from":"sensor.$id","stat_rate":"sensor.${id}_now"}"""

    private fun device(resource: String, id: String, within: String? = null) =
        """{"resource":"$resource","stat_consumption":"sensor.$id","stat_rate":"sensor.${id}_now"${if (within == null) "" else ""","included_in_stat":"sensor.$within""""}}"""

    private fun prefs(sources: List<String>, devices: List<String>): EnergyPrefs =
        januaryPrefs(JSONObject("""{"sources":$sources,"devices":$devices,"fixed_costs":[]}"""))

    private fun sankey(prefs: EnergyPrefs, january: Boolean = true, untracked: Boolean = true, combine: Boolean = false) = EnergySankey(SankeyInput(
        prefs, { key, _ -> key.substringAfterLast('.') }, names, { null }, { true }, { it.removePrefix("sensor.") }, "Home",
        combine = combine, byFloor = true, byArea = true, maxDevices = 20.0, january = january, untracked = untracked,
    ))

    private fun data(prefs: EnergyPrefs, vararg used: Pair<String, Double>) = EnergyData(0, 86_399_999, prefs, EnergyInfo.EMPTY,
        used.associate { (id, change) -> "sensor.$id" to listOf(StatisticValue(0, 3_600_000, change)) }, emptyMap())

    private fun Sankey.at(id: String) = nodes.single { it.id == id }

    /** A pump behind the car's meter behind the garage's: 10 in the garage, 6 in the car, 1 in the pump, 14 at the meter. */
    private val nested = prefs(listOf(meter("electricity", "grid")), listOf(
        device("electricity", "garage"), device("electricity", "car", "garage"), device("electricity", "pump", "car"), device("electricity", "tv"),
    ))
    private val nestedUse = data(nested, "grid" to 14.0, "garage" to 10.0, "car" to 6.0, "pump" to 1.0, "tv" to 3.0)

    @Test fun whatADeviceLeavesIsNamedAfterItAndStandsRightBehindIt() {
        val now = sankey(nested).energy(nestedUse)
        assertEquals("garage (untracked)", now.at("untracked_sensor.garage").label)
        assertEquals(4.0, now.at("untracked_sensor.garage").value, 1e-9)
        assertEquals(now.at("sensor.car").index, now.at("untracked_sensor.garage").index)
        assertEquals(now.at("sensor.pump").index, now.at("untracked_sensor.car").index)
        assertEquals("the home's own keeps its name", "untracked_consumption", now.at("untracked").label)
        val december = sankey(nested, january = false).energy(nestedUse)
        assertEquals("untracked_consumption", december.at("untracked_sensor.garage").label)
        assertEquals("December has it with the last devices", december.at("sensor.pump").index, december.at("untracked_sensor.garage").index)
    }

    @Test fun hidingItLeavesEveryDeviceAsItIs() {
        val all = sankey(nested).energy(nestedUse)
        val less = sankey(nested, untracked = false).energy(nestedUse)
        fun Sankey.devices() = nodes.filter { !it.id.startsWith("untracked") }.map { listOf(it.id, it.label, it.value, it.index) }
        assertEquals(all.devices(), less.devices())
        assertFalse(less.nodes.any { it.id.startsWith("untracked") } || less.links.any { it.target.startsWith("untracked") })
        assertTrue(all.links.any { it.target == "untracked" })
    }
}
