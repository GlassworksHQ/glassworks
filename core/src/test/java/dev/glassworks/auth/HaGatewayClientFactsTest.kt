/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import dev.glassworks.pocket.HomeFacts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a home's Home Assistant says of itself, in one connection. `cloud/status` isn't there without the cloud integration. */
class HaGatewayClientFactsTest {
    /** Answers [results] by type, and "unknown command" to the rest, as Home Assistant does. */
    private fun ask(vararg results: Pair<String, String>): HomeFacts? = client(*results).homeFacts("http://homeassistant.local:8123", "TOKEN")

    private val asked = mutableListOf<String>()
    private fun client(vararg results: Pair<String, String>): HaGatewayClient {
        val by = results.toMap()
        return HaGatewayClient(HaTokenClient(object : HttpPoster {
            override fun postForm(url: String, body: String) = error("not used")
            override fun get(url: String, maxBytes: Int) = error("not used")
        })) {
            object : HaSocket {
                val out = ArrayDeque(listOf("""{"type":"auth_required"}"""))
                override fun send(text: String) {
                    val m = JSONObject(text)
                    val type = m.getString("type")
                    asked += text
                    out += if (type == "auth") """{"type":"auth_ok"}""" else JSONObject().put("id", m.getInt("id")).put("type", "result").put("success", type in by)
                        .put("result", by[type]?.let(::JSONObject)).toString()
                }
                override fun receive(): String? = out.removeFirstOrNull()
                override fun close() {}
            }
        }
    }

    private val config = "get_config" to """{"location_name":"Harbour House","external_url":null,"internal_url":"http://homeassistant.local:8123"}"""

    @Test fun nameAndAddresses() {
        val cloud = "cloud/status" to """{"logged_in":true,"remote_domain":"made-up.ui.nabu.casa","prefs":{"remote_enabled":true}}"""
        assertEquals(HomeFacts("Harbour House", null, "http://homeassistant.local:8123", "https://made-up.ui.nabu.casa"), ask(config, cloud))
    }

    @Test fun withoutTheCloudIntegration() = assertEquals(HomeFacts("Harbour House", null, "http://homeassistant.local:8123", null), ask(config))

    @Test fun noAnswerIsNull() = assertNull(ask())

    private val whole = "get_config" to """{"location_name":"Harbour House","latitude":52.5,"longitude":13.4,"time_zone":"Europe/Berlin","version":"2026.12.0","external_url":null}"""
    private fun proof(vararg results: Pair<String, String>) = client(*results).homeProof("http://homeassistant.local:8123", "TOKEN")

    @Test fun aLinkForHalfAMinuteAndWhatItLeadsTo() {
        val proof = proof(whole, "auth/sign_path" to """{"path":"/api/config?authSig=made-up"}""")!!
        assertEquals("/api/config?authSig=made-up", proof.path)
        assertEquals("Harbour House", proof.mark.name)
        assertFalse(proof.localOnly)
        val request = JSONObject(asked.last())
        assertEquals(listOf("auth/sign_path", "/api/config", 30), listOf(request.get("type"), request.get("path"), request.get("expires")))
        assertTrue(proof(whole.first to whole.second.replace(""","external_url":null""", ""), "auth/sign_path" to """{"path":"/api/config?authSig=made-up"}""")!!.localOnly)
    }

    @Test fun halfAnAnswerProvesNothing() {
        assertNull(proof(whole))
        assertNull(proof(config, "auth/sign_path" to """{"path":"/api/config?authSig=made-up"}"""))
        assertNull("a link to somewhere else", proof(whole, "auth/sign_path" to """{"path":"/api/states?authSig=made-up"}"""))
        assertNull(proof(whole, "auth/sign_path" to """{"path":"https://192.0.2.66/api/config?authSig=made-up"}"""))
    }
}
