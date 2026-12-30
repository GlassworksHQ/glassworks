/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.NewerCards
import dev.glassworks.engine.vitro.data.EnergyPanelRead
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergyResources
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** Core 3ec1cf8f, energy/websocket_api.py _with_legacy_keys. Only the sensor names and readings are made up. */
internal fun januaryEnergy() = JSONObject("""{
    "sources":[
        {"resource":"electricity","type":"meter","stat_energy_from":"sensor.grid","stat_rate":"sensor.power"},
        {"resource":"electricity","type":"production","stat_energy_from":"sensor.sun"},
        {"resource":"water","type":"meter","stat_energy_from":"sensor.water"},
        {"resource":"gas","type":"meter","stat_energy_from":"sensor.gas"}
    ],
    "energy_sources":[
        {"type":"grid","stat_energy_from":"sensor.grid","stat_rate":"sensor.power"},
        {"type":"solar","stat_energy_from":"sensor.sun"},
        {"type":"water","stat_energy_from":"sensor.water"},
        {"type":"gas","stat_energy_from":"sensor.gas"}
    ],
    "devices":[{"resource":"electricity","stat_consumption":"sensor.pump"}],
    "device_consumption":[{"stat_consumption":"sensor.pump"}],
    "device_consumption_gas":[],"device_consumption_water":[],"device_consumption_heat":[],"fixed_costs":[]
}""").apply {
    // Core sends nulls for absent import prices and export meters in both lists.
    for (key in listOf("sources", "energy_sources")) {
        val sources = getJSONArray(key)
        for (i in listOf(0, 2, 3)) {
            sources.getJSONObject(i).put("stat_cost", JSONObject.NULL)
                .put("entity_energy_price", JSONObject.NULL).put("number_energy_price", JSONObject.NULL)
        }
        sources.getJSONObject(0).put("stat_energy_to", JSONObject.NULL).put("stat_compensation", JSONObject.NULL)
            .put("entity_energy_price_export", JSONObject.NULL).put("number_energy_price_export", JSONObject.NULL)
    }
}

/** 2027.1's words for heat, over the tests' own, which are the pinned frontend's. [HaText.reset] ends them. */
internal fun januaryWords() = HaText.install("en", mapOf(
    "ui.panel.energy.title.heat" to "Heat", "ui.panel.energy.cards.energy_heat_graph_title" to "Heat consumption",
    "ui.panel.energy.cards.heat_sankey_title" to "Heat flow", "ui.panel.energy.cards.heat_flow_sankey_title" to "Current heat flow",
    "ui.panel.lovelace.cards.energy.heat_total_title" to "Heat power",
))

internal fun januaryWithHeat() = januaryEnergy().apply {
    getJSONArray("sources").put(JSONObject("""{"resource":"heat","type":"meter","stat_energy_from":"sensor.heat"}"""))
    getJSONArray("energy_sources").put(JSONObject("""{"type":"heat","stat_energy_from":"sensor.heat"}"""))
}

/** A kind of source no release has yet: Vitro can't say what it leaves out, so every card that shows numbers is Home Assistant's. */
internal fun januaryWithAnUnknownSource() = januaryEnergy().apply {
    getJSONArray("sources").put(JSONObject("""{"resource":"future","type":"meter","stat_energy_from":"sensor.future"}"""))
}

class JanuaryEnergyTest {
    @Before fun words() = januaryWords()
    @After fun ownWords() = HaText.reset()

    private fun dashboard(prefs: JSONObject, version: String = "2027.1.0b0"): JSONObject? {
        val config = JSONObject().put("version", version).put("components", JSONArray().put("energy"))
        fun result(value: JSONObject) = JSONObject().put("success", true).put("result", value)
        val answers = mapOf("preferences" to result(prefs), "settings" to result(JSONObject()))
        var dashboard: JSONObject? = null
        var done = false
        EnergyPanelRead.finish(config, answers, JSONObject()) { built, code ->
            assertEquals(if (built == null) HaDashboardClient.CONFIG_NOT_FOUND else null, code)
            done = true
            dashboard = built
        }
        check(done)
        return dashboard
    }

    @Test fun ordinaryMetersStillGiveAllFiveTabsAndDecemberStillReadsItsOwnKeys() {
        val views = dashboard(januaryEnergy())!!.getJSONArray("views")
        assertEquals(listOf("overview", "electricity", "gas", "water", "now"), (0 until views.length()).map { views.getJSONObject(it).getString("path") })
        val december = JSONObject("""{"energy_sources":[{"type":"grid","stat_energy_from":"sensor.grid"}],"device_consumption":[]}""")
        assertNotNull(dashboard(december, "2026.12.4"))
    }

    @Test fun januaryDoesNotNeedTheDeprecatedListsButRejectsAPartialCopy() {
        val answer = januaryEnergy()
        for (key in listOf("energy_sources", "device_consumption", "device_consumption_heat", "device_consumption_water", "device_consumption_gas")) {
            answer.remove(key)
        }
        assertNotNull(dashboard(answer))
        assertNull(dashboard(answer, "2026.12.4"))
        answer.put("energy_sources", JSONArray())
        assertNull(dashboard(answer))
    }

    @Test fun theLegacyPowerConfigHasToDescribeTheSameReading() {
        val answer = januaryEnergy()
        val rate = JSONObject().put("stat_rate", "sensor.grid_rate")
        answer.getJSONArray("sources").getJSONObject(0).put("rate_config", rate)
        answer.getJSONArray("energy_sources").getJSONObject(0).put("power_config", JSONObject(rate.toString()))
        assertNotNull(dashboard(answer))
        rate.put("stat_rate", "sensor.other")
        assertNull(dashboard(answer))
    }

    @Test fun everyResourceAndItsDevicesHaveATabAndAnUnknownOneGivesThePanelToHomeAssistant() {
        fun tabs(prefs: JSONObject) = dashboard(prefs)?.getJSONArray("views")?.let { v -> (0 until v.length()).map { v.getJSONObject(it).getString("path") } }
        val five = listOf("overview", "electricity", "gas", "water", "now")
        val six = five.dropLast(1) + "heat" + "now"
        assertEquals(six, tabs(januaryWithHeat()))
        for (resource in listOf("heat", "water", "gas", "future")) {
            val device = JSONObject().put("stat_consumption", "sensor.meter")
            val home = januaryEnergy().apply {
                put("device_consumption_$resource", JSONArray().put(device))
                getJSONArray("devices").put(JSONObject(device.toString()).put("resource", resource))
            }
            assertEquals(resource, when (resource) { "future" -> null; "heat" -> six; else -> five }, tabs(home))
        }
        assertNull(tabs(januaryWithAnUnknownSource()))
    }

    private fun reason(card: String, prefs: JSONObject = januaryEnergy(), version: String = "2027.1.0b0"): String? {
        val view = LovelaceParser.parseView(0, JSONObject("""{"cards":[$card]}"""))
        val config = JSONObject().put("version", version)
        return NewerCards.decision(view, config, EnergyResources.check(config, EnergyPrefs.parse(prefs, config)))?.reason
    }

    @Test fun onlyViewsThatUseTheMissingNumbersGoToHomeAssistant() {
        val mixed = januaryWithHeat()
        assertNull(reason("""{"type":"energy-sources-table"}""", mixed))
        assertNull(reason("""{"type":"energy-sources-table","types":["heat"]}""", mixed))
        assertNull(reason("""{"type":"energy-sources-table","types":["grid","gas"]}""", mixed))
        assertNull(reason("""{"type":"home-summary","summary":"energy"}""", mixed))
        assertNull(reason("""{"type":"energy-distribution"}""", mixed))
        mixed.getJSONArray("fixed_costs").put(JSONObject("""{"id":"yearly","resource":"electricity","type":"grid","name":"Annual","period":"year","number_amount":9,"entity_amount":null}"""))
        assertNull(reason("""{"type":"energy-usage-graph","title":"Use"}""", mixed))
        assertNull(reason("""{"type":"energy-usage-graph"}""", mixed))
        assertNull(reason("""{"type":"energy-sources-table","types":["water"]}""", mixed))
        val priced = januaryEnergy()
        for (key in listOf("sources", "energy_sources")) priced.getJSONArray(key).getJSONObject(2).put("stat_cost", "sensor.water_cost")
        assertNotNull(dashboard(priced))
        assertNull(reason("""{"type":"energy-sources-table"}""", priced))
        assertNull(reason("""{"type":"energy-water-graph","title":"Water"}""", priced))
        assertNull(reason("""{"type":"energy-gas-graph","title":"Gas"}""", priced))
    }

    @Test fun gridPricesAndExportCreditsKeepThePanelTableAndGraphNative() {
        for ((field, price) in listOf("number_energy_price" to 0, "entity_energy_price_export" to "sensor.credit")) {
            val prefs = januaryEnergy()
            for (key in listOf("sources", "energy_sources")) {
                prefs.getJSONArray(key).getJSONObject(0).put("stat_energy_to", "sensor.export").put(field, price)
            }
            assertNotNull(dashboard(prefs))
            assertNull(reason("""{"type":"energy-sources-table"}""", prefs))
            assertNull(reason("""{"type":"energy-usage-graph","title":"Use"}""", prefs))
            assertNull(reason("""{"type":"energy-usage-graph"}""", prefs))
            assertNull(reason("""{"type":"energy-sources-table","types":["water"]}""", prefs))
            assertNull(reason("""{"type":"home-summary","summary":"energy"}""", prefs))
        }
    }

    @Test fun aCardsResourceAndItsUntrackedUsageStayNative() {
        for (card in listOf(
            """{"type":"energy-devices-graph","resource":"water"}""",
            """{"type":"energy-devices-detail-graph","resource":"heat"}""",
            """{"type":"energy-sankey","show_untracked":false}""",
        )) assertNull(card, reason(card))
    }

    @Test fun aRateBadgeNamesItsResourceFromJanuaryOn() {
        fun badge(raw: String, version: String) = LovelaceParser.parseView(0, JSONObject("""{"badges":[$raw],"cards":[]}""")).let {
            it.webFallback ?: NewerCards.decision(it, JSONObject().put("version", version))
        }
        for (resource in listOf("gas", "water", "heat")) {
            val named = """{"type":"energy-rate-total","resource":"$resource"}"""
            assertNull(resource, badge(named, "2027.1.0b0"))
            assertNotNull("HA 2026.12 has no such badge", badge(named, "2026.12.4"))
        }
        for (raw in listOf("""{"type":"energy-rate-total"}""", """{"type":"energy-rate-total","resource":"electricity"}""", """{"type":"energy-rate-total","resource":3}""")) {
            assertNotNull(raw, badge(raw, "2027.1.0b0"))
        }
        // The older ones take another resource, and before 2027.1 don't read it.
        assertNull(badge("""{"type":"water-total","resource":"gas"}""", "2027.1.0b0"))
        assertNull(badge("""{"type":"water-total","resource":"gas"}""", "2026.12.1"))
        assertNotNull(badge("""{"type":"gas-total","resource":"electricity"}""", "2027.1.0b0"))
        assertNull(badge("""{"type":"gas-total","resource":"electricity"}""", "2026.12.1"))
        assertNull(badge("""{"type":"gas-total","resource":null}""", "2027.1.0b0"))
    }

    @Test fun anUnrecognizedEntryOrAnIncompleteLegacyListCannotGiveAPartialPage() {
        assertNull(dashboard(januaryEnergy().apply { getJSONArray("sources").getJSONObject(0).put("type", "future") }))
        assertNull(dashboard(januaryEnergy().apply { getJSONArray("devices").getJSONObject(0).put("type", "future") }))
        assertNull(dashboard(januaryEnergy().apply { getJSONArray("energy_sources").remove(1) }))
        assertNull(dashboard(januaryEnergy().apply { remove("sources") }))
        assertNull(dashboard(JSONObject().put("sources", januaryEnergy().getJSONArray("sources"))))
        val broken = januaryEnergy().apply {
            getJSONArray("device_consumption").getJSONObject(0).put("stat_consumption", "sensor.other")
        }
        assertNull(dashboard(broken))
        assertNotNull(reason("""{"type":"energy-devices-graph"}""", broken))
        assertNull(reason("""{"type":"energy-date-selection"}""", broken))
        assertNull(reason("""{"type":"markdown","content":"Hello"}""", broken))
    }
}
