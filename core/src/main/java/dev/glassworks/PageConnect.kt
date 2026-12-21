/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import dev.glassworks.engine.PagePort
import org.json.JSONObject

/** What the app tells a page as it connects ([MainActivity]'s page host, [dev.glassworks.engine.PageHost.onConnect]). */
internal object PageConnect {
    /**
     * [port]'s greeting: the app's current [state] (presence, light, screen, voice) and its settings, [config] (Full
     * screen's header and sidebar, whether to copy HA's storage). The app sends a `config` otherwise only when a setting
     * changes: content.js asks for it as it starts, a Vitro page never did, and after an app restart it kept its
     * defaults, the header and the sidebar hidden, with Full screen off (#3383). Every engine's page has it from the
     * start now. content.js applies it as its own request's answer, twice over to the same effect.
     */
    fun greet(port: PagePort, state: JSONObject, config: JSONObject) {
        port.post(JSONObject().put("type", "state").put("state", state))
        port.post(JSONObject().put("type", "config").put("config", config))
    }
}
