/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import dev.glassworks.auth.HaSocket
import dev.glassworks.pocket.setup.DashboardOutline.About
import dev.glassworks.pocket.setup.DashboardOutline.Kind
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the setup asks Home Assistant for once someone is signed in, and what it makes of the answers. */
class HomeAccountTest {
    /** Answers each request by its type, as Home Assistant does. What isn't in [answers] is refused. */
    private class Ha(private val answers: Map<String, Any?>, private val auth: String = "auth_ok") : HaSocket {
        val asked = ArrayList<JSONObject>()
        private val out = ArrayDeque(listOf("""{"type":"auth_required"}"""))
        var closed = false
        override fun send(text: String) {
            val m = JSONObject(text)
            if (m.optString("type") == "auth") { out += """{"type":"$auth"}"""; return }
            asked += m
            val key = listOfNotNull(m.optString("type"), (m.opt("key") ?: m.opt("url_path"))?.takeIf { it != JSONObject.NULL }).joinToString(" ")
            out += """{"id":7000,"type":"event","event":{}}""" // something else in between
            val a = answers[key]
            out += JSONObject().put("id", m.getInt("id")).put("type", "result").put("success", a != null).put("result", a ?: JSONObject.NULL).toString()
        }
        override fun receive(): String? = out.removeFirstOrNull()
        override fun close() { closed = true }
    }

    private fun panel(title: String, admin: Boolean = false, kind: String = "lovelace", show: Boolean = true) =
        JSONObject().put("title", title).put("component_name", kind).put("require_admin", admin).put("show_in_sidebar", show)

    private val panels = JSONObject().put("lovelace", panel("states")).put("upstairs", panel("Upstairs")).put("attic", panel("Attic"))
        .put("garage", panel("Garage", admin = true)).put("secret", panel("Secret", show = false)).put("map", panel("map", kind = "map"))

    private fun answers(vararg more: Pair<String, Any?>) = mapOf(
        "auth/current_user" to JSONObject().put("name", "Alex Example").put("is_admin", false),
        "get_config" to JSONObject().put("location_name", "Maple Street"),
        "get_panels" to panels,
        "lovelace/config upstairs" to JSONObject("""{"views":[{"cards":[{"type":"light","entity":"light.bedside"}]},{"title":"Two"}]}"""),
    ) + more

    private fun ask(ha: Ha) = HomeAccount.ask("http://192.0.2.10:8123", "made-up", night = true) { ha }

    @Test fun theDefaultComesFirstAndTheRestByName() {
        val ha = Ha(answers())
        val a = ask(ha)!!
        assertEquals("Alex", a.firstName)
        assertEquals("Maple Street", a.homeName)
        assertEquals(listOf(null, "attic", "upstairs"), a.dashboards.map { it.path })
        assertEquals(listOf(true, false, false), a.dashboards.map { it.default })
        assertEquals("Home Assistant's own name for it is a word of its translations", listOf("", "Attic", "Upstairs"), a.dashboards.map { it.title })
        assertSame("no config to read: made up as it goes", DashboardOutline.GENERIC, a.dashboards[0].outline)
        assertEquals(2, a.dashboards[2].outline.views)
        assertTrue(ha.closed)
        assertFalse("states are never asked for", ha.asked.any { "state" in it.getString("type") })
    }

    @Test fun aDefaultSomeoneChoseIsNotThereTwice() {
        val a = ask(Ha(answers("frontend/get_user_data core" to JSONObject().put("value", JSONObject().put("default_panel", "upstairs")))))!!
        assertEquals("by its own path: the bare address is the Overview to Vitro", listOf("upstairs", "attic"), a.dashboards.map { it.path })
        assertEquals("Upstairs", a.dashboards[0].title)
    }

    @Test fun homeAssistantsOwnHomeOpensWhereNobodyChose() {
        val own = JSONObject(panels.toString()).put("home", panel("home", kind = "home"))
        fun paths(p: JSONObject) = ask(Ha(answers("get_panels" to p)))!!.dashboards.map { it.path to it.at }
        assertEquals(listOf(null to "home", "attic" to "attic", "upstairs" to "upstairs"), paths(own))
        own.getJSONObject("lovelace").put("config", JSONObject().put("mode", "storage"))
        assertEquals("the Overview is one more once it's someone's own", listOf(null to "home", "lovelace" to "lovelace"), paths(own).take(2))
    }

    @Test fun anAdministratorSeesTheirsToo() {
        val a = ask(Ha(answers("auth/current_user" to JSONObject().put("name", "Alex").put("is_admin", true))))!!
        assertTrue("garage" in a.dashboards.map { it.path })
    }

    @Test fun aHomeAssistantThatSaysLittleStillOpens() {
        val a = ask(Ha(mapOf("auth/current_user" to JSONObject())))!!
        assertEquals("", a.firstName)
        assertEquals(1, a.dashboards.size)
        assertNull(ask(Ha(answers(), auth = "auth_invalid")))
        assertNull(HomeAccount.ask("http://192.0.2.10:8123", "made-up", night = true) { throw java.io.IOException("gone") })
    }

    // ---- its colors

    @Test fun theThemeSomeoneChoseGivesTheGlow() {
        val themes = JSONObject("""{"default_theme":"default","themes":{"Sunset":{"primary-color":"#f59e5b","accent-color":"var(--my-teal)","my-teal":"rgb(45, 212, 191)",
            "modes":{"dark":{"primary-background-color":"#101010"},"light":{"primary-background-color":"#fefefe"}}},
            "Plain":{"primary-color":"#123456"},"Night":{"modes":{"dark":{}}}}}""")
        val look = HomeLook.of(themes, JSONObject().put("theme", "Sunset"), night = true)
        assertEquals(0xFFF59E5B.toInt(), look.primary)
        assertEquals(0xFF2DD4BF.toInt(), look.accent)
        assertEquals(0xFF101010.toInt(), look.page)
        assertEquals("their own choice over the phone's", 0xFFFEFEFE.toInt(), HomeLook.of(themes, JSONObject().put("theme", "Sunset").put("dark", false), night = true).page)
        fun dark(theme: String, wants: Boolean) = HomeLook.of(themes, JSONObject().put("theme", theme).put("dark", wants), night = wants).dark
        assertEquals("a theme with no modes is light, one with one is in it", listOf(false, true), listOf(dark("Plain", true), dark("Night", false)))
        assertEquals("a loop ends", HomeLook.of(null, null, true).primary, HomeLook.of(JSONObject("""{"default_theme":"L","themes":{"L":{"primary-color":"var(--primary-color)"}}}"""), null, true).primary)
        assertNull("no picture is read as a color", HomeLook.parse("url(/local/me.jpg)"))
    }

    // ---- the picture of a dashboard

    private fun outline(json: String) = DashboardOutline.of(JSONObject(json))

    @Test fun aSectionsViewKeepsItsHeadingsNamesAndHalves() {
        val o = outline("""{"views":[{"subview":true,"cards":[]},{"type":"sections","sections":[{"cards":[
            {"type":"heading","heading":"Living room"},
            {"type":"tile","entity":"light.reading_lamp"},
            {"type":"tile","entity":"lock.front","name":"Front door","grid_options":{"columns":"full"}},
            {"type":"history-graph","entities":["sensor.a"]},
            {"type":"entities","title":"More","entities":["switch.fan",{"entity":"light.x","name":"Lamp"},{"type":"divider"}]}]}]}]}""")
        assertEquals(listOf(Kind.HEADING, Kind.TILE, Kind.TILE, Kind.GRAPH, Kind.LIST), o.items.map { it.kind })
        assertEquals(listOf("Living room", "Reading lamp", "Front door"), o.items.take(3).map { it.name })
        assertFalse(o.items[1].wide)
        assertTrue(o.items[2].wide)
        assertEquals(About.LOCK, o.items[2].about)
        assertEquals(listOf("Fan", "Lamp"), o.items[4].rows)
        assertEquals("a subview is no view of its own", 1, o.views)
    }

    @Test fun stacksAreOpenedUp() {
        val o = outline("""{"views":[{"cards":[{"type":"vertical-stack","cards":[{"type":"horizontal-stack","cards":[
            {"type":"button","entity":"light.a"},{"type":"custom:mushroom-cover-card","entity":"cover.b"}]},{"type":"conditional","card":{"type":"thermostat","entity":"climate.c"}}]}]}]}""")
        assertEquals(listOf(false, false, true), o.items.map { it.wide })
        assertEquals(listOf(About.LIGHT, About.COVER, About.CLIMATE), o.items.map { it.about })
    }

    @Test fun nothingLongDeepOrTemplatedGetsThrough() {
        val many = JSONArray().apply { repeat(500) { put(JSONObject().put("type", "tile").put("entity", "light.l$it")) } }
        assertEquals(DashboardOutline.MAX_ITEMS, DashboardOutline.of(JSONObject().put("views", JSONArray().put(JSONObject().put("cards", many)))).items.size)
        var deep = JSONObject().put("type", "tile")
        repeat(300) { deep = JSONObject().put("type", "vertical-stack").put("cards", JSONArray().put(deep)) }
        assertSame(DashboardOutline.GENERIC, DashboardOutline.of(JSONObject().put("views", JSONArray().put(JSONObject().put("cards", JSONArray().put(deep))))))
        val o = outline("""{"views":[{"cards":[{"type":"tile","name":"{{ states('sensor.x') }}","entity":"sensor.outside"}]}]}""")
        assertEquals("Outside", o.items.single().name)
        assertSame(DashboardOutline.GENERIC, outline("""{"strategy":{"type":"home"}}"""))
    }
}
