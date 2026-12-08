/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.ClockWeatherCardModel
import dev.glassworks.engine.vitro.cards.ClockWeatherCardView
import dev.glassworks.engine.vitro.cards.MeteoconSvg
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.model.CardConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** clock-weather-card 3.1.0's rules ([ClockWeatherCardModel]) and its clock's timer ([ClockWeatherCardView]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ClockWeatherCardTest {
    private val utc = FrontendLocale(language = "en", timeZone = "local")

    private fun model(json: String, locale: FrontendLocale = utc) =
        ClockWeatherCardModel(JSONObject(json).put("time_zone", "UTC"), locale, JSONObject())

    private val base = """{"type": "custom:clock-weather-card", "entity": "weather.home"}"""

    // 2026-11-12 10:08 UTC.
    private val now = 1_794_478_080_000L
    private fun iso(hoursFromMidnight: Int) = "2026-11-12T%02d:00:00+00:00".format(hoursFromMidnight)

    @Test
    fun iconFilesFollowTheCardsMapping() {
        assertEquals("partly-cloudy-day", ClockWeatherCardModel.iconFile("partlycloudy", false))
        assertEquals("clear-night", ClockWeatherCardModel.iconFile("sunny", true))
        assertEquals("thunderstorms-night-rain", ClockWeatherCardModel.iconFile("lightning-rainy", true))
        assertEquals("extreme-rain", ClockWeatherCardModel.iconFile("pouring", false))
        assertEquals("not-available", ClockWeatherCardModel.iconFile("unavailable", false))
        // Every icon the mapping can name is bundled, in every style, and parses.
        for (type in listOf("fill", "flat", "line", "monochrome")) for (state in listOf("sunny", "partlycloudy", "cloudy", "fog", "hail", "lightning", "lightning-rainy", "pouring", "rainy", "snowy", "snowy-rainy", "windy", "windy-exceptional", "exceptional", "sunrise", "sunset", "x"))
            for (night in listOf(false, true)) assertNotNull("$type $state", MeteoconSvg.icon(type, ClockWeatherCardModel.iconFile(state, night)))
    }

    @Test
    fun numbersAndTemperatures() {
        val m = model(base)
        assertEquals("12", m.formatTemperature(12.2, true))
        assertEquals("13", m.formatTemperature(12.5, true))
        assertEquals("-12", m.formatTemperature(-12.5, true))
        assertEquals("0", m.formatTemperature(-0.4, true))
        assertEquals("7", m.formatNumber(7.0))
        assertEquals("1,234.568", m.formatNumber(1234.5678))
        val f = model("""{"entity": "weather.home", "temperature_unit": "fahrenheit"}""")
        // Kept to the value's own decimals, as the card's toFixed does: 53.96 °F shows as 54.
        assertEquals(54.0, f.convert(12.2, "°C"), 1e-9)
    }

    @Test
    fun theDailyListSpansLowToHighWithTodaysCurrentTemperature() {
        val m = model(base)
        val days = listOf(
            ForecastDay(iso(12), "sunny", 14.7, 9.1, null, null),
            ForecastDay("2026-11-13T12:00:00+00:00", "rainy", 12.5, 8.7, null, null),
            ForecastDay("2026-11-11T12:00:00+00:00", "rainy", 1.0, 0.0, null, null),
        )
        val rows = m.visibleRows(days, false, 5, now, null, "°C")
        assertEquals(listOf("Today", "Fri"), rows.map { it.label })
        val bars = m.listBars(rows, false, 16.0)
        // Today's current 16 °C widens the bar and gets the dot; the label rounds.
        assertEquals("9°C", bars[0].low)
        assertEquals("16°C", bars[0].high)
        assertEquals(16.0, bars[0].current!!, 0.0)
        assertEquals(null, bars[1].current)
        assertEquals(9.1 to 16.0, bars[0].span)
    }

    @Test
    fun theHourlyStripStartsAtNowAndSlotsTheSunsetIn() {
        val m = model("""{"entity": "weather.home", "sections": {"forecast_strip": {"count": 4}}}""")
        val hours = (9..14).map { h -> ForecastDay(iso(h), "cloudy", 10.0 + h, null, null, listOf(0.0, 4.0, 15.0, 0.0, 60.0, 0.0)[h - 9]) }
        val sun = EntityState("sun.sun", "above_horizon", mapOf("next_setting" to "2026-11-12T12:30:00+00:00", "next_rising" to "2026-11-13T06:40:00+00:00"))
        val rows = m.visibleRows(hours, true, 4, now, sun, "°C")
        assertEquals("Now", rows.first().label)
        val items = m.stripItems(rows, false, sun, now)
        assertEquals(listOf("Now", "11:00 AM", "12:00 PM", "12:30 PM"), items.map { it.label })
        // 4 % rounds to 0 and hides; 15 % rounds half up to 20 %.
        assertEquals(listOf(null, "20%", null, null), items.map { it.attribute })
        assertEquals(false, items[3].sunrise)
        assertTrue(m.isNight(sun, java.util.Date.from(java.time.Instant.parse("2026-11-12T13:00:00Z")).time))
        assertFalse(m.isNight(sun, now))
    }

    @Test
    fun whatTheOptionListsCantSayFallsBack() {
        fun reasons(json: String) = ClockWeatherCardModel.optionReasons(JSONObject(json))
        assertEquals(1, reasons(base).size)
        assertTrue(reasons("""{"entity": "weather.home", "sections": {"header": {"animated_icons": false}}}""").isEmpty())
        assertTrue(reasons("""{"entity": "weather.home", "sections": {"header": {"hide": true}}}""").isEmpty())
        assertEquals(1, reasons("""{"entity": "weather.home", "sections": {"header": {"hide": true}, "forecast_list": {"count": 2.5}}}""").size)
        assertEquals(1, reasons("""{"entity": "weather.home", "sections": {"header": {"hide": true}, "forecast_strip": {"forecast_type": "daily", "hide_sunrise_sunset": true}}}""").size)
        assertEquals(1, reasons("""{"entity": "weather.home", "sections": {"header": {"hide": true}, "forecast_list": {"gradient": {"warm": "#fff"}}}}""").size)
        assertEquals(1, reasons("""{"entity": "weather.home", "time_zone": "Mars/Base", "sections": {"header": {"hide": true}}}""").size)
    }

    @Test
    fun theClockTicksOnTheMinuteWhileAttachedAndStopsOnDetach() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var clock = now
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "cloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 0)))
        val ctx = testContext(activity, store, session = testSession(store = store, now = { clock }))
        val view = ClockWeatherCardView(ctx, CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC")
            .put("sections", JSONObject().put("header", JSONObject().put("animated_icons", false)))))
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view)
        ShadowLooper.idleMainLooper()
        assertEquals("10:08 AM", view.timeView.text.toString())
        assertTrue(view.ticking)
        clock += 60_000L
        ShadowLooper.idleMainLooper(60_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("10:09 AM", view.timeView.text.toString())
        // Detached: the timer is released, and nothing redraws the clock any more.
        host.removeView(view)
        assertFalse(view.ticking)
        // The minute's runnable is taken off the main thread's queue, not left to fire and find the card gone.
        ShadowLooper.idleMainLooper()
        assertEquals(java.time.Duration.ZERO, org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).nextScheduledTaskTime)
        clock += 60_000L
        ShadowLooper.idleMainLooper(120_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("10:09 AM", view.timeView.text.toString())
        // Back: the time at once, and the timer again.
        host.addView(view)
        ShadowLooper.idleMainLooper()
        assertEquals("10:10 AM", view.timeView.text.toString())
        assertTrue(view.ticking)
    }

    @Test
    fun aNarrowCardDrawsAndKeepsItsTemperaturesWhole() {
        // The device run's w150: today's dot is wider than its bar there, which the clamp must keep (Vitro drew an error
        // tile, 184-220 px short of HA's card), and at every width a strip's "12°C" and a list's "9°C" are shown whole
        // ("12°" on the device, its "C" cut by an ellipsis rule the card doesn't have there).
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "cloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 3)))
        var forecast: ((JSONObject) -> Unit)? = null
        val session = testSession(store = store, now = { now }, subscribeWs = { msg, onEvent, _ -> if (msg.optString("forecast_type") == "daily") forecast = onEvent; {} })
        val view = ClockWeatherCardView(testContext(activity, store, session = session), CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC")
            .put("sections", JSONObject().put("header", JSONObject().put("animated_icons", false)).put("forecast_strip", JSONObject().put("forecast_type", "daily")))))
        forecast?.invoke(JSONObject().put("forecast", org.json.JSONArray().put(JSONObject().put("datetime", iso(12)).put("condition", "sunny").put("temperature", 14.7).put("templow", 9.1))))
        ShadowLooper.idleMainLooper()
        val dp = activity.resources.displayMetrics.density
        // 150 px, and 110 px, where no room is left for the bar at all.
        for (width in listOf(150, 110)) {
            view.measure(android.view.View.MeasureSpec.makeMeasureSpec((width * dp).toInt(), android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            view.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)))
            // A throw in measure, layout or draw turns the card into HA's error card (what the device run showed).
            org.junit.Assert.assertNull("at $width px: ${view.failure}", view.failure)
        }
        fun all(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        // The header's own temperature is a segment the card does cut (`text-overflow: ellipsis`); the rest aren't.
        val temps = all(view).filterIsInstance<android.widget.TextView>().filter { it.text.endsWith("°C") && it !== view.temperatureView }
        assertTrue(temps.map { it.text }.toString(), temps.size >= 4)
        for (t in temps) assertFalse("${t.text} is cut by GeckoView's ellipsis rule", t is dev.glassworks.engine.vitro.ui.GeckoCutText)
    }

    @Test
    fun aTickThatThrowsShowsTheCardsErrorAndStopsTicking() {
        // The minute's runnable runs on the main looper outside every card guard: a throw in its render must turn the
        // card into HA's error card (not end the app), and the card mustn't tick again.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var clock = now
        var boom = false
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "cloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 0)))
        val ctx = testContext(activity, store, session = testSession(store = store, now = { if (boom) error("boom") else clock }))
        val view = ClockWeatherCardView(ctx, CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC")
            .put("sections", JSONObject().put("header", JSONObject().put("animated_icons", false)))))
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view)
        ShadowLooper.idleMainLooper()
        assertTrue(view.ticking)
        org.junit.Assert.assertNull(view.failure)
        boom = true
        clock += 60_000L
        // Idling runs the tick (which throws inside the card's guard) and then whatever the failure posts.
        ShadowLooper.idleMainLooper(60_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertNotNull(view.failure)
        ShadowLooper.idleMainLooper()
        assertEquals(java.time.Duration.ZERO, org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).nextScheduledTaskTime)
    }
}
