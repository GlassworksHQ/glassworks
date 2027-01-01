/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dashboard

import dev.glassworks.auth.HaGatewayClient
import dev.glassworks.auth.HaSocket
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.UrlConnectionPoster
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardLookupTest {
    private val origin = "http://homeassistant.local:8123"
    private val sent = mutableListOf<String>()
    private val published = mutableMapOf<String, DashboardCheck>()
    private var plan: () -> Int? = { 0 }
    private var current = true
    private var resources: JSONArray? = JSONArray("""[{"url":"/local/example.js"}]""")
    private var user = JSONObject("""{"id":"alex","is_admin":false}""")
    private var onReceive = {}
    private var now = 0L
    private val data = mutableMapOf<String, JSONObject>()
    private var primary = "#f59e5b"
    private val panels = JSONObject("""{
        "dash-admin":{"component_name":"lovelace","require_admin":true},
        "dash-missing":{"component_name":"lovelace"},
        "dash-other":{"component_name":"custom"},
        "dash-room":{"component_name":"lovelace"}
    }""")

    private val socket = object : HaSocket {
        var reply = """{"type":"auth_required"}"""
        override fun send(text: String) {
            val message = JSONObject(text)
            val type = message.getString("type")
            sent += if (type == "lovelace/config") message.optString("url_path") else message.optString("key").takeIf { it.isNotEmpty() }?.let { "$type $it" } ?: type
            if (type == "auth") {
                reply = """{"type":"auth_ok"}"""
                return
            }
            if (sent.last() == "dash-deep") {
                reply = """{"type":"result","id":${message.getInt("id")},"success":true,"result":{"views":${"[".repeat(100_000)}${"]".repeat(100_000)}}}"""
                return
            }
            val result = when (type) {
                "auth/current_user" -> user
                "get_panels" -> panels
                "lovelace/resources" -> resources
                "lovelace/config" -> if (message.getString("url_path") == "dash-room") {
                    JSONObject("""{"views":[{"visible":[{"user":"alex"}],"cards":[{"type":"thermostat"}]}]}""")
                } else null
                "frontend/get_user_data", "frontend/get_system_data" -> data[sent.last()]?.let { JSONObject().put("value", it) }
                "frontend/get_themes" -> JSONObject("""{"default_theme":"Sunset","themes":{"Sunset":{"primary-color":"$primary","modes":{"dark":{},"light":{"primary-background-color":"#fefefe"}}}}}""")
                "config/area_registry/list" -> JSONArray("""[{"area_id":"k","name":"Kitchen"}]""")
                "config/floor_registry/list" -> JSONArray()
                else -> error("unexpected request")
            }
            reply = JSONObject().put("type", "result").put("id", message.getInt("id"))
                .put("success", result != null).put("result", result).toString()
        }

        override fun receive(): String = reply.also { onReceive() }
        override fun close() = Unit
    }

    private fun check(paths: List<String> = listOf("dash-admin", "dash-hidden", "dash-other", "dash-missing", "dash-room")) {
        val gateway = HaGatewayClient(HaTokenClient(UrlConnectionPoster())) { url ->
            assertEquals("ws://homeassistant.local:8123/api/websocket", url)
            socket
        }
        gateway.checkDashboards(origin, "example", paths, HomeScreen(960, 480, night = false),
            { current }, { path, count -> published[path] = count }, { now }) { id, scripts, config ->
            assertEquals("alex", id)
            assertEquals("/local/example.js", scripts.getJSONObject(0).getString("url"))
            assertEquals(1, config.getJSONArray("views").length())
            plan()
        }
    }

    @Test fun oneAuthenticatedSocketChecksOnlyAccessibleLovelacePanelsAndSkipsMissingConfigs() {
        check()
        assertEquals(listOf("auth", "auth/current_user", "get_panels", "lovelace/resources", "dash-missing", "dash-room"), sent)
        assertEquals(0, onlyRoom())
    }

    @Test fun missingResourcesDoNotBecomeAnEmptyList() {
        resources = null
        check()
        assertEquals(null, onlyRoom())
    }

    @Test fun anUncheckedViewCanStillHaveAnOutline() {
        plan = { null }
        check()
        assertEquals(null, onlyRoom())
    }

    @Test fun aFailedPlanDoesNotHideTheOutline() {
        plan = { error("unavailable") }
        check()
        assertEquals(null, onlyRoom())
    }

    @Test fun missingUserStopsTheCheck() {
        user = JSONObject()
        check()
        assertEquals(listOf("auth", "auth/current_user"), sent)
        assertTrue(published.isEmpty())
    }

    @Test fun aChangedSignInWhileConnectingSendsNothing() {
        onReceive = { current = false }
        check()
        assertTrue(sent.isEmpty())
    }

    @Test fun aChangedSignInWhileReadingCannotPublish() {
        onReceive = { if (sent.lastOrNull() == "dash-room") current = false }
        check()
        assertEquals("dash-room", sent.last())
        assertTrue(published.isEmpty())
    }

    /** The one dashboard that was read has its picture; its count, which may be missing. */
    private fun onlyRoom(): Int? {
        assertEquals(setOf("dash-room"), published.keys)
        assertEquals(listOf(DashboardOutline.Kind.DIAL), published.getValue("dash-room").outline!!.items.map { it.kind })
        return published.getValue("dash-room").count
    }

    private val basics = listOf("auth", "auth/current_user", "get_panels", "frontend/get_themes", "frontend/get_user_data theme", "frontend/get_user_data core")

    @Test fun theOneSomebodyChoseIsReadFirstWithTheHomesColors() {
        data["frontend/get_user_data core"] = JSONObject().put("default_panel", "dash-room")
        panels.getJSONObject("dash-room").put("title", "Living room")
        check(listOf(CompatibilityChecks.DEFAULT))
        assertEquals(basics + listOf("dash-room", "lovelace/resources"), sent)
        val it = published.getValue(CompatibilityChecks.DEFAULT)
        assertEquals("Living room", it.home!!.title)
        assertEquals(listOf(0xFFF59E5B.toInt(), 0xFFFEFEFE.toInt()), listOf(it.home!!.look.primary, it.home!!.look.page))
        assertEquals(listOf(DashboardOutline.Kind.DIAL), it.outline!!.items.map { i -> i.kind })
    }

    @Test fun theOneThatOpensIsReadOnceAlsoWhereItStandsInTheList() {
        data["frontend/get_user_data core"] = JSONObject().put("default_panel", "dash-room")
        check(listOf(CompatibilityChecks.DEFAULT, "dash-room"))
        assertEquals(basics + listOf("dash-room", "lovelace/resources"), sent)
        assertEquals(published.getValue("dash-room").outline, published.getValue(CompatibilityChecks.DEFAULT).outline)
        assertEquals(0, published.getValue("dash-room").count)
    }

    /** Somebody's theme, or the dashboard that opens, may have anything in it. */
    @Test fun whatCannotBeReadTakesNothingElseAlong() {
        assertEquals("CSS takes a number that's too big for the biggest", 0xFFFF0000.toInt(), HomeLook.parse("rgb(99999999999,0,0)"))
        primary = "rgb(red,0,0)"
        data["frontend/get_user_data core"] = JSONObject().put("default_panel", "dash-deep")
        panels.put("dash-deep", JSONObject().put("component_name", "lovelace").put("title", "Deep"))
        check(listOf(CompatibilityChecks.DEFAULT, "dash-room"))
        assertEquals(setOf(CompatibilityChecks.DEFAULT, "dash-room"), published.keys)
        val it = published.getValue(CompatibilityChecks.DEFAULT)
        assertEquals("Deep" to "dash-deep", it.home!!.title to it.home!!.path)
        assertEquals("Home Assistant's own color", HomeLook.of(null, null, false).primary, it.home!!.look.primary)
        assertEquals("the theme's other colors", 0xFFFEFEFE.toInt(), it.home!!.look.page)
        assertEquals(DashboardOutline.STAND_IN, it.outline)
        val room = published.getValue("dash-room")
        assertEquals(listOf(DashboardOutline.Kind.DIAL) to 0, room.outline!!.items.map { i -> i.kind } to room.count)
    }

    @Test fun oneNobodyCanReadLeavesTheOnesAfterItTheirs() {
        panels.put("dash-deep", JSONObject().put("component_name", "lovelace"))
        check(listOf("dash-deep", "dash-room"))
        assertEquals(0, onlyRoom())
    }

    @Test fun onASlowConnectionTheOthersStillHaveTheirTime() {
        data["frontend/get_user_data core"] = JSONObject().put("default_panel", "dash-room")
        panels.put("dash-two", JSONObject().put("component_name", "lovelace"))
        onReceive = { now += 1_200_000_000L }
        check(listOf(CompatibilityChecks.DEFAULT, "dash-two", "dash-room"))
        assertEquals(setOf(CompatibilityChecks.DEFAULT, "dash-room"), published.keys)
        assertEquals("dash-two", sent.last())
    }

    @Test fun homeIsItsRoomsAndTheOtherDashboardsStillCome() {
        panels.put("home", JSONObject().put("component_name", "home"))
        check(listOf(CompatibilityChecks.DEFAULT, "dash-room"))
        assertEquals(setOf(CompatibilityChecks.DEFAULT, "dash-room"), published.keys)
        val it = published.getValue(CompatibilityChecks.DEFAULT)
        assertEquals("" to "home", it.home!!.title to it.home!!.path)
        assertEquals(listOf("", "Kitchen"), it.outline!!.items.map { i -> i.name })
        assertTrue(sent.none { "state" in it })
    }
}
