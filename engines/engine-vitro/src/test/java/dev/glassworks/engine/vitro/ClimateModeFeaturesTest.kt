/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaControlSelect
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/**
 * HA's climate fan, preset, swing and horizontal swing mode features (frontend 20261125.5,
 * `HuiModeSelectCardFeatureBase`), drawn natively on a tile (#3342).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h800dp-port-mdpi")
class ClimateModeFeaturesTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    /** HA refuses the calls: the optimistic value goes back. */
    private var refuse = false
    private val ctx by lazy {
        testContext(activity, store, session = testSession(store,
            callServiceThen = { domain, service, data, _, done -> calls += "$domain.$service $data"; done(!refuse) }))
    }
    private val hall = EntityState("climate.hall", "cool", mapOf(
        "supported_features" to (1 or 8 or 16 or 32 or 512),
        "fan_modes" to listOf("auto", "low", "high"), "fan_mode" to "low",
        "preset_modes" to listOf("none", "eco"), "preset_mode" to "eco",
        "swing_modes" to listOf("off", "vertical"), "swing_mode" to "off",
        "swing_horizontal_modes" to listOf("off", "on"), "swing_horizontal_mode" to "on",
    ))

    @Before fun setup() {
        dev.glassworks.engine.vitro.ui.MdiIcons.init(activity)
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject()
            .put("component.climate.entity_component._.state_attributes.fan_mode.name", "Fan mode")
            .put("component.climate.entity_component._.state_attributes.fan_mode.state.auto", "Auto")
            .put("component.climate.entity_component._.state_attributes.fan_mode.state.low", "Low")
            .put("component.climate.entity_component._.state_attributes.fan_mode.state.high", "High")
            .put("component.climate.entity_component._.state_attributes.preset_mode.state.eco", "Eco")
            .put("component.climate.entity_component._.state_attributes.swing_mode.state.vertical", "Vertical")), true, listOf("climate"))
        HaDisplay.applyIcons(JSONObject("""{"resources": {"climate": {"_": {"state_attributes": {
            "fan_mode": {"default": "mdi:circle-medium", "state": {"auto": "mdi:fan-auto", "low": "mdi:fan-speed-1", "high": "mdi:fan-speed-3"}},
            "preset_mode": {"default": "mdi:circle-medium", "state": {"eco": "mdi:leaf"}},
            "swing_mode": {"default": "mdi:arrow-oscillating", "state": {"off": "mdi:arrow-oscillating-off", "vertical": "mdi:arrow-up-down"}},
            "swing_horizontal_mode": {"default": "mdi:circle-medium", "state": {"off": "mdi:arrow-oscillating-off", "on": "mdi:arrow-expand-horizontal"}}
        }}}}}"""), true, listOf("climate"))
        store.putLocal(hall)
    }

    @After fun restore() = HaDisplay.reset()

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) List(v.childCount) { all(v.getChildAt(it)) }.flatten() else emptyList()

    private fun tile(vararg features: String): View {
        val card = LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "climate.hall", "features": [${features.joinToString()}]}"""))
        val view = TileCardView(ctx, card)
        activity.setContentView(view)
        showWindow(activity.window.decorView)
        idleMainLooper()
        return view
    }

    private fun shownMenus(view: View) = all(view).filterIsInstance<HaSelectMenuBox>().filter { it.isShown }

    @Test
    fun theFourFeaturesAreDrawnNatively() {
        for (type in listOf("climate-fan-modes", "climate-preset-modes", "climate-swing-modes", "climate-swing-horizontal-modes")) {
            val card = LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "climate.hall", "features": [{"type": "$type"}]}"""))
            assertNull(type, WebFallback.cardReason(card))
        }
    }

    @Test
    fun theDropdownShowsTheCurrentModesIconAndNameAndListsEachModeWithItsIcon() {
        val menu = shownMenus(tile("""{"type": "climate-fan-modes"}""")).single()
        val icons = all(menu).filterIsInstance<MdiIconView>()
        assertEquals(listOf("mdi:fan-speed-1", "mdi:menu-down"), icons.map { it.icon })
        assertEquals("Low", all(menu).filterIsInstance<TextView>().single().text.toString())
        assertEquals("Fan mode", menu.contentDescription.toString())

        menu.performClick()
        idleMainLooper()
        val rows = activity.shownDropdown().dropdownRows()
        assertEquals(listOf("Auto", "Low", "High"), rows.map { it.contentDescription.toString() })
        assertEquals(listOf("mdi:fan-auto", "mdi:fan-speed-1", "mdi:fan-speed-3"), rows.map { (it.getChildAt(0) as MdiIconView).icon })
        assertEquals(listOf(false, true, false), rows.map { it.isSelected })
        assertEquals(ctx.theme.primaryColor, (rows[1].getChildAt(0) as MdiIconView).tintColor)
        rows[2].performClick()
        idleMainLooper()
        assertEquals("""climate.set_fan_mode {"entity_id":"climate.hall","fan_mode":"high"}""", calls.single())
        assertEquals("mdi:fan-speed-3", icons[0].icon)
    }

    @Test
    fun aRefusedPickPutsTheModeBack() {
        refuse = true
        val menu = shownMenus(tile("""{"type": "climate-fan-modes"}""")).single()
        val value = all(menu).filterIsInstance<TextView>().single()
        menu.performClick()
        idleMainLooper()
        activity.shownDropdown().dropdownRows()[2].performClick()
        idleMainLooper()
        assertEquals("""climate.set_fan_mode {"entity_id":"climate.hall","fan_mode":"high"}""", calls.single())
        assertEquals("Low", value.text.toString())
        assertEquals("mdi:fan-speed-1", all(menu).filterIsInstance<MdiIconView>().first().icon)
    }

    @Test
    fun withoutAValueTheDropdownShowsItsSlotIconAndNoName() {
        store.putLocal(hall.copy(attributes = hall.attributes - "preset_mode"))
        val menu = shownMenus(tile("""{"type": "climate-preset-modes"}""")).single()
        assertEquals("mdi:tune-variant", all(menu).filterIsInstance<MdiIconView>().first().icon)
        assertEquals("", all(menu).filterIsInstance<TextView>().single().text.toString())
        // A value that isn't one of the configured modes keeps its icon but shows no name.
        store.putLocal(hall)
        idleMainLooper()
        val swing = shownMenus(tile("""{"type": "climate-swing-modes", "swing_modes": ["vertical"]}""")).single()
        assertEquals("mdi:arrow-oscillating-off", all(swing).filterIsInstance<MdiIconView>().first().icon)
        assertEquals("", all(swing).filterIsInstance<TextView>().single().text.toString())
        swing.performClick()
        idleMainLooper()
        assertEquals(listOf("Vertical"), activity.shownDropdown().dropdownRows().map { it.contentDescription.toString() })
    }

    @Test
    fun iconsStyleShowsTheConfiguredModesAsIconsAndSetsTheAttribute() {
        val view = tile("""{"type": "climate-swing-horizontal-modes", "style": "icons", "swing_horizontal_modes": ["on", "off", "both"]}""")
        val select = all(view).filterIsInstance<HaControlSelect>().single { it.isShown }
        val icons = all(select).filterIsInstance<MdiIconView>()
        assertEquals(listOf("mdi:arrow-expand-horizontal", "mdi:arrow-oscillating-off"), icons.map { it.icon })
        assertTrue(all(select).filterIsInstance<TextView>().none { it.isShown && it.text.isNotEmpty() })
        (icons[1].parent.parent as View).performClick()
        idleMainLooper()
        assertEquals("""climate.set_swing_horizontal_mode {"entity_id":"climate.hall","swing_horizontal_mode":"off"}""", calls.single())
    }

    @Test
    fun aClimateWithoutTheFeatureOrUnavailableHidesOrDisablesIt() {
        store.putLocal(hall.copy(attributes = hall.attributes + ("supported_features" to (1 or 8))))
        val view = tile("""{"type": "climate-fan-modes"}""", """{"type": "climate-preset-modes"}""")
        assertEquals(1, shownMenus(view).size)
        store.putLocal(hall.copy(state = "unavailable", attributes = hall.attributes + ("supported_features" to (1 or 8))))
        idleMainLooper()
        val menu = shownMenus(view).single()
        assertFalse(menu.isEnabled)
        // ha-control-select-menu only disables itself: the current mode keeps its icon and name, greyed.
        assertEquals("mdi:fan-speed-1", all(menu).filterIsInstance<MdiIconView>().first().icon)
        assertEquals("Low", all(menu).filterIsInstance<TextView>().single().text.toString())
        menu.performClick()
        idleMainLooper()
        assertTrue(calls.isEmpty())
        // `unknown` isn't unavailable: the dropdown stays enabled and reads the mode.
        store.putLocal(hall.copy(state = "unknown", attributes = hall.attributes + ("supported_features" to (1 or 8))))
        idleMainLooper()
        assertTrue(menu.isEnabled)
        assertEquals("Low", all(menu).filterIsInstance<TextView>().single().text.toString())
    }

    @Test
    fun aRightToLeftPagePutsEachOptionsIconAfterItsLabel() {
        val previous = dev.glassworks.engine.vitro.data.HaLocale.current
        dev.glassworks.engine.vitro.data.HaLocale.set(previous.copy(language = "he"), notify = false)
        try {
            val menu = shownMenus(tile("""{"type": "climate-fan-modes"}""")).single()
            menu.performClick()
            idleMainLooper()
            val row = activity.shownDropdown().dropdownRows()[0] as LinearLayout
            assertTrue(row.getChildAt(0) is TextView)
            assertEquals("mdi:fan-auto", (row.getChildAt(1) as MdiIconView).icon)
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(previous, notify = false)
        }
    }

    @Test
    fun aPickFromAMenuLeftOpenSendsOnlyWhatTheClimateStillOffers() {
        // CodeRabbit's #3400 thread: the dropdown can stay open while the climate goes unavailable or drops the mode. A
        // pick then sends nothing and changes nothing; an `unknown` climate still takes one, as HA's menu stays enabled.
        fun pickAfter(next: EntityState, row: Int) {
            store.putLocal(hall)
            val menu = shownMenus(tile("""{"type": "climate-fan-modes"}""")).single()
            menu.performClick()
            idleMainLooper()
            val rows = activity.shownDropdown().dropdownRows()
            store.putLocal(next)
            idleMainLooper()
            rows[row].performClick()
            idleMainLooper()
        }
        pickAfter(hall.copy(state = "unavailable"), 2)
        assertTrue(calls.toString(), calls.isEmpty())
        assertEquals("low", store["climate.hall"]?.attributes?.get("fan_mode"))
        pickAfter(hall.copy(attributes = hall.attributes + ("fan_modes" to listOf("auto", "low"))), 2)
        assertTrue("high is no longer offered: $calls", calls.isEmpty())
        pickAfter(hall.copy(attributes = hall.attributes + ("supported_features" to 1)), 2)
        assertTrue("the fan mode isn't supported any more: $calls", calls.isEmpty())
        pickAfter(hall.copy(state = "unknown"), 2)
        assertEquals("""climate.set_fan_mode {"entity_id":"climate.hall","fan_mode":"high"}""", calls.single())
    }

    @Test
    fun aRightToLeftPageKeepsALongLabelBesideItsIcon() {
        // CodeRabbit's #3400 thread: in a right-to-left row the label comes first, and a label wider than the menu took
        // the whole row, pushing its icon out. The label gets only the room beside the 24 px icon and its gap.
        val long = "superturbo".repeat(12)
        store.putLocal(hall.copy(attributes = hall.attributes + ("fan_modes" to listOf("auto", long))))
        val previous = dev.glassworks.engine.vitro.data.HaLocale.current
        dev.glassworks.engine.vitro.data.HaLocale.set(previous.copy(language = "he"), notify = false)
        try {
            val menu = shownMenus(tile("""{"type": "climate-fan-modes"}""")).single()
            menu.performClick()
            idleMainLooper()
            val row = activity.shownDropdown().dropdownRows()[1] as LinearLayout
            val label = row.getChildAt(0) as TextView
            val glyph = row.getChildAt(1) as MdiIconView
            val dp = activity.resources.displayMetrics.density
            assertEquals((24 * dp).toInt(), glyph.width)
            assertTrue("the icon inside the row: ${glyph.left}..${glyph.right} of ${row.width}", glyph.left >= 0 && glyph.right <= row.width - row.paddingRight)
            assertTrue("the label before it: ${label.left}..${label.right}, icon at ${glyph.left}", label.right <= glyph.left && label.left >= row.paddingLeft)
            // A short label still sits against its icon, at the row's right.
            val short = activity.shownDropdown().dropdownRows()[0] as LinearLayout
            val shortGlyph = short.getChildAt(1)
            val shortLabel = short.getChildAt(0) as TextView
            assertEquals(short.width - short.paddingRight, shortGlyph.right)
            val gap = shortGlyph.left - (shortGlyph.layoutParams as LinearLayout.LayoutParams).leftMargin
            val textEnd = shortLabel.left + shortLabel.totalPaddingLeft + shortLabel.layout.getLineRight(0)
            assertTrue("the label's text ends where its icon's gap begins: $textEnd vs $gap", kotlin.math.abs(textEnd - gap) <= 1f)
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(previous, notify = false)
        }
    }
}
