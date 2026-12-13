/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HassRegistries
import dev.glassworks.engine.vitro.model.HomeEntityFilters
import dev.glassworks.engine.vitro.model.SecurityPanel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Vitro's Security panel ([SecurityPanel]) against HA's own: each fixture under `security-panel/` holds a home (`hass.states`,
 * the registries, `hass.panels`, HA's strings) and, as `expected`, the view HA's frontend generated from it:
 * `tools/vitro-parity/home-overview-oracle.mjs` runs HA's `SecurityViewStrategy.generate` (frontend 20261125.1) on it.
 */
class SecurityPanelOracleTest {
    private val dir = File("src/test/resources/dev/glassworks/engine/vitro/security-panel")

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
        val config: SecurityPanel.Config,
        val logbook: Boolean,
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
            config = SecurityPanel.Config.of(fx.optJSONObject("security")),
            logbook = fx.optJSONArray("components")?.let { c -> (0 until c.length()).any { c.optString(it) == "logbook" } } == true,
            registries = reg,
            localize = { key, args -> ui.optString(key, "").replace(Regex("""\{(\w+)\}""")) { m -> args[m.groupValues[1]] ?: "" } },
            homePanel = (0 until (panels?.length() ?: 0)).any { panels!!.optString(it) == "home" },
        )
    }

    private fun generate(i: Inputs) = SecurityPanel.generate(i.entityIds, { i.attributes[it] }, i.registries, i.localize, i.homePanel, i.config, i.logbook)

    @Test fun eachFixtureGeneratesWhatHAsFrontendDoes() {
        val files = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
        assertTrue("the fixtures are there: ${dir.absolutePath}", files.size >= 8)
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
        val dashboard = inputs(fx).let { SecurityPanel.dashboard(it.entityIds, { id -> it.attributes[id] }, it.registries, { k, _ -> if (k == "panel.security") "Security" else "" }, false, it.config, it.logbook) }
        val views = dashboard.getJSONArray("views")
        assertEquals(1, views.length())
        // The panel's header is a subview's toolbar: titled `panel.security`, with a back arrow.
        assertEquals("Security", views.getJSONObject(0).getString("title"))
        assertTrue(views.getJSONObject(0).getBoolean("subview"))
        assertEquals("sections", views.getJSONObject(0).getString("type"))
    }

    @Test fun aConfigHaStrategyCantReadIsHAsToAnswer() {
        // `config.favorite_entities.filter` on something that isn't a list throws, and so does `computeDomain` on an
        // alert without an entity: HA shows its error card, so Vitro leaves the page to HA.
        assertThrows(IllegalArgumentException::class.java) { SecurityPanel.Config.of(JSONObject().put("favorite_entities", "lock.a")) }
        assertThrows(IllegalArgumentException::class.java) { SecurityPanel.Config.of(JSONObject().put("alert_entities", JSONArray().put("lock.a"))) }
        val noEntity = SecurityPanel.Config.of(JSONObject().put("alert_entities", JSONArray().put(JSONObject())))
        val fx = JSONObject(File(dir, "typical-home.json").readText())
        val i = inputs(fx)
        assertThrows(IllegalArgumentException::class.java) {
            SecurityPanel.generate(i.entityIds, { i.attributes[it] }, i.registries, i.localize, i.homePanel, noEntity, i.logbook)
        }
        // A missing system data, or a null one: no alerts and no favorites.
        assertEquals(canon(SecurityPanel.generate(i.entityIds, { i.attributes[it] }, i.registries, i.localize, i.homePanel, SecurityPanel.Config.NONE, i.logbook)),
            canon(SecurityPanel.generate(i.entityIds, { i.attributes[it] }, i.registries, i.localize, i.homePanel, SecurityPanel.Config.of(null), i.logbook)))
    }
}
