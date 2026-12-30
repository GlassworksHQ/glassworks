/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlarmPanelCardView
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.cards.GaugeCardView
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.MediaControlCardView
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.cards.energyChip
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The dashboard's cards draw each text in the size variable Home Assistant's own styles name for it (#4804): `--ha-font-size-scale`
 * grows them all, one variable only its own texts, and a fixed `px` or `rem` neither.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardFontTokensTest {
    private val store = EntityStore().apply {
        putLocal(EntityState("weather.home", "sunny", mapOf(
            "friendly_name" to "Home", "temperature" to 12, "temperature_unit" to "°C", "humidity" to 76,
            "forecast" to listOf(
                mapOf("datetime" to "2026-12-28T12:00:00+00:00", "condition" to "rainy", "temperature" to 9, "templow" to 3),
                mapOf("datetime" to "2026-12-29T12:00:00+00:00", "condition" to "cloudy", "temperature" to 8, "templow" to 2),
            ),
        )))
        putLocal(EntityState("sensor.power", "42", mapOf("friendly_name" to "Power")))
        putLocal(EntityState("sensor.hall", "21.5", mapOf("friendly_name" to "Hall", "unit_of_measurement" to "°C")))
        putLocal(EntityState("media_player.group", "playing", mapOf("friendly_name" to "All", "supported_features" to 524289, "group_members" to listOf("media_player.den", "media_player.group"))))
        putLocal(EntityState("climate.hall", "heat", mapOf(
            "friendly_name" to "Hall", "hvac_modes" to listOf("off", "heat"), "temperature" to 21, "current_temperature" to 19, "min_temp" to 7, "max_temp" to 35, "supported_features" to 1,
        )))
        putLocal(EntityState("media_player.den", "playing", mapOf("friendly_name" to "Den", "media_title" to "Song", "media_artist" to "Band", "media_content_type" to "music", "supported_features" to 1)))
        putLocal(EntityState("calendar.family", "off", mapOf("friendly_name" to "Family")))
        putLocal(EntityState("alarm_control_panel.house", "disarmed", mapOf("friendly_name" to "House", "code_format" to "number", "supported_features" to 3)))
    }

    private class Text(val css: Float, val height: Int)

    /** Every shown text of [config]'s card, [width] CSS px wide, by what it says. */
    private fun texts(config: String, vars: Map<String, String>, dpi: Int = 160, width: Int = 400, heightCss: Int? = null): Map<String, Text> {
        RuntimeEnvironment.setQualifiers("+${dpi}dpi")
        return Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val theme = ThemeResolver.resolve(
                ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(vars + ("a" to "b")))).put("default_theme", "T").put("default_dark_theme", "T")),
                dark = true, overrideTheme = "T",
            )
            val ctx = testContext(activity, store = store, theme = theme, session = testSession(store = store, subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("events", JSONArray())); {} }, haConfig = { JSONObject().put("version", "2026.12.0") }))
            val card = view(ctx, config)
            activity.setContentView(card)
            ShadowLooper.idleMainLooper()
            val exactly = View.MeasureSpec.EXACTLY
            val h = heightCss?.let { View.MeasureSpec.makeMeasureSpec(ctx.px(it.toFloat()), exactly) } ?: View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            card.measure(View.MeasureSpec.makeMeasureSpec(ctx.px(width.toFloat()), exactly), h)
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            card.measure(View.MeasureSpec.makeMeasureSpec(ctx.px(width.toFloat()), exactly), h)
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            all(card).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotBlank() }
                .associate { it.text.toString().replace('\u00a0', ' ').trim() to Text(it.textSize / ctx.dp, it.height) }
        }
    }

    private fun view(ctx: VitroCardContext, config: String): View = LovelaceParser.parseCard(JSONObject(config)).let {
        when (it.type) {
            "weather-forecast" -> WeatherCardView(ctx, it)
            "gauge" -> GaugeCardView(ctx, it)
            "entity" -> EntityCardView(ctx, it)
            "glance" -> GlanceCardView(ctx, it)
            "thermostat" -> ThermostatCardView(ctx, it)
            "calendar" -> CalendarCardView(ctx, it)
            "media-control" -> MediaControlCardView(ctx, it)
            "chip" -> energyChip(ctx, "8 kWh", "8 kWh")
            else -> AlarmPanelCardView(ctx, it)
        }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    private fun assertSizes(what: String, config: String, sizes: Map<String, Float>, vars: Map<String, String>, width: Int = 400, heightCss: Int? = null, most: Float = 2.3f) {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            val shown = texts(config, vars, dpi, width, heightCss)
            for ((words, css) in sizes) {
                val text = shown[words] ?: throw AssertionError("$what: no '$words' in ${shown.keys}")
                assertEquals("$what at $dpi dpi: '$words'", css, text.css, 0.05f)
                // On a line of its own size to [most] times it (a gauge's name has 2), to a whole px.
                val lines = text.height / (css * dpi / 160f)
                assertTrue("$what at $dpi dpi: '$words' is on a line of $lines times its size", text.height > css * dpi / 160f - 1f && lines <= most)
            }
        }
    }

    /** [sizes]: each text with its size by default, and Home Assistant's variable for it (null: a fixed size). */
    private fun follows(config: String, sizes: Map<String, Pair<Float, String?>>, width: Int = 400, heightCss: Int? = null, most: Float = 2.3f) {
        assertSizes("default", config, sizes.mapValues { it.value.first }, emptyMap(), width, heightCss, most)
        assertSizes("scale", config, sizes.mapValues { (_, s) -> if (s.second == null) s.first else s.first * 1.25f }, mapOf("ha-font-size-scale" to "1.25"), width, heightCss, most)
        for (one in sizes.values.mapNotNull { it.second }.toSet()) {
            assertSizes("only $one", config, sizes.mapValues { (_, s) -> if (s.second == one) 22f * s.first / defaults.getValue(one) else s.first }, mapOf(one to "22px"), width, heightCss, most)
        }
        assertSizes("Vitro's own", config, sizes.mapValues { it.value.first * 1.5f }, mapOf("vitro-font-scale" to "1.5"), width, heightCss, most)
    }

    private val xs = "ha-font-size-xs"
    private val s = "ha-font-size-s"
    private val m = "ha-font-size-m"
    private val l = "ha-font-size-l"
    private val xl = "ha-font-size-xl"
    private val xxl = "ha-font-size-2xl"
    private val xxxl = "ha-font-size-3xl"
    private val defaults = mapOf(xs to 10f, s to 12f, m to 14f, l to 16f, xl to 20f, xxl to 24f, xxxl to 28f)
    private val weather = """{"type":"weather-forecast","entity":"weather.home","show_forecast":false}"""

    /** `tall`: from 235 px. */
    @Test fun aWeatherCard() = follows(weather, mapOf("Sunny" to (28f to xxxl), "12" to (28f to xxxl), "°C" to (24f to xxl), "Home" to (14f to m)), heightCss = 260)

    @Test fun aNarrowWeatherCard() = follows(weather, mapOf("Sunny" to (20f to xl), "12" to (20f to xl), "°C" to (16f to l), "Home" to (14f to m)), width = 340, heightCss = 260)

    /** `.short .state { font-size: 24px }`: no variable. */
    @Test fun aShortWeatherCard() = follows(weather, mapOf("Sunny" to (24f to null), "12" to (24f to null), "°C" to (24f to xxl)), heightCss = 80)

    @Test fun anEntityCard() = follows("""{"type":"entity","entity":"sensor.hall"}""", mapOf("Hall" to (16f to l), "21.5" to (28f to xxxl), "°C" to (16f to l)), most = 2.51f) // the name's line is 40 px

    @Test fun aSpeakerGroupsCount() = follows("""{"type":"media-control","entity":"media_player.group"}""", mapOf("All" to (14f to m), "2" to (10f to xs)))

    @Test fun aGaugeCard() = follows("""{"type":"gauge","entity":"sensor.power"}""", mapOf("Power" to (14f to m)))

    @Test fun aGlanceCard() = follows("""{"type":"glance","entities":["sensor.power"]}""", mapOf("Power" to (14f to m), "42" to (14f to m)))

    @Test fun aThermostatCard() = follows("""{"type":"thermostat","entity":"climate.hall"}""", mapOf("Hall" to (16f to l)), most = 3.01f) // twice its size and 16 px

    /** Its chip is `0.875rem`, a fixed size. */
    @Test fun anAlarmPanelCard() = follows("""{"type":"alarm-panel","entity":"alarm_control_panel.house"}""",
        mapOf("5" to (24f to xxl), "Arm away" to (14f to m), "Disarmed" to (12.25f to null)), most = 2.4f) // a key is 56 px

    /** FullCalendar's own texts, such as an event's, are fixed. */
    @Test fun aCalendarCard() = follows("""{"type":"calendar","entities":["calendar.family"]}""", mapOf("Today" to (14f to m), "15" to (12f to s), "Mon" to (10f to xs)), width = 700, heightCss = 600)

    /** The title is `1.2em`. */
    @Test fun aMediaCard() = follows("""{"type":"media-control","entity":"media_player.den"}""", mapOf("Den" to (14f to m), "Song" to (16.8f to m), "Band" to (14f to m)))

    @Test fun anEnergyTotal() = follows("""{"type":"chip"}""", mapOf("8 kWh" to (14f to m)))
}
