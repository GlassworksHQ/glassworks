/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaControlSelect
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A tile's humidifier and water heater features (#3461): the call each one sends, and what shows when HA turns it down. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h1200dp-port-mdpi")
class TileHumidityFeaturesTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = mutableListOf<String>()

    /** HA turns the calls down. */
    private var refuse = false
    private val ctx by lazy {
        testContext(activity, store, session = testSession(store, callServiceThen = { domain, service, data, _, done -> calls += "$domain.$service $data"; done(!refuse) }))
    }
    private val host by lazy { FrameLayout(activity).also { activity.setContentView(it) } }

    private val humidifier = EntityState("humidifier.bedroom", "on", mapOf(
        "supported_features" to 1, "available_modes" to listOf("normal", "eco", "sleep"), "mode" to "eco",
        "min_humidity" to 30, "max_humidity" to 80, "humidity" to 45, "current_humidity" to 41,
    ))
    private val boiler = EntityState("water_heater.boiler", "eco", mapOf(
        "supported_features" to 3, "operation_list" to listOf("eco", "electric", "performance", "off"), "operation_mode" to "eco",
        "min_temp" to 40, "max_temp" to 60, "temperature" to 50, "current_temperature" to 48,
    ))

    @Before fun setup() {
        dev.glassworks.engine.vitro.ui.MdiIcons.init(activity)
        store.putLocal(humidifier)
        store.putLocal(boiler)
    }

    @After fun restore() = HaDisplay.reset()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) List(v.childCount) { all(v.getChildAt(it)) }.flatten() else emptyList()
    private inline fun <reified T : View> shown(v: View) = all(v).filterIsInstance<T>().filter { it.isShown }
    private fun config(entity: String, feature: String) = LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "$entity", "features": [$feature]}"""))

    private fun tile(entity: String, feature: String): TileCardView {
        val view = TileCardView(ctx, config(entity, feature))
        host.removeAllViews()
        host.addView(view, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT))
        showWindow(activity.window.decorView)
        idle()
        calls.clear()
        return view
    }

    private fun pick(select: HaControlSelect, i: Int) { select.getChildAt(i).performClick(); idle() }

    /** The option of [select] shown as picked. */
    private fun picked(select: HaControlSelect) = (0 until select.childCount).single { select.getChildAt(it).background != null }

    @Test
    fun aTileWithThemIsNativeWhateverItsEntity() {
        fun reason(entity: String, f: String) = WebFallback.cardReason(config(entity, f))
        for (f in listOf(
            """{"type": "humidifier-toggle"}""", """{"type": "humidifier-modes"}""", """{"type": "humidifier-modes", "style": "icons", "modes": ["eco"]}""",
            """{"type": "target-humidity"}""", """{"type": "target-humidity", "style": "buttons"}""",
        )) assertNull(f, reason("humidifier.bedroom", f))
        for (f in listOf("""{"type": "water-heater-operation-modes"}""", """{"type": "water-heater-operation-modes", "style": "dropdown", "operation_modes": ["eco"]}""")) assertNull(f, reason("water_heater.boiler", f))
        // HA throws on modes that aren't a list, and a style it doesn't know is HA's to draw.
        assertNotNull(reason("humidifier.bedroom", """{"type": "humidifier-modes", "modes": "eco"}"""))
        assertNotNull(reason("water_heater.boiler", """{"type": "water-heater-operation-modes", "style": "buttons"}"""))
    }

    @Test
    fun theToggleTurnsTheHumidifierOnAndOff() {
        val select = shown<HaControlSelect>(tile("humidifier.bedroom", """{"type": "humidifier-toggle"}""")).single()
        assertEquals(1, picked(select))
        pick(select, 0)
        assertEquals(listOf("""humidifier.turn_off {"entity_id":"humidifier.bedroom"}"""), calls)
        assertEquals(0, picked(select))
        pick(select, 1)
        assertEquals("""humidifier.turn_on {"entity_id":"humidifier.bedroom"}""", calls.last())
        refuse = true
        pick(select, 0)
        assertEquals("turned down: still on", 1, picked(select))
        assertEquals("on", store["humidifier.bedroom"]?.state)
    }

    @Test
    fun theModesSetTheMode() {
        val select = shown<HaControlSelect>(tile("humidifier.bedroom", """{"type": "humidifier-modes", "style": "icons"}""")).single()
        val was = picked(select)
        assertEquals("normal, eco, sleep", 1, was)
        pick(select, 2)
        assertEquals(listOf("""humidifier.set_mode {"entity_id":"humidifier.bedroom","mode":"sleep"}"""), calls)
        refuse = true
        pick(select, 0)
        assertEquals("""humidifier.set_mode {"entity_id":"humidifier.bedroom","mode":"normal"}""", calls.last())
        assertEquals("turned down: the mode HA last reported", was, picked(select))
        assertEquals("eco", store["humidifier.bedroom"]?.attributes?.get("mode"))
    }

    @Test
    fun theModesDropdownSetsTheMode() {
        val menu = shown<HaSelectMenuBox>(tile("humidifier.bedroom", """{"type": "humidifier-modes"}""")).single()
        menu.performClick()
        idle()
        activity.shownDropdown().dropdownRows()[0].performClick()
        idle()
        assertEquals(listOf("""humidifier.set_mode {"entity_id":"humidifier.bedroom","mode":"normal"}"""), calls)
    }

    @Test
    fun theTargetSetsTheHumidity() {
        val slider = shown<HaHorizontalSliderView>(tile("humidifier.bedroom", """{"type": "target-humidity"}""")).single()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(0, 0, action, slider.width - 1f, slider.height / 2f, 0).also { slider.dispatchTouchEvent(it); it.recycle() }
        idle()
        assertEquals(listOf("""humidifier.set_humidity {"entity_id":"humidifier.bedroom","humidity":80}"""), calls)

        store.putLocal(humidifier)
        val view = tile("humidifier.bedroom", """{"type": "target-humidity", "style": "buttons"}""")
        fun plus() { shown<View>(view).last { it.contentDescription == HaText.ui("ui.components.number-buttons.increment") }.performClick(); idle() }
        fun shows(value: String) = shown<TextView>(view).any { it.text.toString() == value }
        plus()
        assertEquals(listOf("""humidifier.set_humidity {"entity_id":"humidifier.bedroom","humidity":46}"""), calls)
        assertTrue(shows("46%"))
        refuse = true
        plus()
        assertEquals("""humidifier.set_humidity {"entity_id":"humidifier.bedroom","humidity":47}""", calls.last())
        assertTrue("turned down: the target HA last reported", shows("45%"))
    }

    @Test
    fun aWaterHeatersModesSetItsOperationMode() {
        val select = shown<HaControlSelect>(tile("water_heater.boiler", """{"type": "water-heater-operation-modes"}""")).single()
        // OPERATION_MODES' order, reversed: off, performance, eco, electric.
        assertEquals(2, picked(select))
        pick(select, 1)
        assertEquals(listOf("""water_heater.set_operation_mode {"entity_id":"water_heater.boiler","operation_mode":"performance"}"""), calls)
        assertEquals(1, picked(select))
        refuse = true
        pick(select, 0)
        assertEquals("""water_heater.set_operation_mode {"entity_id":"water_heater.boiler","operation_mode":"off"}""", calls.last())
        assertEquals("turned down: the mode HA last reported", 2, picked(select))
        assertEquals("eco", store["water_heater.boiler"]?.state)
    }

    /** As in HA: a feature its entity has nothing for takes no room, and an unavailable one sends nothing. */
    @Test
    fun whatTheEntityHasNothingForDrawsNothing() {
        store.putLocal(EntityState("switch.fan", "on", emptyMap()))
        for (f in listOf("humidifier-toggle", "humidifier-modes", "target-humidity", "water-heater-operation-modes")) {
            val view = tile("switch.fan", """{"type": "$f"}""")
            assertTrue(f, shown<HaControlSelect>(view).isEmpty() && shown<HaSelectMenuBox>(view).isEmpty() && shown<HaHorizontalSliderView>(view).isEmpty())
        }
        store.putLocal(humidifier.copy(state = "unavailable"))
        pick(shown<HaControlSelect>(tile("humidifier.bedroom", """{"type": "humidifier-toggle"}""")).single(), 1)
        assertEquals("the humidifier", emptyList<String>(), calls)
        store.putLocal(boiler.copy(state = "unavailable"))
        pick(shown<HaControlSelect>(tile("water_heater.boiler", """{"type": "water-heater-operation-modes"}""")).single(), 1)
        assertEquals(emptyList<String>(), calls)
    }
}
