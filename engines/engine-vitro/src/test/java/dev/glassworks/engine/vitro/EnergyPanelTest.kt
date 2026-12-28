/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.EnergyPanelRead
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.model.EnergyPanel
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.StrategyPanels
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnergyPanelTest {
    private val grid = """{"type":"grid","stat_energy_from":"sensor.import"}"""
    private val live = """{"type":"grid","stat_energy_from":"sensor.import","stat_rate":"sensor.power"}"""
    private val gas = """{"type":"gas","stat_rate":"sensor.gas_rate"}"""
    private val meter = """{"stat_consumption":"sensor.meter"}"""
    private fun prefs(sources: String = grid, electric: String = "", gas: String = "", water: String = "") =
        JSONObject("""{"energy_sources":[$sources],"device_consumption":[$electric],"device_consumption_gas":[$gas],"device_consumption_water":[$water]}""")

    private fun tabs(data: JSONObject, vararg hidden: String) =
        EnergyPanel.Catalog(EnergyPrefs.parse(data), hidden.toSet()).views.keys.toList()

    private fun result(data: JSONObject) = JSONObject().put("success", true).put("result", data)
    private val refused = JSONObject("""{"success":false,"error":{"code":"unauthorized"}}""")

    @Test fun candidateOrderAndVisibilityFollowTheWholeSetup() {
        assertEquals(emptyList<String>(), tabs(prefs("")))
        assertEquals(listOf("electricity"), tabs(prefs()))
        assertEquals(listOf("overview", "electricity", "now"), tabs(prefs(live)))
        assertEquals(listOf("overview", "electricity", "gas", "water", "now"), tabs(prefs("$live,$gas", water = meter)))
        assertEquals(listOf("electricity", "water"), tabs(prefs("", electric = meter, water = meter)))
        assertEquals(listOf("overview", "gas", "water"), tabs(prefs("", gas = meter, water = meter)))
        assertEquals(listOf("gas", "now"), tabs(prefs(gas))) // Now has only the total badge.
        assertEquals(listOf("overview", "electricity"), tabs(prefs(live), "now.power-sources-graph"))
        assertEquals(listOf("gas", "water"), tabs(prefs("", gas = meter, water = meter), "overview.energy-gas-graph", "overview.energy-water-graph"))
        assertEquals(listOf("water"), tabs(prefs("", water = meter), "water.water-sankey"))
    }

    @Test fun noSetupOrPartialDashboardAndNoStaleRead() {
        assertTrue(EnergyPanelRead.generate(result(prefs()), refused) != null)
        assertNull(EnergyPanelRead.generate(refused, refused))
        for (p in listOf(prefs(""), prefs("$grid,$gas"), prefs(water = meter), prefs(electric = "{}"),
            prefs("""{"type":"solar"}"""), prefs("$grid,null"), prefs("""{"type":"grid","stat_energy_to":"sensor.export"}"""))) {
            assertNull(p.toString(), EnergyPanelRead.generate(result(p), refused))
        }
        assertNull(EnergyPanel.dashboard(EnergyPrefs.parse(prefs()), emptySet(), { null }) { "" })
    }

    @Test fun gridHasOneSharedDateASidebarAndItsSingleColumnEquivalent() {
        val raw = EnergyPanelRead.generate(result(prefs()), refused)!!
        val view = LovelaceParser.parseDashboard(raw).views.single()
        assertEquals("Electricity", view.title)
        assertEquals("electricity", view.path)
        assertFalse(view.subview)
        val sidebar = view.raw.getJSONObject("sidebar")
        assertEquals(2, sidebar.getJSONArray("visibility").getJSONObject(0).getInt("min"))
        val cards = sidebar.getJSONArray("sections").getJSONObject(0).getJSONArray("cards")
        assertEquals("energy-distribution", cards.getJSONObject(0).getString("type"))
        assertEquals(1, cards.getJSONObject(1).getInt("columns"))
        assertEquals("energy-carbon-consumed-gauge", cards.getJSONObject(1).getJSONArray("cards").getJSONObject(0).getString("type"))
        val sections = view.raw.getJSONArray("sections")
        for (i in 0..1) assertEquals(1, sections.getJSONObject(i).getJSONArray("visibility").getJSONObject(0).getInt("max"))
        val main = sections.getJSONObject(2).getJSONArray("cards")
        assertEquals(listOf("energy-compare", "energy-usage-graph", "energy-sources-table"),
            (0 until main.length()).map { main.getJSONObject(it).getString("type") })
        val picker = view.raw.getJSONObject("footer").getJSONObject("card")
        assertFalse(picker.has("show_combine_sources"))
        assertEquals("up", picker.getString("vertical_opening_direction"))
        for (card in listOf(picker, cards.getJSONObject(0), main.getJSONObject(0), main.getJSONObject(1), main.getJSONObject(2))) {
            assertEquals("energy_dashboard", card.getString("collection_key"))
        }
    }

    @Test fun unavailableOrEmptyDisplaySettingsUseTheDefaultCardsJustAsInHa() {
        val hidden = result(JSONObject("""{"value":{"hidden_cards":["electricity.energy-distribution"]}}"""))
        fun firstCard(settings: JSONObject): String {
            val view = EnergyPanelRead.generate(result(prefs()), settings)!!.getJSONArray("views").getJSONObject(0)
            return view.getJSONObject("sidebar").getJSONArray("sections").getJSONObject(0).getJSONArray("cards").getJSONObject(0).getString("type")
        }
        assertEquals("grid", firstCard(hidden))
        for (settings in listOf(refused, result(JSONObject()), result(JSONObject().put("value", JSONObject.NULL)), result(JSONObject().put("value", JSONObject())))) {
            assertEquals("energy-distribution", firstCard(settings))
        }
    }

    @Test fun customizationsRemoveBothCopiesOfASidebarCard() {
        val settings = result(JSONObject("""{"value":{"hidden_cards":["electricity.energy-distribution","electricity.energy-carbon-consumed-gauge"]}}"""))
        val view = EnergyPanelRead.generate(result(prefs()), settings)!!.getJSONArray("views").getJSONObject(0)
        assertEquals(1, view.getJSONArray("sections").length())
        assertEquals(0, view.getJSONObject("sidebar").getJSONArray("sections").getJSONObject(0).getJSONArray("cards").length())
    }

    private val export = """{"type":"grid","stat_energy_from":"sensor.import","stat_energy_to":"sensor.export"}"""
    private val solar = """{"type":"solar","stat_energy_from":"sensor.roof"}"""
    private val battery = """{"type":"battery","stat_energy_from":"sensor.out","stat_energy_to":"sensor.in"}"""
    private val home = """{"type":"home","stat_energy_to":"sensor.home"}"""

    private fun view(data: JSONObject, hidden: Set<String> = emptySet(), areas: Map<String, String> = emptyMap()) =
        EnergyPanel.dashboard(EnergyPrefs.parse(data), hidden, areas::get) { it }!!.getJSONArray("views").getJSONObject(0)

    private fun JSONObject.side() = getJSONObject("sidebar").getJSONArray("sections").getJSONObject(0).getJSONArray("cards")
    private fun JSONObject.main() = getJSONArray("sections").let { it.getJSONObject(it.length() - 1).getJSONArray("cards") }
    private fun JSONArray.items() = (0 until length()).map { getJSONObject(it) }
    private fun JSONArray.types() = items().map { it.getString("type") }

    @Test fun solarAndExportPairGaugesInBothLayouts() {
        val all = view(prefs("$export,$solar,$battery"))
        assertEquals(listOf("energy-distribution", "energy-grid-balance", "grid"), all.side().types())
        val group = all.side().getJSONObject(2)
        assertEquals(2, group.getInt("columns"))
        val gauges = group.getJSONArray("cards")
        assertEquals(listOf("energy-grid-neutrality-gauge", "energy-solar-consumed-gauge",
            "energy-self-sufficiency-gauge", "energy-carbon-consumed-gauge"), gauges.types())
        assertTrue(gauges.items().none { it.has("grid_options") })
        val narrow = all.getJSONArray("sections").getJSONObject(2).getJSONArray("cards")
        assertEquals(gauges.types(), narrow.types())
        assertTrue(narrow.items().all { it.getJSONObject("grid_options").getInt("columns") == 6 })
        val withoutReturn = view(prefs("$grid,$solar"))
        assertEquals(listOf("energy-distribution", "grid"), withoutReturn.side().types())
        assertEquals(gauges.types().takeLast(2), withoutReturn.side().getJSONObject(1).getJSONArray("cards").types())
        val hidden = setOf("electricity.energy-grid-balance", "electricity.energy-self-sufficiency-gauge")
        val partial = view(prefs("$export,$solar"), hidden)
        assertEquals(3, partial.side().getJSONObject(1).getJSONArray("cards").length())
        assertEquals(3, partial.getJSONArray("sections").getJSONObject(1).getJSONArray("cards").length())
    }

    @Test fun onlyRepeatedGridSolarOrBatterySourcesOfferCombine() {
        fun combine(sources: String) = view(prefs(sources)).getJSONObject("footer").getJSONObject("card").optBoolean("show_combine_sources")
        assertFalse(combine("$export,$solar,$battery,$home"))
        assertFalse(combine("$grid,$home,$home"))
        for (source in listOf(grid, solar, battery)) assertTrue(combine("$grid,$source,${source.replace("sensor.", "sensor.second_")}"))
        val direction = """{"type":"battery","stat_energy_from_grid":"sensor.charge","stat_energy_to_home":"sensor.discharge"}"""
        assertTrue(combine("$grid,$battery,$direction"))
    }

    @Test fun deviceGraphsAndFlowFollowTheTableAndShareTheDate() {
        val input = prefs("$export,$solar,$battery", electric = meter)
        val main = EnergyPanelRead.generate(result(input), refused)!!.getJSONArray("views").getJSONObject(0).main()
        assertEquals(listOf("energy-compare", "energy-usage-graph", "energy-solar-graph", "energy-sources-table",
            "energy-devices-detail-graph", "energy-devices-graph", "energy-sankey"), main.types())
        assertTrue(main.items().all { it.getString("collection_key") == EnergyPanel.DATED && it.getJSONObject("grid_options").getInt("columns") == 36 })
        assertTrue(main.items().drop(1).all { it.getString("title").isNotBlank() })
        assertNull(EnergyPanel.dashboard(EnergyPrefs.parse(input), emptySet(), { null }) { if (it.endsWith("sankey_title")) "" else it })
        assertFalse("energy-sankey" in view(input, setOf("electricity.energy-sankey")).main().types())
    }

    @Test fun nestedDevicesOnlyLoseGroupingWhenBothRoomsAreKnownAndDifferent() {
        val child = """{"stat_consumption":"sensor.child","included_in_stat":"sensor.meter"}"""
        fun checkGrouping(devices: String, areas: Map<String, String>, expected: Boolean) {
            val flow = view(prefs(electric = devices), areas = areas).main().items().last()
            assertEquals(expected, flow.getBoolean("group_by_area"))
            assertEquals(expected, flow.getBoolean("group_by_floor"))
        }
        val rooms = mapOf("sensor.meter" to "hall", "sensor.child" to "kitchen")
        checkGrouping("$meter,$child", rooms, false)
        checkGrouping("$child,$meter", rooms + ("sensor.child" to "hall"), true)
        checkGrouping("$child,$meter", rooms - "sensor.child", true)
        checkGrouping(child, rooms, true)
    }

    @Test fun electricityNeverDropsAnUnsupportedSourceOrAnotherVisibleTab() {
        for (input in listOf(prefs("$grid,$battery", gas = meter), prefs("$grid,$solar", water = meter), prefs("$grid,$solar,$gas"),
            prefs("""$grid,{"type":"other"}"""), prefs("""$grid,{"type":"battery"}"""), prefs("""$grid,{"type":"solar"}"""))) {
            assertNull(input.toString(), EnergyPanelRead.generate(result(input), refused))
        }
        val hidden = setOf("overview.energy-distribution", "overview.energy-usage-graph", "overview.energy-sources-table",
            "overview.power-sources-graph", "now.power-sources-graph")
        assertEquals("electricity", view(prefs(live), hidden).getString("path"))
    }

    @Test fun livePowerAddsSummaryAndNowWithOnlyTheDatedViewsSharingAPicker() {
        val data = prefs("$live,$grid")
        val views = EnergyPanelRead.generate(result(data), refused)!!.getJSONArray("views").items()
        assertEquals(listOf("overview", "electricity", "now"), views.map { it.getString("path") })
        assertEquals(listOf("Summary", "Electricity", "Now"), views.map { it.getString("title") })
        val (summary, electricity, now) = views
        assertTrue(summary.getBoolean("dense_section_placement"))
        assertEquals(3, summary.getInt("max_columns"))
        val sections = summary.getJSONArray("sections").items()
        assertEquals(3, sections.first().getInt("column_span"))
        val cards = sections.map { it.getJSONArray("cards").items().single() }
        assertEquals(listOf("energy-compare", "energy-distribution", "energy-sources-table", "power-sources-graph", "energy-usage-graph"),
            cards.map { it.getString("type") })
        assertTrue(cards.all { it.getString("collection_key") == EnergyPanel.DATED })
        assertTrue(cards[2].getBoolean("show_only_totals"))
        assertFalse(cards[3].getBoolean("show_legend"))
        assertTrue(cards.takeLast(2).all { it.getBoolean("combine_sources") })
        fun picker(view: JSONObject) = view.getJSONObject("footer").getJSONObject("card")
        assertTrue(views.take(2).all { picker(it).getString("collection_key") == EnergyPanel.DATED })
        assertFalse(picker(summary).has("show_combine_sources"))
        assertTrue(picker(electricity).getBoolean("show_combine_sources"))
        assertFalse(now.has("footer"))
        assertEquals(listOf("power-total"), now.getJSONArray("badges").types())
        val chart = now.main().items().single()
        assertEquals("power-sources-graph", chart.getString("type"))
        assertEquals(36, chart.getJSONObject("grid_options").getInt("columns"))
        assertEquals(EnergyPanel.NOW, chart.getString("collection_key"))
        assertEquals(EnergyPanel.NOW, now.getJSONArray("badges").getJSONObject(0).getString("collection_key"))
        assertNull(EnergyPanel.dashboard(EnergyPrefs.parse(data), emptySet(), { null }) { if (it.endsWith(".now")) "" else it })
    }

    @Test fun devicePowerAloneAddsNowWithoutSummaryAndLooksUpRoomsByPowerSensor() {
        val devices = """{"stat_consumption":"sensor.a","stat_rate":"sensor.power_a"},
            {"stat_consumption":"sensor.b","stat_rate":"sensor.power_b","included_in_stat":"sensor.a"}"""
        val data = EnergyPrefs.parse(prefs(electric = devices))
        val rooms = mapOf("sensor.power_a" to "hall", "sensor.power_b" to "attic")
        val views = EnergyPanel.dashboard(data, emptySet(), rooms::get) { it }!!.getJSONArray("views").items()
        assertEquals(listOf("electricity", "now"), views.map { it.getString("path") })
        assertFalse(views.last().has("badges"))
        assertTrue(views.first().main().items().last().getBoolean("group_by_area"))
        val flow = views.last().main().items().single()
        assertEquals("power-sankey", flow.getString("type"))
        assertFalse(flow.getBoolean("group_by_area"))
        assertFalse(flow.getBoolean("group_by_floor"))
    }

    @Test fun aChargeBadgeNeedsALiveTabAndOnlyMultipleBatteriesGetNames() {
        fun charge(id: String) = JSONObject(battery).put("stat_soc", "sensor.$id").put("name", id).toString()
        val one = charge("east")
        assertEquals(listOf("electricity"), tabs(prefs("$grid,$one")))
        fun badges(sources: String) = EnergyPanelRead.generate(result(prefs("$live,$sources")), refused)!!
            .getJSONArray("views").items().last().getJSONArray("badges").items().drop(1)
        assertFalse(badges(one).single().has("show_name"))
        assertFalse(badges("$one,$battery").single().has("show_name"))
        val unnamed = JSONObject(battery).put("stat_soc", "sensor.west").toString()
        val mixed = badges("$one,$unnamed")
        assertTrue(mixed.all { it.getString("type") == "entity" && it.getBoolean("show_name") })
        assertEquals("east", mixed[0].getString("name"))
        assertFalse(mixed[1].has("name"))
        val pair = badges("$one,${charge("west")}")
        assertEquals(listOf("sensor.east", "sensor.west"), pair.map { it.getString("entity") })
        assertTrue(pair.all { it.getString("type") == "entity" && it.getBoolean("show_name") })
        assertEquals(listOf("east", "west"), pair.map { it.getString("name") })
        val deviceRate = """{"stat_consumption":"sensor.a","stat_rate":"sensor.power_a"}"""
        val deviceViews = EnergyPanelRead.generate(result(prefs("$grid,$one", electric = deviceRate)), refused)!!.getJSONArray("views").items()
        assertEquals(listOf("electricity", "now"), deviceViews.map { it.getString("path") })
        assertEquals(listOf("entity"), deviceViews.last().getJSONArray("badges").types())
    }

    @Test fun gridPowerNeedsTheRateCoreSavesOnTheSource() {
        for (config in listOf("{}", """{"stat_rate_inverted":"sensor.grid_out"}""")) {
            val source = JSONObject(grid).put("power_config", JSONObject(config))
            assertEquals(listOf("electricity"), tabs(prefs(source.toString())))
        }
    }

    @Test fun everyPowerSourceKindAndAllHiddenRestoreFollowHa() {
        val powerConfig = """{"type":"grid","stat_energy_from":"sensor.import","power_config":{"stat_rate_inverted":"sensor.grid_out"},"stat_rate":"sensor.grid_power"}"""
        val solarRate = JSONObject(solar).put("stat_rate", "sensor.solar_w").toString()
        val batteryRate = JSONObject(battery).put("stat_rate", "sensor.bat_w").toString()
        val homeRate = JSONObject(home).put("stat_rate", "sensor.home_w").toString()
        for (sources in listOf(powerConfig, "$grid,$solarRate", "$grid,$batteryRate", "$grid,$homeRate")) {
            val views = EnergyPanelRead.generate(result(prefs(sources)), refused)!!.getJSONArray("views").items()
            assertEquals(sources, listOf("overview", "electricity", "now"), views.map { it.getString("path") })
            assertEquals(listOf("power-total"), views.last().getJSONArray("badges").types())
        }
        val allHidden = setOf(
            "overview.energy-distribution", "overview.energy-sources-table", "overview.power-sources-graph", "overview.energy-usage-graph",
            "electricity.energy-distribution", "electricity.energy-carbon-consumed-gauge", "electricity.energy-usage-graph", "electricity.energy-sources-table",
            "now.power-sources-graph",
        )
        val restored = EnergyPanel.dashboard(EnergyPrefs.parse(prefs(live)), allHidden, { null }) { it }!!.getJSONArray("views").items()
        assertEquals(listOf("overview", "electricity", "now"), restored.map { it.getString("path") })
        val compare = restored[0].getJSONArray("sections").items().single().getJSONArray("cards").items().single()
        assertEquals("energy-compare", compare.getString("type"))
        assertEquals("full", compare.getJSONObject("grid_options").getString("columns"))
        assertEquals(0, restored[2].main().length())
        assertEquals(listOf("power-total"), restored[2].getJSONArray("badges").types())
        // Gas rate still adds a gas-total badge on Now even if gas tab and summary gas card are hidden.
        val gasWithEnergy = """{"type":"gas","stat_energy_from":"sensor.gas","stat_rate":"sensor.gas_rate"}"""
        val hideGas = setOf("gas.energy-gas-graph", "gas.energy-sources-table", "overview.energy-gas-graph")
        assertNull(EnergyPanel.dashboard(EnergyPrefs.parse(prefs("$live,$gasWithEnergy")), hideGas, { null }) { it })
        assertNull(EnergyPanel.dashboard(EnergyPrefs.parse(prefs(live)), emptySet(), { null }) { if (it.endsWith(".overview")) "" else it })
        assertNull(EnergyPanel.dashboard(EnergyPrefs.parse(prefs(live)), emptySet(), { null }) { if (it.endsWith("power_sources_graph_title")) "" else it })
    }

    @Test fun over256RuntimeEntitiesFallsBackToHomeAssistant() {
        fun devices(count: Int) = (1..count).joinToString(",") { i ->
            """{"stat_consumption":"sensor.dev_$i","stat_rate":"sensor.dev_power_$i"}"""
        }
        // 1 grid import + 127 * 2 device sensors = 255 <= 256: stays native.
        assertTrue(EnergyPanelRead.generate(result(prefs(grid, electric = devices(127))), refused) != null)
        // 1 grid import + 128 * 2 device sensors = 257 > 256: whole page goes to HA.
        assertNull(EnergyPanelRead.generate(result(prefs(grid, electric = devices(128))), refused))
        // Non-entity external statistics (colon instead of dot) are not runtime entity subscriptions.
        val external = (1..128).joinToString(",") { i ->
            """{"stat_consumption":"esphome:dev_$i","stat_rate":"sensor.dev_power_$i"}"""
        }
        assertTrue(EnergyPanelRead.generate(result(prefs(grid, electric = external)), refused) != null)
        // CO2 entities from registries and generated cost sensors count toward the 256 limit.
        val pricedGrid = """{"type":"grid","stat_energy_from":"sensor.import","number_energy_price":0.25}"""
        val regs = JSONObject().put("entities", JSONObject().put("sensor.co2", JSONObject().put("platform", "co2signal")))
        // 1 grid + 1 generated cost + 1 co2 + 127 * 2 = 257 > 256.
        assertNull(EnergyPanelRead.generate(result(prefs(pricedGrid, electric = devices(127))), refused, regs))
    }

    @Test fun numericPathsOnlyFallBackToFirstTabForEnergy() {
        val raw = EnergyPanelRead.generate(result(prefs(live)), refused)!!
        val regular = LovelaceParser.parseDashboard(raw)
        val energy = regular.copy(namedViewsOnly = true)
        assertEquals(1, regular.viewIndex("1"))
        assertEquals(0, energy.viewIndex("1"))
        assertEquals(0, energy.viewIndex("1", "user-1"))
        assertEquals(1, energy.viewIndex("electricity", "user-1"))
        assertEquals(2, energy.viewIndex("now", "user-1"))
    }

    @Test fun onlyListedEnergyPanelsOnTheSupportedReleaseAreNative() {
        val url = "http://homeassistant.local/energy?historyBack=1&backPath=/home"
        val bare = url.substringBefore('?')
        val config = JSONObject().put("components", JSONArray().put("energy"))
        for (version in listOf("2026.10.5", "2026.11.3", "2026.12.2")) {
            config.put("version", version)
            val supported = version == "2026.12.2"
            assertEquals(supported, EnergyPanelRead.available(config))
            assertEquals(!supported, StrategyPanels.webOnly(url, config))
            assertEquals(!supported, StrategyPanels.webOnly(bare, config))
            assertEquals(!supported, StrategyPanels.webOnly(url.replace("energy?", "energy/electricity?"), config))
            assertEquals(!supported, StrategyPanels.webOnly("$bare/electricity", config))
        }
        assertFalse(EnergyPanelRead.available(JSONObject()))
        assertTrue(StrategyPanels.unlisted("energy", mapOf("energy" to "lovelace")))
        assertFalse(StrategyPanels.unlisted("energy", mapOf("energy" to "energy")))
        assertTrue(LovelaceParser.isDashboardUrl(bare))
        assertTrue(LovelaceParser.isDashboardUrl("$bare/electricity"))
        assertTrue(LovelaceParser.isDashboardUrl(url))
    }
}
