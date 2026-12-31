/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.OriginalStatesStrategy
import dev.glassworks.engine.vitro.theme.HaRootVars
import org.json.JSONArray
import org.json.JSONObject

/** Parses Home Assistant's `get_states`, compressed entity registry, devices, and areas into [OriginalStatesStrategy.Inputs]. */
internal fun originalStatesInputs(
    states: JSONArray?,
    entities: JSONObject?,
    devices: JSONArray?,
    areas: JSONArray?,
    titles: JSONObject?,
    running: Boolean,
    recoveryMode: Boolean,
    isAdmin: Boolean,
    energyPrefs: JSONObject?,
    ui: (String, Map<String, String>) -> String,
    compare: Comparator<String>,
    cssVar: ((String) -> String)?,
    titlesInHass: Boolean,
): OriginalStatesStrategy.Inputs {
    fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k, "").ifEmpty { null }
    val stateList = (0 until (states?.length() ?: 0)).mapNotNull { states!!.optJSONObject(it) }.mapNotNull { s ->
        val id = s.optString("entity_id").ifEmpty { return@mapNotNull null }
        OriginalStatesStrategy.State(id, s.optJSONObject("attributes") ?: JSONObject())
    }
    val categories = entities?.optJSONObject("entity_categories")
    val entityArr = entities?.optJSONArray("entities")
    val entityList = (0 until (entityArr?.length() ?: 0)).mapNotNull { entityArr!!.optJSONObject(it) }.mapNotNull { e ->
        val id = e.optString("ei").ifEmpty { return@mapNotNull null }
        OriginalStatesStrategy.Entity(
            entityId = id,
            deviceId = e.str("di"),
            areaId = e.str("ai"),
            entityCategory = if (e.has("ec") && !e.isNull("ec")) categories?.optString(e.get("ec").toString(), "")?.ifEmpty { null } else null,
            platform = e.str("pl"),
            hidden = e.optBoolean("hb", false),
            name = e.str("en"),
            nextNamePart = e.str("np"),
        )
    }
    val deviceList = (0 until (devices?.length() ?: 0)).mapNotNull { devices!!.optJSONObject(it) }.mapNotNull { d ->
        val id = d.optString("id").ifEmpty { return@mapNotNull null }
        OriginalStatesStrategy.Device(
            id = id,
            name = d.str("name"),
            nameByUser = d.str("name_by_user"),
            areaId = d.str("area_id"),
            entryType = d.str("entry_type"),
            parentDeviceId = d.str("parent_device_id"),
            nextNamePart = d.str("next_name_part"),
        )
    }
    val areaList = (0 until (areas?.length() ?: 0)).mapNotNull { areas!!.optJSONObject(it) }.mapNotNull { a ->
        val id = a.optString("area_id").ifEmpty { return@mapNotNull null }
        OriginalStatesStrategy.Area(id, a.optString("name", ""))
    }
    return OriginalStatesStrategy.Inputs(
        states = stateList,
        entities = entityList,
        devices = deviceList,
        areas = areaList,
        localize = { key, args ->
            // `component.<domain>.title` from the backend's titles, every other key from HA's frontend strings.
            titles?.optString(key, "")?.ifEmpty { null } ?: ui(key, args)
        },
        compare = compare,
        running = running,
        recoveryMode = recoveryMode,
        isAdmin = isAdmin,
        energyPrefs = energyPrefs,
        cssVar = cssVar ?: { name -> HaRootVars.of(false)[name.removePrefix("--")].orEmpty() },
        themeInitialsOnPage = cssVar == null,
        titlesInHass = titlesInHass,
    )
}
