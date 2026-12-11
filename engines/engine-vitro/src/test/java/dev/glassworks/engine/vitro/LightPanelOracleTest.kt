/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HassRegistries
import dev.glassworks.engine.vitro.model.HomeEntityFilters
import dev.glassworks.engine.vitro.model.LightPanel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Vitro's Lights panel ([LightPanel]) against HA's own: each fixture under `light-panel/` holds a home (`hass.states`,
 * the registries, `hass.panels`, HA's strings) and, as `expected`, the view HA's frontend generated from it:
 * `tools/vitro-parity/home-overview-oracle.mjs` runs HA's `LightViewStrategy.generate` (frontend 20261125.1) on it.
 */
class LightPanelOracleTest {
    private val dir = File("src/test/resources/dev/glassworks/engine/vitro/light-panel")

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
            registries = reg,
            localize = { key, args -> ui.optString(key, "").replace(Regex("""\{(\w+)\}""")) { m -> args[m.groupValues[1]] ?: "" } },
            homePanel = (0 until (panels?.length() ?: 0)).any { panels!!.optString(it) == "home" },
        )
    }

    private fun generate(i: Inputs) = LightPanel.generate(i.entityIds, i.registries, i.localize, i.homePanel)

    @Test fun eachFixtureGeneratesWhatHAsFrontendDoes() {
        val files = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
        assertTrue("the fixtures are there: ${dir.absolutePath}", files.size >= 6)
        // The frontend the parity harness pins (ha-reads.json names it): a fixture written at another one is stale.
        val pin = JSONObject(File("src/main/resources/dev/glassworks/engine/vitro/compat/ha-reads.json").readText()).getString("frontend")
        for (f in files) {
            val fx = JSONObject(f.readText())
            assertEquals("${f.name}: HA's answer is the pinned frontend's (rerun home-overview-oracle.mjs)", pin, fx.optString("frontend"))
            assertEquals(f.name, canon(fx.getJSONObject("expected")), canon(generate(inputs(fx))))
        }
    }

    @Test fun thePanelsDashboardIsItsViewUnderTheHeader() {
        val fx = JSONObject(File(dir, "single-floor.json").readText())
        val dashboard = inputs(fx).let { LightPanel.dashboard(it.entityIds, it.registries, { k, _ -> if (k == "panel.light") "Lights" else "" }, false) }
        val views = dashboard.getJSONArray("views")
        assertEquals(1, views.length())
        // The panel's header is a subview's toolbar: titled `panel.light`, with a back arrow.
        assertEquals("Lights", views.getJSONObject(0).getString("title"))
        assertTrue(views.getJSONObject(0).getBoolean("subview"))
        assertEquals("sections", views.getJSONObject(0).getString("type"))
    }

    @Test fun onlyThePanelsOwnConfigAtItsPathIsThePanel() {
        assertTrue(LightPanel.uses(LightPanel.config(), "light"))
        // A dashboard of the user's own that happens to use the strategy isn't the panel, nor the panel's config elsewhere.
        assertFalse(LightPanel.uses(LightPanel.config(), "lights"))
        assertFalse(LightPanel.uses(LightPanel.config(), null))
        assertFalse(LightPanel.uses(JSONObject().put("views", JSONArray()), "light"))
        assertFalse(LightPanel.uses(JSONObject(LightPanel.config().toString()).also { it.getJSONArray("views").put(JSONObject()) }, "light"))
    }

    @Test fun withoutHistoryBackThePanelIsHAsToDraw() {
        // HA's header holds the sidebar's menu button there, which Vitro doesn't draw.
        assertTrue(LightPanel.webOnly("http://192.0.2.10:8123/light"))
        assertTrue(LightPanel.webOnly("http://192.0.2.10:8123/light?historyBackish=1"))
        assertFalse(LightPanel.webOnly("http://192.0.2.10:8123/light?historyBack=1"))
        assertFalse(LightPanel.webOnly("http://192.0.2.10:8123/light?a=b&historyBack"))
        // Other dashboards aren't the panel's.
        assertFalse(LightPanel.webOnly("http://192.0.2.10:8123/lovelace/light"))
        assertFalse(LightPanel.webOnly("http://192.0.2.10:8123/lights"))
    }
}
