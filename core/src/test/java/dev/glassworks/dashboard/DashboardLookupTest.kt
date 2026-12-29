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
            sent += if (type == "lovelace/config") message.getString("url_path") else type
            if (type == "auth") {
                reply = """{"type":"auth_ok"}"""
                return
            }
            val result = when (type) {
                "auth/current_user" -> user
                "get_panels" -> panels
                "lovelace/resources" -> resources
                "lovelace/config" -> if (message.getString("url_path") == "dash-room") {
                    JSONObject("""{"views":[{"visible":[{"user":"alex"}],"cards":[{"type":"thermostat"}]}]}""")
                } else null
                else -> error("unexpected request")
            }
            reply = JSONObject().put("type", "result").put("id", message.getInt("id"))
                .put("success", result != null).put("result", result).toString()
        }

        override fun receive(): String = reply.also { onReceive() }
        override fun close() = Unit
    }

    private fun check() {
        val gateway = HaGatewayClient(HaTokenClient(UrlConnectionPoster())) { url ->
            assertEquals("ws://homeassistant.local:8123/api/websocket", url)
            socket
        }
        gateway.checkDashboards(origin, "example", listOf("dash-admin", "dash-hidden", "dash-other", "dash-missing", "dash-room"),
            { current }, { path, count -> published[path] = count }) { id, scripts, config ->
            assertEquals("alex", id)
            assertEquals("/local/example.js", scripts.getJSONObject(0).getString("url"))
            assertEquals(1, config.getJSONArray("views").length())
            plan()
        }
    }

    @Test fun oneAuthenticatedSocketChecksOnlyAccessibleLovelacePanelsAndSkipsMissingConfigs() {
        check()
        assertEquals(listOf("auth", "auth/current_user", "get_panels", "lovelace/resources", "dash-missing", "dash-room"), sent)
        assertEquals(mapOf("dash-room" to DashboardCheck(0, listOf("d"))), published)
    }

    @Test fun missingResourcesDoNotBecomeAnEmptyList() {
        resources = null
        check()
        assertEquals(mapOf("dash-room" to DashboardCheck(null, listOf("d"))), published)
    }

    @Test fun anUncheckedViewCanStillHaveAnOutline() {
        plan = { null }
        check()
        assertEquals(mapOf("dash-room" to DashboardCheck(null, listOf("d"))), published)
    }

    @Test fun aFailedPlanDoesNotHideTheOutline() {
        plan = { error("unavailable") }
        check()
        assertEquals(mapOf("dash-room" to DashboardCheck(null, listOf("d"))), published)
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
}
