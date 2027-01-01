/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Panel setup's greeting reads user profile theme data alongside backend themes and never fails "Hi" if unavailable. */
class HaGatewayClientGreetingTest {
    private class FakeHa(
        val name: String = "Alex Example",
        val themes: JSONObject? = JSONObject("""{"default_theme":"default","themes":{}}"""),
        val userTheme: Any? = null,
        val userThemeOk: Boolean = true,
        val closeBeforeUserData: Boolean = false,
    ) {
        fun socket(): HaSocket = object : HaSocket {
            val out = ArrayDeque<String>(listOf(JSONObject().put("type", "auth_required").toString()))
            override fun send(text: String) {
                val m = JSONObject(text)
                val id = m.optInt("id", -1)
                when (m.optString("type")) {
                    "auth" -> out += JSONObject().put("type", "auth_ok").toString()
                    "auth/current_user" -> out += JSONObject().put("id", id).put("type", "result").put("success", true)
                        .put("result", JSONObject().put("name", name)).toString()
                    "frontend/get_themes" -> out += JSONObject().put("id", id).put("type", "result").put("success", themes != null)
                        .put("result", themes ?: JSONObject.NULL).toString()
                    "frontend/get_user_data" -> if (!closeBeforeUserData) {
                        out += JSONObject().put("id", id).put("type", "result").put("success", userThemeOk)
                            .put("result", JSONObject().put("value", userTheme ?: JSONObject.NULL)).toString()
                    }
                }
            }
            override fun receive(): String? = out.removeFirstOrNull()
            override fun close() {}
        }
    }

    private fun greet(ha: FakeHa) = HaGatewayClient(HaTokenClient(object : HttpPoster {
        override fun postForm(url: String, body: String) = error("not used")
        override fun get(url: String, maxBytes: Int) = error("not used")
    })) { ha.socket() }.greeting("http://192.0.2.10:8123", "made-up")

    @Test fun profileColorsAreReturnedEvenWhenBackendUsesDefaultTheme() {
        val gPrimaryOnly = greet(FakeHa(userTheme = JSONObject().put("primaryColor", "#2e9e5b")))!!
        assertEquals("Alex Example", gPrimaryOnly.name)
        assertEquals("#2e9e5b", gPrimaryOnly.primary)
        assertEquals("#ff9800", gPrimaryOnly.accent)
        assertFalse(gPrimaryOnly.accentChosen)

        val gBoth = greet(FakeHa(userTheme = JSONObject().put("primaryColor", "#2e9e5b").put("accentColor", "#7c3aed")))!!
        assertEquals("#2e9e5b", gBoth.primary)
        assertEquals("#7c3aed", gBoth.accent)
        assertTrue(gBoth.accentChosen)
    }

    @Test fun untouchedDefaultHomeKeepsNullColorsSoPanelSetupKeepsBrandGlow() {
        val g = greet(FakeHa())!!
        assertEquals("Alex Example", g.name)
        assertNull(g.primary)
        assertNull(g.accent)
    }

    @Test fun missingOrFailedUserDataNeverFailsTheGreeting() {
        val themes = JSONObject("""{"default_theme":"Sunset","themes":{"Sunset":{"primary-color":"#fbbf6b","accent-color":"#2dd4bf"}}}""")
        val gErr = greet(FakeHa(themes = themes, userThemeOk = false))!!
        assertEquals("Alex Example", gErr.name)
        assertEquals("#fbbf6b", gErr.primary)
        assertEquals("#2dd4bf", gErr.accent)
        assertTrue(gErr.accentChosen)

        val gClosed = greet(FakeHa(themes = themes, closeBeforeUserData = true))!!
        assertEquals("Alex Example", gClosed.name)
        assertEquals("#fbbf6b", gClosed.primary)
        assertEquals("#2dd4bf", gClosed.accent)
        assertTrue(gClosed.accentChosen)
    }
}
