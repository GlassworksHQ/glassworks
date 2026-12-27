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
        for (p in listOf(prefs(""), prefs(live), prefs("$grid,$gas"), prefs(water = meter), prefs(electric = meter),
            prefs("""{"type":"solar"}"""), prefs("$grid,null"), prefs("""{"type":"grid","stat_energy_to":"sensor.export"}"""))) {
            assertNull(p.toString(), EnergyPanelRead.generate(result(p), refused))
        }
        assertNull(EnergyPanel.dashboard(EnergyPrefs.parse(prefs()), emptySet()) { "" })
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
