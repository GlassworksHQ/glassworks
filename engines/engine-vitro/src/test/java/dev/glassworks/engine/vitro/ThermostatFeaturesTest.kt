/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CardFeaturesBox
import dev.glassworks.engine.vitro.cards.FeatureColumn
import dev.glassworks.engine.vitro.cards.HaControlSelect
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.time.Duration

/**
 * The thermostat card's `features` (frontend 20261125.5, `hui-thermostat-card.ts` with `hui-card-features`): the
 * tile's features drawn under the dial, in the entity's state color (#3338).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h1200dp-port-mdpi")
class ThermostatFeaturesTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    private val ctx by lazy {
        testContext(activity, store, session = testSession(store,
            callServiceThen = { domain, service, data, _, done -> calls += "$domain.$service $data"; done(true) }))
    }
    private val host by lazy { FrameLayout(activity).also { activity.setContentView(it) } }
    private val language = HaLocale.current

    private val hall = EntityState("climate.hall", "heat", mapOf(
        "supported_features" to (1 or 4 or 8 or 16), "hvac_modes" to listOf("off", "heat", "auto", "cool", "fan_only"),
        "min_temp" to 7, "max_temp" to 30, "target_temp_step" to 0.5, "temperature" to 21, "current_temperature" to 19.5,
        "preset_modes" to listOf("none", "eco"), "preset_mode" to "eco", "fan_modes" to listOf("auto", "low"), "fan_mode" to "low",
        "humidity" to 40, "min_humidity" to 30, "max_humidity" to 80, "target_humidity_step" to 5,
    ))
    private val boiler = EntityState("water_heater.boiler", "eco", mapOf(
        "supported_features" to 3, "min_temp" to 40, "max_temp" to 60, "temperature" to 50, "current_temperature" to 48,
        "operation_list" to listOf("off", "eco", "electric", "performance"), "operation_mode" to "eco",
    ))

    @Before fun setup() {
        dev.glassworks.engine.vitro.ui.MdiIcons.init(activity)
        HaDisplay.applyIcons(JSONObject("""{"resources": {
            "climate": {"_": {"state_attributes": {"preset_mode": {"default": "mdi:circle-medium", "state": {"eco": "mdi:leaf"}}}}},
            "water_heater": {"_": {"state_attributes": {"operation_mode": {"default": "mdi:circle-medium", "state": {
                "eco": "mdi:leaf", "electric": "mdi:lightning-bolt", "performance": "mdi:rocket-launch", "off": "mdi:power"}}}}}
        }}"""), true, listOf("climate", "water_heater"))
        store.putLocal(hall)
        store.putLocal(boiler)
    }

    @After fun restore() {
        HaDisplay.reset()
        HaLocale.set(language, notify = false)
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) List(v.childCount) { all(v.getChildAt(it)) }.flatten() else emptyList()

    private fun json(entity: String, features: Array<out String>) =
        """{"type": "thermostat", "entity": "$entity", "features": [${features.joinToString()}]}"""

    /** The card on screen, [height] CSS px tall (a sections cell) or as tall as it wants (a masonry column). */
    private fun card(vararg features: String, entity: String = "climate.hall", height: Int = ViewGroup.LayoutParams.WRAP_CONTENT): ThermostatCardView {
        val view = ThermostatCardView(ctx, LovelaceParser.parseCard(JSONObject(json(entity, features))))
        host.removeAllViews()
        host.addView(view, FrameLayout.LayoutParams(400, height))
        showWindow(activity.window.decorView)
        idle()
        return view
    }

    private inline fun <reified T : View> shown(v: View) = all(v).filterIsInstance<T>().filter { it.isShown }
    private fun icons(v: View) = shown<MdiIconView>(v).map { it.icon }
    private fun top(card: View, v: View): Int = generateSequence(v) { (it.parent as? View)?.takeIf { p -> p !== card } }.sumOf { it.top }

    private fun tapOption(select: HaControlSelect, i: Int) {
        (select.getChildAt(i)).performClick()
        idle()
    }

    private fun touch(v: View, x: Float) {
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 0, action, x, v.height / 2f, 0)
            v.dispatchTouchEvent(e)
            e.recycle()
        }
        idle()
    }

    @Test
    fun theCardsFeaturesAreClaimedAndAnythingElseFallsBack() {
        fun reason(entity: String, vararg f: String) = WebFallback.cardReason(LovelaceParser.parseCard(JSONObject(json(entity, f))))
        for (type in listOf("climate-hvac-modes", "climate-preset-modes", "climate-fan-modes", "climate-swing-modes",
            "climate-swing-horizontal-modes", "target-temperature", "target-humidity")) {
            assertNull(type, reason("climate.hall", """{"type": "$type"}"""))
        }
        assertNull(reason("water_heater.boiler", """{"type": "water-heater-operation-modes", "style": "dropdown", "operation_modes": ["eco"]}"""))
        assertNotNull(reason("climate.hall", """{"type": "toggle"}"""))
        assertNotNull(reason("climate.hall", """{"type": "custom:my-feature"}"""))
        assertNotNull(reason("climate.hall", """{"type": "climate-hvac-modes", "style": "buttons"}"""))
    }

    @Test
    fun theModesShowInHasOrderInTheStatesColorAndSetTheMode() {
        val select = shown<HaControlSelect>(card("""{"type": "climate-hvac-modes"}""")).single()
        // HVAC_MODES' order (auto, heat_cool, heat, cool, dry, fan_only, off), reversed.
        assertEquals(listOf("mdi:power", "mdi:fan", "mdi:snowflake", "mdi:fire", "mdi:thermostat-auto"), icons(select))
        val fill = select.getChildAt(3).background as android.graphics.drawable.GradientDrawable
        assertEquals(HaStateColor.of(ctx, hall), fill.color!!.defaultColor)
        tapOption(select, 2)
        assertEquals("""climate.set_hvac_mode {"entity_id":"climate.hall","hvac_mode":"cool"}""", calls.single())
        // The mode it's already in sends nothing.
        tapOption(select, 2)
        assertEquals(1, calls.size)
    }

    @Test
    fun theModeDropdownListsTheConfiguredModesWithTheirIcons() {
        val menu = shown<HaSelectMenuBox>(card("""{"type": "climate-hvac-modes", "style": "dropdown", "hvac_modes": ["heat", "off", "dry"]}""")).single()
        assertEquals(listOf("mdi:fire", "mdi:menu-down"), icons(menu))
        menu.performClick()
        idle()
        // ha-control-select-menu's `_renderOption` draws an option's iconPath, which every hvac mode has.
        val rows = activity.shownDropdown().dropdownRows()
        assertEquals(listOf("mdi:fire", "mdi:power"), rows.map { r -> all(r).filterIsInstance<MdiIconView>().single().icon })
        rows[1].performClick()
        idle()
        assertEquals("""climate.set_hvac_mode {"entity_id":"climate.hall","hvac_mode":"off"}""", calls.single())
    }

    @Test
    fun anAttributeModesIconsTakeTheStatesColor() {
        val select = shown<HaControlSelect>(card("""{"type": "climate-preset-modes", "style": "icons"}""")).single()
        assertEquals(listOf("mdi:circle-medium", "mdi:leaf"), icons(select))
        assertEquals(HaStateColor.of(ctx, hall), (select.getChildAt(1).background as android.graphics.drawable.GradientDrawable).color!!.defaultColor)
        tapOption(select, 0)
        assertEquals("""climate.set_preset_mode {"entity_id":"climate.hall","preset_mode":"none"}""", calls.single())
    }

    @Test
    fun aWaterHeatersModesShowInHasOrderAndSetTheOperationMode() {
        val select = shown<HaControlSelect>(card("""{"type": "water-heater-operation-modes"}""", entity = "water_heater.boiler")).single()
        // OPERATION_MODES (electric, gas, heat_pump, eco, performance, high_demand, off), reversed.
        assertEquals(listOf("mdi:power", "mdi:rocket-launch", "mdi:leaf", "mdi:lightning-bolt"), icons(select))
        tapOption(select, 1)
        assertEquals("""water_heater.set_operation_mode {"entity_id":"water_heater.boiler","operation_mode":"performance"}""", calls.single())
        // The state is the mode: the pick shows at once.
        assertEquals("performance", store["water_heater.boiler"]?.state)
    }

    @Test
    fun aWaterHeatersDropdownKeepsTheConfiguredOrder() {
        val view = card("""{"type": "water-heater-operation-modes", "style": "dropdown", "operation_modes": ["eco", "off", "gas"]}""", entity = "water_heater.boiler")
        val menu = shown<HaSelectMenuBox>(view).single()
        assertEquals(listOf("mdi:leaf", "mdi:menu-down"), icons(menu))
        menu.performClick()
        idle()
        assertEquals(listOf("mdi:leaf", "mdi:power"), activity.shownDropdown().dropdownRows().map { r -> all(r).filterIsInstance<MdiIconView>().single().icon })
        // Unavailable: disabled, and `unavailable` has only the attribute's default icon.
        store.putLocal(boiler.copy(state = "unavailable"))
        idle()
        assertFalse(menu.isEnabled)
        assertEquals("mdi:circle-medium", icons(menu).first())
    }

    @Test
    fun theTargetTemperatureIsSentThroughTheEntitysDomainASecondLater() {
        for ((entity, domain) in listOf("climate.hall" to "climate", "water_heater.boiler" to "water_heater")) {
            calls.clear()
            val view = card("""{"type": "target-temperature"}""", entity = entity)
            val plus = shown<View>(view).last { it.contentDescription == dev.glassworks.engine.vitro.data.HaText.ui("ui.components.number-buttons.increment") }
            plus.performClick()
            idle(900)
            assertTrue(calls.isEmpty())
            idle(200)
            val value = if (domain == "climate") "21.5" else "50.5"
            assertEquals("""$domain.set_temperature {"entity_id":"$entity","temperature":$value}""", calls.single())
        }
    }

    @Test
    fun theTargetTemperatureSliderReadsItsDegreesAndMovesByItsStep() {
        val slider = shown<HaHorizontalSliderView>(card("""{"type": "target-temperature", "style": "slider"}""")).single()
        assertEquals("21 °C", slider.createAccessibilityNodeInfo().stateDescription.toString().replace('\u00A0', ' '))
        assertTrue(slider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        assertEquals("21.5 °C", slider.createAccessibilityNodeInfo().stateDescription.toString().replace('\u00A0', ' '))
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) slider.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_RIGHT))
        idle(1100)
        assertEquals("""climate.set_temperature {"entity_id":"climate.hall","temperature":22}""", calls.single())
        // The ends are the climate's own.
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) slider.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_MOVE_END))
        idle(1100)
        assertEquals("""climate.set_temperature {"entity_id":"climate.hall","temperature":30}""", calls.last())
    }

    @Test
    fun theSwingModesSetTheirOwnAttribute() {
        store.putLocal(hall.copy(attributes = hall.attributes + mapOf("supported_features" to (32 or 512), "swing_modes" to listOf("off", "vertical"),
            "swing_mode" to "off", "swing_horizontal_modes" to listOf("off", "on"), "swing_horizontal_mode" to "off")))
        val selects = shown<HaControlSelect>(card("""{"type": "climate-swing-modes", "style": "icons"}""", """{"type": "climate-swing-horizontal-modes", "style": "icons"}"""))
        tapOption(selects[0], 1)
        tapOption(selects[1], 1)
        assertEquals(listOf("""climate.set_swing_mode {"entity_id":"climate.hall","swing_mode":"vertical"}""",
            """climate.set_swing_horizontal_mode {"entity_id":"climate.hall","swing_horizontal_mode":"on"}"""), calls)
    }

    @Test
    fun aModeListThatIsntAListGoesToHa() {
        // HA's filterModes throws on it.
        val card = { f: String -> LovelaceParser.parseCard(JSONObject(json("climate.hall", arrayOf(f)))) }
        assertNotNull(WebFallback.cardReason(card("""{"type": "climate-hvac-modes", "hvac_modes": "heat"}""")))
        assertNotNull(WebFallback.cardReason(card("""{"type": "climate-preset-modes", "preset_modes": "eco"}""")))
        assertNull(WebFallback.cardReason(card("""{"type": "climate-hvac-modes", "hvac_modes": ["heat"]}""")))
    }

    @Test
    fun theTargetHumidityIsSetInStepsWithinItsRange() {
        val view = card("""{"type": "target-humidity"}""", """{"type": "target-humidity", "style": "buttons"}""")
        val slider = shown<HaHorizontalSliderView>(view).single()
        assertEquals(0.2f, slider.value, 0.001f)
        // The middle, 55 %, is a step of 5.
        touch(slider, slider.width / 2f)
        assertEquals("""climate.set_humidity {"entity_id":"climate.hall","humidity":55}""", calls.single())
        assertTrue(shown<TextView>(view).any { it.text.toString() == "55%" })
        shown<View>(view).last { it.contentDescription == dev.glassworks.engine.vitro.data.HaText.ui("ui.components.number-buttons.decrement") }.performClick()
        idle()
        assertEquals("""climate.set_humidity {"entity_id":"climate.hall","humidity":50}""", calls.last())
        assertEquals(2, calls.size)
        // A climate without TARGET_HUMIDITY has neither.
        store.putLocal(hall.copy(attributes = hall.attributes + ("supported_features" to 1)))
        idle()
        assertTrue(shown<HaHorizontalSliderView>(view).isEmpty())
    }

    private fun withGap(gap: String, tile: Boolean): ViewGroup {
        val theme = ThemeCatalog.ThemeDefinition(mapOf("ha-card-feature-gap" to gap))
        val context = testContext(activity, store, testTheme(catalog = ThemeCatalog(themes = mapOf("Test" to theme)), name = "Test"))
        val features = arrayOf("""{"type":"climate-hvac-modes"}""", """{"type":"climate-swing-modes"}""", """{"type":"climate-preset-modes"}""")
        val raw = JSONObject(json("climate.hall", features))
        val view = if (tile) TileCardView(context, LovelaceParser.parseCard(raw.put("type", "tile")))
        else ThermostatCardView(context, LovelaceParser.parseCard(raw))
        host.removeAllViews()
        host.addView(view, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT))
        showWindow(activity.window.decorView)
        idle()
        return if (tile) shown<FeatureColumn>(view).single() else shown<CardFeaturesBox>(view).single()
    }

    @Test fun aTilesGapIncludesTheEmptyFeatureButDoesNotChangeTheBottomPadding() {
        for ((raw, gap) in listOf("5px" to 5, "0" to 0, "-4px" to 0, "5" to 0, "invalid" to 0, "4px 8px" to 0, "calc(4px + 2px)" to 12, "2vw" to 12)) {
            val column = withGap(raw, true)
            assertEquals(raw, gap * 2, column.getChildAt(3).top - column.getChildAt(1).bottom)
            assertEquals(raw, 12, column.height - column.getChildAt(3).bottom)
        }
    }

    @Test fun theDialReservesTheGridGapsAndTheFixedBottomPadding() {
        val box = withGap("7px", false)
        assertEquals(42 * 2 + 7 * 2 + 12, box.height)
        assertEquals(14, box.getChildAt(2).top - box.getChildAt(0).bottom)
        assertEquals(12, box.height - box.getChildAt(2).bottom)
    }

    @Test
    fun theFeaturesTakeTheirRowsUnderTheDialAndAnUnsupportedOneKeepsItsGap() {
        // hui-card-features: 42 px rows 12 px apart, 12 px of padding at the sides and the bottom; the dial has the rest.
        val height = 400
        fun dialBox(v: View) = (all(v).filterIsInstance<ThermostatDialView>().single().parent as View).height
        val plain = dialBox(card(height = height))
        val two = card("""{"type": "climate-hvac-modes"}""", """{"type": "climate-preset-modes"}""", height = height)
        val select = shown<HaControlSelect>(two).single()
        val menu = shown<HaSelectMenuBox>(two).single()
        assertEquals(42, select.height)
        assertEquals(top(two, select) + 42 + 12, top(two, menu))
        assertEquals(height - two.paddingBottom - 12, top(two, menu) + menu.height)
        assertEquals(400 - two.paddingLeft - two.paddingRight - 24, select.width)
        assertEquals(plain - (42 * 2 + 12 + 12), dialBox(two))
        // An empty grid item is 0 px tall, but the gap beside it stays.
        val swing = """{"type": "climate-swing-modes"}"""
        assertEquals(plain - (42 + 12 + 12), dialBox(card(swing, """{"type": "climate-hvac-modes"}""", height = height)))
        assertEquals(plain - (12 + 12), dialBox(card(swing, swing, height = height)))
        assertEquals(plain - 12, dialBox(card(swing, height = height)))
    }

    @Test
    fun aRightToLeftPageRunsTheModesFromTheRight() {
        HaLocale.set(language.copy(language = "he"), notify = false)
        val select = shown<HaControlSelect>(card("""{"type": "climate-hvac-modes"}""")).single()
        assertTrue("${select.getChildAt(0).left} right of ${select.getChildAt(1).left}", select.getChildAt(0).left > select.getChildAt(1).left)
    }

    @Test
    fun aRightToLeftPageMirrorsTheMenuAndTheStepsAndNamesTheActionInItsLanguage() {
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject()
            .put("component.climate.entity_component._.state_attributes.hvac_action.state.heating", "מחמם")), true, listOf("climate"))
        store.putLocal(hall.copy(attributes = hall.attributes + ("hvac_action" to "heating")))
        fun x(card: View, v: View) = generateSequence(v) { (it.parent as? View)?.takeIf { p -> p !== card } }.sumOf { it.left }
        fun step(card: View, name: String) = x(card, shown<View>(card).first { it.contentDescription == name })
        val dots = { card: View -> x(card, shown<MdiIconView>(card).first { it.icon == "mdi:dots-vertical" }) }
        val ltr = card()
        assertTrue(dots(ltr) > ltr.width / 2)
        assertTrue(step(ltr, "Decrease temperature") < step(ltr, "Increase temperature"))
        assertTrue(all(ltr).filterIsInstance<ThermostatDialView>().single().contentDescription.startsWith("מחמם"))
        HaLocale.set(language.copy(language = "he"), notify = false)
        val rtl = card()
        assertTrue(dots(rtl) < rtl.width / 2)
        assertTrue(step(rtl, "Decrease temperature") > step(rtl, "Increase temperature"))
    }

    @Test
    fun anUnavailableClimateDisablesItsFeatures() {
        val view = card("""{"type": "climate-hvac-modes"}""", """{"type": "climate-fan-modes"}""", """{"type": "target-temperature"}""",
            """{"type": "target-humidity"}""", """{"type": "target-humidity", "style": "buttons"}""")
        store.putLocal(hall.copy(state = "unavailable", attributes = hall.attributes - "temperature" - "humidity"))
        idle()
        val select = shown<HaControlSelect>(view).single()
        assertTrue((0 until select.childCount).none { select.getChildAt(it).isEnabled })
        assertFalse(shown<HaSelectMenuBox>(view).single().isEnabled)
        for (v in all(view)) if (v !== view && v !is ThermostatDialView && v.isClickable && v.isEnabled && v.contentDescription != "More info" &&
            generateSequence(v) { it.parent as? View }.any { it.javaClass.simpleName == "CardFeaturesBox" }) v.performClick()
        shown<HaHorizontalSliderView>(view).forEach { touch(it, it.width / 2f) }
        idle(1100)
        assertTrue(calls.toString(), calls.isEmpty())
    }

    @Test
    fun aCardThatLeavesAndComesBackFollowsItsEntityOnce() {
        val before = store.listenerCount("climate.hall")
        val view = card("""{"type": "climate-hvac-modes"}""", """{"type": "target-temperature"}""", """{"type": "target-humidity", "style": "buttons"}""")
        val following = store.listenerCount("climate.hall")
        fun plus(i: Int) = shown<View>(view).filter { it.contentDescription == dev.glassworks.engine.vitro.data.HaText.ui("ui.components.number-buttons.increment") }[i]
        val lp = view.layoutParams
        // A target waiting out its second when the card leaves is dropped, and the entity's shows again on its return.
        plus(0).performClick()
        repeat(3) {
            host.removeView(view)
            idle(1100)
            assertEquals(before, store.listenerCount("climate.hall"))
            host.addView(view, lp)
            idle(1100)
            assertEquals(following, store.listenerCount("climate.hall"))
        }
        assertTrue(calls.toString(), calls.isEmpty())
        assertTrue(shown<TextView>(view).any { it.text.toString().startsWith("21.0") })
        // Then each control calls once.
        tapOption(shown<HaControlSelect>(view).single(), 2)
        plus(0).performClick()
        idle(1100)
        plus(1).performClick()
        idle()
        assertEquals(listOf("climate.set_hvac_mode", "climate.set_temperature", "climate.set_humidity"), calls.map { it.substringBefore(' ') })
        // Rebuilt (a new card in its place): the old one follows nothing.
        card("""{"type": "climate-hvac-modes"}""")
        host.removeAllViews()
        idle()
        assertEquals(before, store.listenerCount("climate.hall"))
    }

    @Test
    fun thermostatCardUpdatesDialUnitWhenHaConfigArrives() {
        var config = JSONObject()
        val unitCtx = testContext(activity, store, session = testSession(store, haConfig = { config },
            callServiceThen = { domain, service, data, _, done -> calls += "$domain.$service $data"; done(true) }))
        store.putLocal(EntityState("climate.f_room", "heat", mapOf(
            "supported_features" to 1, "hvac_modes" to listOf("off", "heat"),
            "min_temp" to 50, "max_temp" to 90, "temperature" to 70, "current_temperature" to 68,
        )))
        store.putLocal(EntityState("water_heater.f_tank", "eco", mapOf(
            "supported_features" to 3, "operation_list" to listOf("off", "eco"),
            "min_temp" to 100, "max_temp" to 140, "temperature" to 120, "current_temperature" to 118,
        )))
        val climateCard = ThermostatCardView(unitCtx, LovelaceParser.parseCard(JSONObject("""{"type": "thermostat", "entity": "climate.f_room"}""")))
        val heaterCard = ThermostatCardView(unitCtx, LovelaceParser.parseCard(JSONObject("""{"type": "thermostat", "entity": "water_heater.f_tank"}""")))
        host.removeAllViews()
        host.addView(climateCard, FrameLayout.LayoutParams(400, 400))
        host.addView(heaterCard, FrameLayout.LayoutParams(400, 400))
        showWindow(activity.window.decorView)
        idle()
        val climateDial = all(climateCard).filterIsInstance<ThermostatDialView>().single()
        val heaterDial = all(heaterCard).filterIsInstance<ThermostatDialView>().single()
        assertTrue("before config: ${climateDial.contentDescription}", climateDial.contentDescription.toString().contains("°C"))
        assertTrue("before config: ${heaterDial.contentDescription}", heaterDial.contentDescription.toString().contains("°C"))

        config = JSONObject().put("version", "2027.1.0").put("unit_system", JSONObject().put("temperature", "°F"))
        store.renotifyAll()
        idle()

        assertTrue("climate dial after config: ${climateDial.contentDescription}", climateDial.contentDescription.toString().contains("°F"))
        assertFalse("climate dial must not keep °C: ${climateDial.contentDescription}", climateDial.contentDescription.toString().contains("°C"))
        assertTrue("water heater dial after config: ${heaterDial.contentDescription}", heaterDial.contentDescription.toString().contains("°F"))
        assertFalse("water heater dial must not keep °C: ${heaterDial.contentDescription}", heaterDial.contentDescription.toString().contains("°C"))

        climateDial.nudge(1)
        idle(1100)
        assertEquals("""climate.set_temperature {"entity_id":"climate.f_room","temperature":71}""", calls.last())
    }
}
