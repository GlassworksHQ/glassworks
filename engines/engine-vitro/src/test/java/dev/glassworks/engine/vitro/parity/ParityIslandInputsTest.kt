/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the parity harness gives an island page besides its states, as a panel gives it: HA's registries from the
 * reference's display block ([ParityIslands.registries]), and its card's own `render_template` answered from HA's
 * rendering ([ParityWs.islandTemplate]). Batch 8's census Bubble separator showed its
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
    fun mushroomContextCannotFallBackToAnUnrelatedBareRendering() {
        for (type in listOf("custom:mushroom-title-card", "template")) {
            val config = JSONObject().put("type", type)
            val vars = JSONObject().put("config", config)
            for (text in listOf("{{ area }}", "Hello {{ user }}", "{{ config.entity }}")) {
                val msg = JSONObject().put("type", "render_template").put("template", text)
                    .put("variables", vars).put("strict", true)
                val recorded = JSONObject(msg.toString())
                recorded.getJSONObject("variables").put("user", "Sam")
                val ws = ParityWs(JSONArray().put(JSONObject().put("request", recorded).put("events", JSONArray())))
                assertEquals(null, ws.find(msg))
                assertEquals(null, ParityWs.islandTemplate(msg))
                ws.subscribe(msg, { it.run() }, { error("Unexpected replay") })
                assertEquals(listOf(ParityWs.canonical(msg)), ws.unmatched)
            }
        }
    }

    @Test
    fun strictMushroomReplayUsesOnlyRecordedCallsEvenWhenTheFieldReadsNoCardVariable() {
        val text = "Hi {{ missing }}"
        for (type in listOf("custom:mushroom-title-card", "template")) {
            val vars = JSONObject().put("config", JSONObject().put("type", type))
            val msg = JSONObject().put("type", "render_template").put("template", text)
                .put("variables", vars).put("strict", true)
            assertEquals(text, ParityWs(null).templateKey(msg))
            val call = JSONObject().put("request", msg).put("result", JSONObject.NULL).put("events", JSONArray())
            val ws = ParityWs(JSONArray().put(call))
            assertNull(ws.templateKey(msg))
            ws.subscribe(msg, { it.run() }, { error("Silent subscription produced a result") })
            assertTrue(ws.unmatched.isEmpty())
            val other = JSONObject(msg.toString()).put("strict", false)
            assertNull(ws.templateKey(other))
            ws.subscribe(other, { it.run() }, { error("Unexpected replay") })
            assertEquals(listOf(ParityWs.canonical(other)), ws.unmatched)
        }
    }

    @Test
    fun olderChipKeysBindOnlyTheRecordedEntity() {
        val vars = JSONObject().put("config", JSONObject().put("type", "template")).put("entity", "light.desk")
        val msg = JSONObject().put("type", "render_template").put("variables", vars).put("template", "{{ states(entity) }}")
        assertEquals("{% set entity = 'light.desk' %}{{ states(entity) }}", ParityWs.islandTemplate(msg))
        vars.put("other", "Lamp")
        assertEquals(null, ParityWs.islandTemplate(msg.put("template", "{{ other }} {{ states(entity) }}")))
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
