/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyGraphInput
import dev.glassworks.engine.vitro.energy.EnergyInfo
import dev.glassworks.engine.vitro.energy.EnergyNames
import dev.glassworks.engine.vitro.energy.EnergyRequests
import dev.glassworks.engine.vitro.energy.EnergySourcesTable
import dev.glassworks.engine.vitro.energy.EnergyUsageGraph
import dev.glassworks.engine.vitro.energy.StatisticValue
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** The amounts on the settings are deliberately different from the recorded charges. */
class EnergyCostsTest {
    private val prefs = januaryPrefs(JSONObject("""{
        "sources":[
            {"resource":"electricity","type":"meter","stat_energy_from":"sensor.grid","stat_cost":"sensor.buy",
             "stat_energy_to":"sensor.out","number_energy_price_export":0.2},
            {"resource":"gas","type":"meter","stat_energy_from":"sensor.gas","number_energy_price":0},
            {"resource":"water","type":"meter","stat_energy_from":"sensor.water"}
        ],"devices":[],"fixed_costs":[
            {"resource":"electricity","id":"d","name":"Daily","period":"day","number_amount":6,"entity_amount":null},
            {"resource":"electricity","id":"m","name":"Monthly","period":"month","number_amount":null,"entity_amount":"sensor.price"},
            {"resource":"gas","id":"y","name":"Yearly","period":"year","number_amount":42,"entity_amount":null}
        ]
    }"""))
    private val info = EnergyInfo(JSONObject("""{
        "cost_sensors":{"sensor.out":"sensor.credit","sensor.gas":"sensor.free"},
        "fixed_cost_sensors":{"d":"sensor.day","m":"sensor.month","y":"sensor.year"}
    }"""))
    private val names = object : EnergyNames {
        override fun label(id: String) = id
        override fun device(id: String): String? = null
    }
    private val say = { key: String, _: Map<String, Any?> -> key.substringAfterLast('.') }
    private val now = mapOf("grid" to 5.0, "buy" to 3.0, "out" to 2.0, "credit" to 0.75, "day" to 1.25, "gas" to 7.0, "year" to 11.0)
    private val previous = mapOf("grid" to 4.0, "buy" to 1.0, "month" to 2.0, "year" to 0.0)
    private fun stats(changes: Map<String, Double>) = changes.entries.associate { (id, change) ->
        "sensor.$id" to listOf(StatisticValue(0, 3600000, change))
    }

    private fun data(changes: Map<String, Double>, before: Map<String, Double>? = null) =
        EnergyData(0, 86399999, prefs, info, stats(changes), emptyMap(), statsCompare = before?.let(::stats))

    private fun table(types: Set<String>? = null, totalsOnly: Boolean = false) =
        EnergySourcesTable(data(now, previous), names, say, "", types, totalsOnly, false) { null to null }

    @Test fun chargesAndCreditsFollowTheirOwnPeriodAndSource() {
        val rows = table().rows.associateBy { it.label }
        fun amounts(key: String, current: Double?, before: Double?) {
            val row = rows.getValue(key)
            assertEquals(key, current to before, row.cost to row.comparedCost)
        }
        amounts("Daily", 1.25, null)
        amounts("Monthly", null, 2.0)
        amounts("Yearly", 11.0, 0.0)
        amounts("grid_total", 3.5, 3.0)
        amounts("gas_total", 11.0, 0.0)
        amounts("total_costs", 14.5, 3.0)
        assertNull(rows.getValue("Monthly").energy)
        assertEquals("sensor.day", rows.getValue("Daily").opens)
        assertEquals(1, rows.getValue("Daily").color?.idx)
        assertEquals(3.0, rows.getValue("grid_total").energy)
    }

    @Test fun totalsOnlyAndFilteredTablesNeverAddOtherResources() {
        val grid = table(setOf("grid"), true)
        assertEquals(listOf("grid_total"), grid.rows.map { it.label })
        assertEquals(3.5, grid.rows.single().cost)
        assertFalse(table(setOf("water")).costs)
        assertEquals(listOf("water_total"), table(setOf("water")).rows.map { it.label })
        assertTrue(table(setOf("gas")).costs)
        assertEquals(14.5, table(totalsOnly = true).rows.last().cost)
    }

    @Test fun theUsageChipHasTheSameNetCostIncludingFixedReadings() {
        fun chip(values: Map<String, Double>) = EnergyUsageGraph.of(
            EnergyGraphInput(data(values), ZoneOffset.UTC, 5000000, 86399999, say, names), "Home",
        ).cost
        assertEquals(3.5, chip(now))
        assertEquals(0.0, chip(mapOf("day" to 0.0)))
        assertEquals(-2.0, chip(mapOf("credit" to 2.0)))
        assertNull(chip(emptyMap()))
    }

    @Test fun fixedSensorsAreRequestedOnceAndAnAbsentSensorMakesNoCharge() {
        val ids = EnergyRequests.metadataIds(prefs, info)
        assertEquals(listOf("sensor.day", "sensor.month", "sensor.year"), ids.takeLast(3))
        assertFalse("sensor.price" in ids)
        val noInfo = EnergyData(0, 3600000, prefs, EnergyInfo.EMPTY, stats(now), emptyMap())
        val rows = EnergySourcesTable(noInfo, names, say, "", null, false, false) { null to null }.rows
        assertFalse(rows.any { it.label in listOf("Daily", "Monthly", "Yearly") })
    }
}
