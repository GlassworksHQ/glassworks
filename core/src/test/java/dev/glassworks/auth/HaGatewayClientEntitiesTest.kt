/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A shard entity picker's list (#2491): well-formed ids and their names, and nothing else of Home Assistant's states. */
class HaGatewayClientEntitiesTest {
    private class FakeHa(val states: JSONArray, val ok: Boolean = true) {
        val asked = ArrayList<String>()
        fun socket(): HaSocket = object : HaSocket {
            val out = ArrayDeque<String>(listOf(JSONObject().put("type", "auth_required").toString()))
            override fun send(text: String) {
                val m = JSONObject(text)
                asked += m.optString("type")
                when (m.optString("type")) {
                    "auth" -> out += JSONObject().put("type", if (m.optString("access_token") == "TOKEN") "auth_ok" else "auth_invalid").toString()
                    "get_states" -> out += JSONObject().put("id", m.getInt("id")).put("type", "result").put("success", ok)
                        .put("result", states).toString()
                }
            }
            override fun receive(): String? = out.removeFirstOrNull()
            override fun close() {}
        }
    }

    private fun ask(ha: FakeHa, token: String = "TOKEN") = HaGatewayClient(HaTokenClient(object : HttpPoster {
        override fun postForm(url: String, body: String) = error("not used")
        override fun get(url: String, maxBytes: Int) = error("not used")
    })) { ha.socket() }.entityNames("http://homeassistant.local:8123", token)

    private fun state(id: Any?, name: String? = null) = JSONObject().put("entity_id", id).put("state", "on")
        .put("attributes", JSONObject().apply { if (name != null) put("friendly_name", name) })

    @Test fun idsAndFriendlyNamesOnly() {
        val ha = FakeHa(JSONArray()
            .put(state("light.hallway", "Hallway"))
            .put(state("binary_sensor.hall_motion", "  Hall motion  "))
            .put(state("sensor.no_name"))
            .put(state("switch.blank", "   ")))
        assertEquals(listOf(
            "light.hallway" to "Hallway", "binary_sensor.hall_motion" to "Hall motion",
            "sensor.no_name" to "sensor.no_name", "switch.blank" to "switch.blank",
        ), ask(ha))
        assertEquals(listOf("auth", "get_states"), ha.asked)
    }

    @Test fun malformedIdsAreLeftOut() {
        val ha = FakeHa(JSONArray()
            .put(state("light.ok", "OK"))
            .put(state("nodot", "No dot")).put(state("Light.Upper", "Upper")).put(state("light.", "Empty object"))
            .put(state(".light", "Empty domain")).put(state("light.a.b", "Two dots")).put(state("light.with space", "Space"))
            .put(state(42, "Number")).put(JSONObject().put("state", "on")).put("not an object"))
        assertEquals(listOf("light.ok" to "OK"), ask(ha))
    }

    @Test fun aLongNameIsCut() {
        val ha = FakeHa(JSONArray().put(state("light.long", "x".repeat(500))))
        assertEquals(120, ask(ha)!!.single().second.length)
    }

    @Test fun noAnswerOrARefusedTokenIsNull() {
        assertNull(ask(FakeHa(JSONArray(), ok = false)))
        assertNull(ask(FakeHa(JSONArray().put(state("light.ok", "OK"))), token = "WRONG"))
    }
}
