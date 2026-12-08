/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.model.HomeEntityFilters
import dev.glassworks.engine.vitro.model.HomeEntityFilters.Area
import dev.glassworks.engine.vitro.model.HomeEntityFilters.Device
import dev.glassworks.engine.vitro.model.HomeEntityFilters.Entity
import dev.glassworks.engine.vitro.model.HomeEntityFilters.Floor
import dev.glassworks.engine.vitro.model.HomeEntityFilters.Registries
import dev.glassworks.engine.vitro.model.HomeOverviewStrategy
import dev.glassworks.engine.vitro.model.HomeOverviewStrategy.Prediction
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** HA's Home overview's areas, favorites and welcome header ([HomeOverviewStrategy]), as frontend 20261125.1 makes them. */
class HomeOverviewStrategyTest {
    private val localize: (String, Map<String, String>) -> String = { key, args -> "<${key.substringAfterLast('.')}${if (args.isEmpty()) "" else args}>" }

    private fun inputs(
        reg: Registries,
        ids: List<String> = reg.entities.keys.toList(),
        loaded: Boolean = true,
        prediction: Prediction? = Prediction.Entities(emptyList()),
    ) = HomeOverviewStrategy.Inputs(ids, { null }, reg, localize, loaded, prediction)

    /** A config as a panel reads it ([AndroidJson]: a JSON null's `optString` is "null"). */
    private fun strategy(vararg kv: Pair<String, Any?>) = AndroidJson().apply {
        put("type", "home-overview")
        for ((k, v) in kv) put(k, v ?: JSONObject.NULL)
    }

    /** Every section of a sections view (none of a panel view). */
    private fun all(view: JSONObject) = view.optJSONArray("sections")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()

    /** The sections on every screen: not the summaries' and alerts' small-screen ones. */
    private fun sections(view: JSONObject) = all(view).filter { !it.has("visibility") }
    private fun cards(section: JSONObject) = section.getJSONArray("cards").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    /** [o] with its objects' keys sorted: JSON compared by content (a JVM's org.json keeps no key order). */
    private fun canon(o: Any?): Any? = when (o) {
        is JSONObject -> o.keys().asSequence().toList().associateWith { canon(o.get(it)) }.toSortedMap()
        is JSONArray -> (0 until o.length()).map { canon(o.get(it)) }
        else -> o
    }

    private fun assertJson(expected: String, actual: Any) = assertEquals(canon(JSONObject(expected)), canon(actual))

    private val twoFloors = Registries(
        entities = listOf(Entity("light.lounge", areaId = "lounge"), Entity("switch.plug", deviceId = "plug")).associateBy { it.entityId },
        devices = mapOf("plug" to Device("plug")),
        areas = listOf(Area("lounge", "ground", temperatureEntityId = "sensor.lounge_temp"), Area("loft", "upstairs"), Area("shed"), Area("attic", "upstairs")),
        floors = listOf(Floor("ground", "Ground floor", level = 0), Floor("upstairs", "Upstairs", icon = "mdi:stairs-up", level = 1), Floor("cellar", "Cellar", level = -1)),
    )

    @Test fun aSectionPerFloorThenTheOtherAreasAndTheDevicesTile() {
        val s = sections(HomeOverviewStrategy.generate(strategy(), inputs(twoFloors)))
        // No favorites (nothing predicted, none pinned): the floors with areas, then the rest. An empty floor has none.
        assertEquals(3, s.size)
        assertTrue(s.all { it.getString("type") == "grid" && it.getInt("column_span") == 3 })
        val ground = cards(s[0])
        assertJson("""{"type":"heading","heading":"Ground floor","heading_style":"title","icon":"mdi:home-floor-0"}""", ground[0])
        assertJson(
            """{"type":"area","area":"lounge","display_type":"compact","sensor_classes":["temperature"],
                "tap_action":{"action":"navigate","navigation_path":"areas-lounge"},"vertical":true,"grid_options":{"rows":2,"columns":4}}""",
            ground[1],
        )
        val upstairs = cards(s[1])
        assertEquals("the floor's own icon", "mdi:stairs-up", upstairs[0].getString("icon"))
        assertEquals(listOf("loft", "attic"), upstairs.drop(1).map { it.getString("area") })
        assertEquals("no temperature sensor named", 0, upstairs[1].getJSONArray("sensor_classes").length())
        val rest = cards(s[2])
        assertEquals("<other_areas>", rest[0].getString("heading"))
        assertFalse("no icon on the other areas' heading", rest[0].has("icon"))
        assertEquals("shed", rest[1].getString("area"))
        assertJson(
            """{"type":"tile","entity":"zone.home","vertical":true,"name":"<devices>","icon":"mdi:devices","hide_state":true,
                "tap_action":{"action":"navigate","navigation_path":"other-devices"},"grid_options":{"rows":2,"columns":4}}""",
            rest[2],
        )
    }

    @Test fun theHeadingsFollowHowManyFloorsAndOtherAreasThereAre() {
        fun headings(areas: List<Area>, floors: List<Floor>, devices: Boolean): List<String?> {
            val reg = Registries(
                if (devices) mapOf("switch.plug" to Entity("switch.plug", deviceId = "plug")) else emptyMap(),
                mapOf("plug" to Device("plug")), areas, floors,
            )
            return sections(HomeOverviewStrategy.generate(strategy(), inputs(reg))).map { s ->
                cards(s).firstOrNull()?.takeIf { it.getString("type") == "heading" }?.getString("heading")
            }
        }
        val one = listOf(Floor("g", "Ground", level = 0))
        assertEquals("one floor: \"Areas\", not its name", listOf("<areas>"), headings(listOf(Area("k", "g")), one, devices = false))
        assertEquals("one floor and the devices: \"Devices\"", listOf("<areas>", "<devices>"), headings(listOf(Area("k", "g")), one, devices = true))
        assertEquals("no floor: \"Areas\"", listOf("<areas>"), headings(listOf(Area("k")), emptyList(), devices = false))
        assertEquals("no floor, no area, the devices: no heading", listOf<String?>(null), headings(emptyList(), emptyList(), devices = true))
        assertEquals("one floor and an area on none: the floor's name", listOf("Ground", "<other_areas>"),
            headings(listOf(Area("k", "g"), Area("x")), one, devices = false))
        assertEquals("nothing", emptyList<String?>(), headings(emptyList(), emptyList(), devices = false))
        assertEquals("two floors, one empty: the other's name (the count is of floors, not of their sections)", listOf("Ground"),
            headings(listOf(Area("k", "g")), one + Floor("e", "Empty"), devices = false))
    }

    @Test fun aFloorsDefaultIconIsItsLevels() {
        assertEquals(listOf("mdi:home-floor-0", "mdi:home-floor-1", "mdi:home-floor-2", "mdi:home-floor-3", "mdi:home-floor-negative-1", "mdi:home", "mdi:home"),
            listOf(0, 1, 2, 3, -1, 4, null).map(HomeOverviewStrategy::floorDefaultIcon))
        val r = Registries.of(AndroidJson(), AndroidJson(), emptyList(), listOf(
            AndroidJson().put("floor_id", "a").put("name", "Attic").put("level", 2).put("icon", JSONObject.NULL),
            AndroidJson().put("floor_id", "b").put("name", JSONObject.NULL).put("level", JSONObject.NULL).put("icon", ""),
        ))
        val a = r.floors.getValue("a")
        assertEquals("Attic" to 2, a.name to a.level)
        assertNull("no icon, not \"null\"", a.icon)
        val b = r.floors.getValue("b")
        assertEquals("", b.name)
        assertNull(b.level)
        assertNull("an empty icon is none", b.icon)
        // A level HA's `switch` matches no case for: its default icon, never another level's.
        val odd = Registries.of(AndroidJson(), AndroidJson(), emptyList(), listOf(
            AndroidJson().put("floor_id", "huge").put("level", 4294967296L), AndroidJson().put("floor_id", "half").put("level", 1.5),
        ))
        assertEquals(listOf("mdi:home", "mdi:home"), listOf("huge", "half").map { HomeOverviewStrategy.floorDefaultIcon(odd.floors.getValue(it).level) })
    }

    private val home = Registries(
        entities = listOf(Entity("light.a"), Entity("light.b"), Entity("light.hidden", hidden = true), Entity("camera.door"), Entity("light.c")).associateBy { it.entityId },
        devices = emptyMap(), areas = emptyList(), floors = emptyList(),
    )

    @Test fun theFavoritesAreThePinnedThenThePredictedCommonControlsThatFit() {
        val view = HomeOverviewStrategy.generate(
            strategy("favorite_entities" to JSONArray().put("light.b").put("light.gone")),
            inputs(home, prediction = Prediction.Entities(listOf("light.b", "light.hidden", "light.nope", "camera.door", "light.a", "light.c"))),
        )
        val fav = sections(view).single()
        assertEquals(3, fav.getInt("column_span"))
        assertEquals("grid", fav.getString("type"))
        val c = cards(fav)
        assertJson(
            """{"type":"heading","heading":"<favorites>","heading_style":"title","visibility":[{"condition":"view_columns","min":2}],
                "grid_options":{"rows":"auto"}}""",
            c[0],
        )
        // Pinned first; then the predictions with a state, not hidden and not pinned, as many as fit 8 slots (a camera is 2).
        assertEquals(listOf("light.b", "camera.door", "light.a", "light.c"), c.drop(1).map { it.getString("entity") })
        assertJson("""{"type":"tile","entity":"light.b","state_content":["state","area_name"],"show_entity_picture":true}""", c[1])
        assertJson("""{"type":"picture-entity","entity":"camera.door","show_name":false,"show_state":false,"grid_options":{"columns":6,"rows":2}}""", c[2])
    }

    @Test fun thePredictionsFillOnlyTheFreeSlots() {
        val many = Registries((1..12).map { Entity("light.l$it") }.associateBy { it.entityId } + mapOf("camera.a" to Entity("camera.a")),
            emptyMap(), emptyList(), emptyList())
        val pinned = JSONArray().apply { (1..7).forEach { put("light.l$it") } }
        val c = cards(sections(HomeOverviewStrategy.generate(strategy("favorite_entities" to pinned),
            inputs(many, prediction = Prediction.Entities(listOf("camera.a", "light.l8", "light.l9"))))).single())
        assertEquals("one slot left: the camera doesn't fit, the next light does", (1..8).map { "light.l$it" }, c.drop(1).map { it.getString("entity") })
        // More pinned than 8: the limit grows to them, and nothing is predicted.
        val all = JSONArray().apply { (1..10).forEach { put("light.l$it") } }
        val d = cards(sections(HomeOverviewStrategy.generate(strategy("favorite_entities" to all),
            inputs(many, prediction = Prediction.Entities(listOf("light.l11"))))).single())
        assertEquals((1..10).map { "light.l$it" }, d.drop(1).map { it.getString("entity") })
    }

    @Test fun withoutPredictionsTheFavoritesAloneOrNoSection() {
        val pinned = strategy("favorite_entities" to JSONArray().put("light.a"))
        assertEquals("predictions not loaded: the pinned", listOf("light.a"),
            cards(sections(HomeOverviewStrategy.generate(pinned, inputs(home, loaded = false, prediction = null))).single()).drop(1).map { it.getString("entity") })
        assertTrue("predictions not loaded, nothing pinned: no section (hide_empty)",
            sections(HomeOverviewStrategy.generate(strategy(), inputs(home, loaded = false, prediction = null))).isEmpty())
        assertTrue("nothing predicted: no section",
            sections(HomeOverviewStrategy.generate(strategy(), inputs(home, prediction = Prediction.Entities(listOf("light.gone"))))).isEmpty())
        val failed = sections(HomeOverviewStrategy.generate(strategy(), inputs(home, prediction = Prediction.Failed))).single()
        assertJson(
            """{"cards":[{"type":"markdown","content":"Error loading the section strategy:\n> [object Object]"}],"column_span":3}""",
            failed,
        )
    }

    @Test fun pinnedFavoritesFillingTheLimitNeverAskForThePrediction() {
        val many = Registries((1..10).map { Entity("light.l$it") }.associateBy { it.entityId }, emptyMap(), emptyList(), emptyList())
        val pinned = JSONArray().apply { (1..10).forEach { put("light.l$it") } }
        val c = cards(sections(HomeOverviewStrategy.generate(strategy("favorite_entities" to pinned), inputs(many, prediction = Prediction.Failed))).single())
        assertEquals("the pinned, no error section", (1..10).map { "light.l$it" }, c.drop(1).map { it.getString("entity") })
        assertEquals("<favorites>", c[0].getString("heading"))
    }

    @Test fun favoritesThatArentAListAreHAsErrorNotNoFavorites() {
        for (bad in listOf("light.a", 5, true, JSONObject())) {
            try {
                HomeOverviewStrategy.generate(strategy("favorite_entities" to bad), inputs(home))
                throw AssertionError("no error for $bad")
            } catch (_: HomeOverviewStrategy.ConfigError) {
            }
        }
        // A falsy value is none, as `|| []` makes it.
        for (none in listOf("", 0, false, null)) HomeOverviewStrategy.generate(strategy("favorite_entities" to none), inputs(home))
    }

    @Test fun withTheSuggestionsHiddenTheFavoritesAlone() {
        val view = HomeOverviewStrategy.generate(
            strategy("hide_suggested_entities" to true, "favorite_entities" to JSONArray().put("camera.door").put("light.gone").put("light.a")),
            inputs(home, prediction = Prediction.Entities(listOf("light.c"))),
        )
        val c = cards(sections(view).single())
        assertEquals("<favorites>", c[0].getString("heading"))
        assertEquals(listOf("picture-entity", "tile"), c.drop(1).map { it.getString("type") })
        assertTrue("none pinned: no section", sections(HomeOverviewStrategy.generate(strategy("hide_suggested_entities" to true), inputs(home))).isEmpty())
        assertFalse(HomeOverviewStrategy.asksForPrediction(strategy("hide_suggested_entities" to true), predictionsLoaded = true))
        assertTrue(HomeOverviewStrategy.asksForPrediction(strategy("hide_suggested_entities" to JSONObject.NULL), predictionsLoaded = true))
        assertFalse(HomeOverviewStrategy.asksForPrediction(strategy(), predictionsLoaded = false))
    }

    @Test fun theWelcomeHeaderGreetsTheUserUnlessHidden() {
        val pinned = JSONArray().put("light.a")
        val view = HomeOverviewStrategy.generate(strategy("hide_welcome_message" to JSONObject.NULL, "favorite_entities" to pinned), inputs(home))
        assertEquals("sections", view.getString("type"))
        assertEquals(3, view.getInt("max_columns"))
        assertJson(
            """{"layout":"responsive","card":{"type":"markdown","text_only":true,"content":"## <welcome_user{user={{ user }}}>"}}""",
            view.getJSONObject("header"),
        )
        assertFalse(HomeOverviewStrategy.generate(strategy("hide_welcome_message" to true, "favorite_entities" to pinned), inputs(home)).has("header"))
    }
}
