/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HassRegistries
import dev.glassworks.engine.vitro.model.HomeEntityFilters
import dev.glassworks.engine.vitro.model.MaintenancePanel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Compare the complete view with HA's MaintenanceViewStrategy.generate, run by home-overview-oracle.mjs. */
class MaintenancePanelOracleTest {
    private val dir = File("src/test/resources/dev/glassworks/engine/vitro/maintenance-panel")

    private fun canon(value: Any?): Any? = when (value) {
        is JSONObject -> value.keys().asSequence().associateWith { canon(value.get(it)) }.toSortedMap()
        is JSONArray -> (0 until value.length()).map { canon(value.get(it)) }
        else -> value
    }

    private fun list(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }

    @Test fun eachFixtureMatchesThePinnedStrategyUnderTheMaintenanceHeader() {
        val pin = JSONObject(File("src/main/resources/dev/glassworks/engine/vitro/compat/ha-reads.json").readText()).getString("frontend")
        val files = dir.listFiles { f -> f.extension == "json" }.orEmpty()
        assertTrue("Maintenance fixtures", files.size >= 7)
        for (file in files) {
            val fx = JSONObject(file.readText())
            assertEquals(file.name, pin, fx.getString("frontend"))
            val reg = HomeEntityFilters.Registries.of(
                HassRegistries.entities(fx.getJSONObject("entities")),
                HassRegistries.keyed(fx.getJSONArray("devices"), "id"),
                list(fx.getJSONArray("areas")), list(fx.getJSONArray("floors")),
            )
            val states = list(fx.getJSONArray("states")).associate { it.getString("entity_id") to it.getJSONObject("attributes") }
            val panels = fx.getJSONArray("panels")
            val home = (0 until panels.length()).any { panels.getString(it) == "home" }
            val strings = fx.getJSONObject("ui").put("panel.maintenance", "Maintenance")
            val dashboard = MaintenancePanel.dashboard(states, reg, { key, _ -> strings.getString(key) }, home)
            val expected = fx.getJSONObject("expected").put("subview", true).put("title", "Maintenance")
            assertEquals(file.name, canon(JSONObject().put("views", JSONArray().put(expected))), canon(dashboard))
        }
    }
}
