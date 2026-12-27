/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONObject

/**
 * `hass.config` on one connection, as home-assistant-js-websocket's `subscribeConfig` keeps it: `get_config`, then
 * `get_config` again on every `core_config_updated` (Home Assistant fires it once it has started, and when its core
 * config is edited). A read Home Assistant refuses changes nothing: the last good config stays, and the next event or
 * connection reads it again.
 */
internal class HaCoreConfig {
    /** Most panels keep the last good config. Energy must wait for this connection's answer before it can route. */
    @Volatile var current = JSONObject()
        private set
    @Volatile var answer: JSONObject? = null
        private set

    /** A null [answer] is pending. A refusal answers with an empty config and leaves [current] intact. */
    fun follow(transport: HaWsTransport, onConfig: (JSONObject?) -> Unit) {
        answer = null
        val read = {
            transport.request(JSONObject().put("type", "get_config")) { res ->
                if (HaDashboardClient.isTransportError(res)) return@request
                val config = res.takeIf { it.optBoolean("success") }?.optJSONObject("result")
                if (config != null) current = config
                answer = config ?: JSONObject()
                onConfig(config)
            }
        }
        read()
        transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", "core_config_updated")) { _ -> read() }
    }
}
