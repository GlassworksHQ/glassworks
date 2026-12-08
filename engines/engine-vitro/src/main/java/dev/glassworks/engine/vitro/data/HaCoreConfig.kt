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
internal object HaCoreConfig {
    /** Reads Home Assistant's config on [transport]'s connection now and on every change, each good one to [onConfig]. */
    fun follow(transport: HaWsTransport, onConfig: (JSONObject) -> Unit) {
        val read = {
            transport.request(JSONObject().put("type", "get_config")) { res ->
                if (res.optBoolean("success", false)) res.optJSONObject("result")?.let(onConfig)
            }
        }
        read()
        transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", "core_config_updated")) { _ -> read() }
    }
}
