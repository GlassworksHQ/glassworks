/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClockWeatherCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TileTemperatureForecastFeatureView
import dev.glassworks.engine.vitro.cards.WeatherRow
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The forecasts of cards that look after their own refusals, on a real client: Home Assistant restarts, and their weather
 * entity comes back `unavailable` before it's there. It has nothing to show then, and its next state brings the forecast.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w720dp-h1280dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ForecastAfterRestartTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val feed = "weather/subscribe_forecast"
    private val now = 1789214400000L // 2026-09-12T12:00:00Z
    private val store = EntityStore()
    private val server = FakeHaServer()
    private val client = HaDashboardClient(haBase = FakeHaServer.BASE, tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
        store = store, connect = server::connect, listener = object : HaDashboardClient.Listener {})

    @After fun close() {
        client.close()
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun awaitThat(what: String, there: () -> Boolean) = awaitCondition(what, tick = ::idle, cond = there)

    /** Everything Home Assistant has sent so far is in, and drawn. */
    private fun settled() = repeat(2) {
        val answered = java.util.concurrent.atomic.AtomicBoolean()
        client.callWs(JSONObject().put("type", "get_config")) { _, _, _ -> answered.set(true) }
        awaitThat("a round trip") { answered.get() }
        idle()
    }

    private fun weather(state: String) = JSONObject().put("weather.home", JSONObject().put("s", state).put("a", JSONObject()
        .put("friendly_name", "Home").put("supported_features", 1).put("temperature", 12).put("temperature_unit", "°C")))

    /** [count] days from today, the first one's high [high]. */
    private fun days(high: Int, count: Int) = JSONArray((12 until 12 + count).map { d ->
        JSONObject().put("datetime", "2026-09-${d}T12:00:00+00:00").put("condition", "sunny").put("temperature", high + d - 12).put("templow", 3)
    })

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /**
     * Shows [card] and restarts Home Assistant under it. [read] is what it shows of a forecast: [old] for the one before
     * (three days from 21°), [new] for the one after (four from 27°).
     */
    private fun outlivesARestart(card: (VitroCardContext) -> View, old: String = "21", new: String = "27", read: (View) -> String) {
        server.initialEntities = weather("sunny")
        server.forecast = days(21, count = 3)
        client.subscribeViewEntities(setOf("weather.home"))
        client.start(null)
        awaitThat("the weather") { store.get("weather.home") != null }
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = card(testContext(activity, store, session = testSession(store = store, now = { now }, haConfig = { client.haConfig },
            subscribeWs = { msg, onEvent, onError -> client.subscribeWs(msg, onEvent, onError) })))
        activity.setContentView(LinearLayout(activity).apply { addView(view, ViewGroup.LayoutParams(480, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        awaitThat("the first forecast: ${read(view)}") { old in read(view) }
        assertEquals(1, server.commands(feed).size)

        fun starts(state: String) { server.haConfig = JSONObject(server.haConfig.toString()).put("state", state) }
        starts("NOT_RUNNING")
        server.noEntity = setOf(feed)
        server.forecast = days(27, count = 4)
        server.initialEntities = weather("unavailable")
        server.dropConnection()
        awaitThat("asked too early") { server.commands(feed).size == 2 && store.get("weather.home")?.state == "unavailable" }
        settled()
        assertEquals("nothing to show yet", 2, server.commands(feed).size)

        server.noEntity = emptySet()
        server.pushEvent(server.lastId("subscribe_entities")!!, JSONObject("""{"c": {"weather.home": {"+": {"s": "cloudy"}}}}"""))
        awaitThat("the new forecast, while the rest still loads: ${read(view)}") { new in read(view) }
        starts("RUNNING")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        settled()
        assertEquals("asked for once more, not twice", 3, server.commands(feed).size)
    }

    private fun words(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown }.joinToString(" ") { it.text }

    @Test fun theWeatherRows() = outlivesARestart({ ctx ->
        EntitiesCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": ["weather.home"]}""")))
    }) { card -> all(card).filterIsInstance<WeatherRow>().single().extra.text.toString() }

    @Test fun theTiles() = outlivesARestart({ ctx ->
        TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "weather.home", "features": [{"type": "temperature-forecast", "forecast_type": "daily", "days_to_show": 5}]}""")))
    }, old = "3 bars", new = "4 bars") { card ->
        all(card).filterIsInstance<TileTemperatureForecastFeatureView>().single().let { it.errorForTests ?: "${it.plottedCountForTests} bars" }
    }

    @Test fun theClockWeatherCards() = outlivesARestart({ ctx ->
        ClockWeatherCardView(ctx, CardConfig("custom:clock-weather-card", JSONObject(
            """{"type": "custom:clock-weather-card", "entity": "weather.home", "time_zone": "UTC", "sections": {"header": {"hide": true}, "forecast_strip": {"hide": true}}}""")))
    }) { card -> words(card) }
}
