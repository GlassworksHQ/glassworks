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
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
    private val session = view.useTestSession(subscribeTemplate = { _, send -> answer = send; { answer = null } })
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
                    --amber-color: cyan; --state-climate-heat-color: magenta; --weather-icon-sun-color: orange;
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
        assertTrue(icons.all { it.fallbackColor == Color.GREEN && it.themeVars["weather-icon-sun-color"] == "orange" })
        toggle()
        assertEquals(before, colors())
        assertTrue(icons.none { it.themeVars["weather-icon-sun-color"] == "orange" })
    }

    @Test fun thermostatColors() = climate("thermostat", "climate.room", "Room")
    @Test fun humidifierColors() = climate("humidifier", "humidifier.room", "Mist")

    private fun climate(type: String, entity: String, name: String) = probe("""
        {"type":"$type","entity":"$entity"}
    """) { root, toggle ->
        val title = root.label(name)
        val icons = root.all<MdiIconView>()
        assertEquals(3, icons.size)
        fun colors() = listOf(title.currentTextColor) + icons.map { it.tintColor }
        val before = colors()
        toggle()
        assertEquals(listOf(Color.RED, Color.BLUE, Color.BLUE, Color.BLUE), colors())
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
