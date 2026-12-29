/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.EnergyPanel
import dev.glassworks.engine.vitro.model.SecurityPanel
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/** Read fresh states for every panel. Energy has its own inputs and never uses the list shortcut. */
internal class PanelRequests(
    private val transport: HaWsTransport,
    private val current: (JSONObject) -> Lists?,
) {
    class Lists(val areas: JSONArray, val floors: JSONArray)

    fun commands(panel: String): Map<String, JSONObject> {
        val commands = if (panel == EnergyPanel.PANEL) EnergyPanelRead.commands() else linkedMapOf(
            "states" to JSONObject().put("type", "get_states"),
            "areas" to JSONObject().put("type", HassRegistries.Kind.AREAS.command),
            "floors" to JSONObject().put("type", HassRegistries.Kind.FLOORS.command),
        )
        // The Security panel's `_loadConfig`: its `security` system data, the alerts and favorites its strategy shows.
        if (panel == SecurityPanel.PANEL) commands["security"] = JSONObject().put("type", "frontend/get_system_data").put("key", "security")
        return commands
    }

    fun send(reg: JSONObject, commands: Map<String, JSONObject>, settle: (String, JSONObject?) -> Unit) {
        val gen = transport.generation
        val reuse = "areas" in commands && "floors" in commands && current(reg) != null
        val remaining = AtomicInteger(commands.size - if (reuse) 2 else 0)
        fun request(key: String, reply: (JSONObject?) -> Unit) {
            if (transport.request(commands.getValue(key), expectedGen = gen) { reply(it) } < 0) reply(null)
        }
        for (key in commands.keys) {
            if (reuse && (key == "areas" || key == "floors")) continue
            request(key) { result ->
                settle(key, result)
                if (reuse && remaining.decrementAndGet() == 0) {
                    // An edit or a failed refresh while states were pending invalidates both lists.
                    val lists = current(reg)
                    if (lists == null) {
                        request("areas") { settle("areas", it) }
                        request("floors") { settle("floors", it) }
                    } else {
                        settle("areas", success(lists.areas))
                        settle("floors", success(lists.floors))
                    }
                }
            }
        }
    }

    private fun success(list: JSONArray) = JSONObject().put("success", true).put("result", list)
}
