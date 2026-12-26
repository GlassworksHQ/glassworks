/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.PictureStateBadge
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/**
 * Where texts sit in their cards, device px from the card's top at the device parity run's 1.5x (#4455). The expected
 * baselines are those of HA's page in that run (GeckoView, frontend 20261125.5): a text's box plus its font's ascent.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h800dp-land-hdpi")
class TextBaselinesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun ctx(days: List<ForecastDay> = emptyList()) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        haConfig = { JSONObject().put("version", "2026.12.0").put("unit_system", JSONObject().put("temperature", "°C").put("length", "km")) },
        subscribeForecast = { _, _, on -> on(days); ({}) },
    )

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) = store.putLocal(EntityState(id, state, mapOf(*attrs)))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The texts drawn on it, each with its baseline on the page. */
    private class Baselines(b: Bitmap) : Canvas(b) {
        val of = LinkedHashMap<String, Float>()
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
            val at = floatArrayOf(x, y)
            @Suppress("DEPRECATION") matrix.mapPoints(at)
            // Without the marks that set a paragraph's direction.
            of[text.filterNot { it in '\u200E'..'\u200F' || it in '\u2066'..'\u2069' }] = at[1]
            super.drawText(text, x, y, paint)
        }
    }

    private fun drawn(v: View): Map<String, Float> = Baselines(Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)).also(v::draw).of

    /** The card [json], [w] by [h] device px, and the baselines of what it draws itself. */
    private fun card(json: String, w: Int, h: Int): View {
        val view = VitroView(activity, store, 0xFF000000.toInt()).buildCard(LovelaceParser.parseCard(JSONObject(json)), ctx(), false)
        idleMainLooper()
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        return view
    }

    private fun Map<String, Float>.assertAt(what: String, ha: Float, text: String) = assertEquals("$what: $text, of $keys", ha, getValue(text), 0.8f)

    /** ha-big-number's `.addon.bottom`: the decimals on the "%"'s baseline. A thermostat's stay under its unit. */
    @Test fun aHumidifiersDecimalsAreOnItsUnitsBaseline() {
        put("humidifier.b", "on", "min_humidity" to 30, "max_humidity" to 80, "current_humidity" to 45.5, "humidity" to 45, "action" to "humidifying", "friendly_name" to "Bedroom")
        for ((w, ha) in listOf(486 to 299f, 225 to 289.9f)) {
            val texts = drawn(card("""{"type": "humidifier", "entity": "humidifier.b", "show_current_as_primary": true}""", w, 468))
            texts.assertAt("$w", ha, ".5")
            texts.assertAt("$w", ha, "%")
        }
    }

    /** `_renderCurrentTemperature` without a reading is a no-break space on a line of its own under the label. */
    @Test fun anUnavailableWaterHeatersWordLeavesRoomForALineUnderIt() {
        put("water_heater.b", "unavailable", "min_temp" to 43.3, "max_temp" to 60, "operation_list" to listOf("eco", "off"), "friendly_name" to "Boiler", "supported_features" to 15)
        val json = """{"type": "thermostat", "entity": "water_heater.b", "features": [{"type": "water-heater-operation-modes"},
            {"type": "water-heater-operation-modes", "style": "dropdown"}, {"type": "target-temperature", "style": "slider"}]}"""
        for ((w, ha) in listOf(486 to 238.3f, 225 to 242.2f)) drawn(card(json, w, 660)).assertAt("$w", ha, "Unavailable")
    }

    /** modern-circular-gauge's raised unit, in the three shapes' sizes. */
    @Test fun aCircularGaugesUnitIsAsHighAsInTheOriginal() {
        put("sensor.h", "47", "unit_of_measurement" to "%", "friendly_name" to "Humidity")
        for ((type, w, ha) in listOf(Triple("standard", 486, 207.6f to 173.5f), Triple("full", 486, 203.8f to 175.8f), Triple("half", 486, 272.1f to 234.2f), Triple("half", 747, 293.6f to 247f))) {
            val texts = drawn(card("""{"type": "custom:modern-circular-gauge", "entity": "sensor.h", "gauge_type": "$type"}""", w, 372))
            texts.assertAt("$type $w", ha.first, "47")
            texts.assertAt("$type $w", ha.second, "%")
        }
    }

    /** `.label span` stands on the label's baseline, so the pill and its text are the letters' descent above the line's bottom. */
    @Test fun aStateBadgesUnitStandsOnItsLinesBaseline() {
        put("sensor.t", "21.4", "unit_of_measurement" to "°C", "friendly_name" to "T")
        val card = card("""{"type": "picture-elements", "image": "/x.png", "elements": [{"type": "state-badge", "entity": "sensor.t", "style": {"left": "50%", "top": "50%"}}]}""", 486, 300)
        val texts = drawn(all(card).filterIsInstance<PictureStateBadge>().single())
        assertEquals("under the value", 33.6f, texts.getValue("°C") - texts.getValue("21.4"), 0.8f)
    }

    /** `line-height: normal` splits its room around each temperature: 1.5 px over the high one's letters, 1 px over the low one's. */
    @Test fun aForecastsTemperaturesAreInTheMiddleOfTheirLines() {
        put("weather.home", "sunny", "friendly_name" to "Home", "supported_features" to 1, "temperature" to 21, "temperature_unit" to "°C")
        val sheet = MoreInfoSheet(ctx(listOf(ForecastDay("2026-11-12T12:00:00+00:00", "sunny", 24.0, 13.0, 0.0, null)))) {}
        activity.setContentView(sheet)
        sheet.show("weather.home")
        idleMainLooper()
        fun baseline(text: String): Int = all(sheet).filterIsInstance<TextView>().single { it.text.toString() == text && it.isShown }
            .let { t -> generateSequence(t as View) { it.parent as? View }.takeWhile { it !== sheet }.sumOf { it.top } + t.baseline }
        val day = baseline("Thu")
        assertEquals("the high", 109.5f, (baseline("24°") - day).toFloat(), 0.8f)
        assertEquals("the low", 144f, (baseline("13°") - day).toFloat(), 0.8f)
    }
}
