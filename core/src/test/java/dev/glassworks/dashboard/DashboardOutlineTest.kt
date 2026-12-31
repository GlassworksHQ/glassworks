/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package dev.glassworks.dashboard

import dev.glassworks.dashboard.DashboardOutline.About
import dev.glassworks.dashboard.DashboardOutline.Form
import dev.glassworks.dashboard.DashboardOutline.Kind
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Setup's picture of a dashboard follows what its opening view has, and shows nothing that may be hidden. */
@RunWith(RobolectricTestRunner::class)
class DashboardOutlineTest {
    private fun of(json: String, viewer: Viewer = Viewer()) = DashboardOutline.of(JSONObject(json), viewer)
    private fun kinds(o: DashboardOutline?) = o?.groups?.map { g -> g.items.map { it.kind } }
    private fun cards(vararg more: String) = """{"views":[{"cards":[{"type":"tile","entity":"light.a"},{"type":"tile","entity":"light.b"},${more.joinToString(",")}]}]}"""
    /** How many of [card] show, next to two that always do. */
    private fun shown(card: String, viewer: Viewer = Viewer()) = of(cards(card), viewer)!!.items.size - 2

    @Test fun aSectionsViewKeepsItsHeadingsNamesAndHalves() {
        val o = of("""{"views":[{"subview":true,"cards":[]},{"type":"sections","max_columns":3,"sections":[{"column_span":2,"cards":[
            {"type":"heading","heading":"Living room"},
            {"type":"tile","entity":"light.reading_lamp"},
            {"type":"tile","entity":"lock.front","name":"Front door","grid_options":{"columns":"full"}},
            {"type":"history-graph","entities":["sensor.a"]},
            {"type":"entities","title":"More","entities":["switch.fan",{"entity":"light.x","name":"Lamp"},{"type":"divider"}]}]},{"cards":[]}]}]}""")!!
        assertEquals(listOf(Kind.HEADING, Kind.TILE, Kind.TILE, Kind.GRAPH, Kind.LIST), o.items.map { it.kind })
        assertEquals(listOf("Living room", "Reading lamp", "Front door"), o.items.take(3).map { it.name })
        assertEquals(listOf(6, DashboardOutline.FULL), o.items.subList(1, 3).map { it.columns })
        assertEquals(About.LOCK, o.items[2].about)
        assertEquals(listOf("Fan", "Lamp"), o.items[4].rows)
        assertEquals("a subview is no view of its own", 1, o.views)
        assertEquals("an empty section takes no room", listOf(2), o.groups.map { it.span })
        assertEquals(Form.SECTIONS to 3, o.form to o.most)
    }

    @Test fun eachCardOfAMasonryViewStandsAloneAndStacksStayTogether() {
        val o = of("""{"views":[{"cards":[{"type":"weather-forecast"},{"type":"thermostat"},{"type":"media-control"},{"type":"area","area":"living_room"},{"type":"custom:clock-weather-card"},{"type":"clock"},
            {"type":"vertical-stack","cards":[{"type":"horizontal-stack","cards":[{"type":"button","entity":"light.a"},{"type":"custom:mushroom-cover-card","entity":"cover.b"}]},{"type":"custom:mini-graph-card"}]}]}]}""")!!
        assertEquals(Form.MASONRY, o.form)
        assertEquals(listOf(listOf(Kind.WEATHER), listOf(Kind.DIAL), listOf(Kind.MEDIA), listOf(Kind.PICTURE), listOf(Kind.WEATHER), listOf(Kind.TEXT), listOf(Kind.TILE, Kind.TILE, Kind.GRAPH)), kinds(o))
        assertEquals("Living room", o.items[3].name)
        assertEquals(listOf(6, 6, DashboardOutline.FULL), o.groups.last().items.map { it.columns })
        assertEquals(listOf(About.LIGHT, About.COVER), o.groups.last().items.take(2).map { it.about })
    }

    @Test fun aPanelAndASidebarViewKeepTheirShape() {
        assertEquals(Form.PANEL to 1, of("""{"views":[{"type":"panel","cards":[{"type":"map"},{"type":"tile"}]}]}""")!!.let { it.form to it.items.size })
        val beside = of("""{"views":[{"type":"sidebar","cards":[{"type":"tile"},{"type":"gauge","view_layout":{"position":"sidebar"}},{"type":"map"}]}]}""")!!
        assertEquals(Form.SIDEBAR, beside.form)
        assertEquals(listOf(listOf(Kind.TILE, Kind.PICTURE), listOf(Kind.DIAL)), kinds(beside))
    }

    @Test fun aHiddenViewIsNeverTheOpeningOne() {
        val config = """{"views":[
            {"visible":false,"cards":[{"type":"picture"}]},
            {"visible":[{"user":"first"}],"cards":[{"type":"thermostat"}]},
            {"visible":[{"user":"second"}],"cards":[{"type":"history-graph"}]}]}"""
        assertNull(of(config))
        assertNull(of(config, Viewer("other")))
        assertEquals(listOf(Kind.DIAL), of(config, Viewer("first"))!!.items.map { it.kind })
        assertEquals("and doesn't count", 1, of(config, Viewer("second"))!!.views)
        assertEquals(1, of("""{"views":[{"visible":true,"cards":[{"type":"tile"}]}]}""")!!.items.size)
    }

    @Test fun aCardForSomebodyElseIsLeftOut() {
        fun card(condition: String) = """{"type":"tile","visibility":[$condition]}"""
        val mine = """{"condition":"user","users":["alex"]}"""
        val alex = Viewer("alex")
        assertEquals(listOf(1, 0, 0), listOf(alex, Viewer("sam"), Viewer()).map { shown(card(mine), it) })
        assertEquals(0, shown(card("""{"condition":"not","conditions":[$mine]}"""), alex))
        assertEquals(1, shown(card("""{"condition":"not","conditions":[$mine]}"""), Viewer("sam")))
        assertEquals("a conditional card's own conditions", listOf(1, 0), listOf("alex", "sam").map { shown("""{"type":"conditional","conditions":[$mine],"card":{"type":"tile"}}""", Viewer(it)) })
        assertEquals("inside a stack too", 1, shown("""{"type":"vertical-stack","cards":[{"type":"tile"},${card(mine)}]}""", Viewer("sam")))
        val rows = of(cards("""{"type":"entities","entities":["light.x",{"entity":"lock.safe","visibility":[$mine]}]}"""), Viewer("sam"))!!.items.last().rows
        assertEquals(listOf("X"), rows)
    }

    @Test fun whatHangsOnAStateIsLeftOutAsNoStateIsRead() {
        val state = """{"condition":"state","entity":"lock.front","state":"unlocked"}"""
        val mine = """{"condition":"user","users":["alex"]}"""
        val alex = Viewer("alex")
        fun card(condition: String) = """{"type":"tile","visibility":[$condition]}"""
        for (c in listOf(state, """{"entity":"lock.front","state":"unlocked"}""", """{"condition":"numeric_state","entity":"sensor.a","above":1}""", """{"condition":"not","conditions":[$state]}""",
            """{"condition":"made-up"}""", """{"condition":"and","conditions":[$mine,$state]}""", "$mine,$state")) assertEquals(c, 0, shown(card(c), alex))
        assertEquals("either is enough", 1, shown(card("""{"condition":"or","conditions":[$state,$mine]}"""), alex))
        assertEquals("one by itself is as good as a list", listOf(0, 0, 0), listOf("and", "or", "not").map { shown(card("""{"condition":"$it","conditions":$state}"""), alex) })
        assertEquals(listOf(1, 1, 0), listOf("and", "or", "not").map { shown(card("""{"condition":"$it","conditions":$mine}"""), alex) })
        assertEquals("a group without any holds", listOf(1, 1, 1), listOf("and", "or", "not").map { shown(card("""{"condition":"$it"}"""), alex) })
        assertEquals(0, shown(card("""{"condition":"and","conditions":"{{ true }}"}"""), alex))
        assertEquals("no list of conditions", 0, shown("""{"type":"tile","visibility":"{{ true }}"}""", alex))
    }

    @Test fun aCardForOtherScreensIsLeftOut() {
        fun at(query: String, w: Int, h: Int) = shown("""{"type":"tile","visibility":[{"condition":"screen","media_query":"$query"}]}""", Viewer(null, w, h))
        assertEquals(listOf(0, 1), listOf(at("(max-width: 767px)", 960, 480), at("(max-width: 767px)", 400, 800)))
        assertEquals(1, at("(min-width: 768px) and (max-width: 1023px)", 960, 480))
        assertEquals(1, at("(max-width: 500px), (orientation: landscape)", 960, 480))
        assertEquals("nobody can tell", listOf(0, 0), listOf(at("(hover: none)", 960, 480), at("(min-width: 1px)", 0, 0)))
    }

    /** Matching one takes the square of its length. */
    @Test(timeout = 20_000) fun anEndlessQueryIsNotRead() =
        assertEquals(0, shown("""{"type":"tile","visibility":[{"condition":"screen","media_query":"(a:${" ".repeat(400_000)}"}]}""", Viewer(null, 960, 480)))

    @Test fun anOlderCardsColumnsMayBeADecimal() {
        fun columns(n: String) = of("""{"views":[{"sections":[{"cards":[{"type":"map","layout_options":{"grid_columns":$n}}]}]}]}""")!!.items.single().columns
        assertEquals(listOf(6, 6, 12, 12), listOf("2", "2.0", "4", "4.0").map(::columns))
    }

    /** Home Assistant gives a card 12 columns unless it or its kind says otherwise, however wide the section is. */
    @Test fun aWideSectionHasRoomForMoreBesideACard() {
        val o = of("""{"views":[{"sections":[{"column_span":2,"cards":[{"type":"heading","heading":"All"},{"type":"history-graph"},{"type":"entities","entities":["light.a"]},
            {"type":"markdown","grid_options":{"columns":18}},{"type":"tile"},{"type":"map","grid_options":{"columns":"full"}}]}]}]}""")!!
        assertEquals(listOf(DashboardOutline.FULL, 12, 12, 18, 6, DashboardOutline.FULL), o.items.map { it.columns })
    }

    /** Its entities come and go with their states, and it may not be there at all. */
    @Test fun aFilterOfEntitiesIsLeftOut() {
        val filter = """"type":"entity-filter","entities":["light.kitchen"],"state_filter":["on"]"""
        assertEquals(0, shown("{$filter}"))
        assertEquals(0, shown("""{$filter,"card":{"type":"glance","title":"On now"},"show_empty":false}"""))
        assertNull(of("""{"views":[{"cards":[{$filter}]}]}"""))
    }

    @Test fun readAgainItIsTheSame() {
        fun read(name: String) = of("""{"views":[{"cards":[{"type":"entities","entities":["light.a"]},{"type":"tile","name":"$name"}]}]}""")
        assertEquals(read("Lamp"), read("Lamp"))
        assertFalse(read("Lamp") == read("Fan"))
    }

    /** An empty page would say the dashboard is empty. */
    @Test fun aViewWithNextToNothingLeftIsNotDrawn() {
        val gone = """{"type":"tile","visibility":[{"condition":"state","entity":"light.a","state":"on"}]}"""
        assertNull(of("""{"views":[{"cards":[$gone,$gone]}]}"""))
        assertNull(of("""{"views":[{"cards":[$gone,{"type":"tile"}]}]}"""))
        assertNotNull(of("""{"views":[{"cards":[$gone,{"type":"tile"},{"type":"tile"}]}]}"""))
        assertNotNull("one card alone is a view", of("""{"views":[{"cards":[{"type":"map"}]}]}"""))
        val o = of("""{"views":[{"sections":[{"cards":[{"type":"heading","heading":"Doors"},$gone]},{"cards":[{"type":"heading","heading":"Lights"},{"type":"tile"},{"type":"tile"}]}]}]}""")!!
        assertEquals("a heading over nothing goes too", "Lights", o.items.first().name)
    }

    @Test fun nothingLongDeepOrTemplatedGetsThrough() {
        val tile = """{"type":"tile","entity":"light.a"}"""
        val many = of("""{"views":[{"sections":[${List(30) { """{"cards":[${List(300) { tile }.joinToString(",")}]}""" }.joinToString(",")}]}]}""")!!
        assertTrue(many.items.size <= DashboardOutline.MAX_ITEMS && many.groups.all { it.items.size <= DashboardOutline.MAX_IN_GROUP })
        assertTrue(many.groups.size > 1)
        var deep = JSONObject().put("type", "tile")
        repeat(200) { deep = JSONObject().put("type", "vertical-stack").put("cards", JSONArray().put(deep)) }
        assertNull(DashboardOutline.of(JSONObject().put("views", JSONArray().put(JSONObject().put("cards", JSONArray().put(deep))))))
        assertEquals("Outside", of("""{"views":[{"cards":[{"type":"tile","name":"{{ states('sensor.x') }}","entity":"sensor.outside"}]}]}""")!!.items.single().name)
        assertNull(of("""{"views":[{"cards":[]}]}"""))
        assertNull(of("""{"views":[]}"""))
    }

    @Test fun oneHomeAssistantMakesUpSaysNothingWrong() {
        assertNull(of("""{"strategy":{"type":"original-states"}}"""))
        assertNull(of("""{"views":[{"strategy":{"type":"area"}}]}"""))
        assertNull(of("""{"views":[{"sections":[{"strategy":{"type":"common-controls"}}]}]}"""))
        val blank = DashboardOutline.STAND_IN.items
        assertTrue(blank.all { it.name.isEmpty() && it.about == About.OTHER && it.kind in setOf(Kind.HEADING, Kind.BLANK) })
    }

    @Test fun homeIsItsRoomsFloorByFloor() {
        val areas = JSONArray("""[{"area_id":"a","name":"Kitchen","floor_id":"down"},{"area_id":"b","name":"Bedroom","floor_id":"up"},{"area_id":"c","name":"Hall","floor_id":"down"},{"area_id":"d","name":"Garden"},{"area_id":"e","name":"Lost","floor_id":"gone"}]""")
        val floors = JSONArray("""[{"floor_id":"down","name":"Ground floor"},{"floor_id":"up","name":"Upstairs"},{"floor_id":"attic","name":"Attic"}]""")
        val o = DashboardOutline.ofRooms(areas, floors)!!
        assertEquals(listOf(listOf("Ground floor", "Kitchen", "Hall"), listOf("Upstairs", "Bedroom"), listOf("", "Garden")), o.groups.map { g -> g.items.map { it.name } })
        assertEquals("one floor has no name on it", listOf("", "Garden"), DashboardOutline.ofRooms(JSONArray("""[{"area_id":"d","name":"Garden"}]"""), null)!!.items.map { it.name })
        assertNull(DashboardOutline.ofRooms(JSONArray(), floors))
        assertNull(DashboardOutline.ofRooms(null, null))
        assertFalse(o.items.any { it.kind !in setOf(Kind.HEADING, Kind.ROOM) })
    }
}
