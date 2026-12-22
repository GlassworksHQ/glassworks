/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.HumidifierCardView
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFontContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Where a card feature's 20 px icons are drawn under their card's top at 1.5x, as Gecko draws HA's (#3459). Its boxes, read
 * in Firefox 1495 at `layout.css.devPixelsPerPx` 1.5 with HA 20261125.5: an `ha-icon`'s svg is 17.95 device px into a
 * 42 px row (13.45 into an inline 36 px one), a plain svg in the row's middle, 16.5 (12). A tile's rows below its info start
 * at a half px, its inline row and the thermostat's and humidifier's rows at a whole one. It paints an svg at the nearest
 * px, a half down the page: the bar of a − whose box starts at 1017.50 is on rows 1029 and 1030.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h1200dp-land-hdpi")
class FeatureIconOriginTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp get() = activity.resources.displayMetrics.density
    private val store = EntityStore().apply {
        putLocal(EntityState("climate.hall", "cool", mapOf("friendly_name" to "Hall", "supported_features" to 953, "temperature" to 22, "min_temp" to 7,
            "max_temp" to 30, "hvac_modes" to listOf("off", "heat", "cool"), "fan_modes" to listOf("auto", "low"), "fan_mode" to "low",
            "preset_modes" to listOf("none", "eco"), "preset_mode" to "eco", "swing_modes" to listOf("off", "on"), "swing_mode" to "off",
            "swing_horizontal_modes" to listOf("off", "on"), "swing_horizontal_mode" to "on")))
        putLocal(EntityState("humidifier.den", "on", mapOf("friendly_name" to "Den", "supported_features" to 1, "available_modes" to listOf("normal", "eco"),
            "mode" to "eco", "humidity" to 45, "min_humidity" to 30, "max_humidity" to 80)))
    }

    /** Every mode's icon is named after its feature, so a test can tell the rows apart. */
    @Before fun icons() {
        dev.glassworks.engine.vitro.ui.MdiIcons.init(activity)
        fun all(icon: String) = """{"default": "$icon"}"""
        HaDisplay.applyIcons(JSONObject("""{"resources": {
            "climate": {"_": {"state_attributes": {"fan_mode": ${all("mdi:fan")}, "preset_mode": ${all("mdi:leaf")}, "swing_mode": ${all("mdi:arrow-up-down")},
                "swing_horizontal_mode": ${all("mdi:arrow-expand-horizontal")}}}},
            "humidifier": {"_": {"state_attributes": {"mode": ${all("mdi:leaf")}}}}}}"""), true, listOf("climate", "humidifier"))
    }

    @After fun restore() = HaDisplay.reset()

    private class Above(context: android.content.Context, var exact: Float) : View(context), ExactHeight {
        override val exactHeightPx get() = exact
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Math.round(exact))
    }

    private fun View.all(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).all() } } ?: emptyList())

    private fun features(vararg f: String) = features(f.asList())

    private fun features(f: List<String>) = f.joinToString(",", "[", "]") { if (it.startsWith("{")) it else """{"type":"$it","style":"icons"}""" }

    private fun tile(features: String, more: String = "") = """{"type":"tile","entity":"climate.hall","features":$features$more}"""

    /** The card [json] says, in a sections grid under a block that ends [f] px off a whole one; [rows] 0 for its own height. */
    private fun laid(json: String, rows: Int, f: Float = 0f, ctx: VitroCardContext = testContext(activity, store, cardLayout = "grid")): View {
        val config = LovelaceParser.parseCard(JSONObject(json))
        val card = when (config.type) { "tile" -> TileCardView(ctx, config); "humidifier" -> HumidifierCardView(ctx, config); else -> ThermostatCardView(ctx, config) }
        val grid = HaGridLayout(activity, 1, 0, 0, false).apply {
            addView(Above(activity, 600f + f), HaGridLayout.LayoutParams(1))
            addView(card, if (rows == 0) HaGridLayout.LayoutParams(1) else HaGridLayout.LayoutParams.slot(1, rows * 56f + (rows - 1) * 8f, dp, rowSpan = rows))
        }
        grid.measure(MeasureSpec.makeMeasureSpec((498 * dp).toInt(), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        return card
    }

    /** Each row's icon tops under the card's, device px, from the top: one number a row, as a row's icons are level. */
    private fun tops(card: View): List<Int> = card.all().filterIsInstance<MdiIconView>()
        .filter { i -> i.icon !in setOf("mdi:dots-vertical", "mdi:menu-down") && generateSequence(i as View) { it.parent as? View }.takeWhile { it !== card }.all { it.visibility == View.VISIBLE } }
        .filter { i -> generateSequence(i as View) { it.parent as? View }.takeWhile { it !== card }.any { it.javaClass.simpleName in setOf("HaControlSelect", "ControlNumberButtons") || it is dev.glassworks.engine.vitro.cards.HaSelectMenuBox } }
        .map { i -> generateSequence(i as View) { it.parent as View }.takeWhile { it !== card }.sumOf { (it.top + it.translationY).toDouble() }.toInt() }.distinct()

    private val four = listOf("climate-fan-modes", "climate-preset-modes", "climate-swing-modes", "climate-swing-horizontal-modes")

    @Test fun aTilesModeIconsSitWhereHasIconLineDoes() {
        // GeckoView on run 50894824645: 162.45, 243.45, 324.45 and 405.45.
        assertEquals(listOf(162, 243, 324, 405), tops(laid(tile(features(four)), rows = 5)))
        // A row's own height, vertical, and beside the info: 101.45 and 181; 228.45; 28.45; 35.95 over 116 and 117.45.
        assertEquals(listOf(101, 181), tops(laid(tile(features("climate-fan-modes", "climate-hvac-modes")), rows = 0)))
        assertEquals(listOf(28), tops(laid(tile(features("climate-fan-modes"), ""","features_position":"inline""""), rows = 1)))
        assertEquals(listOf(36, 116, 117), tops(laid(tile(features("climate-fan-modes", "climate-hvac-modes", "climate-fan-modes"), ""","features_position":"inline""""), rows = 2)))
    }

    @Test fun aModesIconIsOnALineOfTheCardsFont() {
        // ha-control-select.ts sets no family, so its options inherit the card's: a theme's (which the view's cards are
        // built with, VitroViewRouting) or the card's own. The hvac row's plain icons don't depend on it.
        val card = tile(features("climate-fan-modes", "climate-hvac-modes"))
        fun inset(family: String) = dev.glassworks.engine.vitro.cards.SpecialRows.iconInsetAu(android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            typeface = VitroFonts.typeface(activity, 500, 14f, fontFamily = family)
            textSize = 14f * dp
        }, dp, 42f, iconCss = 20f) / 40.0
        fun want(family: String) = listOf(Math.floor(114.5 + inset(family) + 0.5).toInt(), 212)
        val own = "cursive"
        assertNotEquals("a font that puts the icon on another px", want(VitroFonts.HA_DEFAULT), want(own))
        assertEquals(want(VitroFonts.HA_DEFAULT), tops(laid(card, rows = 3)))
        assertEquals(want(own), tops(laid(card, rows = 3, ctx = testContext(VitroFontContext(activity, own), store, cardLayout = "grid"))))
    }

    @Test fun theyRoundFromTheCardsExactTopAndThePlainOnesDont() {
        // Rows at 114.5 and 195.5 of a 276 px tile: 132.45 and, in the hvac row under it, 212.
        val card = tile(features("climate-fan-modes", "climate-hvac-modes"))
        for ((f, fan) in listOf(0f to 132, 0.04f to 132, 0.06f to 133, 0.4f to 133, -0.3f to 132, -0.45f to 132)) {
            assertEquals("$f", listOf(fan, 212), tops(laid(card, rows = 3, f = f)))
        }
    }

    /** The hvac row, the fan row and the preset dropdown, how far each icon is drawn under its row's top. */
    private fun insets(card: View): List<Int> = card.all().filterIsInstance<MdiIconView>().mapNotNull { i ->
        val up = generateSequence(i as View) { it.parent as? View }.takeWhile { it !== card }.toList()
        val row = up.indexOfFirst { it is dev.glassworks.engine.vitro.cards.HaControlSelect || it is dev.glassworks.engine.vitro.cards.HaSelectMenuBox }
        if (row < 0 || up.any { it.visibility != View.VISIBLE }) null else up.take(row).sumOf { it.top + it.translationY.toInt() }
    }.distinctUntilNew()

    private fun List<Int>.distinctUntilNew() = filterIndexed { i, v -> i == 0 || this[i - 1] != v }

    /** Firefox at each density, both cards at a whole top. A plain icon on a tile stays where centering it puts it. */
    private fun atDensity(tile: List<Int>, thermostat: List<Int>) {
        val f = features("climate-hvac-modes", "climate-fan-modes", """{"type":"climate-preset-modes","style":"dropdown"}""")
        assertEquals("tile", tile, insets(laid(tile(f), rows = 4)))
        assertEquals("thermostat", thermostat, insets(laid("""{"type":"thermostat","entity":"climate.hall","features":$f}""", rows = 7)))
    }

    @Test @Config(qualifiers = "w960dp-h1200dp-land-mdpi") fun at1x() = atDensity(listOf(11, 12, 11), listOf(11, 12, 11))
    @Test fun at1Point5x() = atDensity(listOf(16, 17, 16), listOf(17, 18, 17))
    @Test @Config(qualifiers = "w960dp-h1200dp-land-xhdpi") fun at2x() = atDensity(listOf(22, 24, 22), listOf(22, 24, 22))

    @Test fun aThermostatsAndHumidifiersIconsRoundFromTheirWholeRows() {
        // Rows at 446, 527, 608, 689 and 770 of an 852 px card: 462.5, 543.5, 625.95, 706.95 and 786.5.
        val dropdown = { t: String -> """{"type":"$t","style":"dropdown"}""" }
        val thermostat = """{"type":"thermostat","entity":"climate.hall","features":${features("climate-hvac-modes", dropdown("climate-preset-modes"),
            "climate-fan-modes", "climate-swing-modes", dropdown("climate-swing-horizontal-modes"))}}"""
        assertEquals(listOf(463, 544, 626, 707, 787), tops(laid(thermostat, rows = 9)))
        // The last row's − and + are on a line of the button's font, 20.85 px down: 790.85.
        val humidifier = """{"type":"humidifier","entity":"humidifier.den","features":${features("""{"type":"humidifier-toggle"}""", dropdown("humidifier-modes"),
            "humidifier-modes", """{"type":"target-humidity"}""", """{"type":"target-humidity","style":"buttons"}""")}}"""
        assertEquals(listOf(463, 544, 626, 791), tops(laid(humidifier, rows = 9)))
        // Under a card at a fraction, each from its own.
        assertEquals(listOf(463, 544, 626, 707, 787), tops(laid(thermostat, rows = 9, f = 0.3f)))
        assertEquals(listOf(462, 543, 626, 707, 786), tops(laid(thermostat, rows = 9, f = -0.2f)))
    }
}
