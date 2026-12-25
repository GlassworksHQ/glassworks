/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import dev.glassworks.pocket.HomeFacts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a home's Home Assistant says of itself, in one connection. `cloud/status` isn't there without the cloud integration. */
class HaGatewayClientFactsTest {
    /** Answers [results] by type, and "unknown command" to the rest, as Home Assistant does. */
    private fun ask(vararg results: Pair<String, String>): HomeFacts? {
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
                    out += if (type == "auth") """{"type":"auth_ok"}""" else JSONObject().put("id", m.getInt("id")).put("type", "result").put("success", type in by)
                        .put("result", by[type]?.let(::JSONObject)).toString()
                }
                override fun receive(): String? = out.removeFirstOrNull()
                override fun close() {}
            }
        }.homeFacts("http://homeassistant.local:8123", "TOKEN")
    }

    private val config = "get_config" to """{"location_name":"Harbour House","external_url":null,"internal_url":"http://homeassistant.local:8123"}"""

    @Test fun nameAndAddresses() {
        val cloud = "cloud/status" to """{"logged_in":true,"remote_domain":"made-up.ui.nabu.casa","prefs":{"remote_enabled":true}}"""
        assertEquals(HomeFacts("Harbour House", null, "http://homeassistant.local:8123", "https://made-up.ui.nabu.casa"), ask(config, cloud))
    }

    @Test fun withoutTheCloudIntegration() = assertEquals(HomeFacts("Harbour House", null, "http://homeassistant.local:8123", null), ask(config))

    @Test fun noAnswerIsNull() = assertNull(ask())
}
