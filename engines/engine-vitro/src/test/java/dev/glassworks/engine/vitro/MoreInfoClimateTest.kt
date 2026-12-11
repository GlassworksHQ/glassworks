/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaControlSelectMenu
import dev.glassworks.engine.vitro.cards.HaIconToggleGroup
import dev.glassworks.engine.vitro.cards.MoreInfoClimateView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The sheet's climate dialog as HA's `more-info-climate` draws it (#1906, frontend 20261125.5): the current values, the
 * temperature (or humidity) control, the toggle between them, and the menus HA's `render()` shows, in HA's words.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoClimateTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val services = ArrayList<String>()

    @After fun tearDown() {
        HaDisplay.reset()
        HaText.reset()
    }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
        callService = { domain, service, data, _ -> services += "$domain.$service ${data?.toString()}" }, navigate = {},
        openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun open(vararg attrs: Pair<String, Any?>, state: String = "cool"): MoreInfoSheet {
        store.putLocal(EntityState(AC, state, mapOf("friendly_name" to "Living Room AC", "min_temp" to 16.0, "max_temp" to 30.0,
            "temperature" to 23.0, "current_temperature" to 25.5, "hvac_modes" to listOf("off", "cool", "heat_cool", "auto", "dry", "fan_only")) + attrs))
        val sheet = MoreInfoSheet(ctx()) {}
        activity.setContentView(sheet)
        sheet.show(AC)
        ShadowLooper.idleMainLooper()
        return sheet
    }

    private fun menus(sheet: MoreInfoSheet) = all(sheet).filterIsInstance<HaControlSelectMenu>().filter { it.isShown }

    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }

    @Test
    fun theMaintainersAcHasItsModeAndFanMenus() {
        // supported_features 395: target temperature, range, fan mode, turn on and off.
        val sheet = open("supported_features" to 395, "fan_modes" to listOf("low", "medium", "high", "auto"), "fan_mode" to "auto")
        assertTrue(all(sheet).any { it is MoreInfoClimateView })
        val shown = menus(sheet)
        assertEquals(2, shown.size)
        // "Mode" whole (ui.card.climate.mode), then the fan mode's attribute name.
        assertEquals(listOf("Mode", "Cool"), texts(shown[0]))
        assertEquals(listOf("Fan mode", "auto"), texts(shown[1]))
    }

    @Test
    fun everyMenuShowsOnlyWithItsFeatureAndItsList() {
        // PRESET 16, FAN 8, SWING 32, SWING_HORIZONTAL 512; a list missing hides its menu.
        val sheet = open("supported_features" to (1 or 8 or 16 or 32 or 512), "preset_modes" to listOf("eco", "comfort"),
            "preset_mode" to "eco", "fan_modes" to listOf("low"), "swing_modes" to listOf("off", "vertical"), "swing_mode" to "off")
        // Without HA's translations, each attribute's own words (computeAttributeNameDisplay's fallback).
        assertEquals(listOf("Mode", "Preset mode", "Fan mode", "Swing mode"), menus(sheet).map { texts(it).first() })
    }

    @Test
    fun theWordsAreHas() {
        // The mode's options as formatEntityState names them (compareClimateHvacModes' order), the preset's as
        // formatEntityAttributeValue, the attribute names as formatEntityAttributeName, and the action as HA words it.
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject()
            .put("component.climate.entity_component._.state.cool", "Kühlen")
            .put("component.climate.entity_component._.state.heat_cool", "Heizen/Kühlen")
            .put("component.climate.entity_component._.state_attributes.preset_mode.name", "Voreinstellung")
            .put("component.climate.entity_component._.state_attributes.preset_mode.state.eco", "Öko")
            .put("component.climate.entity_component._.state_attributes.hvac_action.state.cooling", "Kühlt")), true, listOf("climate"))
        HaText.install("en", mapOf("ui.card.climate.mode" to "Modus"))
        val sheet = open("supported_features" to (1 or 16), "preset_modes" to listOf("eco"), "preset_mode" to "eco", "hvac_action" to "cooling")
        val shown = menus(sheet)
        assertEquals(listOf("Modus", "Kühlen"), texts(shown[0]))
        assertEquals(listOf("Voreinstellung", "Öko"), texts(shown[1]))
        assertEquals("Kühlt", all(sheet).filterIsInstance<ThermostatDialView>().first { it.isShown }.label)
    }

    @Test
    fun aPickSetsTheModeOnceAndNotTheOneAlreadySet() {
        val sheet = open("supported_features" to (1 or 8), "fan_modes" to listOf("low", "high"), "fan_mode" to "low")
        val (mode, fan) = menus(sheet)
        mode.onPick!!.invoke("cool")
        fan.onPick!!.invoke("low")
        assertEquals(emptyList<String>(), services)
        mode.onPick!!.invoke("heat_cool")
        fan.onPick!!.invoke("high")
        assertEquals(listOf(
            """climate.set_hvac_mode {"entity_id":"$AC","hvac_mode":"heat_cool"}""",
            """climate.set_fan_mode {"entity_id":"$AC","fan_mode":"high"}""",
        ), services)
    }

    @Test
    fun targetHumidityAddsTheToggleAndItsDial() {
        val sheet = open("supported_features" to (1 or 4), "humidity" to 45, "current_humidity" to 52)
        @Suppress("UNCHECKED_CAST")
        val toggle = all(sheet).filterIsInstance<HaIconToggleGroup<*>>().single() as HaIconToggleGroup<Any>
        assertTrue(toggle.isShown)
        val dials = all(sheet).filterIsInstance<ThermostatDialView>()
        assertTrue(dials[0].isShown)
        assertFalse(dials[1].isShown)
        // Both current values, each under its attribute's name.
        assertTrue(texts(sheet).containsAll(listOf("Current temperature", "Current humidity")))
        toggle.getChildAt(1).performClick()
        ShadowLooper.idleMainLooper()
        assertFalse(dials[0].isShown)
        assertTrue(dials[1].isShown)
        dials[1].onCommit(50.0)
        assertEquals(listOf("""climate.set_humidity {"entity_id":"$AC","humidity":50}"""), services.takeLast(1))
    }

    @Test
    fun withoutTargetHumidityThereIsNoToggle() {
        val sheet = open("supported_features" to 1)
        assertFalse(all(sheet).filterIsInstance<HaIconToggleGroup<*>>().single().isShown)
    }

    private companion object {
        const val AC = "climate.living_room_ac"
    }
}
