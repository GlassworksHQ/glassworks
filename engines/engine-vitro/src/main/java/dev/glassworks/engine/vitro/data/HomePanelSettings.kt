/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.ClimatePanel
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.HomeSummaries
import dev.glassworks.engine.vitro.model.LightPanel
import dev.glassworks.engine.vitro.model.MaintenancePanel
import dev.glassworks.engine.vitro.model.RoomLights
import dev.glassworks.engine.vitro.model.SecurityPanel
import org.json.JSONObject

/** HA sends the initial value and every edit on each subscription. One snapshot per generation keeps
 * a late read from combining an old room target with a newer list on the overview. Security already has a feed. */
internal data class HomePanelSettings(
    val lights: RoomLights = RoomLights.WholeArea,
    val hidden: Map<String, Set<String>>? = null,
    /** The code Home Assistant refused a panel's settings with. Its page tells an administrator, so theirs is that one. */
    val refused: String? = null,
    /** Canonical JSON per `frontend/subscribe_system_data` key seen by [Feed], for [StrategyToken] shelf invalidation. */
    val rawValues: Map<String, String?> = emptyMap(),
) {
    fun withSecurity(security: JSONObject?): HomePanelSettings {
        val lists = hidden ?: return this
        val light = (lights as? RoomLights.Listed)?.hidden.orEmpty()
        return copy(hidden = lists + mapOf("light" to light, "security" to HomeSummaries.ids(security?.optJSONArray("hidden"))))
    }

    /** [hides]: the panels whose hidden devices the page leaves out, null before 2027.1. Security's come with its own settings ([withSecurity]). */
    class Feed(filterLights: Boolean, hides: Set<String>?) {
        private val keys = buildList {
            if (filterLights) add("light")
            hides?.filterTo(this) { it != SecurityPanel.PANEL }
        }
        private val pending = keys.toMutableSet()
        private var latest = HomePanelSettings(hidden = hides?.let { emptyMap() })
        val ready: HomePanelSettings? get() = latest.takeIf { pending.isEmpty() }

        // Called under GeneratedDashboards' lock. An immediate send failure can race a different key's first event.
        fun update(key: String, event: JSONObject?): HomePanelSettings? {
            pending.remove(key)
            val raw = latest.rawValues + (key to StrategyToken.canonicalValue(event?.opt("value")))
            latest = if (key == "light") {
                latest.copy(lights = RoomLights.from(event), rawValues = raw)
            } else {
                val hidden = HomeSummaries.ids(event?.optJSONObject("value")?.optJSONArray("hidden"))
                latest.copy(hidden = latest.hidden.orEmpty() + (key to hidden), rawValues = raw)
            }
            event?.optString(REFUSED)?.ifEmpty { null }?.let { latest = latest.copy(refused = it) }
            return ready
        }

        fun subscribe(transport: HaWsTransport, shared: SharedSubscriptions, changed: (String, JSONObject?) -> Unit): () -> Unit {
            val gen = transport.generation
            val stops = keys.mapNotNull { key ->
                val msg = JSONObject().put("type", "frontend/subscribe_system_data").put("key", key)
                shared.subscribeOnConnection(gen, msg, onError = { changed(key, refusal(it)) }) { event -> changed(key, event) }
                    .also { if (it == null) changed(key, null) }
            }
            return { for (stop in stops) stop() }
        }

        companion object {
            /** What the page of [panel] (Home, or one of its summary panels) follows on this release. */
            fun of(panel: String?, haVersion: String): Feed {
                val home = panel == HomeDashboardStrategy.PANEL
                val lights = (home || panel == LightPanel.PANEL) && HaRelease.has(HaChange.ROOM_LIGHT_TARGETS, haVersion)
                val panels = if (home) HIDING else HIDING.intersect(setOfNotNull(panel))
                return Feed(lights, panels.takeIf { it.isNotEmpty() && HaRelease.has(HaChange.HOME_SUMMARY_FILTERS, haVersion) })
            }

            private const val REFUSED = "refused"

            /** A refusal in an event's place, which has no `value`. Null when it's only the connection that went. */
            private fun refusal(error: JSONObject?): JSONObject? {
                val answer = JSONObject().put("success", false).put("error", error ?: return null)
                return if (HaDashboardClient.isTransportError(answer)) null else JSONObject().put(REFUSED, errorCode(answer))
            }

            private val HIDING = setOf(ClimatePanel.PANEL, MaintenancePanel.PANEL, SecurityPanel.PANEL)
        }
    }
}
