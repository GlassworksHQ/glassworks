/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.data.HassRegistries
import dev.glassworks.engine.vitro.data.HomePanelSettings
import dev.glassworks.engine.vitro.data.SummaryPanelRead
import dev.glassworks.engine.vitro.data.canonical
import dev.glassworks.engine.vitro.model.HomeSummaries
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The devices an administrator hides on HA 2027.1's Security, Climate and Maintenance panels (#1893). Each fixture's
 * `expected` is what the strategies of frontend 20261223.0 made of it, run as home-overview-oracle.mjs runs the pinned ones.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HiddenDevicesTest {
    private fun fixture(panel: String) = JSONObject(File("src/test/resources/dev/glassworks/engine/vitro/hidden-devices/$panel.json").readText())
    private fun answer(result: Any?) = JSONObject().put("success", true).put("result", result)

    private fun view(fx: JSONObject, panel: String, january: Boolean): JSONObject {
        val hidden = if (january) mapOf(panel to HomeSummaries.ids(fx.optJSONArray("hidden"))) else null
        val settings = HomePanelSettings(hidden = hidden)
        val config = JSONObject().put("components", fx.getJSONArray("components"))
        val served = mapOf("states" to fx.getJSONArray("states"), "areas" to fx.getJSONArray("areas"), "floors" to fx.getJSONArray("floors"),
            "security" to JSONObject().put("value", fx.opt("security")), "energy" to fx.opt("energy_prefs"))
        // Only what the page asks for: an answer it doesn't ask for can't be in it.
        val answers = SummaryPanelRead.commands(panel, config, settings).mapValues { answer(served.getValue(it.key)) }
        val registries = JSONObject().put(HassRegistries.Kind.ENTITIES.key, HassRegistries.entities(fx.getJSONObject("entities")))
            .put(HassRegistries.Kind.DEVICES.key, HassRegistries.keyed(fx.getJSONArray("devices"), "id"))
        val words = fx.getJSONObject("ui")
        return SummaryPanelRead.generate(panel, answers, registries, config, homePanel = true, settings, fx.optJSONObject("security")) { key, _ -> words.optString(key) }
            .getJSONArray("views").getJSONObject(0).apply { remove("subview"); remove("title") }
    }

    @Test fun eachPanelLeavesOutWhatHomeAssistantDoes() {
        for (panel in listOf("security", "climate", "maintenance")) {
            val fx = fixture(panel)
            assertEquals("20261223.0", fx.getString("frontend"))
            assertEquals(panel, canonical(fx.getJSONObject("expected")), canonical(view(fx, panel, january = true)))
        }
    }

    @Test fun before2027EveryDeviceStaysAndNothingMoreIsAsked() {
        for (panel in listOf("security", "climate", "maintenance")) {
            val fx = fixture(panel)
            val page = view(fx, panel, january = false)
            assertNotEquals(panel, canonical(fx.getJSONObject("expected")), canonical(page))
            val states = fx.getJSONArray("states")
            for (i in 0 until states.length()) {
                val id = states.getJSONObject(i).getString("entity_id")
                assertEquals("$panel: $id", true, "\"$id\"" in page.toString())
            }
            val settings = HomePanelSettings()
            assertFalse("energy" in SummaryPanelRead.commands(panel, JSONObject().put("components", JSONArray().put("energy")), settings))
        }
    }

    @Test fun phonesAndHomeBatteriesStayOutOfMaintenanceWithNothingHidden() {
        val fx = fixture("maintenance").put("hidden", JSONArray())
        val page = view(fx, "maintenance", january = true).toString()
        assertFalse("sensor.phone_battery" in page || "sensor.wall_soc" in page)
        assertEquals(true, "sensor.remote_battery" in page && "binary_sensor.leak_problem" in page)
        // Without the energy settings, or with ones Home Assistant refuses, a home battery is a battery like any other.
        assertEquals(true, "sensor.wall_soc" in view(fx.put("components", JSONArray()), "maintenance", january = true).toString())
    }
}
