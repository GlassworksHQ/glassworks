/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.theme.ProfileTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import org.json.JSONObject

/** Home Assistant's themes and the user's choice among them, on each connection and as they change. The socket's thread. */
internal class ThemeFeed(
    private val transport: HaWsTransport,
    private val shared: SharedSubscriptions,
    private val listener: HaDashboardClient.Listener,
    /** The connected release, which the themes carry. */
    private val haVersion: () -> String,
) {
    /** The themes, again on every `themes_updated`. */
    fun followCatalog() {
        readCatalog()
        transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", "themes_updated")) { readCatalog() }
    }

    private fun readCatalog() {
        transport.request(JSONObject().put("type", "frontend/get_themes")) { res ->
            if (res.optBoolean("success", false)) {
                listener.onThemes(ThemeCatalog.parse(res.optJSONObject("result"), haVersion()))
            }
        }
    }

    /** The theme the user picked in their profile. */
    fun followUser() {
        // data/theme.ts and themes-mixin.ts: a null value keeps the local choice. An empty object
        // returns to the server defaults. A late initial read must not overwrite a newer live choice.
        var liveTheme = false
        transport.request(JSONObject().put("type", "frontend/get_user_data").put("key", "theme")) { res ->
            if (!liveTheme && res.optBoolean("success")) {
                res.optJSONObject("result")?.optJSONObject("value")?.let { listener.onUserTheme(ProfileTheme.parse(it)) }
            }
        }
        shared.subscribeOnConnection(transport.generation, JSONObject().put("type", "frontend/subscribe_user_data").put("key", "theme")) { ev ->
            // Even a null event supersedes the initial read, while preserving the local choice.
            liveTheme = true
            ev.optJSONObject("value")?.let { listener.onUserTheme(ProfileTheme.parse(it)) }
        }
    }
}
