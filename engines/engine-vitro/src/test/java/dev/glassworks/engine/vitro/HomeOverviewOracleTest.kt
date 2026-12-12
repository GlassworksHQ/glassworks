/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HassRegistries
import dev.glassworks.engine.vitro.data.HomeOverviewRead
import dev.glassworks.engine.vitro.model.HomeAreaStrategy
import dev.glassworks.engine.vitro.model.HomeEntityFilters
import dev.glassworks.engine.vitro.model.HomeMediaPlayersStrategy
import dev.glassworks.engine.vitro.model.HomeOtherDevicesStrategy
import dev.glassworks.engine.vitro.model.HomeOverviewStrategy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Vitro's Home overview ([HomeOverviewStrategy]) against HA's own: each fixture under `home-overview/` holds a home
 * (`hass.states`, the registries, `hass.panels`, the integrations loaded, the energy preferences, the predicted common
 * controls, HA's strings) and the overview's strategy config, and, as `expected`, the view HA's frontend generated from
 * them: `tools/vitro-parity/home-overview-oracle.mjs` runs HA's `HomeOverviewViewStrategy.generate` (frontend
 * 20261125.1) on it. `{"error": true}` is a config HA's view throws on.
 */
class HomeOverviewOracleTest {
    private val dir = File("src/test/resources/dev/glassworks/engine/vitro/home-overview")

    /** [o] with its objects' keys sorted: JSON compared by content (a JVM's org.json keeps no key order). */
    private fun canon(o: Any?): Any? = when (o) {
        is JSONObject -> o.keys().asSequence().toList().associateWith { canon(o.get(it)) }.toSortedMap()
        is JSONArray -> (0 until o.length()).map { canon(o.get(it)) }
        else -> o
    }

    private fun list(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }

    private fun strings(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }

    private fun inputs(fx: JSONObject): HomeOverviewStrategy.Inputs {
        val states = list(fx.getJSONArray("states"))
        val ui = fx.getJSONObject("ui")
        val components = strings(fx.optJSONArray("components"))
        val reg = HomeEntityFilters.Registries.of(
            HassRegistries.entities(fx.getJSONObject("entities")),
            HassRegistries.keyed(fx.getJSONArray("devices"), "id"),
            list(fx.getJSONArray("areas")),
            list(fx.optJSONArray("floors")),
        )
        return HomeOverviewStrategy.Inputs(
            entityIds = states.map { it.getString("entity_id") },
            deviceClass = { id -> states.firstOrNull { it.getString("entity_id") == id }?.optJSONObject("attributes")?.opt("device_class") },
            registries = reg,
            localize = { key, args -> ui.optString(key, "").replace(Regex("""\{(\w+)\}""")) { m -> args[m.groupValues[1]] ?: "" } },
            predictionsLoaded = "usage_prediction" in components,
            prediction = if (fx.optBoolean("prediction_error", false)) HomeOverviewStrategy.Prediction.Failed
            else HomeOverviewStrategy.Prediction.Entities(strings(fx.optJSONArray("prediction"))),
            panels = strings(fx.optJSONArray("panels")).toSet(),
            energyPrefs = fx.optJSONObject("energy_prefs"),
            isAdmin = fx.optBoolean("is_admin", false),
        )
    }

    /** HA's HomeMMediaPlayersViewStrategy.generate, run by home-overview-oracle.mjs on the same inputs. */
    @Test fun mediaPlayersMatchThePinnedStrategyAndBothParityThemes() {
        checkSubview("media-players", HomeMediaPlayersStrategy::generate)
    }

    @Test fun otherDevicesMatchThePinnedStrategyAndBothParityThemes() {
        checkSubview("other-devices", HomeOtherDevicesStrategy::generate)
    }

    private fun checkSubview(path: String, generate: (HomeOverviewStrategy.Inputs) -> JSONObject) {
        val pin = JSONObject(File("src/main/resources/dev/glassworks/engine/vitro/compat/ha-reads.json").readText()).getString("frontend")
        val files = File(dir.parentFile, "home-$path").listFiles { f -> f.extension == "json" }.orEmpty()
        assertTrue("$path fixtures", files.size >= 7)
        for (file in files) {
            val fx = JSONObject(file.readText())
            assertEquals(file.name, pin, fx.getString("frontend"))
            val expected = canon(fx.getJSONObject("expected"))
            assertEquals(file.name, expected, canon(generate(inputs(fx))))
            if (file.name.startsWith("parity-")) {
                // Parity renders the expanded dashboard, with relative links resolved as in the browser.
                val view = fx.getJSONObject("expected")
                HomeOverviewRead.absolutePaths(view, "/home/$path")
                val name = file.nameWithoutExtension.removePrefix("parity-")
                for (suffix in listOf("", "-light")) {
                    val case = File("src/test/parity/corpus/home-$path-$name$suffix.json")
                    assertEquals(case.name, canon(view), canon(JSONObject(case.readText()).getJSONObject("view_config")))
                }
            }
        }
    }

    @Test fun homeAreasMatchThePinnedStrategyAndBothParityThemes() {
        val pin = JSONObject(File("src/main/resources/dev/glassworks/engine/vitro/compat/ha-reads.json").readText()).getString("frontend")
        val files = File(dir.parentFile, "home-area").listFiles { f -> f.extension == "json" }.orEmpty()
        assertTrue("area fixtures", files.size >= 10)
        for (file in files) {
            val fx = JSONObject(file.readText())
            assertEquals(file.name, pin, fx.getString("frontend"))
            val source = inputs(fx)
            val area = source.registries.areas.getValue(fx.getString("area"))
            val attrs = list(fx.getJSONArray("states")).associate { it.getString("entity_id") to it.getJSONObject("attributes") }
            val view = HomeAreaStrategy(source, attrs::get).generate(area)
            assertEquals(file.name, canon(fx.getJSONObject("expected")), canon(view))
            if (!file.name.startsWith("parity-")) continue
            HomeOverviewRead.absolutePaths(view, "/home/areas-${area.id}")
            val name = file.nameWithoutExtension.removePrefix("parity-")
            for (suffix in listOf("", "-light")) {
                val case = File("src/test/parity/corpus/home-area-$name$suffix.json")
                assertEquals(case.name, canon(view), canon(JSONObject(case.readText()).getJSONObject("view_config")))
            }
        }
    }

    @Test fun eachFixtureGeneratesWhatHAsFrontendDoes() {
        val files = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
        assertTrue("the fixtures are there: ${dir.absolutePath}", files.size >= 8)
        // The frontend the parity harness pins (ha-reads.json names it): a fixture written at another one is stale.
        val pin = JSONObject(File("src/main/resources/dev/glassworks/engine/vitro/compat/ha-reads.json").readText()).getString("frontend")
        for (f in files) {
            val fx = JSONObject(f.readText())
            assertEquals("${f.name}: HA's answer is the pinned frontend's (rerun home-overview-oracle.mjs)", pin, fx.optString("frontend"))
            val expected = fx.getJSONObject("expected")
            if (expected.optBoolean("error", false)) {
                try {
                    HomeOverviewStrategy.generate(fx.getJSONObject("strategy"), inputs(fx))
                    fail("${f.name}: HA's view throws here")
                } catch (_: HomeOverviewStrategy.ConfigError) {
                }
                continue
            }
            assertEquals(f.name, canon(expected), canon(HomeOverviewStrategy.generate(fx.getJSONObject("strategy"), inputs(fx))))
        }
    }
}
