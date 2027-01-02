/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CardBuild
import dev.glassworks.engine.vitro.cards.CardHost
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.EnergyGraphCardView.Kind
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.NewerCards
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.EnergyColor
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyGraphInput
import dev.glassworks.engine.vitro.energy.EnergyInfo
import dev.glassworks.engine.vitro.energy.EnergyMeter
import dev.glassworks.engine.vitro.energy.EnergyMeterGraph
import dev.glassworks.engine.vitro.energy.EnergyNames
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergyRange
import dev.glassworks.engine.vitro.energy.EnergySourcesTable
import dev.glassworks.engine.vitro.energy.StatisticValue
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneOffset
import org.junit.Rule

/** Frontend 20261223.0, hui-energy-resource-graph-card.ts and energy-resource-graph-data.ts: one chart for gas, water and heat. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h900dp-hdpi")
class EnergyResourceGraphTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val january = JSONObject().put("version", "2027.1.0b0")
    private val december = JSONObject().put("version", "2026.12.4")
    private val prefs = januaryPrefs(JSONObject("""{
        "sources":[
            {"resource":"gas","type":"meter","stat_energy_from":"sensor.gas","stat_cost":"sensor.gas_cost"},
            {"resource":"water","type":"meter","stat_energy_from":"sensor.water"},
            {"resource":"heat","type":"meter","stat_energy_from":"sensor.heat","name":"District"},
            {"resource":"heat","type":"meter","stat_energy_from":"sensor.boiler"}
        ],"devices":[],"fixed_costs":[
            {"resource":"heat","id":"m","name":"Monthly","period":"month","number_amount":9,"entity_amount":null}
        ]
    }"""))
    private val info = EnergyInfo(JSONObject("""{"cost_sensors":{"sensor.heat":"sensor.heat_cost"},"fixed_cost_sensors":{"m":"sensor.month"}}"""))
    private val names = object : EnergyNames {
        override fun label(id: String) = id
        override fun device(id: String): String? = null
    }

    private fun stats(vararg changes: Pair<String, Double>) =
        changes.associate { (id, change) -> "sensor.$id" to listOf(StatisticValue(0, 3_600_000, change)) }

    private val used = stats("gas" to 3.0, "gas_cost" to 2.5, "water" to 40.0, "heat" to 6.0, "boiler" to 1.5, "heat_cost" to 1.25, "month" to 0.3)

    private fun graph(meter: EnergyMeter, prefs: EnergyPrefs = this.prefs, combine: Boolean = false, stats: Map<String, List<StatisticValue>> = used) =
        EnergyMeterGraph.of(meter, EnergyGraphInput(
            EnergyData(0, 86_399_999, prefs, info, stats, emptyMap(), gasUnit = "m³", waterUnit = "L"),
            ZoneOffset.UTC, 5_000_000, 86_399_999, { key, _ -> key }, names, combine,
        ))

    @Test fun heatAddsItsMetersInKilowattHoursWithTheirCostAndCharge() {
        val heat = graph(EnergyMeter.HEAT)
        assertEquals(7.5, heat.total!!, 1e-9)
        assertEquals("kWh", heat.unit)
        assertEquals(1.55, heat.cost!!, 1e-9)
        val bars = heat.series.filter { !it.compare }
        assertEquals(listOf("District", "sensor.boiler"), bars.map { it.name })
        assertEquals(EnergyColor("--energy-heat-color", 1), bars[1].color)
        val one = graph(EnergyMeter.HEAT, combine = true).series.single { !it.compare }
        assertEquals("energy_distribution.heat", one.name)
        assertEquals(7.5, one.points.sumOf { it.y }, 1e-9)
    }

    @Test fun theWaterComparisonStackFollowsTheFrontendsMeterFormat() {
        fun stacks(home: EnergyPrefs): List<String> {
            val data = EnergyData(0, 86_399_999, home, info, used, emptyMap(), waterUnit = "L",
                compared = EnergyRange(-86_400_000, -1), statsCompare = emptyMap())
            val input = EnergyGraphInput(data, ZoneOffset.UTC, 5_000_000, 86_399_999, { key, _ -> key }, names, false)
            return EnergyMeterGraph.of(EnergyMeter.WATER, input).series.map { it.stack }
        }
        val old = EnergyPrefs.parse(JSONObject("""{"energy_sources":[{"type":"water","stat_energy_from":"sensor.water"}]}"""), december)
        assertEquals(listOf("compare", "water"), stacks(old))
        assertEquals(listOf("compare-water", "water"), stacks(prefs))
    }

    @Test fun eachResourceSaysOnlyItsOwnCostAndDecemberSaysNone() {
        assertEquals(2.5, graph(EnergyMeter.GAS).cost!!, 1e-9)
        assertNull("a meter without a price", graph(EnergyMeter.WATER).cost)
        assertNull("no readings at all", graph(EnergyMeter.HEAT, stats = emptyMap()).cost)
        val old = EnergyPrefs.parse(JSONObject("""{"energy_sources":[{"type":"gas","stat_energy_from":"sensor.gas","stat_cost":"sensor.gas_cost"}],"device_consumption":[]}"""), december)
        assertNull(graph(EnergyMeter.GAS, old).cost)
        assertEquals(3.0, graph(EnergyMeter.GAS, old).total!!, 1e-9)
    }

    @Test fun waterInTheSourceTableFollowsItsMetersDecimalsOnlyInJanuary() {
        fun decimals(prefs: EnergyPrefs, unit: String = "L") = EnergySourcesTable(
            EnergyData(0, 86_399_999, prefs, info, used, emptyMap(), gasUnit = "m³", waterUnit = "L"),
            names, { key, _ -> key.substringAfterLast('.') }, "", setOf("water"), false, false,
        ) { unit to 2 }.rows.map { it.precision }
        assertEquals(listOf(2, 2), decimals(prefs))
        assertEquals("a converted reading", listOf(null, null), decimals(prefs, "m³"))
        val old = EnergyPrefs.parse(JSONObject("""{"energy_sources":[{"type":"water","stat_energy_from":"sensor.water"}],"device_consumption":[]}"""), december)
        assertEquals(listOf(null, null), decimals(old))
    }

    @Test fun heatHasItsOwnRowsAndTotalAfterWaterAndCountsInTheTotalCosts() {
        fun rows(types: Set<String>?, totals: Boolean = false) = EnergySourcesTable(
            EnergyData(0, 86_399_999, prefs, info, used, emptyMap(), gasUnit = "m³", waterUnit = "L"),
            names, { key, _ -> key.substringAfterLast('.') }, "", types, totals, false,
        ) { "kWh" to 1 }.rows
        val all = rows(null)
        assertEquals(listOf("sensor.gas", "gas_total", "sensor.water", "water_total", "District", "sensor.boiler", "Monthly", "heat_total", "total_costs"), all.map { it.label })
        val total = all.single { it.label == "heat_total" }
        assertEquals(7.5, total.energy!!, 1e-9)
        assertEquals("kWh", total.unit)
        assertEquals(1, total.precision)
        assertEquals(1.55, total.cost!!, 1e-9)
        assertNull("a meter without a price", all.single { it.label == "sensor.boiler" }.cost)
        assertEquals(EnergyColor("--energy-heat-color", 1), all.single { it.label == "sensor.boiler" }.color)
        assertEquals(4.05, all.last().cost!!, 1e-9)
        assertEquals(listOf("heat_total"), rows(setOf("heat"), totals = true).map { it.label })
        // An answer from before 2027.1 has no such type.
        val old = EnergyPrefs.parse(JSONObject("""{"energy_sources":[{"type":"heat","stat_energy_from":"sensor.heat"}],"device_consumption":[]}"""), december)
        assertTrue(EnergySourcesTable(EnergyData(0, 1, old, info, used, emptyMap()), names, { k, _ -> k }, "", null, false, false) { null to null }.rows.isEmpty())
    }

    private fun kind(card: String, config: JSONObject, own: Kind?) = Kind.metered(LovelaceParser.parseCard(JSONObject(card)), config, own)

    @Test fun aNamedResourceWinsOverTheCardsOwnFromJanuaryOn() {
        assertEquals(Kind.HEAT, kind("""{"type":"energy-gas-graph","resource":"heat"}""", january, Kind.GAS))
        assertEquals(Kind.GAS, kind("""{"type":"energy-gas-graph","resource":"heat"}""", december, Kind.GAS))
        assertEquals(Kind.HEAT, kind("""{"type":"energy-gas-graph","resource":"heat"}""", JSONObject(), Kind.GAS))
        assertEquals(Kind.WATER, kind("""{"type":"energy-water-graph","resource":null}""", january, Kind.WATER))
        assertEquals(Kind.WATER, kind("""{"type":"energy-resource-graph","resource":"water"}""", january, null))
    }

    @Test fun olderReleasesAndUnknownResourcesNeverGetAWrongChart() {
        fun view(card: String) = LovelaceParser.parseView(0, JSONObject().put("cards", JSONArray().put(JSONObject(card))))
        fun reason(card: String, config: JSONObject) = view(card).let { (it.webFallback ?: NewerCards.decision(it, config))?.reason }
        for (card in listOf("""{"type":"energy-heat-graph"}""", """{"type":"energy-resource-graph","resource":"gas"}""")) {
            assertNull(card, reason(card, january))
            for (version in listOf("2026.10.1", "2026.11.2", "2026.12.4")) assertNotNull("$card $version", reason(card, JSONObject().put("version", version)))
        }
        for (config in listOf(january, december)) {
            assertNull(reason("""{"type":"energy-gas-graph","resource":"heat"}""", config))
            assertNotNull(reason("""{"type":"energy-gas-graph","resource":"electricity"}""", config))
        }
        // Home Assistant's page says "Unsupported resource".
        assertNotNull(reason("""{"type":"energy-resource-graph"}""", january))
        assertNotNull(reason("""{"type":"energy-resource-graph","resource":"electricity"}""", january))
    }

    // ---- The card on the screen ----

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val now = 1_800_000_000_000L

    private fun answer(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) = when (msg.getString("type")) {
        "energy/get_prefs" -> done(true, prefs.raw, null)
        "energy/info" -> done(true, info.raw, null)
        "recorder/get_statistics_metadata" -> done(true, JSONArray(), null)
        "recorder/statistics_during_period" -> done(true, JSONObject().apply {
            val ids = msg.getJSONArray("statistic_ids")
            for (i in 0 until ids.length()) used[ids.getString(i)]?.let { all ->
                put(ids.getString(i), JSONArray().put(JSONObject().put("start", now - 7_200_000).put("end", now - 3_600_000).put("change", all[0].change)))
            }
        }, null)
        else -> done(false, null, JSONObject().put("code", "unknown_command"))
    }

    @Before fun januarysWords() = HaText.install("en", mapOf(
        TOTAL to "Total {num} {unit}", "ui.panel.lovelace.cards.energy.energy_resource_graph.total_cost" to "Total cost {cost}",
        // January no longer sends these.
        "ui.panel.lovelace.cards.energy.energy_gas_graph.total_consumed" to "", "ui.panel.lovelace.cards.energy.energy_water_graph.total_consumed" to "",
    ))

    @After fun back() = HaText.reset()

    private fun plain(text: CharSequence) = text.toString().replace('\u00A0', ' ')

    /** Each chip's words, with what a tap on it says. */
    private fun chips(card: String): Map<String, String> {
        val store = EntityStore().apply {
            for ((id, unit) in listOf("gas" to "m³", "water" to "L", "heat" to "kWh", "boiler" to "kWh", "gas_cost" to "USD", "heat_cost" to "USD", "month" to "USD")) putLocal(EntityState("sensor.$id", "1", mapOf("unit_of_measurement" to unit)))
        }
        val session = testSession(store, haConfig = { JSONObject(january.toString()).put("time_zone", "UTC").put("currency", "USD") }, callWs = ::answer, now = { now })
        val ctx = testContext(activity, store, session = session)
        val parsed = LovelaceParser.parseCard(JSONObject(card))
        val host = object : CardHost {
            override fun stateForBuild(card: CardConfig): EntityState? = null
            override fun adoptIsland(key: String): WebIslandCardView.Island? = null
            override fun island(b: CardBuild): View = error("an island")
            override fun verticalStack(b: CardBuild): View = error("a stack")
            override fun horizontalStack(b: CardBuild): View = error("a stack")
            override fun grid(b: CardBuild): View = error("a grid")
            override fun conditional(b: CardBuild): View = error("a conditional card")
        }
        val build = requireNotNull(CardSpecs[parsed.type]?.build) { parsed.type }
        val view = CardBuild(ctx, parsed, activity, false, null, { View(activity) }, host).build()
        activity.setContentView(LinearLayout(activity).apply { addView(view, ctx.px(480f), ViewGroup.LayoutParams.WRAP_CONTENT) })
        repeat(4) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle() }
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
        assertTrue("a chart", all(view).any { it is ChartView })
        return all(view).filterIsInstance<TextView>().filter { it.hasOnClickListeners() }.associate { plain(it.text) to plain(it.contentDescription) }
    }

    @Test fun theChipsSayTheTotalAndTheCostInJanuarysWords() {
        assertEquals(mapOf("7.5 kWh" to "Total 7.5 kWh", "$1.55" to "Total cost $1.55"), chips("""{"type":"energy-heat-graph","title":"Heat"}"""))
        assertEquals(mapOf("3 m³" to "Total 3 m³", "$2.50" to "Total cost $2.50"), chips("""{"type":"energy-resource-graph","resource":"gas","title":"Gas"}"""))
        assertEquals(mapOf("40 L" to "Total 40 L"), chips("""{"type":"energy-gas-graph","resource":"water","title":"Water"}"""))
    }

    private companion object {
        const val TOTAL = "ui.panel.lovelace.cards.energy.energy_resource_graph.total_consumed"
    }
}
