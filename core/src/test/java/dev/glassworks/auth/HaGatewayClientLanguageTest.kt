/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The HA user's profile language, as HA 2026.11's frontend reads it: `frontend/get_user_data` with key `language`
 * answers `{"value": {"language": "de", "number_format": ...}}`, or `{"value": null}` for a profile that saved none.
 */
class HaGatewayClientLanguageTest {
    private class FakeHa(val value: Any?, val ok: Boolean = true) {
        val sent = ArrayList<JSONObject>()
        fun socket(): HaSocket = object : HaSocket {
            val out = ArrayDeque<String>(listOf(JSONObject().put("type", "auth_required").toString()))
            override fun send(text: String) {
                val m = JSONObject(text).also { sent += it }
                when (m.optString("type")) {
                    "auth" -> out += JSONObject().put("type", if (m.optString("access_token") == "TOKEN") "auth_ok" else "auth_invalid").toString()
                    "frontend/get_user_data" -> out += JSONObject().put("id", m.getInt("id")).put("type", "result").put("success", ok)
                        .put("result", JSONObject().put("value", value ?: JSONObject.NULL)).toString()
                }
            }
            override fun receive(): String? = out.removeFirstOrNull()
            override fun close() {}
        }
    }

    private fun ask(ha: FakeHa, token: String = "TOKEN") = HaGatewayClient(HaTokenClient(object : HttpPoster {
        override fun postForm(url: String, body: String) = error("not used")
        override fun get(url: String, maxBytes: Int) = error("not used")
    })) { ha.socket() }.profileLanguage("http://homeassistant.local:8123", token)

    @Test fun theProfilesLanguage() {
        val ha = FakeHa(JSONObject().put("language", "pt-BR").put("number_format", "language"))
        assertEquals(HaGatewayClient.ProfileLanguage("pt-BR"), ask(ha))
        val call = ha.sent.single { it.optString("type") == "frontend/get_user_data" }
        assertEquals("language", call.getString("key"))
    }

    @Test fun aProfileWithNoneSavedIsNoTagNotNoAnswer() {
        assertEquals(HaGatewayClient.ProfileLanguage(null), ask(FakeHa(null)))
        assertEquals(HaGatewayClient.ProfileLanguage(null), ask(FakeHa(JSONObject().put("time_format", "24"))))
        assertEquals(HaGatewayClient.ProfileLanguage(null), ask(FakeHa(JSONObject().put("language", JSONObject.NULL))))
    }

    @Test fun noAnswerIsNull() {
        assertNull(ask(FakeHa(JSONObject().put("language", "de"), ok = false)))
        assertNull(ask(FakeHa(JSONObject().put("language", "de")), token = "REFUSED"))
    }
}
