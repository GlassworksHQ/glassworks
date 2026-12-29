/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONArray
import org.json.JSONObject

/** HA 2027.1's Home room and Lights panel use the same list for their headings, controls and service targets. */
internal sealed class RoomLights {
    object WholeArea : RoomLights()
    data class Listed(val hidden: Set<String>) : RoomLights()
    object Unavailable : RoomLights()

    fun filter(ids: List<String>): List<String> = when (this) {
        WholeArea -> ids
        is Listed -> ids.filterNot { it in hidden }
        Unavailable -> emptyList()
    }

    fun target(areaId: String, lights: List<String>): JSONObject = when (this) {
        WholeArea -> JSONObject().put("area_id", areaId)
        is Listed -> JSONObject().put("entity_id", JSONArray(lights))
        Unavailable -> error("No room power button without the light settings")
    }

    companion object {
        /** A successful null value means no settings saved. A missing or malformed answer cannot grant access to every light. */
        fun from(event: JSONObject?): RoomLights {
            if (event == null || !event.has("value")) return Unavailable
            if (event.isNull("value")) return Listed(emptySet())
            val config = event.optJSONObject("value") ?: return Unavailable
            if (config.isNull("hidden")) return Listed(emptySet())
            val hidden = config.optJSONArray("hidden") ?: return Unavailable
            return Listed((0 until hidden.length()).mapTo(HashSet()) { hidden.opt(it) as? String ?: return Unavailable })
        }

        fun warning(title: String, unavailable: String): JSONObject =
            JSONObject().put("type", "markdown").put("content", "**$title** — $unavailable")
    }
}
