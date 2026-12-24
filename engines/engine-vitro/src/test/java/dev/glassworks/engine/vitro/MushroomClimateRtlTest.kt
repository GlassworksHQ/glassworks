/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MushroomClimateCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Mushroom's climate card mirrors its target-temperature control (− value + -> + value −) and heat/cool range row in a
 * right-to-left HA language on a panel without `supportsRtl` (#3164), while keeping `.minus { padding-right: 0 }` and
 * `.plus { padding-left: 0 }` physical (Mushroom `src/shared/input-number.ts:186-191`).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class MushroomClimateRtlTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun english() = HaLocale.set(FrontendLocale(), notify = false)

    private fun hebrew() = HaLocale.set(FrontendLocale(language = "he"), notify = false)

    private fun ctx(store: EntityStore) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun show(view: View, widthPx: Int = 516): View {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { ShadowLooper.idleMainLooper() }
        assertEquals("a panel lays every view out left to right", View.LAYOUT_DIRECTION_LTR, view.layoutDirection)
        return view
    }

    private fun x(v: View): Int = IntArray(2).also { v.getLocationInWindow(it) }[0]

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun climateCard(): MushroomClimateCardView {
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "climate.heat_pump", "heat",
                    mapOf(
                        "hvac_modes" to listOf("off", "heat", "cool", "auto"),
                        "min_temp" to 4.5, "max_temp" to 28.0, "target_temp_step" to 0.5,
                        "current_temperature" to 19.5, "temperature" to 22.0,
                        "hvac_action" to "heating", "friendly_name" to "Heat Pump",
                        "supported_features" to 395,
                    ),
                ),
            )
        }
        val raw = JSONObject("""{"type":"custom:mushroom-climate-card","entity":"climate.heat_pump","show_temperature_control":true,"hvac_modes":["heat","cool","off"]}""")
        return MushroomClimateCardView(ctx(store), CardConfig("custom:mushroom-climate-card", raw))
    }

    private fun rangeCard(): MushroomClimateCardView {
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "climate.heat_pump", "heat_cool",
                    mapOf(
                        "hvac_modes" to listOf("off", "heat_cool"),
                        "min_temp" to 4.5, "max_temp" to 28.0, "target_temp_step" to 0.5,
                        "current_temperature" to 19.5, "target_temp_low" to 18.0, "target_temp_high" to 24.0,
                        "friendly_name" to "Heat Pump", "supported_features" to 395,
                    ),
                ),
            )
        }
        val raw = JSONObject("""{"type":"custom:mushroom-climate-card","entity":"climate.heat_pump","show_temperature_control":true}""")
        return MushroomClimateCardView(ctx(store), CardConfig("custom:mushroom-climate-card", raw))
    }

    @Test
    fun hebrewMirrorsInputNumberAndKeepsPhysicalButtonPadding() {
        hebrew()
        val views = all(show(climateCard()))
        val minus = views.first { it.contentDescription == "Decrease" }
        val plus = views.first { it.contentDescription == "Increase" }
        val value = views.filterIsInstance<TextView>().first { it.text.toString() == "22.0" }
        assertTrue("plus sits left of value in Hebrew (${x(plus)} vs ${x(value)})", x(plus) < x(value))
        assertTrue("value sits left of minus in Hebrew (${x(value)} vs ${x(minus)})", x(value) < x(minus))
        assertEquals(".minus keeps physical padding-right: 0", 0, minus.paddingRight)
        assertTrue(".minus keeps physical padding-left", minus.paddingLeft > 0)
        assertEquals(".plus keeps physical padding-left: 0", 0, plus.paddingLeft)
        assertTrue(".plus keeps physical padding-right", plus.paddingRight > 0)
    }

    @Test
    fun hebrewMirrorsHeatCoolRangeRow() {
        hebrew()
        val views = all(show(rangeCard()))
        val low = views.first { it.contentDescription == "Decrease lower target temperature" }
        val high = views.first { it.contentDescription == "Increase upper target temperature" }
        assertTrue("high range input sits left of low range input in Hebrew (${x(high)} vs ${x(low)})", x(high) < x(low))
    }

    private fun modesOnlyCard(): MushroomClimateCardView {
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "climate.heat_pump", "heat",
                    mapOf(
                        "hvac_modes" to listOf("off", "heat", "cool"),
                        "min_temp" to 4.5, "max_temp" to 28.0, "target_temp_step" to 0.5,
                        "current_temperature" to 19.5, "temperature" to 22.0,
                        "hvac_action" to "heating", "friendly_name" to "Heat Pump",
                        "supported_features" to 395,
                    ),
                ),
            )
        }
        val raw = JSONObject("""{"type":"custom:mushroom-climate-card","entity":"climate.heat_pump","show_temperature_control":false,"hvac_modes":["heat","cool","off"]}""")
        return MushroomClimateCardView(ctx(store), CardConfig("custom:mushroom-climate-card", raw))
    }

    @Test
    fun hebrewMirrorsHvacModeRowFromRight() {
        hebrew()
        val views = all(show(modesOnlyCard()))
        val heat = views.first { it.contentDescription == "heat" }
        val cool = views.first { it.contentDescription == "cool" }
        val off = views.first { it.contentDescription == "off" }
        assertTrue("off sits left of cool in Hebrew (${x(off)} vs ${x(cool)})", x(off) < x(cool))
        assertTrue("cool sits left of heat in Hebrew (${x(cool)} vs ${x(heat)})", x(cool) < x(heat))

        english()
        val enViews = all(show(modesOnlyCard()))
        val enHeat = enViews.first { it.contentDescription == "heat" }
        val enCool = enViews.first { it.contentDescription == "cool" }
        val enOff = enViews.first { it.contentDescription == "off" }
        assertTrue("heat sits left of cool in English (${x(enHeat)} vs ${x(enCool)})", x(enHeat) < x(enCool))
        assertTrue("cool sits left of off in English (${x(enCool)} vs ${x(enOff)})", x(enCool) < x(enOff))
    }

    /**
     * shared/button-group.ts: in a narrow card the modes shrink beside the button that switches controls, and the last one's
     * icon still shows whole, over the gap before that button.
     */
    @Test
    fun aSqueezedModesIconReachesOverTheGapBesideIt() {
        val card = climateCard()
        show(card, 200)
        all(card).first { it.contentDescription == "HVAC modes" }.performClick()
        ShadowLooper.idleMainLooper()
        val off = all(card).first { it.contentDescription == "off" }
        val next = all(card).first { it.contentDescription == "Temperature" }
        assertTrue("squeezed: ${off.width} px", off.width in 1..20)
        val picture = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888).also { card.draw(Canvas(it)) }
        val end = x(off) - x(card) + off.width
        assertTrue("a gap before the next button", x(next) - x(card) >= end + 4)
        val top = IntArray(2).also(off::getLocationInWindow)[1] - IntArray(2).also(card::getLocationInWindow)[1]
        val gap = (top until top + off.height).flatMap { y -> (end until end + 4).map { picture.getPixel(it, y) } }
        assertTrue("the icon goes on past its button", gap.toSet().size > 1)
    }

    @Test
    fun nativeRtlMirrorsInputNumberOnce() {
        activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        val card = climateCard().apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(card, FrameLayout.LayoutParams(516, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { ShadowLooper.idleMainLooper() }
        val views = all(card)
        val minus = views.first { it.contentDescription == "Decrease" }
        val plus = views.first { it.contentDescription == "Increase" }
        val value = views.filterIsInstance<TextView>().first { it.text.toString() == "22.0" }
        assertEquals("native RTL resolves on the input layout", View.LAYOUT_DIRECTION_RTL, (minus.parent as View).layoutDirection)
        assertTrue("plus sits left of value under native RTL (${x(plus)} vs ${x(value)})", x(plus) < x(value))
        assertTrue("value sits left of minus under native RTL (${x(value)} vs ${x(minus)})", x(value) < x(minus))
    }

    @Test
    fun englishKeepsInputNumberAndRangeLeftToRight() {
        val views = all(show(climateCard()))
        val minus = views.first { it.contentDescription == "Decrease" }
        val plus = views.first { it.contentDescription == "Increase" }
        val value = views.filterIsInstance<TextView>().first { it.text.toString() == "22.0" }
        assertTrue("minus sits left of value in English (${x(minus)} vs ${x(value)})", x(minus) < x(value))
        assertTrue("value sits left of plus in English (${x(value)} vs ${x(plus)})", x(value) < x(plus))

        val rangeViews = all(show(rangeCard()))
        val low = rangeViews.first { it.contentDescription == "Decrease lower target temperature" }
        val high = rangeViews.first { it.contentDescription == "Increase upper target temperature" }
        assertTrue("low range input sits left of high range input in English (${x(low)} vs ${x(high)})", x(low) < x(high))
    }

    private fun horizontalModesCard(): MushroomClimateCardView {
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "climate.heat_pump", "heat",
                    mapOf(
                        "hvac_modes" to listOf("off", "heat", "cool"),
                        "min_temp" to 4.5, "max_temp" to 28.0, "target_temp_step" to 0.5,
                        "current_temperature" to 19.5, "temperature" to 22.0,
                        "hvac_action" to "heating", "friendly_name" to "Heat Pump",
                        "supported_features" to 395,
                    ),
                ),
            )
        }
        val raw = JSONObject("""{"type":"custom:mushroom-climate-card","entity":"climate.heat_pump","layout":"horizontal","hvac_modes":["heat","cool","off"]}""")
        return MushroomClimateCardView(ctx(store), CardConfig("custom:mushroom-climate-card", raw))
    }

    @Test
    fun horizontalModeRowPacksFlexEndInBothDirections() {
        // English LTR: [heat, cool, off] packed flush against the right edge of modeRow, keeping 42 dp width (63 px at hdpi).
        english()
        val enViews = all(show(horizontalModesCard(), widthPx = 750))
        val enHeat = enViews.first { it.contentDescription == "heat" }
        val enCool = enViews.first { it.contentDescription == "cool" }
        val enOff = enViews.first { it.contentDescription == "off" }
        val enRow = enHeat.parent as View
        assertEquals("horizontal modeRow height matches controlHeight (36 CSS px = 54 px at hdpi)", 54, enRow.height)
        assertEquals("mode button keeps controlHeight (36 CSS px = 54 px at hdpi)", 54, enHeat.width)
        assertEquals("mode button matches controlHeight vertically (54 px, not 63 px)", 54, enHeat.height)
        assertEquals("mode button sits centered at top of 54 px row", 0, enHeat.top)
        assertTrue("English order heat < cool < off", x(enHeat) < x(enCool) && x(enCool) < x(enOff))
        assertEquals("English horizontal modeRow packs flush right", enRow.width, enOff.right)

        // Narrow w150 (225 px at 1.5x): GapRow shrinks all three mode buttons to fit without clipping heat/cool.
        val narrowViews = all(show(horizontalModesCard(), widthPx = 225))
        val nHeat = narrowViews.first { it.contentDescription == "heat" }
        val nCool = narrowViews.first { it.contentDescription == "cool" }
        val nOff = narrowViews.first { it.contentDescription == "off" }
        val nRow = nHeat.parent as View
        assertTrue("w150 mode buttons shrink below 54 px (got ${nHeat.width})", nHeat.width in 15..53)
        assertTrue("w150 heat button stays inside modeRow (left=${nHeat.left})", nHeat.left >= 0)
        assertTrue("w150 cool stays right of heat", nCool.left > nHeat.right)
        assertTrue("w150 off stays flush inside modeRow (${nOff.right} vs ${nRow.width})", nOff.right <= nRow.width)

        // Hebrew on panel without supportsRtl: [off, cool, heat] packed flush against the left edge of modeRow.
        hebrew()
        val heViews = all(show(horizontalModesCard(), widthPx = 750))
        val heHeat = heViews.first { it.contentDescription == "heat" }
        val heCool = heViews.first { it.contentDescription == "cool" }
        val heOff = heViews.first { it.contentDescription == "off" }
        assertEquals("mode button keeps controlHeight in Hebrew (36 CSS px = 54 px at hdpi)", 54, heOff.width)
        assertTrue("Hebrew order off < cool < heat", x(heOff) < x(heCool) && x(heCool) < x(heHeat))
        assertEquals("Hebrew horizontal modeRow packs flush left", 0, heOff.left)

        // Native RTL: [off, cool, heat] packed flush left once (no double mirror).
        english()
        activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        val rtlCard = horizontalModesCard().apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(rtlCard, FrameLayout.LayoutParams(750, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { ShadowLooper.idleMainLooper() }
        val rtlViews = all(rtlCard)
        val rtlHeat = rtlViews.first { it.contentDescription == "heat" }
        val rtlCool = rtlViews.first { it.contentDescription == "cool" }
        val rtlOff = rtlViews.first { it.contentDescription == "off" }
        assertTrue("native RTL order off < cool < heat", x(rtlOff) < x(rtlCool) && x(rtlCool) < x(rtlHeat))
        assertEquals("native RTL horizontal modeRow packs flush left", 0, rtlOff.left)
    }

    /** A card with a target, or a [range], and [options] of its own. */
    private fun controlsCard(options: String, range: Boolean = false): MushroomClimateCardView {
        val target = if (range) mapOf("target_temp_low" to 18.0, "target_temp_high" to 24.0) else mapOf("temperature" to 22.0)
        val store = EntityStore().apply {
            putLocal(EntityState("climate.heat_pump", "heat_cool", mapOf<String, Any?>(
                "hvac_modes" to listOf("off", "heat_cool"), "min_temp" to 4.5, "max_temp" to 28.0, "target_temp_step" to 0.5,
                "current_temperature" to 19.5, "friendly_name" to "Heat Pump", "supported_features" to 395,
            ) + target))
        }
        val raw = JSONObject("""{"type":"custom:mushroom-climate-card","entity":"climate.heat_pump","show_temperature_control":true$options}""")
        return MushroomClimateCardView(ctx(store), CardConfig("custom:mushroom-climate-card", raw))
    }

    /** Mushroom's `--control-height` and `--control-spacing` beside the info: 36 and 10 px, not 42 and 12 (#3854). */
    @Test
    fun theControlsBesideTheInfoAreAsTallAsItsIcon() {
        fun named(views: List<View>, name: String) = views.first { it.contentDescription == name }
        val modes = ""","hvac_modes":["heat_cool","off"]"""
        val beside = all(show(controlsCard(""","layout":"horizontal"$modes"""), widthPx = 750))
        val switch = named(beside, "HVAC modes")
        val input = named(beside, "Decrease").parent as View
        assertEquals("36 px at 1.5", 54 to 54, switch.width to switch.height)
        assertEquals("three buttons wide", 162 to 54, input.width to input.height)
        assertEquals("10 px between them", 15, x(switch) - x(input) - input.width)

        val under = all(show(controlsCard(modes)))
        val below = named(under, "HVAC modes")
        val filled = named(under, "Decrease").parent as View
        assertEquals("42 px under the info", 63 to 63, below.width to below.height)
        assertEquals(63, filled.height)
        assertEquals("12 px between them", 18, x(below) - x(filled) - filled.width)
        assertEquals("the target takes the rest of the row", (below.parent as View).width - 63 - 18, filled.width)

        fun ends(width: Int) = all(show(controlsCard(""","layout":"horizontal"""", range = true), widthPx = width))
            .let { v -> named(v, "Decrease lower target temperature").parent as View to named(v, "Decrease upper target temperature").parent as View }
        val (low, high) = ends(1200)
        assertEquals("a range is two of them, at the row's end", listOf(162, 162, 15), listOf(low.width, high.width, x(high) - x(low) - low.width))
        assertEquals((high.parent as View).width, high.right)
        val (narrowLow, narrowHigh) = ends(516)
        assertTrue("both shrink alike where they don't fit: ${narrowLow.width}", narrowLow.width < 162 && kotlin.math.abs(narrowLow.width - narrowHigh.width) <= 1)
        assertTrue(narrowLow.left >= 0)
    }
}
