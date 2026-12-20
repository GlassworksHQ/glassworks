/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A shard's peer values (#2289): only sensor states that start with its prefix leave the call, nothing else of HA's. */
class HaGatewayClientPeersTest {
    private class FakeHa(val states: JSONArray, val ok: Boolean = true, val registry: JSONArray? = null) {
        fun socket(): HaSocket = object : HaSocket {
            val out = ArrayDeque<String>(listOf(JSONObject().put("type", "auth_required").toString()))
            override fun send(text: String) {
                val m = JSONObject(text)
                when (m.optString("type")) {
                    "auth" -> out += JSONObject().put("type", if (m.optString("access_token") == "TOKEN") "auth_ok" else "auth_invalid").toString()
                    "get_states" -> out += JSONObject().put("id", m.getInt("id")).put("type", "result").put("success", ok)
                        .put("result", states).toString()
                    "config/entity_registry/list_for_display" -> out += JSONObject().put("id", m.getInt("id")).put("type", "result")
                        .put("success", registry != null)
                        .put("result", JSONObject().put("entities", registry ?: JSONArray())).toString()
                }
            }
            override fun receive(): String? = out.removeFirstOrNull()
            override fun close() {}
        }
    }

    private fun state(id: String, state: String) = JSONObject().put("entity_id", id).put("state", state)
        .put("attributes", JSONObject().put("friendly_name", "Kitchen Intercom peer"))

    private fun ask(ha: FakeHa, token: String = "TOKEN") = HaGatewayClient(HaTokenClient(object : HttpPoster {
        override fun postForm(url: String, body: String) = error("not used")
        override fun get(url: String, maxBytes: Int) = error("not used")
    })) { ha.socket() }.peerStates("http://homeassistant.local:8123", token, "intercom-peer/")

    private fun platform(vararg pairs: Pair<String, String>) = JSONArray().apply {
        for ((id, pl) in pairs) put(JSONObject().put("ei", id).put("pl", pl))
    }

    @Test fun onlyTheShardsOwnPrefixOnEsphomeSensors() {
        val ha = FakeHa(registry = platform(
            "sensor.kitchen_intercom_peer" to "esphome", "sensor.hall_intercom_peer" to "esphome",
            "sensor.outside_temperature" to "met", "input_text.note" to "input_text", "sensor.photos_peer" to "esphome",
            "sensor.mqtt_impostor" to "mqtt",
        ), states = JSONArray()
            .put(state("sensor.kitchen_intercom_peer", "intercom-peer/v1 a1b2 Kitchen 192.0.2.21 5060 fp"))
            .put(state("sensor.hall_intercom_peer", "intercom-peer/v1 c3d4 Hall 192.0.2.22 5060 fp"))
            .put(state("sensor.outside_temperature", "7.5"))
            .put(state("input_text.note", "intercom-peer/v1 not a sensor"))
            .put(state("sensor.photos_peer", "photos-peer/v1 another shard's"))
            .put(state("sensor.mqtt_impostor", "intercom-peer/v1 e5f6 Impostor 192.0.2.66 5060 fp")))
        assertEquals(
            listOf("intercom-peer/v1 a1b2 Kitchen 192.0.2.21 5060 fp", "intercom-peer/v1 c3d4 Hall 192.0.2.22 5060 fp"),
            ask(ha),
        )
    }

    @Test fun noAnswerIsNull() {
        assertNull(ask(FakeHa(JSONArray(), ok = false, registry = JSONArray())))
        assertNull(ask(FakeHa(JSONArray(), registry = JSONArray()), token = "REFUSED"))
    }

    @Test fun noRegistryMeansNothingRatherThanTrustingTheStatesAlone() {
        val ha = FakeHa(JSONArray().put(state("sensor.kitchen_intercom_peer", "intercom-peer/v1 a1b2 Kitchen 192.0.2.21 5060 fp")), registry = null)
        assertNull(ask(ha))
    }
}
