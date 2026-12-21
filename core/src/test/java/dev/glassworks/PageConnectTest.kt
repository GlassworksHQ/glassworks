/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import dev.glassworks.engine.PagePort
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A page that connects after the app started (#3383): Full screen off, the app restarted, and the page gets the app's
 * settings with its greeting. The app sends a `config` otherwise only when a setting changes, so a Vitro page, which
 * doesn't ask for it as content.js does, kept its defaults and hid the sidebar again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PageConnectTest {
    private class Port : PagePort {
        override val url: String? = "http://192.0.2.10:8123/lovelace/0"
        override val topLevel = true
        val posted = ArrayList<JSONObject>()
        override fun post(message: JSONObject) { posted += message }
    }

    @Test fun aPageThatConnectsGetsTheAppsSettingsWithItsState() {
        val port = Port()
        val state = JSONObject().put("presence", true)
        val config = JSONObject().put("hideHeader", false).put("hideSidebar", false).put("pageStorage", true)
        PageConnect.greet(port, state, config)
        assertEquals(listOf("state", "config"), port.posted.map { it.getString("type") })
        val sent = port.posted.single { it.getString("type") == "config" }.getJSONObject("config")
        assertEquals(false, sent.getBoolean("hideSidebar"))
        assertEquals(false, sent.getBoolean("hideHeader"))
        assertEquals(true, sent.getBoolean("pageStorage"))
        assertEquals(true, port.posted.single { it.getString("type") == "state" }.getJSONObject("state").getBoolean("presence"))
    }
}
