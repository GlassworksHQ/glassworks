/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.deviceResource
import dev.glassworks.engine.vitro.compat.NewerCards
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyDeviceGraphs
import dev.glassworks.engine.vitro.energy.EnergyGraphInput
import dev.glassworks.engine.vitro.energy.EnergyInfo
import dev.glassworks.engine.vitro.energy.EnergyNames
import dev.glassworks.engine.vitro.energy.StatisticValue
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneOffset

/** Frontend 20261223.0: the two device charts of each resource (energy-devices-detail-graph-data.ts, hui-energy-devices-graph-card.ts). */
class EnergyDevicesJanuaryTest {
    private val prefs = januaryPrefs(JSONObject("""{
        "sources":[
            {"resource":"electricity","type":"meter","stat_energy_from":"sensor.grid"},
            {"resource":"water","type":"meter","stat_energy_from":"sensor.main"},
            {"resource":"water","type":"meter","stat_energy_from":"sensor.well"}
        ],"devices":[
            {"resource":"electricity","stat_consumption":"sensor.tv"},
            {"resource":"water","stat_consumption":"sensor.bath"},
            {"resource":"water","stat_consumption":"sensor.shower","included_in_stat":"sensor.bath"},
            {"resource":"heat","stat_consumption":"sensor.radiator"}
        ],"fixed_costs":[]
    }"""))
    private val names = object : EnergyNames {
        override fun label(id: String) = id.removePrefix("sensor.")
        override fun device(id: String): String? = null
    }

    private fun stats(vararg changes: Pair<String, List<Double>>) = changes.associate { (id, all) ->
        "sensor.$id" to all.mapIndexed { i, v -> StatisticValue(i * 3_600_000L, (i + 1) * 3_600_000L, v) }
    }

    private val now = stats("grid" to listOf(9.0), "tv" to listOf(1.0), "main" to listOf(30.0, 5.0), "well" to listOf(10.0), "bath" to listOf(25.0, 8.0), "shower" to listOf(5.0), "radiator" to listOf(2.0))
    private val before = stats("main" to listOf(12.0), "bath" to listOf(4.0))

    private fun graphs(resource: String, compared: Boolean = false) = EnergyDeviceGraphs(EnergyGraphInput(
        EnergyData(0, 86_399_999, prefs, EnergyInfo.EMPTY, now, emptyMap(), waterUnit = "L", statsCompare = before.takeIf { compared }),
        ZoneOffset.UTC, 10_000_000, 86_399_999, { key, _ -> key.substringAfterLast('.') }, names,
    ), resource)

    @Test fun waterIsMeasuredAgainstItsOwnMetersAndNotTheHomesElectricity() {
        val all = graphs("water", compared = true).totals(hideCompound = false, untracked = true).associateBy { it.id }
        assertEquals(setOf("sensor.bath", "sensor.shower", "untracked"), all.keys)
        assertEquals(28.0, all.getValue("sensor.bath").value, 1e-9)
        assertEquals("45 L in, 33 L taken", 12.0, all.getValue("untracked").value, 1e-9)
        assertEquals(8.0, all.getValue("untracked").compared!!, 1e-9)
    }

    @Test fun eachHourSaysWhatNoDeviceTookAndWhatTheyTookTooMuch() {
        val graph = graphs("water").detail(null, { "$it" }, { true })
        assertEquals("L", graph.unit)
        fun points(id: String) = graph.series.single { it.id == id }.points.filter { it.start != null }.map { it.y }
        assertEquals(listOf(15.0, 0.0), points("untracked-0"))
        assertEquals("the bath took 3 L more than came in", listOf(-3.0), points("untracked-negative-0"))
        assertEquals("bath (untracked)", graph.legend.first().name)
    }

    @Test fun devicesWithoutAMeterHaveNoRest() {
        assertEquals(listOf("sensor.radiator"), graphs("heat").totals(hideCompound = false, untracked = true).map { it.id })
        val graph = graphs("heat", compared = true).detail(null, { "$it" }, { true })
        assertEquals("kWh", graph.unit)
        assertFalse(graph.series.any { "untracked" in it.id })
        assertEquals(listOf("sensor.tv", "untracked"), graphs("electricity").totals(hideCompound = false, untracked = true).map { it.id })
    }

    @Test fun aNamedResourceCountsFromJanuaryOnAndNewCardsAreHomeAssistantsBefore() {
        fun config(version: String) = JSONObject().put("version", version)
        val named = LovelaceParser.parseCard(JSONObject("""{"type":"energy-devices-graph","resource":"gas"}"""))
        assertEquals("gas", deviceResource(named, config("2027.1.0"), "electricity"))
        assertEquals("electricity", deviceResource(named, config("2026.12.4"), "electricity"))
        // Only an older release builds the card again once it's known, so before that it's drawn as the newest does.
        assertEquals("gas", deviceResource(named, JSONObject(), "electricity"))
        fun reason(card: String, version: String) = LovelaceParser.parseView(0, JSONObject("""{"cards":[$card]}""")).let {
            (it.webFallback ?: NewerCards.decision(it, config(version)))?.reason
        }
        for (resource in listOf("gas", "water", "heat")) for (kind in listOf("graph", "detail-graph")) {
            val card = """{"type":"$resource-devices-$kind"}"""
            assertNull(card, reason(card, "2027.1.0"))
            for (version in listOf("2026.10.1", "2026.11.2", "2026.12.4")) assertNotNull("$card $version", reason(card, version))
        }
        assertNotNull(reason("""{"type":"energy-devices-graph","resource":"oil"}""", "2027.1.0"))
    }
}
