/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.MushroomLightCardView
import dev.glassworks.engine.vitro.cards.MushroomNumberCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.weatherChipLabel
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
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
 * The arms of Mushroom 5.3.0 that act rather than draw, and the state changes a static parity capture can't see
 * (engines/engine-vitro/docs/source-audit/mushroom.md): unavailable and back, missing and found, controls while
 * unavailable, `color` versus `icon_color`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomTemplateSourceTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val moreInfo = mutableListOf<String>()
    private val calls = mutableListOf<String>()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { d, svc, data, _ -> calls += "$d.$svc ${data?.opt("value")}" },
        navigate = {}, openMoreInfo = { moreInfo += it },
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    @Test
    fun noHoldActionByDefaultSoALongPressIsTheTap() {
        store.putLocal(EntityState("light.porch", "on", mapOf("friendly_name" to "Porch")))
        val c = TileCardView(ctx(), card("""{"type": "custom:mushroom-template-card", "entity": "light.porch", "primary": "Porch"}"""))
        assertTrue(c.isClickable)
        assertFalse(c.isLongClickable)
        c.performClick()
        assertEquals(listOf("light.porch"), moreInfo)
        val held = TileCardView(ctx(), card("""{"type": "custom:mushroom-template-card", "entity": "light.porch",
            "hold_action": {"action": "more-info"}}"""))
        assertTrue(held.isLongClickable)
    }

    @Test
    fun withoutAnEntityOrAnActionTheCardIsNotAButton() {
        // setConfig sets tap_action only with an entity: without one, _hasCardAction is false.
        assertFalse(TileCardView(ctx(), card("""{"type": "custom:mushroom-template-card", "primary": "Hello"}""")).isClickable)
        assertTrue(TileCardView(ctx(), card("""{"type": "custom:mushroom-template-card", "primary": "Hello",
            "tap_action": {"action": "navigate", "navigation_path": "/lovelace/0"}}""")).isClickable)
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** Whether Mushroom's unavailable badge (`mdi:help` in a disc) shows on [card]. */
    private fun helpBadgeShown(card: View) = all(card).filterIsInstance<MdiIconView>()
        .any { it.icon == "mdi:help" && (it.parent as View).visibility == View.VISIBLE && isBadge(it) }

    private fun isBadge(icon: MdiIconView): Boolean = (icon.parent as? ViewGroup)?.let { it.childCount == 1 } == true

    private fun put(id: String, state: String, attrs: Map<String, Any?> = emptyMap()) {
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to id.substringAfter('.')) + attrs))
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun theUnavailableBadgeGoesWhenTheEntityComesBackOnACardWithControls() {
        val dims = mapOf("supported_color_modes" to listOf("brightness"), "brightness" to 128)
        put("light.kitchen", "unavailable", dims)
        val card = MushroomLightCardView(ctx(), card("""{"type": "custom:mushroom-light-card", "entity": "light.kitchen", "show_brightness_control": true}"""))
        assertTrue(helpBadgeShown(card))
        put("light.kitchen", "on", dims)
        assertFalse(helpBadgeShown(card))
        put("light.kitchen", "unavailable", dims)
        assertTrue(helpBadgeShown(card))
    }

    @Test
    fun theUnavailableBadgeGoesWhenTheEntityComesBackOnACardDrawnWithTheTilesParts() {
        put("sensor.attic", "unavailable")
        val card = TileCardView(ctx(), card("""{"type": "custom:mushroom-entity-card", "entity": "sensor.attic"}"""))
        assertTrue(helpBadgeShown(card))
        put("sensor.attic", "21")
        assertFalse(helpBadgeShown(card))
    }

    @Test
    fun aMissingEntityHasNoActionsUntilItAppears() {
        store.markSnapshot(emptySet())
        val card = TileCardView(ctx(), card("""{"type": "custom:mushroom-entity-card", "entity": "sensor.renamed"}"""))
        ShadowLooper.idleMainLooper()
        assertTrue(all(card).filterIsInstance<android.widget.TextView>().any { it.text == "Entity not found" })
        assertFalse(card.isClickable)
        assertFalse(card.isLongClickable)
        put("sensor.renamed", "4")
        assertTrue(card.isClickable)
        assertTrue(card.isLongClickable)
        assertFalse(all(card).filterIsInstance<android.widget.TextView>().any { it.text == "Entity not found" })
        card.performClick()
        assertEquals(listOf("sensor.renamed"), moreInfo)
    }

    @Test
    fun theNumberCardsControlsAreDisabledWhileUnavailable() {
        val range = mapOf("min" to 0.0, "max" to 10.0, "step" to 1.0)
        put("input_number.volume", "4", range)
        val card = MushroomNumberCardView(ctx(), card("""{"type": "custom:mushroom-number-card", "entity": "input_number.volume", "display_mode": "buttons"}"""))
        val plus = all(card).first { it.contentDescription == "Increase" }
        plus.performClick()
        ShadowLooper.idleMainLooper(2000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(listOf("input_number.set_value 5"), calls)
        calls.clear()
        put("input_number.volume", "unavailable", range)
        assertFalse(plus.isEnabled)
        plus.performClick()
        ShadowLooper.idleMainLooper(2000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue(calls.toString(), calls.isEmpty())
        // No value to show, not the raw "unavailable".
        assertFalse(all(card).filterIsInstance<android.widget.TextView>().any { it.text == "unavailable" })
        put("input_number.volume", "6", range)
        assertTrue(plus.isEnabled)
        // `unknown`: Mushroom disables only `unavailable`, shows "-", and `_incrementValue` returns early when value == null.
        put("input_number.volume", "unknown", range)
        assertTrue(plus.isEnabled)
        assertTrue(all(card).filterIsInstance<android.widget.TextView>().any { it.text == "-" })
        plus.performClick()
        ShadowLooper.idleMainLooper(2000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue(calls.toString(), calls.isEmpty())
        // A slider is disabled too.
        put("number.fan_level", "unavailable", range)
        val slider = MushroomNumberCardView(ctx(), card("""{"type": "custom:mushroom-number-card", "entity": "number.fan_level"}"""))
        assertTrue(all(slider).none { it is dev.glassworks.engine.vitro.cards.HaHorizontalSliderView && it.isEnabled })
    }

    @Test
    fun colorWinsOverIconColorAndLayoutYieldsToVertical() {
        fun tint(json: String) = TileCardView(ctx(), card(json)).mushroom!!.iconColor
        val amber = tint("""{"type": "custom:mushroom-template-card", "icon": "mdi:lamp", "color": "amber"}""")
        assertEquals(amber, tint("""{"type": "custom:mushroom-template-card", "icon": "mdi:lamp", "color": "amber", "icon_color": "red"}"""))
        assertEquals(tint("""{"type": "custom:mushroom-template-card", "icon": "mdi:lamp", "color": "red"}"""),
            tint("""{"type": "custom:mushroom-template-card", "icon": "mdi:lamp", "icon_color": "red"}"""))
        // migrateTemplateCardConfig: `layout` sets `vertical` only when it isn't set.
        fun vertical(json: String) = (TileCardView(ctx(), card(json)).mushroom!!.row.orientation == android.widget.LinearLayout.VERTICAL)
        assertTrue(vertical("""{"type": "custom:mushroom-template-card", "primary": "A", "layout": "vertical"}"""))
        assertFalse(vertical("""{"type": "custom:mushroom-template-card", "primary": "A", "layout": "vertical", "vertical": false}"""))
    }

    @Test
    fun aThemeThatRedefinesAColorNameWinsOnTheTemplateCard() {
        // computeCssColor: `red` is var(--red-color), so the theme's own red is the icon's.
        val green = android.graphics.Color.rgb(0, 255, 0)
        val theme = ThemeResolver.resolve(ThemeCatalog(), true)
        val themed = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = theme.copy(vars = theme.vars + ("red-color" to "#00ff00")), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        assertEquals(green, TileCardView(themed, card("""{"type": "custom:mushroom-template-card", "icon": "mdi:lamp", "color": "red"}""")).mushroom!!.iconColor)
        assertEquals(green, TileCardView(themed, card("""{"type": "custom:mushroom-template-card", "icon": "mdi:lamp", "badge_icon": "mdi:alert", "badge_color": "red"}""")).mushroom!!.badgeColor)
    }

    @Test
    fun anIconOnlyCardIsNamedAndACardWithNothingDrawsNoRow() {
        store.putLocal(EntityState("light.sofa", "on", mapOf("friendly_name" to "Sofa lamp")))
        // No primary or secondary: TalkBack gets the entity's name, as the card's only words.
        val iconOnly = TileCardView(ctx(), card("""{"type": "custom:mushroom-template-card", "entity": "light.sofa", "icon": "mdi:sofa"}"""))
        assertEquals("Sofa lamp", iconOnly.contentDescription)
        // Nothing to draw at all (`icon || picture || primary || secondary` is false): no row.
        val empty = TileCardView(ctx(), card("""{"type": "custom:mushroom-template-card", "tap_action": {"action": "navigate", "navigation_path": "/x"}}"""))
        assertEquals(View.GONE, empty.mushroom!!.row.visibility)
        assertEquals("Navigate", empty.contentDescription)
    }

    @Test
    fun aNameIsNotThePrimaryLine() {
        // Mushroom 5.3.0's template card reads `primary` alone: `name` draws nothing, so the card is icon-only.
        val c = TileCardView(ctx(), card("""{"type": "custom:mushroom-template-card", "name": "Hall", "icon": "mdi:door"}"""))
        assertFalse(all(c).filterIsInstance<android.widget.TextView>().any { it.text?.toString() == "Hall" })
    }

    @Test
    fun aJsonNullIsNoContentForTheGrid() {
        fun rows(json: String) = dev.glassworks.engine.vitro.ui.HaGridSize.defaults(card(json)).rows
        // A YAML `primary:` with no value is a JSON null: no line, so no vertical extra row and no content row.
        assertEquals(1, rows("""{"type": "custom:mushroom-template-card", "vertical": true, "icon": "mdi:sofa", "primary": null}"""))
        assertEquals(0, rows("""{"type": "custom:mushroom-template-card", "primary": null}"""))
        assertEquals(2, rows("""{"type": "custom:mushroom-template-card", "vertical": true, "icon": "mdi:sofa", "primary": "Sofa"}"""))
    }

    @Test
    fun aCardWithNothingToShowHasAZeroPxRowAndKeepsItsBorders() {
        // template-card.ts renders only its ha-card when there's no icon, picture, primary or secondary (an entity
        // alone draws nothing: the card's icon is its own `icon`), and getGridOptions answers `rows: 0`. In
        // hui-grid-section the `.card` cell's fit-rows height `0 * (56 + 8) - 8` clamps to 0 and the invalid `span 0`
        // leaves one auto row: a 0 px row between the gaps. The ha-card inside keeps its two borders, drawn over the
        // cell (HA's host capture: a 2 px card slot; s-mushroom-template-primary-empty and -unset).
        val grid = dev.glassworks.engine.vitro.ui.HaGridSize
        for (json in listOf(
            """{"type": "custom:mushroom-template-card", "entity": "light.a", "primary": ""}""",
            """{"type": "custom:mushroom-template-card", "entity": "light.a"}""",
        )) assertEquals(json, dev.glassworks.engine.vitro.ui.HaGridSize(6, 1, 0.0), grid.of(card(json), element = null))
        // Anything to show is a row of its own: a secondary, an icon, or a feature.
        for (json in listOf(
            """{"type": "custom:mushroom-template-card", "entity": "light.a", "primary": "", "secondary": "On"}""",
            """{"type": "custom:mushroom-template-card", "entity": "light.a", "icon": "mdi:lamp"}""",
            """{"type": "custom:mushroom-template-card", "entity": "light.a", "features": [{"type": "toggle"}]}""",
        )) assertEquals(json, dev.glassworks.engine.vitro.ui.HaGridSize(6, 1), grid.of(card(json), element = null))
        // A `min_rows` of the config's own is a bound HA clamps to.
        assertEquals(1, grid.of(card("""{"type": "custom:mushroom-template-card", "primary": "", "grid_options": {"min_rows": 1}}"""), element = null).rows)

        // In the grid: the row is 0 px, so the card after it starts one gap lower, and the empty card is its borders.
        put("light.a", "on")
        val gap = (8 * activity.resources.displayMetrics.density).toInt()
        val layout = dev.glassworks.engine.vitro.ui.HaGridLayout(activity, 12, gap, gap, stretch = true)
        val empty = TileCardView(ctx(), card("""{"type": "custom:mushroom-template-card", "entity": "light.a"}"""))
        val next = View(activity)
        layout.addView(empty, dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(12, 0, 1))
        layout.addView(next, dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(12, 50, 1))
        layout.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout.layout(0, 0, 400, layout.measuredHeight)
        assertTrue("the card keeps its borders", empty.height > 0)
        assertEquals(empty.minimumHeight, empty.height)
        assertEquals(gap, next.top)
        assertEquals(gap + 50, layout.measuredHeight)
    }

    @Test
    fun theWeatherChipSaysUnknownForAMissingTemperature() {
        val chip = JSONObject("""{"type": "weather", "show_conditions": true, "show_temperature": true}""")
        assertEquals("Unavailable \u2E31 Unknown", weatherChipLabel(chip, EntityState("weather.home", "unavailable", emptyMap())))
        assertEquals("Unavailable", weatherChipLabel(JSONObject("""{"type": "weather", "show_conditions": true}"""), EntityState("weather.home", "unavailable", emptyMap())))
    }
}
