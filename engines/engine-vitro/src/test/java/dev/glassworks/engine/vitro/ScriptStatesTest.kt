/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.scripts.ScriptStates
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** What of a state a card's script may see ([ScriptStates]). */
class ScriptStatesTest {
    private fun seen(attributes: Map<String, Any?>) = ScriptStates.json(EntityState("camera.door", "idle", attributes, 1_790_000_000.0, 1_790_000_000.0))
    private fun JSONObject.withheld(of: String) = getJSONObject("withheld").getJSONArray(of).let { a -> (0 until a.length()).map(a::getString).toSet() }

    @Test fun `what opens something is named, never given`() {
        val secrets = mapOf<String, Any?>(
            "access_token" to "s3cret", "entity_picture" to "/api/camera_proxy/camera.door?token=s3cret", "stream" to "https://192.0.2.1/a?x=1&authSig=s3cret",
            "rtsp" to "rtsp://me:s3cret@192.0.2.1/live", "wifi_password" to "s3cret", "apiKey" to "s3cret", "client_secret" to "s3cret", "pin" to "s3cret", "webhook_id" to "s3cret",
            "nested" to mapOf("list" to listOf(mapOf("refresh_token" to "s3cret"))), "pictures" to listOf("/local/a.png", "/api/image/serve?signature=s3cret"),
        )
        val json = seen(secrets + ("friendly_name" to "Door"))
        assertFalse(json.toString().contains("s3cret"))
        assertEquals(secrets.keys, json.withheld("attributes"))
        assertEquals(setOf("friendly_name"), json.getJSONObject("attributes").keys().asSequence().toSet())
    }

    @Test fun `keys of other kinds, webhooks and Wi-Fi codes are named too, in the state itself as well`() {
        val secrets = mapOf<String, Any?>(
            "local_key" to "s3cret", "encryption_key" to "s3cret", "bind_key" to "s3cret", "access_key" to "s3cret", "psk" to "s3cret", "wpa_psk" to "s3cret", "user_code" to "s3cret", "code" to "s3cret", "codes" to listOf("s3cret"), "alarm_code" to "s3cret", "passcode" to "s3cret", "pincode" to "s3cret",
            "picture" to "https://192.0.2.1/a.png?X-Amz-Signature=s3cret&x=1", "hook" to "https://192.0.2.1/api/webhook/s3cret", "qr" to "WIFI:T:WPA;S:Guests;P:s3cret;;",
        )
        val json = seen(secrets)
        assertFalse(json.toString().contains("s3cret"))
        assertEquals(secrets.keys, json.withheld("attributes"))
        for (state in listOf("WIFI:S:Guests;T:WPA;P:s3cret;;", "https://192.0.2.1/api/webhook/s3cret", "/api/image?token=s3cret")) {
            val own = ScriptStates.json(EntityState("sensor.x", state, mapOf("friendly_name" to "X"), 1.0, 1.0))
            assertFalse(own.toString().contains("s3cret"))
            assertEquals(setOf("context", "state"), own.withheld("state"))
        }
        // Weather and errors have codes that open nothing.
        val plain = mapOf<String, Any?>("code_format" to "number", "code_arm_required" to true, "country_code" to "PT", "postal_code" to "1000", "barcode" to 1, "error_code" to "E4", "weather_code" to 3, "keyboard" to "de", "note" to "Wifi: fine", "epsk" to 1)
        assertEquals(emptySet<String>(), seen(plain).withheld("attributes"))
    }

    @Test fun `ordinary attributes are all there`() {
        val plain = mapOf<String, Any?>(
            "friendly_name" to "Door", "author" to "Anna", "opinion" to 1, "spinning" to false, "entity_picture" to "/local/door.png?v=3", "list" to listOf(1, null, "a"),
            "url" to "https://example.org/a?page=2", "code_format" to "number", "source" to null, "pinned" to true,
        )
        val json = seen(plain)
        assertEquals(emptySet<String>(), json.withheld("attributes"))
        assertEquals(plain.keys, json.getJSONObject("attributes").keys().asSequence().toSet())
        assertEquals("camera.door idle", json.getString("entity_id") + " " + json.getString("state"))
        assertEquals("what Vitro doesn't keep", setOf("context"), json.withheld("state"))
    }

    @Test fun `an entity that isn't there is nothing, and they come in Home Assistant's order`() {
        val store = EntityStore()
        for (id in listOf("light.z", "light.a", "light.m")) store.putLocal(EntityState(id, "on", emptyMap()))
        assertNull(ScriptStates(store).state("light.b"))
        assertEquals(listOf("light.z", "light.a", "light.m"), ScriptStates(store).ids())
        assertEquals("on", JSONObject(ScriptStates(store).state("light.a")!!.decodeToString()).getString("state"))
    }
}
