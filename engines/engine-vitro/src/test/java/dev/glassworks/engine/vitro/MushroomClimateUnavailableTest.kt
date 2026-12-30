/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.MushroomClimateCardView
import dev.glassworks.engine.vitro.cards.mushroomDisabledColor
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/** Mushroom 5.3.0's climate card for a thermostat that is unavailable: Home Assistant still sends its `hvac_modes`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomClimateUnavailableTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()

    private fun card(options: String = "", state: String = "unavailable", attributes: Map<String, Any> = emptyMap()): MushroomClimateCardView {
        store.putLocal(EntityState("climate.hall", state, mapOf("friendly_name" to "Hall", "hvac_modes" to listOf("heat", "off"), "supported_features" to 387) + attributes))
        val session = testSession(store = store, callService = { d, s, data, _ -> calls += "$d.$s ${data ?: ""}" })
        val v = MushroomClimateCardView(testContext(activity, store, session = session),
            LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-climate-card", "entity": "climate.hall", "hvac_modes": ["heat", "off"]$options}""")))
        activity.setContentView(v)
        idleMainLooper()
        return v
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** climate-hvac-modes-control.ts: `.disabled=${!isAvailable(this.entity)}`. */
    @Test fun theModeButtonsAreDisabled() {
        val heat = all(card()).single { it.contentDescription?.toString() == "heat" }
        assertEquals("enabled", false, heat.isEnabled)
        heat.performClick()
        assertEquals(emptyList<String>(), calls)
    }

    /** climate-temperature-control.ts: `.disabled=${!isAvailable(this.entity)}`, which only `unavailable` isn't. */
    @Test fun theTemperatureCantBeSetWhileUnavailable() {
        val disabled = mushroomDisabledColor(testContext(activity, store))
        for ((name, attributes) in mapOf(
            "Decrease" to mapOf("temperature" to 21.0),
            "Increase upper target temperature" to mapOf("target_temp_low" to 19.0, "target_temp_high" to 23.0),
        )) for (state in listOf("unavailable", "unknown", "heat")) {
            val v = card(""", "show_temperature_control": true""", state, attributes)
            val button = all(v).single { it.contentDescription?.toString() == name }
            assertEquals("$name, $state", state != "unavailable", button.isEnabled)
            val icon = all(button).filterIsInstance<MdiIconView>().single()
            assertEquals("$name, $state: grey", state == "unavailable", icon.tintColor == disabled)
        }
    }

    /** climate-card.ts: `(!collapsible_controls || isActive(stateObj))`. */
    @Test fun collapsibleControlsAreHidden() {
        val heat = all(card(""", "collapsible_controls": true""")).single { it.contentDescription?.toString() == "heat" }
        assertEquals(false, heat.isShown)
    }
}
