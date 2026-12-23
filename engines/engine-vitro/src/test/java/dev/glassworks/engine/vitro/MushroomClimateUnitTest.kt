/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MushroomClimateCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Mushroom's climate card in the home's own unit system: a climate entity says no unit (#3643). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomClimateUnitTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = ArrayList<String>()

    private fun card(unit: String, vararg extra: Pair<String, Any?>): MushroomClimateCardView {
        val store = EntityStore()
        store.putLocal(EntityState("climate.hall", "heat", mapOf(
            "friendly_name" to "Hall", "hvac_modes" to listOf("off", "heat"), "supported_features" to 1,
            "min_temp" to 45, "max_temp" to 95, "current_temperature" to 72, "temperature" to 70,
        ) + extra))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { domain, service, data, _ -> calls += "$domain.$service $data" },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { JSONObject().put("unit_system", JSONObject().put("temperature", unit)) },
        )
        val raw = JSONObject("""{"type": "custom:mushroom-climate-card", "entity": "climate.hall", "show_temperature_control": true}""")
        return MushroomClimateCardView(ctx, CardConfig(raw.getString("type"), raw)).also { ShadowLooper.idleMainLooper() }
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun texts(card: View) = all(card).filterIsInstance<TextView>().map { it.text.toString().replace('\u00A0', ' ') }

    @Test
    fun aHomeInFahrenheitReadsFahrenheitAndStepsByOne() {
        val card = card("°F")
        assertTrue(texts(card).toString(), "Heat \u2E31 72 °F" in texts(card))
        assertTrue("a whole step shows whole degrees: ${texts(card)}", "70" in texts(card))
        all(card).single { it.contentDescription?.toString() == "Increase" }.performClick()
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(listOf("""climate.set_temperature {"entity_id":"climate.hall","temperature":71}"""), calls)
    }

    @Test
    fun aHomeInCelsiusStepsByAHalf() {
        val card = card("°C", "min_temp" to 7, "max_temp" to 35, "current_temperature" to 19.5, "temperature" to 21)
        assertTrue(texts(card).toString(), "Heat \u2E31 19.5 °C" in texts(card))
        all(card).single { it.contentDescription?.toString() == "Increase" }.performClick()
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(listOf("""climate.set_temperature {"entity_id":"climate.hall","temperature":21.5}"""), calls)
    }

    @Test
    fun theThermostatsOwnStepWinsInEitherUnit() {
        all(card("°F", "target_temp_step" to 0.5)).single { it.contentDescription?.toString() == "Increase" }.performClick()
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(listOf("""climate.set_temperature {"entity_id":"climate.hall","temperature":70.5}"""), calls)
    }

    @Test
    fun theReadingsKeepHomeAssistantsDecimalsAndHumidityHasNoSpace() {
        val shown = texts(card("°C", "current_temperature" to 19.25, "current_humidity" to 41.25))
        assertTrue(shown.toString(), "Heat \u2E31 19.25 °C \u2E31 41.25%" in shown)
        val unread = texts(card("°C", "current_temperature" to null, "current_humidity" to null))
        assertTrue("a reading that's there but empty shows nothing: $unread", "Heat" in unread)
    }
}
