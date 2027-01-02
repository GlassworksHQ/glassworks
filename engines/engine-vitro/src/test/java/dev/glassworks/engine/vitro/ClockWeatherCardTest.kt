/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.ClockWeatherCardModel
import dev.glassworks.engine.vitro.cards.ClockWeatherCardView
import dev.glassworks.engine.vitro.cards.ListGrid
import dev.glassworks.engine.vitro.cards.ListSection
import dev.glassworks.engine.vitro.cards.MeteoconSvg
import dev.glassworks.engine.vitro.cards.MeteoconView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.Attention
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
    fun theSunItReadsIsSubscribedWithOrWithoutSunEntity() {
        // clock-weather-card 3.1.0's resolveConfig: `sun_entity ?? 'sun.sun'`. Its night icon and sunrise come from that state.
        for ((sun, wanted) in listOf("" to "sun.sun", ", \"sun_entity\": null" to "sun.sun", ", \"sun_entity\": \"sun.cabin\"" to "sun.cabin")) {
            val card = JSONObject("""{"type": "custom:clock-weather-card", "entity": "weather.home"$sun}""")
            val view = LovelaceParser.parseView(0, JSONObject().put("cards", JSONArray().put(card)))
            assertEquals(setOf("weather.home", wanted), CardRouter.referencedEntities(view))
            assertEquals(wanted, ClockWeatherCardModel(card, FrontendLocale(), JSONObject()).sunEntity)
        }
    }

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
        assertEquals(listOf("Now", "11:00 AM", "12:00 PM", "12:30 PM"), items.map { it.label })
        // 4 % rounds to 0 and hides; 15 % rounds half up to 20 %.
        assertEquals(listOf(null, "20%", null, null), items.map { it.attribute })
        assertEquals(false, items[3].sunrise)
        assertTrue(m.isNight(sun, java.util.Date.from(java.time.Instant.parse("2026-11-12T13:00:00Z")).time))
        assertFalse(m.isNight(sun, now))
    }

    @Test
    fun sunEventsShiftByTheZonesCalendarDays() {
        // Europe/Berlin's 2026-10-25 lasts 25 h (summer time ends). The card's luxon `minus({days: ceil(diff(n, "days"))})`
        // counts calendar days in the zone, and the last day's fraction over that day's own length: at 17:30 the
        // setting stays on the 24th (−0.98 days rounds to 0) and the morning's rising is later, so it's day.
        // Whole 24 h days would move the setting to 17:00 on the 25th, after the rising, and call it night.
        val m = ClockWeatherCardModel(JSONObject(base).put("time_zone", "Europe/Berlin"), utc, JSONObject())
        val sun = EntityState("sun.sun", "below_horizon", mapOf("next_setting" to "2026-10-24T18:00:00+02:00", "next_rising" to "2026-10-25T07:00:00+01:00"))
        fun at(s: String) = java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli()
        assertFalse(m.isNight(sun, at("2026-10-25T17:30:00+01:00")))
        assertTrue(m.isNight(sun, at("2026-10-25T18:30:00+01:00")))
        assertFalse(m.isNight(sun, at("2026-10-25T07:30:00+01:00")))
        assertTrue(m.isNight(sun, at("2026-10-25T06:30:00+01:00")))
        // The live state, with no forecast time, is still the sun entity's own.
        assertTrue(m.isNight(sun))
        assertFalse(m.isNight(EntityState("sun.sun", "above_horizon", sun.attributes)))
    }

    @Test
    fun timeZonesAndGradientKeysReadAsTheCardsJavaScriptDoes() {
        // luxon's zones go through Intl, which matches IANA names in any case: the zone is the canonical one.
        val m = ClockWeatherCardModel(JSONObject(base).put("time_zone", "europe/london"), utc, JSONObject())
        assertEquals("Europe/London", m.timeZone.id)
        // The card's keys are Number(key): hex, padding and exponents read; "0x-10" is NaN.
        val g = model("""{"entity": "weather.home", "sections": {"forecast_list": {"gradient": {"0x10": "#ff0000", " 5 ": "#00ff00", "1e1": "#0000ff", "0x-10": "#000000"}}}}""")
        assertEquals(listOf(5.0, 10.0, 16.0), g.gradient.map { it.first })
        // After a radix prefix, JavaScript reads ASCII digits only, each below the radix: an Arabic-Indic one (U+0661)
        // or fullwidth ones are NaN, where Character.digit would read them.
        assertEquals(255.0, dev.glassworks.engine.vitro.data.HaFormat.jsNumber("0xfF")!!, 0.0)
        assertEquals(5.0, dev.glassworks.engine.vitro.data.HaFormat.jsNumber("0b101")!!, 0.0)
        assertEquals(15.0, dev.glassworks.engine.vitro.data.HaFormat.jsNumber("0o17")!!, 0.0)
        for (s in listOf("0x١", "0x１０", "0xg", "0b2", "0o8", "0x-10", "0x+1"))
            assertNull(s, dev.glassworks.engine.vitro.data.HaFormat.jsNumber(s))
    }

    @Test
    fun whatTheOptionListsCantSayFallsBack() {
        fun reasons(json: String) = ClockWeatherCardModel.optionReasons(JSONObject(json))
        assertTrue("its animated icons, the default", reasons(base).isEmpty())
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
        assertEquals("10:08 AM", view.timeView.text.toString())
        assertTrue(view.ticking)
        clock += 60_000L
        ShadowLooper.idleMainLooper(60_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("10:09 AM", view.timeView.text.toString())
        // Detached: the timer is released, and nothing redraws the clock any more.
        host.removeView(view)
        assertFalse(view.ticking)
        // The minute's runnable is taken off the main thread's queue, not left to fire and find the card gone.
        ShadowLooper.idleMainLooper()
        assertEquals(java.time.Duration.ZERO, org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).nextScheduledTaskTime)
        clock += 60_000L
        ShadowLooper.idleMainLooper(120_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("10:09 AM", view.timeView.text.toString())
        // Back: the time at once, and the timer again.
        host.addView(view)
        ShadowLooper.idleMainLooper()
        assertEquals("10:10 AM", view.timeView.text.toString())
        assertTrue(view.ticking)
    }

    @Test
    fun theNextTickIsScheduledFromTheTimeTheClockShows() {
        // One reading for the minute drawn and the next deadline: a tick drawn at 10:08:59.999 whose schedule read
        // 10:09:00.000 waited a whole minute more, the clock on 10:08 until 10:10.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var clock = now + 30_000L
        val reads = ArrayDeque<Long>()
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "cloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 0)))
        val ctx = testContext(activity, store, session = testSession(store = store, now = { reads.removeFirstOrNull() ?: clock }))
        val view = ClockWeatherCardView(ctx, CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC")
            .put("sections", JSONObject().put("header", JSONObject().put("animated_icons", false)))))
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view)
        ShadowLooper.idleMainLooper()
        assertEquals("10:08 AM", view.timeView.text.toString())
        val minute = now + 60_000L
        reads += minute - 1
        clock = minute
        ShadowLooper.idleMainLooper(30_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("10:08 AM", view.timeView.text.toString())
        clock = minute + 2
        ShadowLooper.idleMainLooper(5L, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("10:09 AM", view.timeView.text.toString())
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "hdpi")
    fun narrowForecastRowsSnapFromTheHeaderAndStripTogether() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        fun rows(strip: String): List<Int> {
            val store = EntityStore()
            store.putLocal(EntityState("weather.home", "partlycloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 3)))
            store.putLocal(EntityState("sun.sun", "above_horizon", mapOf("next_setting" to iso(11))))
            val pushes = ArrayList<(JSONObject) -> Unit>()
            val session = testSession(store = store, now = { now }, subscribeWs = { _, onEvent, _ -> pushes += onEvent; {} })
            val sections = JSONObject().put("header", JSONObject().put("hide", strip == "daily").put("animated_icons", false))
                .put("forecast_strip", if (strip == "none") JSONObject().put("hide", true) else JSONObject().put("forecast_type", strip))
            val view = ClockWeatherCardView(testContext(activity, store, session = session),
                CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC").put("sections", sections)))
            activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(225, FrameLayout.LayoutParams.WRAP_CONTENT)) })
            ShadowLooper.idleMainLooper()
            val days = org.json.JSONArray()
                .put(JSONObject().put("datetime", iso(12)).put("condition", "sunny").put("temperature", 14.7).put("templow", 9.1))
                .put(JSONObject().put("datetime", "2026-11-13T12:00:00+00:00").put("condition", "rainy").put("temperature", 12.5).put("templow", 8.7))
            pushes.forEach { it(JSONObject().put("forecast", days)) }
            ShadowLooper.idleMainLooper()
            fun grid(v: View): ListGrid? = when (v) {
                is ListGrid -> v
                is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { grid(v.getChildAt(it)) }
                else -> null
            }
            val list = requireNotNull(grid(view))
            val here = IntArray(2)
            list.getLocationInWindow(here)
            val top = here[1]
            view.getLocationInWindow(here)
            val y = top - here[1]
            val today = list.getChildAt(0)
            val positions = listOf(y + today.top + today.baseline, y + list.getChildAt(1).top, list.getChildAt(4).top - today.top)
            fun checkBaselines() {
                // Each row contains the day, icon, low and high, in that order.
                for (first in 0 until list.childCount step 4) {
                    val day = list.getChildAt(first)
                    for (column in 2..3) {
                        val temperature = list.getChildAt(first + column)
                        assertEquals("$strip row ${first / 4} column $column",
                            day.top + day.baseline, temperature.top + temperature.baseline)
                    }
                }
            }
            checkBaselines()
            // Different metrics distinguish a shared baseline from centering each text independently.
            val low = list.getChildAt(2) as android.widget.TextView
            low.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, low.textSize - 4f)
            ShadowLooper.idleMainLooper()
            checkBaselines()
            return positions
        }
        // GeckoView's 14 px Roboto line has a 20 device px ascent. Today starts at 133.4, 188.225
        // and 270.275 respectively, with the next label exactly one 42 device px row below it.
        assertEquals(listOf(listOf(153, 125, 42), listOf(208, 180, 42), listOf(290, 262, 42)),
            listOf("none", "daily", "hourly").map(::rows))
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
        // The forecast is subscribed while the card is attached.
        activity.setContentView(FrameLayout(activity).apply { addView(view) })
        ShadowLooper.idleMainLooper()
        forecast!!.invoke(JSONObject().put("forecast", org.json.JSONArray().put(JSONObject().put("datetime", iso(12)).put("condition", "sunny").put("temperature", 14.7).put("templow", 9.1))))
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
        val temps = all(view).filterIsInstance<android.widget.TextView>().filter { it.text.endsWith("°C") && it !== view.temperatureUnitView }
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

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aRaindropIsPlacedByItsOwnTranslate() {
        // rain.svg's drops are `d="M52 83v12" transform="translate(0 8)"`: drawn from 91 to 103, under the cloud.
        val drop = MeteoconSvg.icon("line", "rain")!!.boundsOf("Raindrop 1")!!
        assertEquals(91f, drop.top, 0.01f)
        assertEquals(103f, drop.bottom, 0.01f)
    }

    @Test
    fun aGradientChannelThatIsntANumberIsNoColorNotAThrow() {
        // `[\\d.]+` matches "." and "1.2.3": not numbers. The compat check runs outside every card guard.
        assertEquals(null, ClockWeatherCardModel.rgb("rgb(., 1, 2)"))
        assertEquals(null, ClockWeatherCardModel.rgb("rgb(1.2.3, 1, 2)"))
        assertEquals(1, ClockWeatherCardModel.optionReasons(JSONObject("""{"entity": "weather.home", "sections": {"header": {"hide": true}, "forecast_list": {"gradient": {"0": "rgb(., 1, 2)"}}}}""")).size)
    }

    @Test
    fun jsonNullsReadAsMissingAndNullOnOffOptionsFallBack() {
        val m = model("""{"entity": "weather.home", "weather_icon_type": null, "temperature_unit": null, "locale": null, "sections": {"forecast_strip": {"forecast_type": null}}}""")
        assertEquals("hourly", m.stripType)
        assertEquals("line", m.stripIconType)
        assertEquals("°C", m.temperatureUnit)
        assertEquals("en", m.localeTag)
        // validateConfig's assertBoolean refuses a null (it skips only a missing key): the card's error, its island.
        assertEquals(1, ClockWeatherCardModel.optionReasons(JSONObject("""{"entity": "weather.home", "round_temperatures": null, "sections": {"header": {"hide": true}}}""")).size)
    }

    private fun attached(store: EntityStore, json: String, admin: Boolean = false, subscribeWs: (JSONObject, (JSONObject) -> Unit, (JSONObject?) -> Unit) -> () -> Unit): Pair<ClockWeatherCardView, FrameLayout> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val ctx = testContext(activity, store, session = testSession(store = store, now = { now }, subscribeWs = subscribeWs, haUser = { JSONObject().put("is_admin", admin) }))
        val view = ClockWeatherCardView(ctx, CardConfig("custom:clock-weather-card", JSONObject(json).put("time_zone", "UTC")))
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view)
        ShadowLooper.idleMainLooper()
        return view to host
    }

    /** The list makes its icons again as the temperature changes, all day long: that's nobody looking (what moves on the page rests). */
    @Test
    fun aNewTemperatureIsNobodyBackAtThePanel() {
        val store = EntityStore()
        fun weather(t: Double) = store.putLocal(EntityState("weather.home", "cloudy", mapOf("temperature" to t, "temperature_unit" to "°C", "supported_features" to 1)))
        val days = org.json.JSONArray().put(JSONObject().put("datetime", iso(12)).put("condition", "rainy").put("temperature", 14.7).put("templow", 9.1))
        val (view, _) = attached(store, """{"type": "custom:clock-weather-card", "entity": "weather.home", "sections": {"forecast_strip": {"hide": true}, "forecast_list": {"animated_icons": false}}}""") { _, onEvent, _ ->
            onEvent(JSONObject().put("type", "daily").put("forecast", days)); {}
        }
        weather(12.2)
        ShadowLooper.idleMainLooper()
        fun icons(v: android.view.View): List<android.view.View> = if (v is MeteoconView) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { icons(g.getChildAt(it)) } } ?: emptyList()
        val before = icons(view)
        assertTrue("the header's icon and the list's: ${before.size}", before.size >= 2)
        assertFalse("the card has just come on screen", Attention.away())
        ShadowLooper.idleMainLooper(Attention.AWAY_MS + 5_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue(Attention.away())
        weather(15.9)
        ShadowLooper.idleMainLooper()
        assertTrue("the list made its icons again", icons(view).any { it !in before })
        assertTrue("still nobody there", Attention.away())
    }

    @Test
    fun theForecastIsAskedForAgainAfterTheCardComesBack() {
        // The entity's state arrives after attach; then the view switches away and back: the subscription ends on
        // detach and is made again on the next attach, never left ended.
        val store = EntityStore()
        var open = 0
        var made = 0
        val (view, host) = attached(store, """{"type": "custom:clock-weather-card", "entity": "weather.home", "sections": {"header": {"hide": true}, "forecast_strip": {"hide": true}}}""") { _, _, _ -> made++; open++; { open-- } }
        assertEquals(0, made)
        store.putLocal(EntityState("weather.home", "cloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 1)))
        ShadowLooper.idleMainLooper()
        assertEquals(1, made)
        assertEquals(1, open)
        host.removeView(view)
        assertEquals(0, open)
        host.addView(view)
        ShadowLooper.idleMainLooper()
        assertEquals(2, made)
        assertEquals(1, open)
    }

    @Test
    fun aRefusedForecastIsAskedForAgainWhenTheEntityChanges() {
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "cloudy", mapOf("supported_features" to 1)))
        var made = 0
        attached(store, """{"type": "custom:clock-weather-card", "entity": "weather.home", "sections": {"header": {"hide": true}, "forecast_strip": {"hide": true}}}""") { _, _, onError ->
            made++
            if (made == 1) onError(null)
            val end: () -> Unit = {}
            end
        }
        ShadowLooper.idleMainLooper()
        assertEquals(1, made)
        store.putLocal(EntityState("weather.home", "rainy", mapOf("supported_features" to 1)))
        ShadowLooper.idleMainLooper()
        assertEquals(2, made)
    }

    @Test
    fun aRefusalThatLandsAfterTheEntityChangedAsksAgain() {
        // The refusal is for the state the request was made under: the entity changed before it came back, so the
        // next render asks once more (recording the newer state as refused never asked again).
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "cloudy", mapOf("supported_features" to 1)))
        var made = 0
        var refuse: ((JSONObject?) -> Unit)? = null
        attached(store, """{"type": "custom:clock-weather-card", "entity": "weather.home", "sections": {"header": {"hide": true}, "forecast_strip": {"hide": true}}}""") { _, _, onError ->
            made++
            if (made == 1) refuse = onError
            val end: () -> Unit = {}
            end
        }
        assertEquals(1, made)
        store.putLocal(EntityState("weather.home", "rainy", mapOf("supported_features" to 1)))
        ShadowLooper.idleMainLooper()
        assertEquals(1, made)
        refuse!!(null)
        ShadowLooper.idleMainLooper()
        assertEquals(2, made)
        // Once, not again and again: the state didn't change since.
        ShadowLooper.idleMainLooper()
        assertEquals(2, made)
    }

    @Test
    fun rowsFromAnotherSourceArentShownAfterTheSourceChanged() {
        // A daily list from an hourly-only entity shows the hours aggregated into days. Off screen, the entity gains
        // daily forecasts; back on screen the list waits for the daily ones instead of showing the hourly days.
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "cloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 2)))
        val pushes = ArrayList<Pair<String, (JSONObject) -> Unit>>()
        val (view, host) = attached(store, """{"type": "custom:clock-weather-card", "entity": "weather.home", "sections": {"header": {"hide": true}, "forecast_strip": {"hide": true}}}""") { msg, onEvent, _ ->
            pushes += msg.optString("forecast_type") to onEvent
            val end: () -> Unit = {}
            end
        }
        fun all(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        fun labels() = all(view).filterIsInstance<android.widget.TextView>().map { it.text.toString() }
        val hours = org.json.JSONArray()
        for (h in 10..14) hours.put(JSONObject().put("datetime", iso(h)).put("condition", "cloudy").put("temperature", 10.0 + h))
        pushes.single().also { assertEquals("hourly", it.first) }.second(JSONObject().put("forecast", hours))
        ShadowLooper.idleMainLooper()
        assertTrue(labels().toString(), "Today" in labels())
        host.removeView(view)
        store.putLocal(EntityState("weather.home", "cloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 3)))
        ShadowLooper.idleMainLooper()
        host.addView(view)
        ShadowLooper.idleMainLooper()
        assertEquals("daily", pushes.last().first)
        assertFalse(labels().toString(), "Today" in labels())
    }

    @Test
    fun anHourCycleInTheCardsLocaleWinsOverTheProfiles() {
        // withHourCycle adds the profile's cycle only to a tag without a `-u-` extension: one with it keeps its own
        // `hc`, or the language's own cycle without one.
        fun use12h(tag: String?, timeFormat: String) = ClockWeatherCardModel(JSONObject(base).put("time_zone", "UTC").apply { if (tag != null) put("locale", tag) },
            FrontendLocale(language = "en", timeFormat = timeFormat), JSONObject()).use12h
        assertFalse(use12h("en-US-u-hc-h23", "12"))
        assertTrue(use12h("en-GB-u-hc-h12", "24"))
        assertFalse(use12h("en-GB-u-nu-latn", "12"))
        assertTrue(use12h("en-US-u-nu-latn", "24"))
        assertTrue(use12h("de", "12"))
        assertFalse(use12h(null, "24"))
        // Vitro's tables are by plain tags: a tag with an extension goes to the island (the `locale` pattern).
        assertTrue(dev.glassworks.engine.vitro.compat.NativeOptions.cardReasons("custom:clock-weather-card",
            JSONObject(base).put("locale", "en-US-u-hc-h23").put("sections", JSONObject().put("header", JSONObject().put("hide", true)))).isNotEmpty())
    }

    @Test
    fun aTranslucentGradientColorKeepsItsAlpha() {
        // The bar's stops between its ends are the colors as written (a CSS gradient keeps rgba's alpha); its ends
        // are interpolated through `toRgb`, which reads three channels: opaque.
        val m = model("""{"entity": "weather.home", "sections": {"forecast_list": {"gradient": {"0": "#0000ff", "10": "rgba(255, 0, 0, 0.25)", "20": "#00ff00"}}}}""")
        val stops = m.stops(0.0, 20.0)
        assertEquals(0x40FF0000, stops[1].second)
        assertEquals(0xFF, stops[0].second ushr 24)
        assertEquals(0xFF, m.colorAt(5.0) ushr 24)
        // Past the last stop, the color as written.
        assertEquals(0x40FF0000, model("""{"entity": "weather.home", "sections": {"forecast_list": {"gradient": {"0": "#0000ff", "10": "rgba(255, 0, 0, 25%)"}}}}""").colorAt(15.0))
        assertEquals(0xFFFF0000.toInt(), ClockWeatherCardModel.rgb("rgb(255, 0, 0)"))
    }

    @Test
    fun aTapActionThatIsntAnActionIsTheCardsError() {
        // validateConfig: a `tap_action` that's set must be an object with one of the card's actions.
        fun reasons(tap: String) = ClockWeatherCardModel.optionReasons(JSONObject("""{"entity": "weather.home", "tap_action": $tap, "sections": {"header": {"hide": true}}}"""))
        for (bad in listOf("null", "{}", "\"toggle\"", """{"action": ""}""", """{"action": 1}""", """{"action": "dance"}""", "[]")) assertEquals(bad, 1, reasons(bad).size)
        for (good in listOf("""{"action": "none"}""", """{"action": "more-info"}""", """{"action": "navigate", "navigation_path": "/x"}""")) assertEquals(good, 0, reasons(good).size)
    }

    @Test
    fun aMissingEntityIsTheCardsError() {
        // assertEntityExists: the card is its error, "Referenced entity "weather.gone" does not exist".
        val store = EntityStore()
        val (view, _) = attached(store, """{"type": "custom:clock-weather-card", "entity": "weather.gone", "sections": {"header": {"animated_icons": false}}}""", admin = true) { _, _, _ -> {} }
        fun texts(v: android.view.View): List<String> = when (v) {
            is android.widget.TextView -> if (v.visibility == android.view.View.VISIBLE && v.isShown) listOf(v.text.toString()) else emptyList()
            is android.view.ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
            else -> emptyList()
        }
        assertTrue(texts(view).toString(), texts(view).any { "Referenced entity \"weather.gone\" does not exist" in it })
        assertFalse(texts(view).toString(), view.timeView.isShown)
    }

    @Test
    fun underRtlTheHeaderIconIsOnTheRight() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            val store = EntityStore()
            store.putLocal(EntityState("weather.home", "cloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 0)))
            val view = ClockWeatherCardView(testContext(activity, store, session = testSession(store = store, now = { now })),
                CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC").put("sections", JSONObject().put("header", JSONObject().put("animated_icons", false)))))
            val host = FrameLayout(activity).apply { layoutDirection = android.view.View.LAYOUT_DIRECTION_RTL }
            activity.setContentView(host)
            host.addView(view, FrameLayout.LayoutParams(500, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
            ShadowLooper.idleMainLooper()
            view.measure(android.view.View.MeasureSpec.makeMeasureSpec(500, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            fun all(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
            val icon = all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.MeteoconView>().first()
            val time = view.timeView
            fun xOf(v: android.view.View): Int { var x = 0; var c: android.view.View? = v; while (c != null && c !== view) { x += c.left; c = c.parent as? android.view.View }; return x }
            assertTrue("icon at ${xOf(icon)}, clock at ${xOf(time)}", xOf(icon) > xOf(time))
        } finally {
            activity.applicationInfo.flags = flags
        }
    }

    @Test
    fun aLargerFontScaleGrowsTheListsRowsPastTheirLeast() {
        // `grid-auto-rows: minmax(var(--cwc-list-row-height), auto)`: 28 px is a row's least height, not its height;
        // at three times the text size the labels (14 px, line-height 1) need 42 px, and HA's rows grow to them.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "cloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 1)))
        var forecast: ((JSONObject) -> Unit)? = null
        val session = testSession(store = store, now = { now }, subscribeWs = { _, onEvent, _ -> forecast = onEvent; {} })
        val view = ClockWeatherCardView(testContext(activity, store, theme = testTheme().copy(fontScale = 3f), session = session),
            CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC")
                .put("sections", JSONObject().put("header", JSONObject().put("hide", true)).put("forecast_strip", JSONObject().put("hide", true)))))
        activity.setContentView(FrameLayout(activity).apply { addView(view) })
        ShadowLooper.idleMainLooper()
        forecast!!.invoke(JSONObject().put("forecast", org.json.JSONArray()
            .put(JSONObject().put("datetime", iso(12)).put("condition", "sunny").put("temperature", 14.7).put("templow", 9.1))
            .put(JSONObject().put("datetime", "2026-11-13T12:00:00+00:00").put("condition", "rainy").put("temperature", 12.5).put("templow", 8.7))))
        ShadowLooper.idleMainLooper()
        view.measure(android.view.View.MeasureSpec.makeMeasureSpec(1000, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        fun all(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        val grid = all(view).single { it.javaClass.simpleName == "ListGrid" } as android.view.ViewGroup
        val label = all(grid).filterIsInstance<android.widget.TextView>().first { it.text.toString() == "Today" }
        val least = 28 * activity.resources.displayMetrics.density
        assertTrue("label ${label.measuredHeight} px", label.measuredHeight > least)
        // Two rows, each at least as tall as its text.
        assertTrue("grid ${grid.measuredHeight} px for labels of ${label.measuredHeight}", grid.measuredHeight >= 2 * label.measuredHeight)
    }

    @Test
    fun theSystemNumberFormatIsTheDevicesLocale() {
        // HA's "system" number format is the browser's language: HaLocale.deviceLocale, as the clock's own "system" is.
        val saved = dev.glassworks.engine.vitro.data.HaLocale.deviceLocale
        dev.glassworks.engine.vitro.data.HaLocale.deviceLocale = { java.util.Locale.GERMANY }
        try {
            val m = ClockWeatherCardModel(JSONObject(base).put("time_zone", "UTC"), FrontendLocale(language = "en", timeZone = "local", numberFormat = "system"), JSONObject())
            assertEquals("1.234,568", m.formatNumber(1234.5678))
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.deviceLocale = saved
        }
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aNarrowHeaderShrinksItsConditionInsteadOfClippingIt() {
        // The condition is an `overflow: hidden` flex item (least width 0): in a row too narrow for it, it shrinks and
        // ends inside the row, never running past its end. The temperature never shrinks (`flex-shrink: 0`, "the
        // condition text gives way instead"): the device run's w150 showed HA's "12°C" whole, Vitro's cut to "1".
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "lightning-rainy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 0)))
        val view = ClockWeatherCardView(testContext(activity, store, session = testSession(store = store, now = { now })),
            CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC").put("sections", JSONObject().put("header", JSONObject().put("animated_icons", false)))))
        activity.setContentView(FrameLayout(activity).apply { addView(view) })
        ShadowLooper.idleMainLooper()
        val condition = view.conditionView
        condition.measure(android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED), android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
        val whole = condition.measuredWidth
        view.measure(android.view.View.MeasureSpec.makeMeasureSpec(260, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val row = condition.parent as android.view.View
        assertTrue("condition ${condition.left}-${condition.right} in a ${row.width} px row", condition.right <= row.width)
        assertTrue("condition ${condition.width} of $whole px: '${condition.text}' ${condition.javaClass.simpleName}", condition.width < whole)
        assertTrue("temperature ends at ${view.temperatureUnitView.right}, condition starts at ${condition.left}", view.temperatureUnitView.right <= condition.left)
        // At 150 px the condition gives way entirely; the temperature stays whole.
        view.measure(android.view.View.MeasureSpec.makeMeasureSpec(150, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        for (t in listOf(view.temperatureView, view.temperatureUnitView)) {
            assertEquals(t.text.toString(), shown(t))
            assertTrue("${t.text}: ${t.width} px", t.width >= t.paint.measureText(t.text.toString()) - 0.5f)
        }
    }

    /** What a text view shows: a GeckoCutText's cut, else its text, "…" where Android ellipsized it. */
    private fun shown(t: android.widget.TextView): String {
        val text = (t.transformationMethod?.getTransformation(t.text, t) ?: t.text).toString()
        val l = t.layout ?: return text
        val cut = if (l.lineCount > 0) l.getEllipsisCount(0) else 0
        return if (cut > 0) text.substring(0, l.getEllipsisStart(0)) + "…" else text
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aStripsItemsKeepTheirWholeTimesAndScrollPastTheCard() {
        // `.strip` items are `flex: 0 0 auto`: each at its own width, a time ("11:00 AM", 0.8em) whole within its 5em
        // cap, the strip scrolling past the card where they don't fit (the device run's w324 cut them to "11:00 …").
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "partlycloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 3)))
        val pushes = ArrayList<Pair<String, (JSONObject) -> Unit>>()
        val session = testSession(store = store, now = { now }, subscribeWs = { msg, onEvent, _ -> pushes += msg.optString("forecast_type") to onEvent; {} })
        val view = ClockWeatherCardView(testContext(activity, store, session = session), CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC")
            .put("sections", JSONObject().put("header", JSONObject().put("hide", true)).put("forecast_strip", JSONObject().put("count", 8)).put("forecast_list", JSONObject().put("hide", true)))))
        val dp = activity.resources.displayMetrics.density
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams((324 * dp).toInt(), android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        ShadowLooper.idleMainLooper()
        val hours = org.json.JSONArray()
        for (h in 10..18) hours.put(JSONObject().put("datetime", iso(h)).put("condition", "cloudy").put("temperature", 13.0).put("precipitation_probability", 40))
        pushes.single { it.first == "hourly" }.second(JSONObject().put("forecast", hours))
        ShadowLooper.idleMainLooper()
        fun all(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        val times = all(view).filterIsInstance<android.widget.TextView>().filter { it.text.endsWith("AM") || it.text.endsWith("PM") }
        assertTrue(times.map { it.text }.toString(), times.size >= 7)
        for (t in times) assertEquals(t.text.toString(), shown(t))
        // The temperatures are their own width too, centered under the time (`align-items: center`).
        val temps = all(view).filterIsInstance<android.widget.TextView>().filter { it.text.toString() == "13°C" }
        assertTrue(temps.size >= 7)
        for (t in temps) {
            val item = t.parent as android.view.View
            val middle = item.paddingLeft + (item.width - item.paddingLeft - item.paddingRight) / 2f
            // Where its glyphs are drawn, not its box: a match-parent text is as wide as its item, its glyphs at the left.
            val l = t.layout
            val glyphs = t.left + t.totalPaddingLeft + l.getLineLeft(0) + l.getLineWidth(0) / 2f
            assertEquals("13°C in a ${item.width} px item, its glyphs around $glyphs", middle, glyphs, 1f)
            assertTrue(t.width >= t.paint.measureText("13°C"))
        }
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun at150PxTheHeaderCutsWithEllipsesAndTheListsHighsRunPastAZeroBar() {
        // The device run's w150: HA shows "10:…" and "Nove…" (each segment `text-overflow: ellipsis`), and the list's
        // `1fr` bar column goes to 0, the highs after it, past the grid, never back over the lows.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "partlycloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 1)))
        var forecast: ((JSONObject) -> Unit)? = null
        val session = testSession(store = store, now = { now }, subscribeWs = { _, onEvent, _ -> forecast = onEvent; {} })
        val view = ClockWeatherCardView(testContext(activity, store, session = session), CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC")
            .put("sections", JSONObject().put("header", JSONObject().put("animated_icons", false)).put("forecast_strip", JSONObject().put("hide", true)))))
        val dp = activity.resources.displayMetrics.density
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams((150 * dp).toInt(), android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        ShadowLooper.idleMainLooper()
        forecast!!.invoke(JSONObject().put("forecast", org.json.JSONArray()
            .put(JSONObject().put("datetime", iso(12)).put("condition", "sunny").put("temperature", 14.7).put("templow", 9.1))
            .put(JSONObject().put("datetime", "2026-11-13T12:00:00+00:00").put("condition", "rainy").put("temperature", 12.5).put("templow", 8.7))))
        ShadowLooper.idleMainLooper()
        assertTrue(shown(view.timeView), shown(view.timeView).endsWith("…"))
        assertTrue(shown(view.dateView), shown(view.dateView).endsWith("…"))
        // `${temperature}${unit}`: two runs, as HA's two text nodes.
        assertEquals("12", view.temperatureView.text.toString())
        assertEquals("°C", view.temperatureUnitView.text.toString())
        fun all(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        val grid = all(view).single { it.javaClass.simpleName == "ListGrid" } as android.view.ViewGroup
        val texts = all(grid).filterIsInstance<android.widget.TextView>()
        val low = texts.first { it.text.toString() == "9°C" }
        val high = texts.first { it.text.toString() == "15°C" }
        // The bar's column at 0: the high 8 + 8 px after the low.
        assertEquals("low ${low.left}-${low.right}, high ${high.left}", low.right + 16 * dp, high.left.toFloat(), 1f)
        // Max-content columns at the texts' fractional widths, each edge rounded where it falls: the low ends at
        // label + 8 + 28 + 8 + low, rounded once (whole-px columns put it a device px right of HA's at w150).
        val au = dev.glassworks.engine.vitro.ui.GeckoTextCut.appUnitsPerDevPx(dp)
        fun exactW(t: android.widget.TextView) = dev.glassworks.engine.vitro.ui.GeckoTextCut.advances(t.text, t.paint, au).sum().toFloat() / au
        val labelsCol = texts.filter { it.text.toString() in listOf("Today", "Fri") }.maxOf(::exactW)
        val lowsCol = texts.filter { it.text.toString() in listOf("9°C") }.maxOf(::exactW)
        assertEquals(kotlin.math.round(labelsCol + 44 * dp + lowsCol).toInt(), low.right)
        // `.bar-track { position: relative }`: today's dot paints over the high it overlaps (its fill, not the text).
        val bitmap = android.graphics.Bitmap.createBitmap(grid.width + 200, grid.height, android.graphics.Bitmap.Config.ARGB_8888)
        grid.draw(android.graphics.Canvas(bitmap))
        val fill = testTheme().cardBackgroundColor
        val cy = high.top + high.height / 2
        for (x in high.left + (1 * dp).toInt() until high.left + (6 * dp).toInt()) for (y in cy - (3 * dp).toInt()..cy + (3 * dp).toInt()) {
            assertEquals("pixel at $x,$y", Integer.toHexString(fill), Integer.toHexString(bitmap.getPixel(x, y)))
        }
        // And nothing between the grid and the card clips them (the card's padding included): HA reads "15°C" whole.
        var p: android.view.ViewParent? = grid
        while (p is android.view.ViewGroup && p !== view) {
            assertFalse("${p.javaClass.simpleName} clips", p.clipChildren || p.clipToPadding)
            p = p.parent
        }
    }

    @Test
    fun aDailyStripsLowIsItsValueAndItsUnitAsTwoRuns() {
        // `<span class="temperature-low">${low}${unit}</span>`: the device run read HA's "9.1" and "°C", and paired a
        // whole "9.1°C" of Vitro's strip with the list's 14 px one.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "partlycloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 1)))
        var forecast: ((JSONObject) -> Unit)? = null
        val session = testSession(store = store, now = { now }, subscribeWs = { _, onEvent, _ -> forecast = onEvent; {} })
        val view = ClockWeatherCardView(testContext(activity, store, session = session), CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC").put("round_temperatures", false)
            .put("sections", JSONObject().put("header", JSONObject().put("hide", true)).put("forecast_strip", JSONObject().put("forecast_type", "daily")).put("forecast_list", JSONObject().put("hide", true)))))
        activity.setContentView(FrameLayout(activity).apply { addView(view) })
        ShadowLooper.idleMainLooper()
        forecast!!.invoke(JSONObject().put("forecast", org.json.JSONArray()
            .put(JSONObject().put("datetime", iso(12)).put("condition", "sunny").put("temperature", 14.7).put("templow", 9.1))))
        ShadowLooper.idleMainLooper()
        fun all(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        val texts = all(view).filterIsInstance<android.widget.TextView>().map { it.text.toString() }
        assertTrue(texts.toString(), "9.1" in texts && "14.7°C" in texts)
        assertFalse(texts.toString(), "9.1°C" in texts)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun theHeadersIconRowsAreTheirIconsLineTallNot14Px() {
        // `ha-icon` (1em, `vertical-align: middle`) in a 14 px line makes the line taller than 14 px. The device run's
        // w150 header, where the rows set its height (not the icon), was 2 px short of HA's with 14 px rows.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "partlycloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 0)))
        val view = ClockWeatherCardView(testContext(activity, store, session = testSession(store = store, now = { now })), CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC")
            .put("sections", JSONObject().put("header", JSONObject().put("animated_icons", false)).put("forecast_strip", JSONObject().put("hide", true)).put("forecast_list", JSONObject().put("hide", true)))))
        val dp = activity.resources.displayMetrics.density
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams((150 * dp).toInt(), android.view.ViewGroup.LayoutParams.WRAP_CONTENT)) })
        ShadowLooper.idleMainLooper()
        val first = view.temperatureView.parent as android.view.View
        val last = view.dateView.parent as android.view.View
        val details = first.parent as android.view.View
        for (row in listOf(first, last)) assertTrue("${row.javaClass.simpleName}: ${row.height / dp} px", row.height > 14 * dp + 0.5f)
        // The clock between them, 2 px apart: the details are the rows, not 14 + 2 + clock + 2 + 14.
        assertEquals((first.height + last.height + view.timeView.height).toFloat() + 4 * dp, details.height.toFloat(), 1.5f)
    }

    /**
     * The device run's w150 daily list: no header or strip, unrounded values, three days from today ("Today", "Fri",
     * "Sat"), laid out in a 150 CSS px card at the test's density. Returns the list's grid and the density.
     */
    private fun w150DailyList(): Pair<ViewGroup, Float> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "partlycloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 1)))
        var forecast: ((JSONObject) -> Unit)? = null
        val session = testSession(store = store, now = { now }, subscribeWs = { _, onEvent, _ -> forecast = onEvent; {} })
        val view = ClockWeatherCardView(testContext(activity, store, session = session), CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC").put("round_temperatures", false)
            .put("sections", JSONObject().put("header", JSONObject().put("hide", true)).put("forecast_strip", JSONObject().put("hide", true)))))
        val dp = activity.resources.displayMetrics.density
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams((150 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)) })
        ShadowLooper.idleMainLooper()
        forecast!!.invoke(JSONObject().put("forecast", org.json.JSONArray()
            .put(JSONObject().put("datetime", iso(12)).put("condition", "sunny").put("temperature", 14.7).put("templow", 9.1))
            .put(JSONObject().put("datetime", "2026-11-13T12:00:00+00:00").put("condition", "rainy").put("temperature", 12.5).put("templow", 8.7))
            .put(JSONObject().put("datetime", "2026-11-14T12:00:00+00:00").put("condition", "cloudy").put("temperature", 11.2).put("templow", 6.4))))
        ShadowLooper.idleMainLooper()
        return allViews(view).single { it is ListGrid } as ViewGroup to dp
    }

    private fun allViews(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { allViews(g.getChildAt(it)) } } ?: emptyList())

    /** [t]'s width in Gecko's advances (app units, unhinted), as HA's max-content columns size it. */
    private fun geckoWidth(t: android.widget.TextView, dp: Float): Float {
        val au = dev.glassworks.engine.vitro.ui.GeckoTextCut.appUnitsPerDevPx(dp)
        return dev.glassworks.engine.vitro.ui.GeckoTextCut.advances(t.text, t.paint, au).sum().toFloat() / au
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "hdpi")
    fun theListsColumnsAreTheirTextsFractionalWidths() {
        // The device run's w150 daily list at 1.5x: "Today" is 55.95 device px and "9.1°C" 51.45 in HA's max-content
        // columns. Each text rounded up first put the lows, the bar and today's dot a device px right of HA's.
        val (grid, dp) = w150DailyList()
        val texts = allViews(grid).filterIsInstance<android.widget.TextView>()
        fun exactW(t: android.widget.TextView) = geckoWidth(t, dp)
        val labels = texts.filter { it.text.toString() in listOf("Today", "Fri", "Sat") }
        val lows = texts.filter { it.text.toString() in listOf("9.1°C", "8.7°C", "6.4°C") }
        assertEquals(3, lows.size)
        val end = kotlin.math.round(labels.maxOf(::exactW) + 44 * dp + lows.maxOf(::exactW)).toInt()
        for (low in lows) assertEquals("${low.text}", end, low.right)
        // Gecko's widths are fractions of a px (Android's are whole here): the test reads what it means to.
        assertTrue("${labels.map(::exactW)}", labels.any { exactW(it) % 1f != 0f })
    }

    @Test
    fun todaysDotIsAWholePxBoxSnappedOnBothAxes() {
        // One rule across and down: a 37.2 px dot is a 37 px box, its start around the exact centre rounded to a device
        // px, as GeckoView paints it (#2797: the w150 ring's rows are [228, 265) there, symmetric about 246.5).
        val r = dev.glassworks.engine.vitro.cards.dotBox(android.graphics.RectF(), 228.6f, 201.3f, 37.2f)
        assertEquals(android.graphics.RectF(210f, 183f, 247f, 220f).toShortString(), r.toShortString())
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "hdpi")
    fun todaysDotIsDrawnOnWholeDevicePxAtTheClippedEnd() {
        // #2797: at w150 the bar is narrower than the dot, so the dot sits at its least centre, 18.6 px past the bar's
        // fractional start. GeckoView draws its ring on whole device px there; Vitro drew it half a px off on both axes.
        val (grid, dp) = w150DailyList()
        val ovals = ArrayList<android.graphics.RectF>()
        val bitmap = android.graphics.Bitmap.createBitmap(grid.width, grid.height, android.graphics.Bitmap.Config.ARGB_8888)
        grid.draw(object : android.graphics.Canvas(bitmap) {
            override fun drawOval(oval: android.graphics.RectF, paint: android.graphics.Paint) {
                ovals += android.graphics.RectF(oval)
                super.drawOval(oval, paint)
            }
        })
        // The fill and the ring's stroke, 1 px in: one dot, today's.
        assertEquals("$ovals", 2, ovals.size)
        val dot = ovals[0]
        val texts = allViews(grid).filterIsInstance<android.widget.TextView>()
        fun exactW(t: android.widget.TextView) = geckoWidth(t, dp)
        val labels = texts.filter { it.text.toString() in listOf("Today", "Fri", "Sat") }
        val lows = texts.filter { it.text.toString() in listOf("9.1°C", "8.7°C", "6.4°C") }
        // The bar starts past the label, icon and low columns and their three gaps; the dot's least centre is half of
        // its 37.2 px past that, and its 37 px box starts 18.5 px before the centre.
        val barX = labels.maxOf(::exactW) + 8 * dp + 28 * dp + 8 * dp + lows.maxOf(::exactW) + 8 * dp
        assertTrue("the bar's start $barX", barX % 1f != 0f)
        val wholeTop = dot.top == Math.round(dot.top).toFloat()
        assertEquals("$dot", Triple(Math.round(barX + 0.1f).toFloat(), true, 37f), Triple(dot.left, wholeTop, dot.width()))
        assertEquals(37f, dot.height())
        assertEquals(android.graphics.RectF(dot).apply { inset(dp, dp) }.toShortString(), ovals[1].toShortString())
    }

    @Test
    fun theListsBoxesAreSnappedToDevicePxAsGeckoPaintsThem() {
        // Gecko rounds each edge of a box to the nearest device px before it paints it: today's dot at 210.4 px is drawn
        // from 210, not smeared over 210 and 211 (the w150 device run's last non-text difference).
        val r = dev.glassworks.engine.vitro.cards.snapped(android.graphics.RectF(), 210.4f, 12.6f, 247.6f, 49.5f)
        assertEquals(android.graphics.RectF(210f, 13f, 248f, 50f), r)
    }

    @Test
    fun exactHeightsSumAColumnAndKeepARowsLeastHeight() {
        // A column of a 16.8 px line, a 3 px margin and a 25.2 px line is 45 px before rounding, not the views' 17 + 3 + 25;
        // an empty row with a 15.12 px min-height is 15.12; the second line's exact top is 19.8.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val exacts = dev.glassworks.engine.vitro.cards.ExactHeights { false }
        val a = android.view.View(activity)
        val b = android.view.View(activity)
        val empty = android.widget.LinearLayout(activity)
        val column = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(a, android.widget.LinearLayout.LayoutParams(10, 17))
            addView(b, android.widget.LinearLayout.LayoutParams(10, 25).apply { topMargin = 3 })
            addView(empty, android.widget.LinearLayout.LayoutParams(10, 15))
        }
        exacts.set(a, 16.8f)
        exacts.set(b, 25.2f)
        exacts.setMin(empty, 15.12f)
        assertEquals(15.12f, exacts.of(empty), 1e-4f)
        assertEquals(16.8f + 3f + 25.2f + 15.12f, exacts.of(column), 1e-3f)
        assertEquals(19.8f, exacts.top(b, column), 1e-4f)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "hdpi")
    fun theListsBarsStartWhereGeckosExactTopPutsThem() {
        // The daily strip above the list is 98.48 px before rounding (4 + 11.2 + 40 + 14 + 2 + 11.2 + 2 + 10.08 + 4,
        // every part a fixed line or size) and the list's divider 5 px: at 1.5x the list starts 155.22 px below the
        // strip's top, where Vitro's whole px put it at 155. A bar's 16.8 px track is snapped from 8.4 px into its row:
        // HA's first fill starts at row 9, Vitro's whole-px rows put it at 8 (the w150 device run's last difference).
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "partlycloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 1)))
        val pushes = ArrayList<(JSONObject) -> Unit>()
        val session = testSession(store = store, now = { now }, subscribeWs = { _, onEvent, _ -> pushes += onEvent; {} })
        val view = ClockWeatherCardView(testContext(activity, store, session = session), CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC").put("round_temperatures", false)
            .put("sections", JSONObject().put("header", JSONObject().put("hide", true)).put("forecast_strip", JSONObject().put("forecast_type", "daily")).put("forecast_list", JSONObject().put("hide_current_temp_indicator", true)))))
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(486, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)) })
        ShadowLooper.idleMainLooper()
        val days = org.json.JSONArray()
            .put(JSONObject().put("datetime", iso(12)).put("condition", "sunny").put("temperature", 14.7).put("templow", 9.1))
            .put(JSONObject().put("datetime", "2026-11-13T12:00:00+00:00").put("condition", "rainy").put("temperature", 12.5).put("templow", 8.7))
        pushes.forEach { it(JSONObject().put("forecast", days)) }
        ShadowLooper.idleMainLooper()
        fun all(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        fun topIn(v: android.view.View): Int { var y = 0; var c: android.view.View? = v; while (c != null && c !== view) { y += c.top; c = c.parent as? android.view.View }; return y }
        val grid = all(view).single { it.javaClass.simpleName == "ListGrid" } as android.view.ViewGroup
        val strip = all(view).single { it.javaClass.simpleName == "SpaceBetween" }
        val shift = topIn(strip) + 98.48f * 1.5f + 7.5f - topIn(grid)
        val bitmap = android.graphics.Bitmap.createBitmap(grid.width, grid.height, android.graphics.Bitmap.Config.ARGB_8888)
        grid.draw(android.graphics.Canvas(bitmap))
        // The first row's fill: the first pixel row with a saturated colour, in the bar's middle.
        val x = grid.width - (grid.width - 1) / 3
        val first = (0 until 42).first { y -> val p = bitmap.getPixel(x, y); val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255; maxOf(r, g, b) - minOf(r, g, b) > 50 }
        assertEquals("the grid ${shift} px below its whole-px top", Math.round(shift + 8.4f), first)
        // `box-shadow: 0 0 1px rgb(0 0 0 / 0.35)` around the track: the row above it is a faint black, not nothing.
        val above = bitmap.getPixel(x, first - 1)
        assertTrue("above the track: #${Integer.toHexString(above)}", (above ushr 24) > 0 && maxOf((above shr 16) and 255, (above shr 8) and 255, above and 255) < 60)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "hdpi")
    fun anIconHasTheCardsDropShadow() {
        // `filter: drop-shadow(0 0 1px rgb(0 0 0 / 0.35))` on every icon: a near-white cloud gets a faint black outline.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val icon = dev.glassworks.engine.vitro.cards.MeteoconView(activity).apply { set("line", "cloudy") }
        icon.measure(android.view.View.MeasureSpec.makeMeasureSpec(60, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(60, android.view.View.MeasureSpec.EXACTLY))
        icon.layout(0, 0, 60, 60)
        val bitmap = android.graphics.Bitmap.createBitmap(60, 60, android.graphics.Bitmap.Config.ARGB_8888)
        icon.draw(android.graphics.Canvas(bitmap))
        var dark = 0
        for (y in 0 until 60) for (x in 0 until 60) {
            val p = bitmap.getPixel(x, y)
            if ((p ushr 24) > 10 && maxOf((p shr 16) and 255, (p shr 8) and 255, p and 255) < 60) dark++
        }
        // The cloud itself has no dark pixel: each one is the shadow's halo, a px or so around the strokes.
        assertTrue("$dark shadow pixels", dark > 0)
    }

    @Test
    fun aNarrowedCardsStripSpreadsAcrossItsNewWidth() {
        // `.strip` is `justify-content: space-between` across the card: when the card narrows, the items spread across
        // the new width. The row measured against its scroller's last width (still the wider one) stayed wide, its last
        // item past the card's edge and the strip scrolling.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "cloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 2)))
        val pushes = ArrayList<(JSONObject) -> Unit>()
        val session = testSession(store = store, now = { now }, subscribeWs = { _, onEvent, _ -> pushes += onEvent; {} })
        val view = ClockWeatherCardView(testContext(activity, store, session = session), CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC")
            .put("sections", JSONObject().put("header", JSONObject().put("hide", true)).put("forecast_strip", JSONObject().put("count", 3)).put("forecast_list", JSONObject().put("hide", true)))))
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(900, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        ShadowLooper.idleMainLooper()
        val hours = org.json.JSONArray()
        for (h in 10..14) hours.put(JSONObject().put("datetime", iso(h)).put("condition", "cloudy").put("temperature", 13.0))
        pushes.forEach { it(JSONObject().put("forecast", hours)) }
        ShadowLooper.idleMainLooper()
        fun all(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        val scroll = all(view).filterIsInstance<android.widget.HorizontalScrollView>().single()
        val row = scroll.getChildAt(0) as android.view.ViewGroup
        assertEquals(scroll.width - scroll.paddingLeft - scroll.paddingRight, row.width)
        view.layoutParams = FrameLayout.LayoutParams(600, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        ShadowLooper.idleMainLooper()
        val inner = scroll.width - scroll.paddingLeft - scroll.paddingRight
        assertTrue("a ${scroll.width} px scroller", scroll.width < 900)
        assertEquals(inner, row.width)
        val last = row.getChildAt(row.childCount - 1)
        assertEquals(inner, last.right)
    }

    @Test
    fun aScrolledStripKeepsItsPlaceThroughAMinutesTick() {
        // Lit re-renders the card's `.strip` in place, so its scrollLeft survives a render; Vitro rebuilt the strip (and a
        // new scroller) on every tick, snapping a scrolled strip back to "Now" and cutting a drag off.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "cloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 2)))
        val pushes = ArrayList<(JSONObject) -> Unit>()
        var clock = now
        val session = testSession(store = store, now = { clock }, subscribeWs = { _, onEvent, _ -> pushes += onEvent; {} })
        val view = ClockWeatherCardView(testContext(activity, store, session = session), CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC")
            .put("sections", JSONObject().put("header", JSONObject().put("animated_icons", false)).put("forecast_strip", JSONObject().put("count", 8)).put("forecast_list", JSONObject().put("hide", true)))))
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(300, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        ShadowLooper.idleMainLooper()
        val hours = org.json.JSONArray()
        for (h in 10..18) hours.put(JSONObject().put("datetime", iso(h)).put("condition", "cloudy").put("temperature", 13.0).put("precipitation_probability", 40))
        pushes.forEach { it(JSONObject().put("forecast", hours)) }
        ShadowLooper.idleMainLooper()
        fun all(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        val scroll = all(view).filterIsInstance<android.widget.HorizontalScrollView>().single()
        scroll.scrollTo(60, 0)
        assertEquals(60, scroll.scrollX)
        val firstItem = ((scroll.getChildAt(0) as android.view.ViewGroup).getChildAt(0))
        // The next minute's tick (10:09, the same hour: the same items).
        clock += 60_000L
        ShadowLooper.idleMainLooper(61, java.util.concurrent.TimeUnit.SECONDS)
        val after = all(view).filterIsInstance<android.widget.HorizontalScrollView>().single()
        assertTrue("the strip was rebuilt", after === scroll)
        assertTrue("its items were rebuilt", (after.getChildAt(0) as android.view.ViewGroup).getChildAt(0) === firstItem)
        assertEquals(60, after.scrollX)
        assertEquals("10:09 AM", view.timeView.text.toString())
    }

    @Test
    fun aNewSourceTypeSubscribesAgain() {
        // The daily list on an hourly-only entity is fed from hourly data; once the entity supports daily forecasts, the
        // hourly subscription ends and a daily one is made (the card's service follows `_sourceForecastType`).
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "cloudy", mapOf("supported_features" to 2)))
        val asked = ArrayList<String>()
        var open = 0
        attached(store, """{"type": "custom:clock-weather-card", "entity": "weather.home", "sections": {"header": {"hide": true}, "forecast_strip": {"hide": true}}}""") { msg, _, _ ->
            asked += msg.optString("forecast_type"); open++
            val end: () -> Unit = { open-- }
            end
        }
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("hourly"), asked)
        store.putLocal(EntityState("weather.home", "cloudy", mapOf("supported_features" to 3)))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("hourly", "daily"), asked)
        assertEquals(1, open)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "hdpi")
    fun theHeadersRowsAreRoundedAtTheirExactRunningSum() {
        // In a card whose header is 120 px the clock's line is 43.2 px (24cqi), the icon lines ~22.6: Gecko rounds each
        // edge of the column once,
        // at the exact sum, so the rows end at round(2 lines + 2 gaps + the clock), not at a sum of rounded boxes.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "partlycloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 0)))
        val view = ClockWeatherCardView(testContext(activity, store, session = testSession(store = store, now = { now })), CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC")
            .put("sections", JSONObject().put("header", JSONObject().put("animated_icons", false)).put("forecast_strip", JSONObject().put("hide", true)).put("forecast_list", JSONObject().put("hide", true)))))
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(230, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)) })
        ShadowLooper.idleMainLooper()
        val row = view.temperatureView.parent as android.view.ViewGroup
        val details = row.parent as android.view.View
        val line = view.exacts.of(row.getChildAt(0))
        val clock = view.exacts.of(view.timeView)
        assertTrue("the clock's line $clock", clock % 1f != 0f)
        assertEquals("lines $line, clock $clock", Math.round(2 * line + 2 * 2f * 1.5f + clock), details.height)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun listGridReusesPathAndBlurMaskFilterAcrossRowsAndDraws() {
        // #1684 item 1: drawBars reuses one Path (via reset()) and sets shadowPaint.maskFilter once, not per row per draw.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "partlycloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 1)))
        var forecast: ((JSONObject) -> Unit)? = null
        val session = testSession(store = store, now = { now }, subscribeWs = { _, onEvent, _ -> forecast = onEvent; {} })
        val view = ClockWeatherCardView(testContext(activity, store, session = session), CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC")
            .put("sections", JSONObject().put("header", JSONObject().put("hide", true)).put("forecast_strip", JSONObject().put("hide", true)))))
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(600, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)) })
        ShadowLooper.idleMainLooper()
        forecast!!.invoke(JSONObject().put("forecast", org.json.JSONArray()
            .put(JSONObject().put("datetime", iso(12)).put("condition", "sunny").put("temperature", 14.7).put("templow", 9.1))
            .put(JSONObject().put("datetime", "2026-11-13T12:00:00+00:00").put("condition", "rainy").put("temperature", 12.5).put("templow", 8.7))))
        ShadowLooper.idleMainLooper()
        fun all(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        val grid = all(view).single { it.javaClass.simpleName == "ListGrid" } as android.view.ViewGroup
        val paths = ArrayList<android.graphics.Path>()
        val filters = ArrayList<android.graphics.MaskFilter>()
        val bitmap = android.graphics.Bitmap.createBitmap(grid.width, grid.height, android.graphics.Bitmap.Config.ARGB_8888)
        val recording = object : android.graphics.Canvas(bitmap) {
            @Deprecated("Overrides deprecated Canvas.clipPath")
            @Suppress("DEPRECATION")
            override fun clipPath(path: android.graphics.Path, op: android.graphics.Region.Op): Boolean {
                paths += path
                return super.clipPath(path, op)
            }
            override fun drawRoundRect(rect: android.graphics.RectF, rx: Float, ry: Float, paint: android.graphics.Paint) {
                paint.maskFilter?.let { filters += it }
                super.drawRoundRect(rect, rx, ry, paint)
            }
        }
        grid.draw(recording)
        grid.draw(recording)
        assertEquals("expected 2 rows x 2 draws of clipPath", 4, paths.size)
        assertEquals("expected 2 rows x 2 draws of blurred shadow", 4, filters.size)
        assertTrue("clipPath must reuse one Path instance", paths.all { it === paths.first() })
        assertTrue("shadowPaint must reuse one BlurMaskFilter instance", filters.all { it === filters.first() })
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun headerIconDrawsAtFractionalOffsetWithoutHalfPixelSnap() {
        // #1684 item 2: at w=99, h=102, m = 99 * 16/96 = 16.5 px. Blitting the off-screen bitmap at a fractional
        // coordinate with a null paint snaps up to 0.5 px; shifting the off-screen canvas by frac(left) keeps it exact.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val w = 99
        val h = 102
        val icon = dev.glassworks.engine.vitro.cards.MeteoconView(activity).apply { set("fill", "clear-day") }
        icon.measure(android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY))
        icon.layout(0, 0, w, h)
        val actual = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        icon.draw(android.graphics.Canvas(actual))

        // Direct vector render at exact (-m, -m) as reference (no intermediate bitmap snapping).
        val pw = w * 128f / 96f
        val m = w * 16f / 96f
        val ref = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(ref).apply {
            translate(-m, -m)
            dev.glassworks.engine.vitro.cards.MeteoconSvg.icon("fill", "clear-day")!!.draw(this, pw, pw)
        }

        fun centroid(bmp: android.graphics.Bitmap): Pair<Double, Double> {
            var sx = 0.0; var sy = 0.0; var sw = 0.0
            for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
                val p = bmp.getPixel(x, y)
                val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
                // Warm sun pixels only (excludes the dark drop-shadow halo).
                val weight = (r - b).coerceAtLeast(0).toDouble()
                if (weight > 40 && g > 80) { sx += (x + 0.5) * weight; sy += (y + 0.5) * weight; sw += weight }
            }
            assertTrue("expected warm icon pixels", sw > 0.0)
            return (sx / sw) to (sy / sw)
        }
        val (refX, refY) = centroid(ref)
        val (actX, actY) = centroid(actual)
        assertEquals("header icon X centroid shifted from reference $refX", refX, actX, 0.1)
        assertEquals("header icon Y centroid shifted from reference $refY", refY, actY, 0.1)
    }

    @Test
    fun gradientKeyMatchesJsWhitespaceTrimming() {
        // #1684 item 4: JS Number() and String.prototype.trim() strip ECMAScript WhiteSpace + LineTerminator (including
        // U+FEFF BOM and NBSP), not ASCII control characters.
        assertEquals(16.0, ClockWeatherCardModel.gradientKey("\uFEFF0x10")!!, 0.0)
        assertEquals(20.0, ClockWeatherCardModel.gradientKey("\u00A020\u2003")!!, 0.0)
        assertNull(ClockWeatherCardModel.gradientKey("\uFEFF"))
        assertNull(ClockWeatherCardModel.gradientKey("\u00A0"))
        assertNull(ClockWeatherCardModel.gradientKey("\u000120"))
        // U+001C..U+001F are whitespace to Kotlin's trim()/Character.isWhitespace, but not to JS Number()/trim().
        assertNull(ClockWeatherCardModel.gradientKey("\u001C20"))
        assertNull(ClockWeatherCardModel.gradientKey("\u001F20"))
    }

    /**
     * The card is as high as its sizes add up to, give or take the px its edge rounds to, and its last section ends 16 CSS px over its
     * column's end: the strip's sizes and the two dividers' were cut, 2.6 px at 2.625x (#3493).
     */
    private fun itsSizesAddUp() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "partlycloudy", mapOf("temperature" to 12.2, "temperature_unit" to "\u00b0C", "supported_features" to 3)))
        val pushes = ArrayList<(JSONObject) -> Unit>()
        val session = testSession(store = store, now = { now }, subscribeWs = { _, onEvent, _ -> pushes += onEvent; {} })
        val page = dev.glassworks.engine.vitro.ui.dashboardContext(activity, null)
        val view = ClockWeatherCardView(testContext(page, store, session = session), CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC")))
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams((324 * page.resources.displayMetrics.density).toInt(), FrameLayout.LayoutParams.WRAP_CONTENT)) })
        val days = org.json.JSONArray()
        for (d in 12..16) days.put(JSONObject().put("datetime", "2026-11-${d}T12:00:00+00:00").put("condition", "sunny").put("temperature", 14.7).put("templow", 9.1))
        pushes.forEach { it(JSONObject().put("forecast", days)) }
        ShadowLooper.idleMainLooper()
        val dp = page.resources.displayMetrics.density
        assertEquals("$dp", view.exactHeightPx, view.height.toFloat(), 0.99f)
        val column = view.getChildAt(0) as ViewGroup
        val content = column.getChildAt(column.childCount - 1) as ViewGroup
        assertEquals("$dp: the header, the strip and the list", 3, content.childCount)
        assertEquals("$dp", column.height, content.bottom)
        assertEquals("$dp", 16 * dp, (content.height - content.getChildAt(2).bottom).toFloat(), 1f)
        for (i in 1..2) assertEquals("$dp, section $i", content.getChildAt(i - 1).bottom.toFloat(), content.getChildAt(i).top.toFloat(), 1f)
        // Each part at the px nearest its exact top, rounded once: not a section's top and then the part's in it.
        for (i in 1..2) for (j in 0..1) {
            val part = (content.getChildAt(i) as ViewGroup).getChildAt(j)
            val at = generateSequence(part as View) { it.parent as? View }.takeWhile { it !== view }.sumOf { it.top }
            assertEquals("$dp, section $i part $j", dev.glassworks.engine.vitro.ui.ExactOrigin.roundHalfUp(view.exacts.top(part, view).toDouble()), at)
        }
    }

    @Test @Config(qualifiers = "mdpi") fun itsSizesAddUpAt1() = itsSizesAddUp()
    @Test @Config(qualifiers = "tvdpi") fun itsSizesAddUpAt133() = itsSizesAddUp()
    @Test @Config(qualifiers = "hdpi") fun itsSizesAddUpAt15() = itsSizesAddUp()
    @Test @Config(qualifiers = "xhdpi") fun itsSizesAddUpAt2() = itsSizesAddUp()
    @Test @Config(qualifiers = "420dpi") fun itsSizesAddUpAt2625() = itsSizesAddUp()

    /** `grid-auto-rows: minmax(28px, auto)`: 73.5 device px a row at 2.625x, five of them 367.5 and not 365 (#3493). */
    @Test
    @Config(qualifiers = "420dpi")
    fun theDailyListsRowsAddUpUncut() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "partlycloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 3)))
        val pushes = ArrayList<(JSONObject) -> Unit>()
        val session = testSession(store = store, now = { now }, subscribeWs = { _, onEvent, _ -> pushes += onEvent; {} })
        val view = ClockWeatherCardView(testContext(activity, store, session = session),
            CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC").put("sections", JSONObject().put("forecast_strip", JSONObject().put("hide", true)))))
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(850, FrameLayout.LayoutParams.WRAP_CONTENT)) })
        val days = org.json.JSONArray()
        for (d in 12..16) days.put(JSONObject().put("datetime", "2026-11-${d}T12:00:00+00:00").put("condition", "sunny").put("temperature", 14.7).put("templow", 9.1))
        pushes.forEach { it(JSONObject().put("forecast", days)) }
        ShadowLooper.idleMainLooper()
        fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
        val list = all(view).filterIsInstance<ListGrid>().single()
        assertEquals(20, list.childCount)
        assertEquals(368, list.height)
        for (row in 1..4) assertEquals("row $row", row * 73.5f, (list.getChildAt(row * 4).top - list.getChildAt(0).top).toFloat(), 1f)
        assertEquals("the last row's day isn't 2 px high", 294f, (list.getChildAt(16).top - list.getChildAt(0).top).toFloat(), 0.51f)
    }

    @Test
    fun staticMeteoconsSkipScrollListenersAndHeaderDetailsIsolatesLayer() {
        val prevScale = dev.glassworks.engine.vitro.cards.AnimatorScale.reader
        val prevPanel = dev.glassworks.engine.vitro.cards.MeteoconView.panel
        try {
            dev.glassworks.engine.vitro.cards.AnimatorScale.reader = { 1f }
            dev.glassworks.engine.vitro.cards.MeteoconView.panel = { dev.glassworks.engine.vitro.ui.LayerPool.CardLayers.BIG }
            val store = EntityStore()
            store.putLocal(EntityState("weather.home", "rainy", mapOf("temperature" to 14.0, "temperature_unit" to "°C", "supported_features" to 3)))
            val pushes = ArrayList<(JSONObject) -> Unit>()
            val (view, _) = attached(store, """{"type": "custom:clock-weather-card", "entity": "weather.home", "sections": {"header": {"animated_icons": true}, "forecast_strip": {"forecast_type": "hourly", "count": 4}, "forecast_list": {"forecast_type": "daily", "count": 3}}}""") { _, onEvent, _ ->
                pushes += onEvent
                val end: () -> Unit = {}
                end
            }
            val hours = org.json.JSONArray()
            for (h in 10..13) hours.put(JSONObject().put("datetime", iso(h)).put("condition", "rainy").put("temperature", 12.0 + h))
            pushes.forEach { it(JSONObject().put("forecast", hours)) }
            ShadowLooper.idleMainLooper()
            fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
            val icons = all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.MeteoconView>()
            assertTrue("header plus forecast icons (${icons.size})", icons.size >= 5)
            val headerIcon = icons.first()
            assertTrue("animated header icon watches scroll", headerIcon.watchingScroll)
            assertTrue("static forecast icons skip scroll listeners", icons.drop(1).none { it.watchingScroll })

            val detailsBox = all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.HeaderDetailsBox>().single()
            assertEquals("header details isolated on hardware layer while header animates", View.LAYER_TYPE_HARDWARE, detailsBox.layerType)

            view.setViewHidden(true)
            assertFalse("hidden header icon detaches scroll listener", headerIcon.watchingScroll)
            assertEquals("header details releases layer when paused", View.LAYER_TYPE_NONE, detailsBox.layerType)
            view.setViewHidden(false)
            assertTrue("shown header icon re-attaches scroll listener", headerIcon.watchingScroll)
        } finally {
            dev.glassworks.engine.vitro.cards.AnimatorScale.reader = prevScale
            dev.glassworks.engine.vitro.cards.MeteoconView.panel = prevPanel
        }
    }

    /** A card whose header icon moves, with four days whose highs run past the list on a narrow card. */
    private class Moving(val card: ClockWeatherCardView, val host: FrameLayout, val density: Float, val push: (JSONObject) -> Unit) {
        fun at(widthCss: Int) {
            card.layoutParams = FrameLayout.LayoutParams(Math.round(widthCss * density), FrameLayout.LayoutParams.WRAP_CONTENT)
            ShadowLooper.idleMainLooper()
            val w = View.MeasureSpec.makeMeasureSpec(Math.round(600 * density), View.MeasureSpec.EXACTLY)
            val h = View.MeasureSpec.makeMeasureSpec(Math.round(600 * density), View.MeasureSpec.EXACTLY)
            host.measure(w, h)
            host.layout(0, 0, host.measuredWidth, host.measuredHeight)
        }

        fun all(v: View = card): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        val grid get() = all().filterIsInstance<ListGrid>().single()
        val list get() = grid.parent as ListSection
        val header get() = all().filterIsInstance<dev.glassworks.engine.vitro.cards.HeaderDetailsBox>().single()

        /** How many px the list shows outside its box, the page's color being none of its own. */
        fun shownPast(): Int {
            val page = 0xff00ff00.toInt()
            val b = android.graphics.Bitmap.createBitmap(host.width, host.height, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(page) }
            host.draw(android.graphics.Canvas(b))
            val at = android.graphics.Rect(0, 0, card.width, card.height).also { host.offsetDescendantRectToMyCoords(card, it) }
            return (at.top until at.bottom).sumOf { y -> (0 until b.width).count { x -> (x < at.left || x >= at.right) && b.getPixel(x, y) != page } }
        }
    }

    private fun days(high: Double, low: Double) = JSONObject().put("forecast", org.json.JSONArray().apply {
        for (d in 12..15) put(JSONObject().put("datetime", "2026-11-${d}T12:00:00+00:00").put("condition", "rainy").put("temperature", high + d).put("templow", low - d))
    })

    private fun moving(density: Float, language: String?, run: (Moving) -> Unit) {
        val scale = AnimatorScale.reader
        val panel = MeteoconView.panel
        AnimatorScale.reader = { 1f }
        MeteoconView.panel = { dev.glassworks.engine.vitro.ui.LayerPool.CardLayers.BIG }
        org.robolectric.RuntimeEnvironment.setQualifiers("w800dp-h700dp-land-${Math.round(density * 160)}dpi")
        if (language != null) HaLocale.set(FrontendLocale(language = language), notify = false)
        try {
            val store = EntityStore()
            store.putLocal(EntityState("weather.home", "partlycloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 1)))
            var push: (JSONObject) -> Unit = {}
            val (card, host) = attached(store, """{"type": "custom:clock-weather-card", "entity": "weather.home", "sections": {"header": {"animated_icons": true}, "forecast_strip": {"hide": true}}}""") { _, onEvent, _ -> push = onEvent; {} }
            host.clipChildren = false
            host.setPadding(Math.round(100 * density), 0, 0, 0)
            host.clipToPadding = false
            run(Moving(card, host, density) { push(it); ShadowLooper.idleMainLooper() })
        } finally {
            AnimatorScale.reader = scale
            MeteoconView.panel = panel
            HaLocale.reset()
        }
    }

    /** The highs run past a narrow card, as Home Assistant's do. A layer on the list cut them off while the header's icon moved. */
    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aNarrowCardShowsItsHighsWhileItsIconMoves() {
        for (density in listOf(1f, 1.33125f, 1.5f, 2f, 2.625f)) for (language in listOf(null, "he")) moving(density, language) { m ->
            val what = "$density $language"
            m.push(days(14.0, 9.0))
            m.at(150)
            assertEquals("$what: the icon moves", View.LAYER_TYPE_HARDWARE, m.header.layerType)
            assertTrue("$what: ${m.shownPast()} px of the highs beside the card", m.shownPast() > 100 * density * density)
            assertEquals(what, View.LAYER_TYPE_NONE, m.list.layerType)
        }
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun theListsLayerComesAndGoesWithWhatRunsPastIt() {
        for (language in listOf(null, "he")) moving(1.5f, language) { m ->
            fun layer(what: String, wanted: Boolean) {
                assertEquals("$language: $what", if (wanted) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE, m.list.layerType)
                assertEquals("$language: $what: the icon still moves", View.LAYER_TYPE_HARDWARE, m.header.layerType)
            }
            m.push(days(14.0, 9.0))
            m.at(400); layer("wide", true)
            m.at(150); layer("made narrow", false)
            m.at(400); layer("made wide again", true)
            // Its width stays, just too narrow, and other days come, with fewer digits.
            val tight = (150..400 step 2).last { m.at(it); m.list.runsPast }
            m.at(tight); layer("long temperatures", false)
            m.push(days(-10.0, 16.0)); m.at(tight); layer("short ones", true)
            m.push(days(14.0, 9.0)); m.at(tight); layer("long ones again", false)
            // Off the page and back, with nothing laid out in between.
            m.host.removeView(m.card)
            m.host.addView(m.card)
            layer("back on the page", false)
            m.card.setViewHidden(true)
            assertEquals(View.LAYER_TYPE_NONE, m.list.layerType)
            m.card.setViewHidden(false); layer("shown again", false)
            // A shadow of its texts keeps the layer away too.
            m.at(400); layer("wide", true)
            fun shadow(css: String) = m.card.applyCardMod(LovelaceParser.parseCard(JSONObject("""{"type": "custom:clock-weather-card", "entity": "weather.home", "card_mod": {"style": "ha-card { text-shadow: $css; }"}}""")))
            shadow("3px 3px red"); layer("with a shadow", false)
            m.at(150); m.at(400); layer("still with it", false)
            shadow("none"); layer("without it", true)
        }
    }

    @Test
    fun temperatureUnitUpdatesWhenHaConfigArrives() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        var config = JSONObject()
        store.putLocal(EntityState("weather.home", "sunny", mapOf("temperature" to 72, "temperature_unit" to "°F", "supported_features" to 0)))
        val view = ClockWeatherCardView(
            testContext(activity, store, session = testSession(store = store, now = { now }, haConfig = { config })),
            CardConfig("custom:clock-weather-card", JSONObject(base).put("time_zone", "UTC")),
        )
        activity.setContentView(FrameLayout(activity).apply { addView(view) })
        ShadowLooper.idleMainLooper()
        assertEquals("°C", view.temperatureUnitView.text.toString())
        assertEquals("22", view.temperatureView.text.toString())

        config = JSONObject().put("version", "2027.1.0").put("unit_system", JSONObject().put("temperature", "°F"))
        store.renotifyAll()
        ShadowLooper.idleMainLooper()

        assertEquals("°F", view.temperatureUnitView.text.toString())
        assertEquals("72", view.temperatureView.text.toString())
    }
}
