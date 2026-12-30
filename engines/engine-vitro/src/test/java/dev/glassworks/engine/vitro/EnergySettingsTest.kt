/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyInfo
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergyRequests
import dev.glassworks.engine.vitro.energy.EnergyStatIds
import dev.glassworks.engine.vitro.energy.ResourceStatistics
import dev.glassworks.engine.vitro.energy.StatisticValue
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

internal fun januaryPrefs(answer: JSONObject) = EnergyPrefs.parse(answer, JSONObject().put("version", "2027.1.0b0"))

class EnergySettingsTest {
    @Test fun bothListsDescribeOneMeterAndOneDevice() {
        val answer = januaryEnergy()
        val january = januaryPrefs(answer)
        val december = EnergyPrefs.parse(answer, JSONObject().put("version", "2026.12.2"))
        assertEquals(listOf("grid", "solar", "water", "gas"), january.sources.map { it.type })
        assertEquals(listOf("sensor.pump"), january.deviceConsumption.map { it.statConsumption })
        val stats = mapOf("sensor.grid" to listOf(StatisticValue(0, 1000, 2.5)), "sensor.sun" to listOf(StatisticValue(0, 1000, 1.0)))
        for (prefs in listOf(december, january)) {
            assertEquals(3.5, EnergyData(0, 1000, prefs, EnergyInfo.EMPTY, stats, emptyMap()).usedTotal(), 0.0)
            assertEquals(1, EnergyRequests.metadataIds(prefs, EnergyInfo.EMPTY).count { it == "sensor.grid" })
        }
    }

    @Test fun heatHasUsageStatisticsButItsLivePowerIsNotAHistoryRequest() {
        val prefs = januaryPrefs(JSONObject("""{
            "sources":[{"resource":"heat","type":"meter","stat_energy_from":"sensor.heat","stat_rate":"sensor.kw"}],
            "devices":[{"resource":"heat","stat_consumption":"sensor.room","stat_rate":"sensor.room_kw"}],
            "fixed_costs":[]
        }"""))
        assertEquals(listOf("heat"), prefs.sources.map { it.type })
        assertEquals(listOf("sensor.heat", "sensor.room"), EnergyRequests.metadataIds(prefs, EnergyInfo.EMPTY))
        assertTrue(EnergyStatIds.referencedStatisticIdsPower(prefs).isEmpty())
        val batch = ResourceStatistics.batches(prefs, EnergyInfo.EMPTY, "gal", "L").single()
        assertEquals(mapOf("energy" to "kWh"), batch.units)
        assertEquals(setOf("sensor.heat", "sensor.room"), batch.ids)
    }

    @Test fun directionsAndDeviceOrderComeFromTheResourceLists() {
        val prefs = januaryPrefs(JSONObject("""{
            "sources":[{"resource":"electricity","type":"storage","stat_energy_from_grid":"sensor.charged",
                "rate_config":{"stat_rate_from_grid":"sensor.charging"}}],
            "devices":[{"resource":"gas","stat_consumption":"sensor.stove","stat_rate":"sensor.flame"},
                {"resource":"electricity","stat_consumption":"sensor.pump","stat_rate":"sensor.power"}],
            "fixed_costs":[]
        }"""))
        assertEquals(mapOf("grid_to_battery" to "sensor.charging"), EnergyStatIds.batteryFlowPowerIds(prefs.sources.single()))
        assertEquals(listOf("sensor.charged", "sensor.stove", "sensor.pump", "sensor.flame", "sensor.power"),
            EnergyRequests.metadataIds(prefs, EnergyInfo.EMPTY))
    }

    @Test fun unitsIncludeDevicesAndSharedReadingsHaveOneOwner() {
        val prefs = januaryPrefs(JSONObject("""{
            "sources":[{"resource":"water","type":"meter","stat_energy_from":"sensor.tap"},
                {"resource":"gas","type":"meter","stat_energy_from":"sensor.meter"}],
            "devices":[{"resource":"water","stat_consumption":"sensor.bath"}],"fixed_costs":[]
        }"""))
        val units = mapOf("sensor.tap" to "gal", "sensor.bath" to "L")
        assertEquals("L", EnergyRequests.waterUnit(prefs, emptyMap(), units::get, true))
        val shared = januaryPrefs(JSONObject("""{
            "sources":[{"resource":"water","type":"meter","stat_energy_from":"sensor.same"},
                {"resource":"gas","type":"meter","stat_energy_from":"sensor.same"}],
            "devices":[],"fixed_costs":[]
        }"""))
        val gas = EnergyRequests.gasUnit(shared, emptyMap(), { "gal" }, true)
        val water = EnergyRequests.waterUnit(shared, emptyMap(), { "gal" }, true)
        assertEquals("m³", gas)
        assertEquals(gas, water)
        assertEquals(setOf("sensor.same"), ResourceStatistics.batches(shared, EnergyInfo.EMPTY, gas, water).single().ids)
    }

    @Test fun gasMeteredInThermsIsShownInTherms() {
        val old = EnergyPrefs.parse(JSONObject("""{"energy_sources":[{"type":"gas","stat_energy_from":"sensor.gas"}],"device_consumption":[]}"""))
        val new = januaryPrefs(JSONObject("""{"sources":[{"resource":"gas","type":"meter","stat_energy_from":"sensor.gas"}],"devices":[],"fixed_costs":[]}"""))
        val meta = mapOf("sensor.gas" to JSONObject().put("unit_class", "energy").put("statistics_unit_of_measurement", "thm"))
        for (prefs in listOf(old, new)) assertEquals("thm", EnergyRequests.gasUnit(prefs, meta, { null }, true))
    }
}
