/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the parity harness gives an island page besides its states, as a panel gives it: HA's registries from the
 * reference's display block ([ParityIslands.registries]), and HA's own `hass.services` listeners held rather than
 * counted as a graph call HA never made ([ParityWs.isServiceListener]). Batch 8's census Bubble separator showed its
 * sensor as "21.42 °C" where HA shows "21.4 °C" (display precision 1) because the harness gave its island no registry.
 */
class ParityIslandInputsTest {
    private val display = JSONObject(
        """{"entities": [{"ei": "sensor.sensor_temperature", "pl": "esphome", "dp": 1, "di": "device-2", "en": "Temperature", "np": "device"},
            {"ei": "binary_sensor.door", "pl": "zha", "di": "device-1", "en": "Door"}],
           "devices": [{"id": "device-1", "name": "Back"}, {"id": "device-2", "name": "Living Room"}],
           "areas": [{"area_id": "kitchen", "name": "Kitchen"}]}""",
    )

    @Test
    fun theReferencesRegistryIsTheIslandsHassEntitiesAndDevices() {
        val r = ParityIslands.registries(display)
        val temp = r.getJSONObject("entities").getJSONObject("sensor.sensor_temperature")
        assertEquals(1, temp.getInt("display_precision"))
        assertEquals("device-2", temp.getString("device_id"))
        assertEquals("Temperature", temp.getString("name"))
        assertEquals("device", temp.getString("next_name_part"))
        assertFalse(r.getJSONObject("entities").getJSONObject("binary_sensor.door").has("display_precision"))
        assertEquals("Living Room", r.getJSONObject("devices").getJSONObject("device-2").getString("name"))
        assertEquals("Kitchen", r.getJSONObject("areas").getJSONObject("kitchen").getString("name"))
        assertEquals(0, r.getJSONObject("floors").length())
        // No display block (an older reference): empty registries, as an HA that answered nothing.
        val none = ParityIslands.registries(null)
        assertEquals(setOf("entities", "devices", "areas", "floors"), none.keys().asSequence().toSet())
        assertEquals(0, none.getJSONObject("entities").length())
    }

    @Test
    fun onlyHasOwnServiceListenersAreHeld() {
        assertTrue(ParityWs.isServiceListener(JSONObject("""{"type": "subscribe_events", "event_type": "service_registered"}""")))
        assertTrue(ParityWs.isServiceListener(JSONObject("""{"id": 7, "type": "subscribe_events", "event_type": "service_removed"}""")))
        // Every other event, all events, and a trigger a card asks for itself are still matched against HA's calls.
        assertFalse(ParityWs.isServiceListener(JSONObject("""{"type": "subscribe_events", "event_type": "state_changed"}""")))
        assertFalse(ParityWs.isServiceListener(JSONObject("""{"type": "subscribe_events"}""")))
        assertFalse(ParityWs.isServiceListener(JSONObject("""{"type": "subscribe_trigger", "event_type": "service_registered"}""")))
        assertFalse(ParityWs.isServiceListener(JSONObject("""{"type": "subscribe_events", "event_type": "service_registered", "extra": 1}""")))
    }

    @Test
    fun anIslandsTemplateIsAnsweredFromHasRenderingUnlessItReadsTheCardsVariables() {
        // Mushroom's title card asks with its config and the user as variables; the subtitle reads neither.
        val subtitle = "{{ states('weather.sunny') | title }} · {{ state_attr('weather.sunny', 'temperature') }} °C"
        val msg = JSONObject().put("type", "render_template").put("template", subtitle).put("strict", true)
            .put("variables", JSONObject().put("config", JSONObject().put("type", "custom:mushroom-title-card")).put("user", "Harness"))
        assertEquals(subtitle, ParityWs.islandTemplate(msg))
        // One that reads them would render otherwise than HA's bare rendering: matched against HA's calls instead.
        assertEquals(null, ParityWs.islandTemplate(JSONObject(msg.toString()).put("template", "Hello {{ user }}")))
        assertEquals(null, ParityWs.islandTemplate(JSONObject(msg.toString()).put("template", "{{ config.entity }}")))
        // `username` isn't `user`.
        assertEquals("{{ username }}", ParityWs.islandTemplate(JSONObject(msg.toString()).put("template", "{{ username }}")))
        // Not a template subscription, or one with keys HA's command doesn't take.
        assertEquals(null, ParityWs.islandTemplate(JSONObject().put("type", "render_template")))
        assertEquals(null, ParityWs.islandTemplate(JSONObject(msg.toString()).put("type", "subscribe_events")))
        assertEquals(null, ParityWs.islandTemplate(JSONObject(msg.toString()).put("odd", 1)))
        val ev = ParityWs.templateEvent("Sunny · 14.2 °C")
        assertEquals("Sunny · 14.2 °C", ev.getString("result"))
        assertFalse(ev.getJSONObject("listeners").getBoolean("all"))
    }
}
