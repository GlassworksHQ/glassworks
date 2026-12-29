/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.model.HomeEntityFilters.Area
import dev.glassworks.engine.vitro.model.HomeEntityFilters.Entity
import dev.glassworks.engine.vitro.model.HomeEntityFilters.Registries
import dev.glassworks.engine.vitro.model.HomeOverviewStrategy
import dev.glassworks.engine.vitro.model.HomeOverviewStrategy.Prediction
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * HA's Home overview's summaries, weather, shortcuts, administrator tiles, alerts, screen-size sections and empty state
 * ([HomeOverviewStrategy]), as frontend 20261125.1 makes them.
 */
class HomeOverviewSummariesTest {
    private val localize: (String, Map<String, String>) -> String = { key, _ -> "<${key.substringAfterLast('.')}>" }

    /** A home with one of each: its entities' device classes, its kitchen naming a temperature sensor. */
    private val classes = mapOf(
        "light.kitchen" to null, "sensor.kitchen_temp" to "temperature", "lock.front" to null, "media_player.tv" to null,
        "sensor.phone_battery" to "battery", "weather.home" to null, "weather.away" to null, "binary_sensor.smoke" to "smoke",
        "binary_sensor.door" to "door", "alarm_control_panel.house" to null,
    )
    private val reg = Registries(
        classes.keys.associateWith { Entity(it) }, emptyMap(),
        listOf(Area("kitchen", temperatureEntityId = "sensor.kitchen_temp")), emptyList(),
    )
    private val allPanels = setOf("light", "climate", "security", "maintenance", "energy")
    private val gridEnergy = JSONObject().put("energy_sources", JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.grid_in")))

    private fun inputs(
        ids: List<String> = classes.keys.toList(),
        panels: Set<String> = allPanels,
        energy: JSONObject? = gridEnergy,
        admin: Boolean = false,
        registries: Registries = reg,
        hidden: Map<String, Set<String>>? = null,
    ) = HomeOverviewStrategy.Inputs(ids, { classes[it] }, registries, localize, true, Prediction.Entities(emptyList()), panels, energy, admin, hidden)

    private fun strategy(vararg kv: Pair<String, Any?>) = AndroidJson().apply {
        put("type", "home-overview")
        put("home_panel", true)
        for ((k, v) in kv) put(k, v ?: JSONObject.NULL)
    }

    /** JSON compared by content: a JVM's org.json keeps no key order. */
    private fun canon(o: Any?): Any? = when (o) {
        is JSONObject -> o.keys().asSequence().toList().associateWith { canon(o.get(it)) }.toSortedMap()
        is JSONArray -> (0 until o.length()).map { canon(o.get(it)) }
        else -> o
    }

    private fun assertJson(expected: String, actual: Any) = assertEquals(canon(JSONArray(expected)), canon(actual))

    private fun all(view: JSONObject) = view.optJSONArray("sections")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
    private fun cards(o: JSONObject) = o.getJSONArray("cards").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    private fun kinds(cards: List<JSONObject>) = cards.map { c -> c.optString("summary").ifEmpty { c.getString("type") } }
    private fun sidebar(view: JSONObject) = view.getJSONObject("sidebar").getJSONArray("sections").getJSONObject(0)

    @Test fun januaryDropsEmptySummariesAndPassesTheListsToBothSizes() {
        val hidden = mapOf("light" to setOf("light.kitchen"), "climate" to setOf("sensor.kitchen_temp"),
            "security" to setOf("lock.front"))
        val energy = JSONObject("""{"sources":[{"resource":"electricity","type":"meter","stat_energy_from":"sensor.in"},
            {"type":"storage","stat_soc":"sensor.phone_battery"}]}""")
        val view = HomeOverviewStrategy.generate(strategy(), inputs(hidden = hidden, energy = energy))
        for (section in listOf(sidebar(view), all(view).single { it.has("visibility") })) {
            val summaries = cards(section)
            assertEquals(listOf("security", "media_players", "energy"), summaries.mapNotNull { it.opt("summary") as? String })
            assertJson("""["lock.front"]""", summaries.single { it.optString("summary") == "security" }.getJSONArray("hidden_entities"))
        }
    }

    @Test fun januaryKeepsImplicitSeveritiesLiveAndExplicitWarningsOffTheAlertsCard() {
        val alerts = JSONArray("""[{"entity":"binary_sensor.door"},{"entity":"lock.front","severity":"warning"}]""")
        val view = HomeOverviewStrategy.generate(strategy("alert_entities" to alerts), inputs(hidden = emptyMap()))
        val card = cards(sidebar(view)).single { it.optString("summary") == "alerts" }
        assertTrue(card.getBoolean("hide_empty"))
        assertFalse(card.has("visibility"))
        assertJson("""[{"entity":"binary_sensor.door"}]""", card.getJSONArray("alert_entities"))
    }

    @Test fun eachSummaryShowsWhereItsPanelAndItsEntitiesAreOnTheSmallScreenAndTheSidebar() {
        val view = HomeOverviewStrategy.generate(strategy(), inputs())
        val mobile = all(view).single { it.has("visibility") }
        assertJson("""[{"condition":"view_columns","max":1}]""", mobile.getJSONArray("visibility"))
        assertEquals(3, mobile.getInt("column_span"))
        val m = cards(mobile)
        assertEquals("<summaries>", m[0].getString("heading"))
        assertEquals(
            listOf("heading", "repairs", "updates", "discovered-devices", "light", "climate", "security", "media_players", "maintenance", "tile", "energy"),
            kinds(m),
        )
        assertTrue("half width on a small screen", m.drop(1).all { it.getJSONObject("grid_options").getInt("columns") == 6 })
        assertTrue("the administrator tiles hide when empty", m.subList(1, 4).all { it.getBoolean("hide_empty") })
        assertEquals("/config/repairs?historyBack=1", m[1].getJSONObject("tap_action").getString("navigation_path"))
        assertFalse(m[3].has("tap_action"))
        assertEquals("/light?historyBack=1", m[4].getJSONObject("tap_action").getString("navigation_path"))
        assertEquals("media-players", m[7].getJSONObject("tap_action").getString("navigation_path"))
        assertEquals("the Home panel's: back to /home", "/maintenance?historyBack=1&backPath=/home", m[8].getJSONObject("tap_action").getString("navigation_path"))
        assertEquals("/energy?historyBack=1&backPath=/home", m[10].getJSONObject("tap_action").getString("navigation_path"))
        val weather = m[9]
        assertEquals("the first weather entity in sorted order", "weather.away", weather.getString("entity"))
        assertEquals("<weather>", weather.getString("name"))
        assertEquals("""["temperature","state"]""", weather.getJSONArray("state_content").toString())

        val side = sidebar(view)
        assertJson("""[{"condition":"view_columns","min":2}]""", view.getJSONObject("sidebar").getJSONArray("visibility"))
        val s = cards(side)
        assertEquals("auto", s[0].getJSONObject("grid_options").getString("rows"))
        assertEquals(kinds(m), kinds(s))
        assertTrue("full width in the sidebar", s.drop(1).all { it.getJSONObject("grid_options").getInt("columns") == 12 })
    }

    @Test fun aSummaryWithoutItsPanelOrItsEntitiesIsNone() {
        val none = HomeOverviewStrategy.generate(strategy("home_panel" to false), inputs(panels = emptySet(), energy = null))
        // Media players need no panel; the weather needs none either.
        assertEquals(listOf("heading", "repairs", "updates", "discovered-devices", "media_players", "tile"), kinds(cards(all(none).single { it.has("visibility") })))
        val noGrid = JSONObject().put("energy_sources", JSONArray().put(JSONObject().put("type", "solar").put("stat_energy_from", "sensor.pv"))
            .put(JSONObject().put("type", "grid").put("stat_energy_from", "")))
        assertFalse("energy" in kinds(cards(sidebar(HomeOverviewStrategy.generate(strategy(), inputs(energy = noGrid))))))
        val notHome = HomeOverviewStrategy.generate(strategy("home_panel" to false), inputs())
        assertEquals("/maintenance?historyBack=1", cards(sidebar(notHome)).single { it.optString("summary") == "maintenance" }
            .getJSONObject("tap_action").getString("navigation_path"))
        // The climate summary for a climate entity alone, with no area sensor.
        val fan = Registries(mapOf("fan.ceiling" to Entity("fan.ceiling")), emptyMap(), emptyList(), emptyList())
        assertTrue("climate" in kinds(cards(sidebar(HomeOverviewStrategy.generate(strategy(), inputs(ids = listOf("fan.ceiling"), registries = fan))))))
        assertFalse("climate" in kinds(cards(sidebar(HomeOverviewStrategy.generate(strategy(), inputs(ids = listOf("light.kitchen"), registries = fan))))))
    }

    @Test fun shortcutsAreTheUsersThenTheSummariesTheyDidntList() {
        val shortcuts = JSONArray()
            .put(JSONObject().put("type", "summary").put("key", "weather").put("hidden", true))
            .put(JSONObject().put("type", "custom").put("path", "/lovelace/garden").put("label", "Garden").put("icon", "mdi:flower"))
            .put(JSONObject().put("type", "summary").put("key", "energy"))
            .put(JSONObject().put("type", "summary").put("key", "persons"))
            .put(JSONObject().put("type", "summary").put("key", "energy"))
            .put(JSONObject().put("type", "custom"))
        val c = cards(sidebar(HomeOverviewStrategy.generate(strategy("shortcuts" to shortcuts), inputs())))
        assertEquals(
            listOf("heading", "repairs", "updates", "discovered-devices", "shortcut", "energy", "shortcut", "light", "climate", "security", "media_players", "maintenance"),
            kinds(c),
        )
        val garden = c[4]
        assertEquals("Garden", garden.getString("label"))
        assertEquals("mdi:flower", garden.getString("icon"))
        assertFalse("no color given, none set", garden.has("color"))
        assertEquals("/lovelace/garden", garden.getJSONObject("tap_action").getString("navigation_path"))
        assertFalse("no path, none set", c[6].getJSONObject("tap_action").has("navigation_path"))
        for (bad in listOf("weather", JSONObject())) {
            try {
                HomeOverviewStrategy.generate(strategy("shortcuts" to bad), inputs())
                fail("no error for $bad")
            } catch (_: HomeOverviewStrategy.ConfigError) {
            }
        }
    }

    @Test fun alertsOfAlertSeverityShowWhileActiveAndTheSecuritySummaryGetsThemAll() {
        val alerts = JSONArray()
            .put(JSONObject().put("entity", "binary_sensor.smoke"))
            .put(JSONObject().put("entity", "lock.front").put("severity", "alert"))
            .put(JSONObject().put("entity", "binary_sensor.door"))
            .put(JSONObject().put("entity", "alarm_control_panel.house").put("severity", "warning"))
        val view = HomeOverviewStrategy.generate(strategy("alert_entities" to alerts), inputs())
        val sections = all(view)
        // Small screens: the alerts, then the summaries; the alerts card heads the sidebar.
        val mobileAlerts = sections[0]
        assertJson("""[{"condition":"view_columns","max":1}]""", mobileAlerts.getJSONArray("visibility"))
        val card = cards(mobileAlerts).single()
        assertEquals("alerts", card.getString("summary"))
        assertEquals(6, card.getJSONObject("grid_options").getInt("columns"))
        assertEquals("a smoke sensor and an alert-severity lock", listOf("binary_sensor.smoke", "lock.front"),
            card.getJSONArray("alert_entities").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("entity") } })
        assertJson(
            """[{"condition":"or","conditions":[{"condition":"and","conditions":[{"condition":"state","entity":"binary_sensor.smoke","state":"on"}]},""" +
                """{"condition":"and","conditions":[{"condition":"state","entity":"lock.front","state":["jammed","unlocked","open"]}]}]}]""",
            card.getJSONArray("visibility"),
        )
        assertEquals("/security?historyBack=1", card.getJSONObject("tap_action").getString("navigation_path"))
        val side = cards(sidebar(view))
        assertEquals(listOf("heading", "alerts", "repairs"), kinds(side).take(3))
        assertEquals(12, side[1].getJSONObject("grid_options").getInt("columns"))
        val security = side.single { it.optString("summary") == "security" }
        assertEquals("every alert entity, as configured", canon(alerts), canon(security.getJSONArray("alert_entities")))
        try {
            HomeOverviewStrategy.generate(strategy("alert_entities" to "binary_sensor.smoke"), inputs())
            fail("no error for a string")
        } catch (_: HomeOverviewStrategy.ConfigError) {
        }
    }

    private val empty = Registries(emptyMap(), emptyMap(), emptyList(), emptyList())

    @Test fun anEmptyHomeIsTheEmptyStateInAPanelView() {
        val view = HomeOverviewStrategy.generate(strategy(), inputs(ids = emptyList(), registries = empty, energy = null, admin = true))
        assertEquals("panel", view.getString("type"))
        assertFalse("no header on the panel view", view.has("header"))
        val card = cards(view).single()
        assertEquals("empty-state", card.getString("type"))
        assertEquals("mdi:home-assistant", card.getString("icon"))
        assertTrue(card.getBoolean("content_only"))
        assertEquals("<welcome_title>", card.getString("title"))
        val buttons = card.getJSONArray("buttons")
        assertEquals("filled", buttons.getJSONObject(0).getString("appearance"))
        assertEquals("add_integration", buttons.getJSONObject(0).getJSONObject("tap_action").getJSONObject("home_panel").getString("type"))
        assertEquals("/config/areas/dashboard", buttons.getJSONObject(1).getJSONObject("tap_action").getString("navigation_path"))
        assertFalse("no buttons for anyone else", cards(HomeOverviewStrategy.generate(strategy(), inputs(ids = emptyList(), registries = empty, energy = null))).single().has("buttons"))
        assertFalse("none off the Home panel", cards(HomeOverviewStrategy.generate(strategy("home_panel" to false),
            inputs(ids = emptyList(), registries = empty, energy = null, admin = true))).single().has("buttons"))
        // A shortcut is something to show: a sections view.
        val shortcut = JSONArray().put(JSONObject().put("type", "custom").put("path", "/x"))
        assertEquals("sections", HomeOverviewStrategy.generate(strategy("shortcuts" to shortcut), inputs(ids = emptyList(), registries = empty, energy = null)).getString("type"))
    }

    @Test fun anEmptyHomeWithAlertsShowsTheEmptyStateWhileNoneIsActive() {
        val smoke = Registries(mapOf("binary_sensor.smoke" to Entity("binary_sensor.smoke")), emptyMap(), emptyList(), emptyList())
        val view = HomeOverviewStrategy.generate(strategy("alert_entities" to JSONArray().put(JSONObject().put("entity", "binary_sensor.smoke"))),
            // No panels: the smoke sensor's security summary would be something to show.
            inputs(ids = listOf("binary_sensor.smoke"), registries = smoke, panels = emptySet()))
        assertEquals("sections", view.getString("type"))
        val sections = all(view)
        val first = cards(sections[0]).single()
        assertEquals("conditional", first.getString("type"))
        assertJson(
            """[{"condition":"not","conditions":[{"condition":"or","conditions":[{"condition":"and","conditions":""" +
                """[{"condition":"state","entity":"binary_sensor.smoke","state":"on"}]}]}]}]""",
            first.getJSONArray("conditions"),
        )
        assertEquals("empty-state", first.getJSONObject("card").getString("type"))
        assertEquals("the empty state, the alerts, the summaries", 3, sections.size)
        assertNull(sections[0].opt("visibility"))
    }

    @Test fun nullItemsInAlertEntitiesOrShortcutsThrowConfigError() {
        // #1696 item 1: HA reads alertEntity.severity and item.type directly, so JSON null items throw in HA's strategy.
        try {
            HomeOverviewStrategy.generate(strategy("alert_entities" to JSONArray().put(JSONObject.NULL)), inputs())
            fail("expected ConfigError for null alert_entities item")
        } catch (_: HomeOverviewStrategy.ConfigError) {
        }
        try {
            HomeOverviewStrategy.generate(strategy("shortcuts" to JSONArray().put(JSONObject.NULL)), inputs())
            fail("expected ConfigError for null shortcuts item")
        } catch (_: HomeOverviewStrategy.ConfigError) {
        }
    }
}
