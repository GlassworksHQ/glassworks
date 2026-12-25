/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.CardBuild
import dev.glassworks.engine.vitro.cards.CardHost
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.HaColorTempBarView
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.MushroomFanCardView
import dev.glassworks.engine.vitro.cards.MushroomLightCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.CardRoute
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/**
 * Mushroom 5.3.0 fan oscillate/direction buttons and light color-temp/color sliders (#4027).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomFanAndLightControlsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<Triple<String, String, JSONObject?>>()
    private val ctx get() = testContext(
        activity, store, testTheme(),
        session = testSession(store = store, callService = { d, s, data, _ -> calls += Triple(d, s, data) }),
    )

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) {
        store.putLocal(EntityState(id, state, mapOf(*attrs)))
        idleMainLooper()
    }

    private fun build(json: String, widthPx: Int = 400): View {
        val card = LovelaceParser.parseCard(JSONObject(json))
        val host = object : CardHost {
            override fun stateForBuild(card: CardConfig) = card.entity?.let { store[it] }
            override fun adoptIsland(key: String): WebIslandCardView.Island? = null
            override fun island(b: CardBuild): View = error("an island")
            override fun verticalStack(b: CardBuild): View = error("a stack")
            override fun horizontalStack(b: CardBuild): View = error("a stack")
            override fun grid(b: CardBuild): View = error("a grid")
            override fun conditional(b: CardBuild): View = error("a conditional card")
        }
        val buildFn = requireNotNull(CardSpecs[card.type]?.build)
        val view = CardBuild(ctx, card, activity, false, null, { View(activity) }, host).buildFn()
        idleMainLooper()
        view.measure(MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun View.all(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).all() } } ?: emptyList())
    private fun View.shown(): List<View> = all().filter { v ->
        generateSequence(v) { it.parent as? View }.takeWhile { it !== this }.all { it.visibility == View.VISIBLE } && v.visibility == View.VISIBLE
    }
    private fun View.button(desc: String): FrameLayout? =
        all().filterIsInstance<FrameLayout>().firstOrNull { it.contentDescription == desc }
    private fun View.slider(): HaHorizontalSliderView? =
        shown().filterIsInstance<HaHorizontalSliderView>().singleOrNull()
    private fun FrameLayout.iconView(): MdiIconView = getChildAt(0) as MdiIconView
    private fun FrameLayout.bgColor(): Int = (background as GradientDrawable).color!!.defaultColor

    private fun routeOf(json: String): CardRoute = LovelaceParser.parseCard(JSONObject(json)).compat.route

    // ---- Routing (#4027) ----

    @Test fun fanAndLightControlsRouteNatively() {
        for (layout in listOf("default", "horizontal")) {
            assertEquals("fan $layout", CardRoute.NATIVE, routeOf("""{"type":"custom:mushroom-fan-card","entity":"fan.bedroom","layout":"$layout","show_percentage_control":true,"show_oscillate_control":true,"show_direction_control":true}"""))
        }
        // Vertical fan controls remain unclaimed in native-options.json.
        assertEquals(CardRoute.ISLAND, routeOf("""{"type":"custom:mushroom-fan-card","entity":"fan.bedroom","layout":"vertical","show_oscillate_control":true}"""))
        // Non-boolean option still goes to web.
        assertEquals(CardRoute.ISLAND, routeOf("""{"type":"custom:mushroom-fan-card","entity":"fan.bedroom","show_oscillate_control":"yes"}"""))

        for (layout in listOf("default", "horizontal", "vertical")) {
            assertEquals("light $layout", CardRoute.NATIVE, routeOf("""{"type":"custom:mushroom-light-card","entity":"light.desk","layout":"$layout","show_brightness_control":true,"show_color_temp_control":true,"show_color_control":true}"""))
        }
        assertEquals(CardRoute.ISLAND, routeOf("""{"type":"custom:mushroom-light-card","entity":"light.desk","show_color_control":1}"""))
    }

    // ---- MushroomFanCardView ----

    @Test fun fanControlsRespectSupportedFeaturesBits() {
        val cfg = """{"type":"custom:mushroom-fan-card","entity":"fan.bedroom","show_percentage_control":true,"show_oscillate_control":true,"show_direction_control":true}"""
        // Bit 2 (OSCILLATE) only: slider and direction must be hidden even when requested.
        put("fan.bedroom", "on", "friendly_name" to "Bedroom", "supported_features" to 2, "oscillating" to false)
        val oscOnly = build(cfg)
        assertNull("slider hidden without SET_SPEED (bit 1)", oscOnly.slider())
        assertEquals(View.VISIBLE, requireNotNull(oscOnly.button("Oscillate")).visibility)
        assertEquals(View.GONE, requireNotNull(oscOnly.button("Direction")).visibility)

        // Bit 4 (DIRECTION) only: only direction button shown.
        put("fan.bedroom", "on", "friendly_name" to "Bedroom", "supported_features" to 4, "direction" to "forward")
        val dirOnly = build(cfg)
        assertNull(dirOnly.slider())
        assertEquals(View.GONE, requireNotNull(dirOnly.button("Oscillate")).visibility)
        assertEquals(View.VISIBLE, requireNotNull(dirOnly.button("Direction")).visibility)

        // All bits 1|2|4: all three controls shown.
        put("fan.bedroom", "on", "friendly_name" to "Bedroom", "supported_features" to 7, "percentage" to 50)
        val allThree = build(cfg)
        assertTrue(allThree.slider() != null)
        assertEquals(View.VISIBLE, requireNotNull(allThree.button("Oscillate")).visibility)
        assertEquals(View.VISIBLE, requireNotNull(allThree.button("Direction")).visibility)

        // Update supported_features to 0 dynamically: hides all controls cleanly.
        put("fan.bedroom", "on", "friendly_name" to "Bedroom", "supported_features" to 0)
        assertNull(allThree.slider())
        assertEquals(View.GONE, requireNotNull(allThree.button("Oscillate")).visibility)
        assertEquals(View.GONE, requireNotNull(allThree.button("Direction")).visibility)
    }

    @Test fun fanButtonsKeepFixedWidthWithoutSlider() {
        put("fan.bedroom", "on", "friendly_name" to "Bedroom", "supported_features" to 6, "oscillating" to true, "direction" to "forward")
        val card = build("""{"type":"custom:mushroom-fan-card","entity":"fan.bedroom","show_oscillate_control":true,"show_direction_control":true}""", widthPx = 400)
        val osc = requireNotNull(card.button("Oscillate"))
        val dir = requireNotNull(card.button("Direction"))
        // Fixed mushroom-button width (42 dp * 1.0 = 42 px at mdpi), NOT stretched to fill 400 px.
        assertEquals("oscillate button keeps fixed controlButtonWidth", 42, osc.width)
        assertEquals("direction button keeps fixed controlButtonWidth", 42, dir.width)
        assertEquals("controlGap (12 dp) between buttons", 12, dir.left - osc.right)
    }

    @Test fun fanOscillateAndDirectionIconsTintDisabledAndCalls() {
        val cfg = """{"type":"custom:mushroom-fan-card","entity":"fan.bedroom","show_oscillate_control":true,"show_direction_control":true}"""
        // On, oscillating=false, direction=null -> arrow-oscillating-off, rotate-right; null direction toggles to "forward".
        put("fan.bedroom", "on", "friendly_name" to "Bedroom", "supported_features" to 6, "oscillating" to false)
        val card = build(cfg)
        val osc = requireNotNull(card.button("Oscillate"))
        val dir = requireNotNull(card.button("Direction"))
        assertTrue(osc.isEnabled)
        assertTrue(dir.isEnabled)
        assertEquals("mdi:arrow-oscillating-off", osc.iconView().icon)
        assertEquals("mdi:rotate-right", dir.iconView().icon)
        val neutralIconTint = osc.iconView().tintColor
        val neutralBg = osc.bgColor()

        calls.clear()
        osc.performClick()
        assertEquals(listOf(Triple("fan", "oscillate", true)), calls.map { Triple(it.first, it.second, it.third?.optBoolean("oscillating")) })
        calls.clear()
        dir.performClick()
        assertEquals("null direction sends forward (Mushroom 5.3.0)", listOf("forward"), calls.map { it.third?.optString("direction") })

        // On, oscillating=true, direction=forward -> arrow-oscillating with fan accent tint & 20% accent bg; forward toggles to "reverse".
        put("fan.bedroom", "on", "friendly_name" to "Bedroom", "supported_features" to 6, "oscillating" to true, "direction" to "forward")
        assertEquals("mdi:arrow-oscillating", osc.iconView().icon)
        assertNotEquals("active oscillate tints icon with fan accent", neutralIconTint, osc.iconView().tintColor)
        assertNotEquals("active oscillate tints background with 20% fan accent", neutralBg, osc.bgColor())
        assertEquals(51, Color.alpha(osc.bgColor()))
        calls.clear()
        dir.performClick()
        assertEquals(listOf("reverse"), calls.map { it.third?.optString("direction") })

        // On, direction=reverse -> rotate-left; toggles back to "forward".
        put("fan.bedroom", "on", "friendly_name" to "Bedroom", "supported_features" to 6, "oscillating" to true, "direction" to "reverse")
        assertEquals("mdi:rotate-left", dir.iconView().icon)
        calls.clear()
        dir.performClick()
        assertEquals(listOf("forward"), calls.map { it.third?.optString("direction") })

        // Off (even with oscillating=true): both buttons disabled, clicks ignored, disabled tint/bg wins over active.
        put("fan.bedroom", "off", "friendly_name" to "Bedroom", "supported_features" to 6, "oscillating" to true, "direction" to "reverse")
        assertFalse(osc.isEnabled)
        assertFalse(dir.isEnabled)
        assertEquals("disabled oscillate uses same disabled icon tint as direction", dir.iconView().tintColor, osc.iconView().tintColor)
        assertEquals("disabled oscillate uses same disabled bg as direction", dir.bgColor(), osc.bgColor())
        calls.clear()
        osc.performClick()
        dir.performClick()
        assertTrue("disabled buttons send no service calls", calls.isEmpty())
    }

    // ---- MushroomLightCardView ----

    @Test fun lightColorTempAndColorControlsGradientsIndicatorsAndModes() {
        // `unknown` color mode must NOT claim brightness support (Mushroom 5.3.0 lightSupportsBrightness).
        put("light.desk", "on", "friendly_name" to "Desk", "supported_color_modes" to listOf("unknown"), "brightness" to 128)
        val unknownMode = build("""{"type":"custom:mushroom-light-card","entity":"light.desk","show_brightness_control":true}""")
        assertNull("unknown mode has no brightness slider", unknownMode.slider())

        // Color temp + color controls: 11-stop gradient, non-uniform 7-stop HSV gradient, indicator pill, and SliderScale.
        put(
            "light.desk", "on",
            "friendly_name" to "Desk",
            "supported_color_modes" to listOf("color_temp", "hs"),
            "min_color_temp_kelvin" to 2700,
            "max_color_temp_kelvin" to 6500,
            "color_temp_kelvin" to 4600,
            "rgb_color" to listOf(0, 255, 0),
        )
        val card = build("""{"type":"custom:mushroom-light-card","entity":"light.desk","show_color_temp_control":true,"show_color_control":true}""")
        val slider = requireNotNull(card.slider())
        assertArrayEquals("11-stop color temp gradient", HaColorTempBarView.gradientStops(2700, 6500), slider.trackGradient)
        assertTrue("indicator shown when color_temp_kelvin present", slider.showIndicator)
        assertTrue("color temp SliderScale exposes Kelvin", slider.scale?.text(4600.0)?.endsWith("K") == true)

        // When color_temp_kelvin is null, Mushroom clips the indicator off-left -> showIndicator is false.
        put(
            "light.desk", "on",
            "friendly_name" to "Desk",
            "supported_color_modes" to listOf("color_temp", "hs"),
            "min_color_temp_kelvin" to 2700,
            "max_color_temp_kelvin" to 6500,
            "rgb_color" to listOf(0, 255, 0),
        )
        assertFalse("indicator hidden when color_temp_kelvin is null", slider.showIndicator)

        // Switch to color_control via palette switch button.
        val paletteBtn = requireNotNull(card.button("color_control"))
        assertEquals(View.VISIBLE, paletteBtn.visibility)
        assertEquals(View.GONE, requireNotNull(card.button("color_temp_control")).visibility)
        paletteBtn.performClick()
        assertEquals(View.GONE, paletteBtn.visibility)
        assertEquals(View.VISIBLE, requireNotNull(card.button("color_temp_control")).visibility)
        assertArrayEquals(
            "Mushroom 5.3.0 7-stop non-uniform HSV positions",
            floatArrayOf(0f, 0.17f, 0.33f, 0.5f, 0.66f, 0.83f, 1f),
            slider.trackGradientPositions,
            0.0001f,
        )
        assertTrue("color control shows indicator", slider.showIndicator)
        assertTrue("color control has SliderScale", slider.scale != null)
    }

    @Test fun defaultFanAndLightCardsAreUnchangedWhenNewOptionsAreOff() {
        put("fan.bedroom", "on", "friendly_name" to "Bedroom", "supported_features" to 7, "percentage" to 50)
        val fan = build("""{"type":"custom:mushroom-fan-card","entity":"fan.bedroom","show_percentage_control":true}""")
        assertTrue(fan.slider() != null)
        assertNull(fan.button("Oscillate"))
        assertNull(fan.button("Direction"))

        put("light.desk", "on", "friendly_name" to "Desk", "supported_color_modes" to listOf("color_temp", "hs"), "brightness" to 128)
        val light = build("""{"type":"custom:mushroom-light-card","entity":"light.desk","show_brightness_control":true}""")
        val slider = requireNotNull(light.slider())
        assertNull("plain brightness slider has no gradient", slider.trackGradient)
        assertNull(light.button("color_temp_control"))
        assertNull(light.button("color_control"))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun inactiveColorSliderDrawsFlatBackgroundAndActiveDrawsMushroomPill() {
        put(
            "light.desk", "on",
            "friendly_name" to "Desk",
            "supported_color_modes" to listOf("hs"),
            "rgb_color" to listOf(0, 255, 0), // hue 120° -> 1/3 along track
        )
        val card = build("""{"type":"custom:mushroom-light-card","entity":"light.desk","show_color_control":true}""", widthPx = 300)
        val slider = requireNotNull(card.slider())

        fun sample(s: View): Bitmap = Bitmap.createBitmap(s.width, s.height, Bitmap.Config.ARGB_8888).also { s.draw(Canvas(it)) }

        val onBmp = sample(slider)
        // Active gradient: left edge is red (#f00), far right is red (#f00), middle is cyan (#0ff) — clearly varied colors!
        val leftOn = onBmp.getPixel(4, onBmp.height / 2)
        val midOn = onBmp.getPixel(onBmp.width / 2, onBmp.height / 2)
        assertTrue("active color slider left edge is red-ish (${Integer.toHexString(leftOn)})", Color.red(leftOn) > 200 && Color.blue(leftOn) < 80)
        assertTrue("active color slider middle is cyan-ish (${Integer.toHexString(midOn)})", Color.green(midOn) > 200 && Color.blue(midOn) > 200 && Color.red(midOn) < 80)
        // Mushroom 10 px white pill indicator centered near 1/3 * (w - 10) + 5: top edge (above the 20 px center bar) is pure white!
        val pillX = (1f / 3f * (onBmp.width - 10) + 5).toInt()
        val pillTop = onBmp.getPixel(pillX, 4)
        assertEquals("Mushroom indicator pill is white at top edge (not 4px half-height bar)", Color.WHITE, pillTop)

        // Off: Mushroom 5.3.0 `.inactive` removes `background-image` -> flat grey background (no red or cyan!).
        put("light.desk", "off", "friendly_name" to "Desk", "supported_color_modes" to listOf("hs"))
        val offBmp = sample(slider)
        val midOff = offBmp.getPixel(offBmp.width / 2, offBmp.height / 2)
        val rightOff = offBmp.getPixel(offBmp.width - 6, offBmp.height / 2)
        assertEquals("inactive color slider has uniform flat background", midOff, rightOff)
        assertTrue("inactive background is desaturated grey (not rainbow)", kotlin.math.abs(Color.red(midOff) - Color.blue(midOff)) <= 2)
    }
}
