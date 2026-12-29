/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.HomeSummaries
import dev.glassworks.engine.vitro.model.RoomLights
import org.json.JSONObject

/** HA sends the initial value and every edit on each subscription. One snapshot per generation keeps
 * a late read from combining an old room target with a newer list on the overview. Security already has a feed. */
internal data class HomePanelSettings(
    val lights: RoomLights = RoomLights.WholeArea,
    val hidden: Map<String, Set<String>>? = null,
) {
    fun withSecurity(security: JSONObject?): HomePanelSettings {
        val lists = hidden ?: return this
        val light = (lights as? RoomLights.Listed)?.hidden.orEmpty()
        return copy(hidden = lists + mapOf("light" to light, "security" to HomeSummaries.ids(security?.optJSONArray("hidden"))))
    }

    class Feed(filterLights: Boolean, summaries: Boolean) {
        private val keys = buildList {
            if (filterLights) add("light")
            if (summaries) addAll(listOf("climate", "maintenance"))
        }
        private val pending = keys.toMutableSet()
        private var latest = HomePanelSettings(hidden = if (summaries) emptyMap() else null)
        val ready: HomePanelSettings? get() = latest.takeIf { pending.isEmpty() }

        // Called under GeneratedDashboards' lock. An immediate send failure can race a different key's first event.
        fun update(key: String, event: JSONObject?): HomePanelSettings? {
            pending.remove(key)
            latest = if (key == "light") {
                latest.copy(lights = RoomLights.from(event))
            } else {
                val hidden = HomeSummaries.ids(event?.optJSONObject("value")?.optJSONArray("hidden"))
                latest.copy(hidden = latest.hidden.orEmpty() + (key to hidden))
            }
            return ready
        }

        fun subscribe(transport: HaWsTransport, changed: (String, JSONObject?) -> Unit): () -> Unit {
            val ids = keys.map { key ->
                val msg = JSONObject().put("type", "frontend/subscribe_system_data").put("key", key)
                transport.subscribeWithId(msg, onError = { changed(key, null) }) { _, event -> changed(key, event) }
                    .also { if (it < 0) changed(key, null) }
            }
            return { for (id in ids) if (id >= 0) transport.unsubscribe(id) }
        }
    }
}
