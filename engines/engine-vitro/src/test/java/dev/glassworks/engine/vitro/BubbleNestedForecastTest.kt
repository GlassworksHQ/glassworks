/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.BubbleStateLine
import dev.glassworks.engine.vitro.compat.CardRoute
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #3363: Bubble Card 3.4.3 nested attribute lookup (`utils.js: getAttribute`) and weather forecast
 * formatting (`base-card/state-line.js: formatForecastAttribute` + `utils.js: formatNumericValue`,
 * `getTemperatureUnit`), plus native vs island routing for supported and unsupported paths.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BubbleNestedForecastTest {
    private val metric = JSONObject("""{"unit_system":{"temperature":"°C","length":"km"}}""")
    private val imperial = JSONObject("""{"unit_system":{"temperature":"°F","length":"mi"}}""")

    @After
    fun restoreLocale() {
        HaLocale.reset()
    }

    private fun entity(id: String, state: String, attrs: Map<String, Any?>) =
        EntityState(id, state, attrs)

    private fun route(json: String) = LovelaceParser.parseCard(JSONObject(json)).compat.route

    @Test
    fun resolvesDotBracketAndQuotedNestedAttributePaths() {
        val state = entity(
            "sensor.weather_detail",
            "ok",
            mapOf(
                "days" to listOf(
                    mapOf("high" to 28.0, "label" to "Sunny", "temp-zone" to "Warm", "a.b" to "Dotted"),
                    mapOf("high" to 0, "tags" to listOf("clear", null, "calm"), "nested" to mapOf("x" to 1)),
                ),
                "meta" to mapOf("room" to "Kitchen", "empty" to "", "bad" to "unknown", "gone" to "unavailable"),
            ),
        )
        assertEquals("28", BubbleStateLine.render(state, listOf("days[0].high"), 0L, metric))
        assertEquals("28", BubbleStateLine.render(state, listOf("days.0.high"), 0L, metric))
        assertEquals("Warm", BubbleStateLine.render(state, listOf("days[0]['temp-zone']"), 0L, metric))
        assertEquals("Dotted", BubbleStateLine.render(state, listOf("""days[0]["a.b"]"""), 0L, metric))
        assertEquals("0", BubbleStateLine.render(state, listOf("days[1].high"), 0L, metric))
        assertEquals("clear,,calm", BubbleStateLine.render(state, listOf("days[1].tags"), 0L, metric))
        assertEquals("[object Object]", BubbleStateLine.render(state, listOf("days[1].nested"), 0L, metric))
        assertEquals("Kitchen • Sunny", BubbleStateLine.render(state, listOf("meta.room", "days[0].label"), 0L, metric))
        // Missing, empty, unknown, unavailable, and out-of-bounds paths fall back to the entity's state.
        assertEquals("Ok", BubbleStateLine.render(state, listOf("days[9].high"), 0L, metric))
        assertEquals("Ok", BubbleStateLine.render(state, listOf("meta.empty"), 0L, metric))
        assertEquals("Ok", BubbleStateLine.render(state, listOf("meta.bad"), 0L, metric))
        assertEquals("Ok", BubbleStateLine.render(state, listOf("meta.gone"), 0L, metric))
        assertEquals("Ok", BubbleStateLine.render(state, listOf("days[0].label.missing"), 0L, metric))
        // Length property on arrays and strings, and flat space-containing names (if rendered directly).
        assertEquals("2", BubbleStateLine.render(state, listOf("days.length"), 0L, metric))
        val spaced = entity("sensor.s", "ok", mapOf("room temp" to 19))
        assertEquals("19", BubbleStateLine.render(spaced, listOf("room temp"), 0L, metric))
    }

    @Test
    fun formatsForecastAttributesAcrossAllBranchesAndUnits() {
        val state = entity(
            "weather.home",
            "sunny",
            mapOf(
                "forecast" to listOf(
                    mapOf(
                        "temperature" to 21.5,
                        "humidity" to 65.4,
                        "precipitation" to 2.45,
                        "precipitation_probability" to 40,
                        "wind_speed" to 14.2,
                        "condition" to "partlycloudy",
                        "templow" to 13.0,
                        "datetime" to "2026-12-25T11:00:00+00:00",
                    ),
                    mapOf(
                        "temperature" to 0,
                        "humidity" to "unknown",
                        "wind_speed" to "12.34 knots",
                    ),
                ),
                "forecast_temperature" to 18,
            ),
        )
        assertEquals("21.5 °C", BubbleStateLine.render(state, listOf("forecast[0].temperature"), 0L, metric))
        assertEquals("21.5 °F", BubbleStateLine.render(state, listOf("forecast[0].temperature"), 0L, imperial))
        assertEquals("21.5 °F", BubbleStateLine.render(state, listOf("forecast[0].temperature"), 0L, JSONObject()))
        assertEquals("0 °C", BubbleStateLine.render(state, listOf("forecast[1].temperature"), 0L, metric))
        assertEquals("18.0 °C", BubbleStateLine.render(state, listOf("forecast_temperature"), 0L, metric))
        assertEquals("65 %", BubbleStateLine.render(state, listOf("forecast.0.humidity"), 0L, metric))
        assertEquals("2.5 mm", BubbleStateLine.render(state, listOf("forecast[0].precipitation"), 0L, metric))
        assertEquals("40.0 mm", BubbleStateLine.render(state, listOf("forecast[0].precipitation_probability"), 0L, metric))
        assertEquals("14.2 km/h", BubbleStateLine.render(state, listOf("forecast[0].wind_speed"), 0L, metric))
        assertEquals("14.2 mph", BubbleStateLine.render(state, listOf("forecast[0].wind_speed"), 0L, imperial))
        assertEquals("12.3 km/h", BubbleStateLine.render(state, listOf("forecast[1].wind_speed"), 0L, metric))
        assertEquals("partlycloudy", BubbleStateLine.render(state, listOf("forecast[0].condition"), 0L, metric))
        assertEquals("13", BubbleStateLine.render(state, listOf("forecast[0].templow"), 0L, metric))
        assertEquals("2026-12-25T11:00:00+00:00", BubbleStateLine.render(state, listOf("forecast[0].datetime"), 0L, metric))
        // Missing forecast value falls back to formatted entity state.
        assertEquals("Sunny", BubbleStateLine.render(state, listOf("forecast[1].humidity"), 0L, metric))

        // Locale formatting follows hass.locale.language without thousands grouping.
        HaLocale.set(FrontendLocale(language = "de", numberFormat = "comma_decimal"))
        assertEquals("21,5 °C", BubbleStateLine.render(state, listOf("forecast[0].temperature"), 0L, metric))
        // Non-finite numbers do not crash BigDecimal conversion.
        val inf = entity("weather.home", "sunny", mapOf("forecast" to listOf(mapOf("temperature" to "Infinity", "wind_speed" to "-Infinity"))))
        HaLocale.set(FrontendLocale(language = "en"))
        assertEquals("∞ °C", BubbleStateLine.render(inf, listOf("forecast[0].temperature"), 0L, metric))
        assertEquals("-∞ km/h", BubbleStateLine.render(inf, listOf("forecast[0].wind_speed"), 0L, metric))
    }

    @Test
    fun routesSupportedNestedAndForecastPathsNativeAndKeepsUnsupportedInIsland() {
        fun cardAttr(attr: String) = route(
            """{"type":"custom:bubble-card","card_type":"button","button_type":"state","entity":"weather.home","show_attribute":true,"attribute":${JSONObject.quote(attr)}}""",
        )
        fun subAttr(attr: String) = route(
            """{"type":"custom:bubble-card","card_type":"button","entity":"weather.home","sub_button":[{"show_attribute":true,"attribute":${JSONObject.quote(attr)}}]}""",
        )
        fun content(item: String) = route(
            """{"type":"custom:bubble-card","card_type":"button","entity":"weather.home","state_content":[${JSONObject.quote(item)}]}""",
        )

        for (ok in listOf("forecast", "forecast[0].temperature", "forecast.0.humidity", "days[0].high", "days[0]['temp-zone']", """days[0]["a.b"]""", "nested.value")) {
            assertEquals("card attribute $ok", CardRoute.NATIVE, cardAttr(ok))
            assertEquals("sub attribute $ok", CardRoute.NATIVE, subAttr(ok))
            assertEquals("state_content $ok", CardRoute.NATIVE, content(ok))
        }
        // fan_modes on sub-button `attribute` has a special legacy hiding branch in Bubble Card.
        assertEquals(CardRoute.ISLAND, subAttr("fan_modes"))
        // Unsupported or ambiguous paths stay in the web card.
        for (bad in listOf("days[bad]", "days[-1]", "days[]", "days..high", ".high", "days.", "a b", "days['foo bar']", "days.constructor", "forecast[0].__proto__", "days.toString", "  days.constructor  ")) {
            assertEquals("card attribute $bad", CardRoute.ISLAND, cardAttr(bad))
            assertEquals("sub attribute $bad", CardRoute.ISLAND, subAttr(bad))
            assertEquals("state_content $bad", CardRoute.ISLAND, content(bad))
        }
    }
}
