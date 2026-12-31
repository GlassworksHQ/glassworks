/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HassRegistries
import dev.glassworks.engine.vitro.model.HomeEntityFilters
import dev.glassworks.engine.vitro.model.ClimatePanel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Vitro's Climate panel ([ClimatePanel]) against HA's own: each fixture under `climate-panel/` holds a home (`hass.states`,
 * the registries, `hass.panels`, HA's strings) and, as `expected`, the view HA's frontend generated from it:
 * `tools/vitro-parity/home-overview-oracle.mjs` runs HA's `ClimateViewStrategy.generate` (frontend 20261125.1) on it.
 */
class ClimatePanelOracleTest {
    private val dir = File("src/test/resources/dev/glassworks/engine/vitro/climate-panel")

    /** [o] with its objects' keys sorted: JSON compared by content (a JVM's org.json keeps no key order). */
    private fun canon(o: Any?): Any? = when (o) {
        is JSONObject -> o.keys().asSequence().toList().associateWith { canon(o.get(it)) }.toSortedMap()
        is JSONArray -> (0 until o.length()).map { canon(o.get(it)) }
        else -> o
    }

    private fun list(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }

    /** What the strategy reads from `hass`, from a fixture. */
    private class Inputs(
        val entityIds: List<String>,
        val attributes: Map<String, JSONObject>,
        val registries: HomeEntityFilters.Registries,
        val localize: (String, Map<String, String>) -> String,
        val homePanel: Boolean,
    )

    private fun inputs(fx: JSONObject): Inputs {
        val ui = fx.getJSONObject("ui")
        val reg = HomeEntityFilters.Registries.of(
            HassRegistries.entities(fx.getJSONObject("entities")),
            HassRegistries.keyed(fx.getJSONArray("devices"), "id"),
            list(fx.getJSONArray("areas")),
            list(fx.optJSONArray("floors")),
        )
        val panels = fx.optJSONArray("panels")
        return Inputs(
            entityIds = list(fx.getJSONArray("states")).map { it.getString("entity_id") },
            attributes = list(fx.getJSONArray("states")).associate { it.getString("entity_id") to it.getJSONObject("attributes") },
            registries = reg,
            localize = { key, args -> ui.optString(key, "").replace(Regex("""\{(\w+)\}""")) { m -> args[m.groupValues[1]] ?: "" } },
            homePanel = (0 until (panels?.length() ?: 0)).any { panels!!.optString(it) == "home" },
        )
    }

    private fun generate(i: Inputs, hidden: Set<String>?) =
        ClimatePanel.generate(i.entityIds, { i.attributes[it] }, i.registries, i.localize, i.homePanel, hidden)

    @Test fun onlyAssignedAreaSensorsGetTrendsAfterTheClimatePanelStartsFiltering() {
        val input = inputs(JSONObject(File(dir, "no-sensor-names.json").readText()))
        fun tiles(hidden: Set<String>?) = list(generate(input, hidden).getJSONArray("sections"))
            .flatMap { list(it.getJSONArray("cards")) }.associateBy { it.optString("entity") }
        fun feature(tile: JSONObject) = tile.getJSONArray("features").getJSONObject(0).getString("type")
        val old = tiles(null)
        val current = tiles(emptySet())
        assertEquals("trend-graph", feature(old.getValue("climate.odd")))
        assertEquals("target-temperature", feature(current.getValue("climate.odd")))
        assertEquals("trend-graph", feature(current.getValue("sensor.kitchen_t")))
        assertEquals("Temperature", old.getValue("sensor.kitchen_t").getString("name"))
        assertTrue(!current.getValue("sensor.kitchen_t").has("name"))
        assertTrue("sensor.kitchen_t" !in tiles(setOf("sensor.kitchen_t")))
    }

    @Test fun eachFixtureGeneratesWhatHAsFrontendDoes() {
        val files = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
        assertTrue("the fixtures are there: ${dir.absolutePath}", files.size >= 8)
        // The frontend the parity harness pins (ha-reads.json names it): a fixture written at another one is stale.
        val pin = JSONObject(File("src/main/resources/dev/glassworks/engine/vitro/compat/ha-reads.json").readText()).getString("frontend")
        for (f in files) {
            val fx = JSONObject(f.readText())
            assertEquals("${f.name}: HA's answer is the pinned frontend's (rerun home-overview-oracle.mjs)", pin, fx.optString("frontend"))
            val filtered = fx.has("ha") && HaRelease.has(HaChange.HOME_SUMMARY_FILTERS, fx.getString("ha"))
            assertEquals(f.name, canon(fx.getJSONObject("expected")), canon(generate(inputs(fx), if (filtered) emptySet() else null)))
        }
    }

    @Test fun thePanelsDashboardIsItsViewUnderTheHeader() {
        val fx = JSONObject(File(dir, "single-floor.json").readText())
        val dashboard = inputs(fx).let { ClimatePanel.dashboard(it.entityIds, { id -> it.attributes[id] }, it.registries, { k, _ -> if (k == "panel.climate") "Climate" else "" }, false) }
        val views = dashboard.getJSONArray("views")
        assertEquals(1, views.length())
        // The panel's header is a subview's toolbar: titled `panel.climate`, with a back arrow.
        assertEquals("Climate", views.getJSONObject(0).getString("title"))
        assertTrue(views.getJSONObject(0).getBoolean("subview"))
        assertEquals("sections", views.getJSONObject(0).getString("type"))
    }

    @Test fun eachTilesFeatureIsTheFirstItsEntitySupports() {
        // `computeAreaTileCardConfig(hass, true)`'s order, each check's own condition (HA's `supports*CardFeature`).
        fun f(id: String, attrs: String?) = ClimatePanel.feature(id, attrs?.let { JSONObject(it) })
        assertEquals("light-brightness", f("light.a", """{"supported_color_modes": ["onoff", "color_temp"]}"""))
        assertEquals(null, f("light.a", """{"supported_color_modes": ["onoff"]}"""))
        assertEquals(null, f("light.a", "{}"))
        assertEquals("cover-open-close", f("cover.a", """{"supported_features": 2}"""))
        assertEquals(null, f("cover.a", """{"supported_features": 4}"""))
        assertEquals("target-temperature", f("climate.a", """{"supported_features": 2}"""))
        assertEquals(null, f("climate.a", """{"supported_features": 4}"""))
        assertEquals("target-temperature", f("water_heater.a", """{"supported_features": 1}"""))
        assertEquals(null, f("water_heater.a", """{"supported_features": 2}"""))
        assertEquals("fan-speed", f("fan.a", """{"supported_features": 1}"""))
        assertEquals(null, f("fan.a", """{"supported_features": 2}"""))
        // JS's `&` on a numeric string, and on none.
        assertEquals("fan-speed", f("fan.a", """{"supported_features": "3"}"""))
        assertEquals(null, f("fan.a", """{"supported_features": null}"""))
        assertEquals("alarm-modes", f("alarm_control_panel.a", "{}"))
        assertEquals("lock-commands", f("lock.a", "{}"))
        assertEquals(null, f("switch.a", """{"supported_features": 3}"""))
        // No state: no feature (`if (!stateObj) return false`).
        assertEquals(null, f("lock.a", null))
    }
}
