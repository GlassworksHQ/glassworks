/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaEntityName
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The area a tile's `area_name` state content shows ([HaEntityName], HA's `formatEntityName(stateObj, {type: "area"})`):
 * the entity's own area, else its device's, else its parent device's; none for an area the registry doesn't have. The
 * registries as a panel reads them ([AndroidJson]: a JSON null's `optString` is "null" there).
 */
class HaEntityNameAreaTest {
    @After fun forget() = HaDisplay.reset()

    private fun o() = AndroidJson()

    private fun area(id: String) = HaEntityName.format(JSONObject().put("type", "area"), id, null)

    @Test fun anEntitysAreaIsItsOwnElseItsDevicesElseItsParentDevices() {
        HaDisplay.applyAreas(JSONArray().put(o().put("area_id", "kitchen").put("name", "Kitchen").put("floor_id", JSONObject.NULL))
            .put(o().put("area_id", "hall").put("name", "  Hall  ")))
        HaDisplay.applyDevices(JSONArray()
            .put(o().put("id", "lamp").put("name", "Lamp").put("area_id", "kitchen").put("parent_device_id", JSONObject.NULL))
            .put(o().put("id", "hub").put("name", "Hub").put("area_id", "hall").put("parent_device_id", JSONObject.NULL))
            .put(o().put("id", "sensor").put("name", "Sensor").put("area_id", JSONObject.NULL).put("parent_device_id", "hub"))
            .put(o().put("id", "loose").put("name", "Loose").put("area_id", JSONObject.NULL).put("parent_device_id", JSONObject.NULL))
            // #1696 item 3: a device literally named "null" in an area ensures di=JSONObject.NULL doesn't match it.
            .put(o().put("id", "null").put("name", "Bogus").put("area_id", "kitchen").put("parent_device_id", JSONObject.NULL)))
        HaDisplay.applyRegistry(o().put("entities", JSONArray()
            .put(o().put("ei", "light.own").put("ai", "hall").put("di", "lamp"))
            .put(o().put("ei", "light.lamp").put("ai", JSONObject.NULL).put("di", "lamp"))
            .put(o().put("ei", "sensor.temp").put("ai", JSONObject.NULL).put("di", "sensor"))
            .put(o().put("ei", "switch.loose").put("ai", JSONObject.NULL).put("di", "loose"))
            .put(o().put("ei", "switch.free").put("ai", JSONObject.NULL).put("di", JSONObject.NULL))
            .put(o().put("ei", "light.gone").put("ai", "attic"))))
        assertEquals("its own, over its device's", "Hall", area("light.own"))
        assertEquals("its device's", "Kitchen", area("light.lamp"))
        assertEquals("its parent device's", "Hall", area("sensor.temp"))
        assertNull("a device in no area", area("switch.loose")?.ifEmpty { null })
        assertNull("no device, no area (not a device called \"null\")", area("switch.free")?.ifEmpty { null })
        assertNull("an area the registry doesn't have: none, not its device's", area("light.gone")?.ifEmpty { null })
        assertNull("no registry entry", area("light.unknown")?.ifEmpty { null })
    }
}
