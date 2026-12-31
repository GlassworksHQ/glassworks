/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.model.EnergyPanel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Frontend 20261223.0's Energy panel, for settings that name each source's and device's resource. */
class EnergyPanelJanuaryTest {
    private fun JSONArray.strings() = (0 until length()).map { getString(it) }.toSet()
    private fun JSONObject.strings() = keys().asSequence().associateWith { getString(it) }
    private fun JSONArray.items() = (0 until length()).map { getJSONObject(it) }

    /** The same homes as `january-strategies.json`, whose views are what January's own strategies made of them. */
    @Test fun everyHomeGetsTheViewsHomeAssistantMakes() {
        val homes = JSONArray(javaClass.getResource("energy-panel/january-strategies.json")!!.readText()).items()
        assertTrue(homes.size > 30)
        for (home in homes) {
            val name = home.getString("name")
            val ours = EnergyPanel.dashboard(januaryPrefs(home.getJSONObject("prefs")), home.getJSONArray("hidden").strings(), home.getJSONObject("areas").strings()::get) { it }
            assertNotNull(name, ours)
            val (made, theirs) = ours!!.getJSONArray("views").items() to home.getJSONArray("views").items()
            assertEquals(name, theirs.map { it.getString("path") }, made.map { it.getString("path") })
            for ((mine, ha) in made.zip(theirs)) {
                if (!EnergyPrefs.sameJson(mine, ha)) assertEquals("$name ${ha.getString("path")}", ha.toString(1), mine.toString(1))
            }
        }
    }

    @Test fun aLiveHeatMeterAndItsPriceCountTowardsTheSensorsAPageMayFollow() {
        fun home(devices: Int, priced: Boolean) = januaryPrefs(JSONObject().put("fixed_costs", JSONArray())
            .put("sources", JSONArray().put(JSONObject("""{"resource":"heat","type":"meter","stat_energy_from":"sensor.heat","stat_rate":"sensor.heat_kw"}""")
                .apply { if (priced) put("number_energy_price", 0.1) }))
            .put("devices", JSONArray((1..devices).map { JSONObject("""{"resource":"heat","stat_consumption":"sensor.used_$it","stat_rate":"sensor.kw_$it"}""") })))
        assertEquals(2 + 2 * 127, EnergyPanel.runtimeEntityCount(home(127, false)))
        assertEquals(3 + 2 * 127, EnergyPanel.runtimeEntityCount(home(127, true)))
        assertNotNull(EnergyPanel.dashboard(home(127, false), emptySet(), { null }) { it })
        assertNull(EnergyPanel.dashboard(home(127, true), emptySet(), { null }) { it })
    }

    @Test fun aHeatDeviceWithoutAMeterOrAMissingWordGivesThePageToHomeAssistant() {
        val home = JSONObject("""{"sources":[{"resource":"heat","type":"meter","stat_energy_from":"sensor.heat"}],"fixed_costs":[],
            "devices":[{"resource":"heat","stat_consumption":"sensor.room"}]}""")
        for (word in listOf("ui.panel.energy.title.heat", "ui.panel.energy.cards.energy_heat_graph_title", "ui.panel.energy.cards.energy_devices_graph_title")) {
            assertNull(word, EnergyPanel.dashboard(januaryPrefs(home), emptySet(), { null }) { if (it == word) "" else it })
        }
        home.getJSONArray("sources").getJSONObject(0).remove("stat_energy_from")
        assertNull(EnergyPanel.dashboard(januaryPrefs(home), emptySet(), { null }) { it })
    }
}
