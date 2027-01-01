/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClimateHandle
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.cards.WeatherIconView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.HaWeatherSvg
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Colors as a stack answers and withdraws its variables, including controls inside the cards (#4539). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HeadingWeatherClimateInkTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply {
        putLocal(EntityState("sensor.level", "42", mapOf("friendly_name" to "Level")))
        putLocal(EntityState("weather.example", "sunny", mapOf(
            "friendly_name" to "Forecast", "temperature" to 21, "temperature_unit" to "°C",
            "forecast" to (1..3).map { day -> mapOf("datetime" to "2026-01-0${day}T12:00:00Z",
                "condition" to "sunny", "temperature" to 22 + day, "templow" to 11 + day) },
        )))
        putLocal(EntityState("climate.room", "heat", mapOf("friendly_name" to "Room", "temperature" to 21,
            "current_temperature" to 20, "hvac_modes" to listOf("off", "heat"), "supported_features" to 1)))
        putLocal(EntityState("humidifier.room", "on", mapOf("friendly_name" to "Mist", "humidity" to 45, "current_humidity" to 38)))
    }
    private val view = VitroView(activity, store, Color.BLACK)
    private var answer: ((String) -> Unit)? = null
    private var version = "2026.12.0"
    private val session = view.useTestSession(haConfig = { JSONObject().put("version", version) }, subscribeTemplate = { _, send -> answer = send; { answer = null } })
    private val ctx = testContext(activity, store, session = session)

    private fun probe(json: String, check: (View, () -> Unit) -> Unit) {
        val stack = JSONObject("""{"type":"vertical-stack","card_mod":{"style":":host { {{ shade }} }"},"cards":[$json]}""")
        val root = view.buildCard(LovelaceParser.parseCard(stack), ctx, false)
        try {
            var styled = false
            check(root) {
                styled = !styled
                val css = if (!styled) "" else """
                    --primary-text-color: red; --secondary-text-color: blue; --disabled-color: lime;
                    --amber-color: cyan; --red-color: yellow; --weather-icon-sun-color: #ff8000;
                    --state-climate-heat-color: magenta; --state-climate-cool-color: cyan;
                    --ha-outlined-icon-button-outline-color: yellow;
                """
                checkNotNull(answer).invoke(":host { $css }")
                shadowOf(Looper.getMainLooper()).idle()
            }
        } finally {
            releaseBuildListeners(root)
        }
    }

    private inline fun <reified T> View.all() = ParityViews.all(this).filterIsInstance<T>().toList()
    private fun View.label(name: String) = all<TextView>().single { it.text.toString().trim() == name }

    @Test fun headingButtonFollowsItsOwnPaletteAndRestoresItsBackground() = probe("""
        {"type":"heading","heading":"Home","badges":[
            {"type":"button","icon":"mdi:lamp","text":"Desk","color":"amber"},
            {"type":"button","icon":"mdi:fan","text":"Fan"},
            {"type":"entity","entity":"sensor.level","show_state":true}]}
    """) { root, toggle ->
        val desk = root.label("Desk")
        val fan = root.label("Fan")
        fun fill(label: TextView) = ((label.parent as View).background as GradientDrawable).color!!.defaultColor
        fun icon(name: String) = root.all<MdiIconView>().single { it.icon == name }.tintColor
        fun colors() = listOf(desk.currentTextColor, icon("mdi:lamp"), fill(desk),
            fan.currentTextColor, icon("mdi:fan"), fill(fan), root.label("42").currentTextColor)
        val before = colors()
        toggle()
        assertEquals(listOf(Color.CYAN, Color.CYAN, 0x3300ffff, Color.RED, Color.RED, 0x3300ff00, Color.BLUE), colors())
        toggle()
        assertEquals(before, colors())
    }

    @Test fun entityBadgeKeepsTheFirstLetterAtTheStartOfTheBox() = probe("""
        {"type":"heading","heading":"Home","badges":[{"type":"entity","entity":"sensor.level"}]}
    """) { root, _ ->
        val state = root.label("42")
        fun firstInk(spacing: Float): Int {
            state.letterSpacing = spacing
            state.measure(View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            state.layout(0, 0, 100, state.measuredHeight)
            val pixels = Bitmap.createBitmap(100, state.height, Bitmap.Config.ARGB_8888)
            state.draw(Canvas(pixels))
            return (0 until 100).first { x -> (0 until state.height).any { y -> Color.alpha(pixels.getPixel(x, y)) > 96 } }
        }
        // Magnify the badge's fractional spacing so an incorrect half-space is visible.
        assertEquals(firstInk(0f), firstInk(12f / state.textSize))
    }

    @Test fun missingHeadingEntityFollowsTheErrorPalette() {
        store.markSnapshot(emptySet())
        probe("""{"type":"heading","heading":"Home","badges":[{"type":"entity","entity":"sensor.missing"}]}""") { root, toggle ->
            val alert = root.all<MdiIconView>().single { it.icon == "mdi:alert-circle" }
            val before = alert.tintColor
            toggle()
            assertEquals(Color.YELLOW, alert.tintColor)
            toggle()
            assertEquals(before, alert.tintColor)
        }
    }

    @Test fun headingButtonReadsStaticVariablesAndKeepsAnExplicitColor() {
        val raw = JSONObject("""{"type":"heading","heading":"Home",
            "badges":[{"type":"button","text":"Default"},{"type":"button","text":"Fixed","color":"#112233"}],
            "card_mod":{"style":"ha-card { --primary-text-color: lime; }"}}""")
        val root = view.buildCard(LovelaceParser.parseCard(raw), ctx, false)
        try {
            assertEquals(Color.GREEN, root.label("Default").currentTextColor)
            assertEquals(0xff112233.toInt(), root.label("Fixed").currentTextColor)
        } finally {
            releaseBuildListeners(root)
        }
    }

    @Test fun forecastHighAndCurrentInheritButLowAndNameAreSecondary() = probe("""
        {"type":"weather-forecast","entity":"weather.example","card_mod":{"style":"ha-card { color: lime; }"}}
    """) { root, toggle ->
        val texts = listOf("21", "°C", "23°", "12°", "Forecast").map { root.label(it) }
        val icons = root.all<WeatherIconView>()
        assertEquals(4, icons.size)
        fun colors() = texts.map { it.currentTextColor }
        val before = colors()
        toggle()
        assertEquals(listOf(Color.GREEN, Color.GREEN, Color.GREEN, Color.BLUE, Color.BLUE), colors())
        fun sun(icon: WeatherIconView): Int {
            val size = View.MeasureSpec.makeMeasureSpec(48, View.MeasureSpec.EXACTLY)
            icon.measure(size, size)
            icon.layout(0, 0, 48, 48)
            val image = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
            icon.draw(Canvas(image))
            return image.getPixel(24, 24)
        }
        for (icon in icons) assertEquals(0xffff8000.toInt(), sun(icon))
        toggle()
        assertEquals(before, colors())
        for (icon in icons) assertEquals(0xfffdd93c.toInt(), sun(icon))
    }

    @Test fun weatherPicturesReuseRecentColorsAndReleaseOldTemplateAnswers() {
        fun picture(n: Int) = checkNotNull(HaWeatherSvg.forCondition("sunny",
            vars = mapOf("weather-icon-sun-color" to "#10" + n.toString(16).padStart(4, '0'))))
        val first = picture(0)
        assertSame(first, picture(0))
        for (i in 1..70) picture(i)
        assertNotSame(first, picture(0))
    }

    @Test fun thermostatColors() = climate("thermostat", "climate.room", "Room")
    @Test fun humidifierColors() = climate("humidifier", "humidifier.room", "Mist")

    private fun View.outline(): Int {
        val plus = all<MdiIconView>().single { it.icon == "mdi:plus" }.parent as View
        val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        plus.background.setBounds(0, 0, 48, 48)
        plus.background.draw(Canvas(bitmap))
        return bitmap.getPixel(24, 0) or Color.BLACK
    }

    private fun offRange(expected: Int) {
        store.putLocal(EntityState("climate.range", "off", mapOf(
            "target_temp_low" to 18, "target_temp_high" to 24, "current_temperature" to 20,
            "hvac_modes" to listOf("off", "heat_cool"), "supported_features" to 2,
        )))
        probe("""{"type":"thermostat","entity":"climate.range"}""") { root, toggle ->
            val dial = root.all<ThermostatDialView>().single()
            assertTrue(dial.isRange)
            val before = root.outline()
            toggle()
            assertEquals(expected, root.outline())
            dial.select(ClimateHandle.HIGH)
            assertEquals(expected, root.outline())
            toggle()
            assertEquals(before, root.outline())
        }
    }

    @Test fun inactiveRangeLeavesTheOutlineToTheButton() = offRange(Color.YELLOW)

    @Test fun octoberButtonDeclaresItsOwnSecondaryOutline() {
        version = "2026.10.0"
        offRange(Color.BLUE)
        climate("thermostat", "climate.room", "Room", Color.BLUE)
    }

    @Test fun modeArcMarkerAndGlowMultiplyTheSourceAlpha() {
        store.putLocal(EntityState("climate.active", "heat", mapOf(
            "temperature" to 21, "current_temperature" to 19, "hvac_action" to "heating",
            "hvac_modes" to listOf("off", "heat"), "supported_features" to 1,
        )))
        probe("""{"type":"thermostat","entity":"climate.active",
            "card_mod":{"style":"ha-card { --state-climate-heat-color: #00ff0080; --clear-background-color: #ff000080; }"}}""") { root, _ ->
            val dial = root.all<ThermostatDialView>().single()
            dial.layout(0, 0, 320, 320)
            val arcs = mutableListOf<Int>()
            val markers = mutableListOf<Int>()
            val glow = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
            dial.draw(object : Canvas(Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)) {
                override fun drawArc(oval: RectF, startAngle: Float, sweepAngle: Float, useCenter: Boolean, paint: Paint) {
                    if ((paint.color or Color.BLACK) == Color.GREEN) arcs += paint.alpha
                    super.drawArc(oval, startAngle, sweepAngle, useCenter, paint)
                }
                override fun drawCircle(cx: Float, cy: Float, radius: Float, paint: Paint) {
                    if ((paint.color or Color.BLACK) == Color.RED) markers += paint.alpha
                    if (paint.shader != null) Canvas(glow).drawCircle(cx, cy, radius, paint)
                    super.drawCircle(cx, cy, radius, paint)
                }
            })
            assertEquals(listOf(64, 128), arcs)
            assertEquals(listOf(64), markers)
            assertEquals(19, Color.alpha(glow.getPixel(160, 160)))
        }
    }

    @Test fun smallRangeTargetsKeepTheTextAlphaAsSelectionMoves() {
        store.putLocal(EntityState("climate.range", "heat_cool", mapOf(
            "target_temp_low" to 18, "target_temp_high" to 24, "current_temperature" to 20,
            "hvac_modes" to listOf("off", "heat_cool"), "supported_features" to 2,
        )))
        probe("""{"type":"thermostat","entity":"climate.range","show_current_as_primary":true,
            "card_mod":{"style":"ha-card { color: rgba(0,255,0,0.5); }"}}""") { root, _ ->
            val dial = root.all<ThermostatDialView>().single()
            dial.layout(0, 0, 320, 320)
            val targets = mutableListOf<Int>()
            val canvas = object : Canvas(Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)) {
                override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
                    if (text.startsWith("18") || text.startsWith("24")) targets += paint.alpha
                    super.drawText(text, x, y, paint)
                }
            }
            dial.draw(canvas)
            dial.select(ClimateHandle.HIGH)
            dial.draw(canvas)
            assertEquals(listOf(128, 89, 89, 128), targets)
        }
    }

    @Test fun selectedTargetOutranksTheStepperOutlineAndSurvivesColorUpdates() {
        store.putLocal(EntityState("climate.range", "heat_cool", mapOf(
            "target_temp_low" to 18, "target_temp_high" to 24, "current_temperature" to 20,
            "hvac_modes" to listOf("off", "heat_cool"), "supported_features" to 2,
        )))
        probe("""{"type":"thermostat","entity":"climate.range"}""") { root, toggle ->
            val dial = root.all<ThermostatDialView>().single()
            dial.select(ClimateHandle.HIGH)
            val before = root.outline()
            toggle()
            assertEquals(ClimateHandle.HIGH, dial.selected)
            assertEquals(Color.CYAN, root.outline())
            dial.select(ClimateHandle.LOW)
            assertEquals(Color.MAGENTA, root.outline())
            dial.select(ClimateHandle.HIGH)
            toggle()
            assertEquals(before, root.outline())
        }
    }

    private fun climate(type: String, entity: String, name: String, outline: Int = Color.YELLOW) = probe("""
        {"type":"$type","entity":"$entity"}
    """) { root, toggle ->
        val title = root.label(name)
        val icons = root.all<MdiIconView>()
        assertEquals(3, icons.size)
        fun colors() = listOf(title.currentTextColor) + icons.map { it.tintColor }
        val before = colors()
        toggle()
        assertEquals(listOf(Color.RED, Color.BLUE, Color.BLUE, Color.BLUE), colors())
        assertEquals(outline, root.outline())
        toggle()
        assertEquals(before, colors())
    }

    @Test fun dialNumberInheritsCardColorAndModeReactsToTemplate() = probe("""
        {"type":"thermostat","entity":"climate.room","card_mod":{"style":"ha-card { color: lime; }"}}
    """) { root, toggle ->
        val dial = root.all<ThermostatDialView>().single()
        val size = View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY)
        dial.measure(size, size)
        dial.layout(0, 0, 320, 320)
        fun heat() = dial.handleColor(ClimateHandle.LOW)
        val before = heat()
        toggle()
        val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        dial.draw(Canvas(bitmap))
        assertTrue("green digits in the middle of the dial", (110..205).any { y ->
            (95..225).any { x -> bitmap.getPixel(x, y) == Color.GREEN }
        })
        assertEquals(Color.MAGENTA, heat())
        toggle()
        assertEquals(before, heat())
    }
}
