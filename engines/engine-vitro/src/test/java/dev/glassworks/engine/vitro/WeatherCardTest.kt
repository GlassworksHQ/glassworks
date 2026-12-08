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
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.cards.WeatherIconView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** HA's weather card's line under the temperature: today's high and low with a forecast, else the humidity. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WeatherCardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun texts(card: View): List<String> {
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        // Displayed text only: the view and each ancestor up to the card visible (the card isn't attached here).
        fun shown(v: View): Boolean {
            var c: View? = v
            while (c != null) {
                if (c.visibility != View.VISIBLE) return false
                if (c === card) return true
                c = c.parent as? View
            }
            return true
        }
        return all(card).filterIsInstance<TextView>().filter(::shown).map { it.text.toString() }
    }

    private fun card(
        attributes: Map<String, Any?>,
        config: String = """{"type": "weather-forecast", "entity": "weather.home"}""",
        state: String = "sunny",
        now: () -> Long = System::currentTimeMillis,
    ): WeatherCardView {
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", state, mapOf("temperature" to 12.2, "temperature_unit" to "°C", "humidity" to 76) + attributes))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = now,
        )
        return WeatherCardView(ctx, LovelaceParser.parseCard(JSONObject(config)))
    }

    @Test
    fun theForecastFollowsEveryPushAndAnEmptyOneKeepsTheLast() {
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "sunny", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "humidity" to 76)))
        var push: ((List<ForecastDay>) -> Unit)? = null
        var ended = false
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeForecast = { _, _, onForecast -> push = onForecast; { ended = true } },
        )
        val card = WeatherCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "daily"}""")))
        fun day(n: Int, high: Double, low: Double) = ForecastDay(iso(n), "sunny", high, low, null, null)
        push!!(listOf(day(0, 15.2, 8.1), day(1, 16.4, 9.3), day(2, 17.1, 10.0)))
        ShadowLooper.idleMainLooper()
        assertTrue(texts(card).toString(), texts(card).any { "16.4" in it })
        // The integration's next list (a new hour or day): drawn, the subscription stays.
        push!!(listOf(day(0, 11.7, 4.6), day(1, 13.9, 5.5), day(2, 14.8, 6.2)))
        ShadowLooper.idleMainLooper()
        assertTrue(texts(card).toString(), texts(card).any { "13.9" in it })
        assertFalse(texts(card).any { "16.4" in it })
        // An empty push keeps the last list on screen.
        push!!(emptyList())
        ShadowLooper.idleMainLooper()
        assertTrue(texts(card).toString(), texts(card).any { "13.9" in it })
        assertFalse(ended)
    }

    private fun iso(daysFromNow: Int, from: Long = System.currentTimeMillis()): String {
        val c = Calendar.getInstance().apply { timeInMillis = from; add(Calendar.DAY_OF_MONTH, daysFromNow); set(Calendar.HOUR_OF_DAY, 12) }
        return SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(c.time).let { it.substring(0, 22) + ":" + it.substring(22) }
    }

    @Test
    fun todayIsTheCardsNowNotTheDevicesClock() {
        // The card's clock (the harness's fixed instant; on a panel the same as the device's) decides which forecast
        // entries are today's: a forecast for a day 40 days off still shows its high and low on that day.
        val then = System.currentTimeMillis() + 40L * 86_400_000L
        val forecast = listOf(
            mapOf("datetime" to iso(0, then), "condition" to "sunny", "temperature" to 14.7, "templow" to 9.1, "precipitation" to 0.4),
            mapOf("datetime" to iso(1, then), "condition" to "rainy", "temperature" to 12.5, "templow" to 8.7, "precipitation" to 6.1),
            mapOf("datetime" to iso(2, then), "condition" to "cloudy", "temperature" to 11.0, "templow" to 7.0, "precipitation" to 0.0),
        )
        val shown = texts(card(mapOf("forecast" to forecast, "precipitation_unit" to "mm"), now = { then }))
        assertTrue(shown.toString(), "14.7 °C / 9.1 °C" in shown)
        assertTrue(shown.toString(), shown.none { "0.4" in it })
    }

    @Test
    fun extremaBefore202612KeepHasFalsyChecks() {
        val now = System.currentTimeMillis()
        fun day(n: Int, t: Double?, low: Double?) = ForecastDay(iso(n, now), "sunny", t, low, null, null)
        fun extrema(vararg days: ForecastDay) = WeatherCardView.extrema(days.toList(), now, since202612 = false)
        // Today's entries only, up to the first that isn't today.
        assertEquals(15.0 to 3.0, extrema(day(0, 12.0, 3.0), day(0, 15.0, 5.0), day(1, 30.0, -9.0)))
        // No templow: the temperature is the low.
        assertEquals(12.0 to 7.0, extrema(day(0, 12.0, null), day(0, 7.0, null)))
        // A 0 °C high or low is "none" in HA 2026.11's JavaScript (`!tempHigh`), so it never shows.
        assertEquals(null to 4.0, extrema(day(0, 0.0, 4.0)))
        // A forecast that starts tomorrow has no extrema at all.
        assertEquals(null to null, extrema(day(1, 12.0, 3.0)))
    }

    @Test
    fun extremaFrom202612CountZeroAndSkipMissingTemperatures() {
        val now = System.currentTimeMillis()
        fun day(n: Int, t: Double?, low: Double?) = ForecastDay(iso(n, now), "sunny", t, low, null, null)
        fun extrema(vararg days: ForecastDay) = WeatherCardView.extrema(days.toList(), now)
        assertEquals(15.0 to 3.0, extrema(day(0, 12.0, 3.0), day(0, 15.0, 5.0), day(1, 30.0, -9.0)))
        assertEquals(12.0 to 7.0, extrema(day(0, 12.0, null), day(0, 7.0, null)))
        // HA 2026.12's getWeatherExtrema: a 0 °C high (or low) is a value.
        assertEquals(0.0 to 4.0, extrema(day(0, 0.0, 4.0)))
        assertEquals(2.0 to 0.0, extrema(day(0, 2.0, 0.0)))
        // An hour without a temperature is skipped, not taken as the high.
        assertEquals(5.0 to -1.0, extrema(day(0, null, null), day(0, 5.0, -1.0)))
        assertEquals(null to null, extrema(day(1, 12.0, 3.0)))
    }

    @Test
    fun anUnavailableForecastCardShowsHasWarningInA100pxCard() {
        HaText.install("en", mapOf("ui.panel.lovelace.warning.entity_unavailable" to "Entity is currently unavailable: {entity}"))
        try {
            val card = card(mapOf("friendly_name" to "Home"), state = "unavailable")
            ShadowLooper.idleMainLooper()
            assertEquals(listOf("Entity is currently unavailable: Home (weather.home)"), texts(card))
            // Sized by its content (masonry), the card is 100 px tall, as `ha-card.unavailable`.
            val dp = activity.resources.displayMetrics.density
            card.measure(View.MeasureSpec.makeMeasureSpec((500 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            assertEquals((100 * dp).toInt(), card.measuredHeight)
            // In a taller grid slot it keeps the slot, but its surface ends 100 px down.
            val tall = (248 * dp).toInt()
            card.measure(View.MeasureSpec.makeMeasureSpec((500 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(tall, View.MeasureSpec.EXACTLY))
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            assertEquals(tall, card.height)
            // The view sets its background's bounds to its own size when it draws.
            val bg = card.background as android.graphics.drawable.InsetDrawable
            bg.setBounds(0, 0, card.width, card.height)
            val bounds = bg.drawable!!.bounds
            assertEquals((100 * dp).toInt(), bounds.height())
            // clock-weather-card (drawn by the same view) has no such warning.
            val clock = card(mapOf("friendly_name" to "Home"), """{"type": "custom:clock-weather-card", "entity": "weather.home"}""", state = "unavailable")
            assertTrue(texts(clock).toString(), texts(clock).none { "unavailable:" in it })
        } finally {
            HaText.reset()
        }
    }

    @Test
    fun withAForecastItShowsTodaysHighAndLow() {
        val forecast = listOf(
            mapOf("datetime" to iso(0), "condition" to "sunny", "temperature" to 15.2, "templow" to 8.1),
            mapOf("datetime" to iso(1), "condition" to "rainy", "temperature" to 11.0, "templow" to 6.0),
            mapOf("datetime" to iso(2), "condition" to "cloudy", "temperature" to 12.0, "templow" to 7.0),
        )
        val shown = texts(card(mapOf("forecast" to forecast)))
        assertTrue(shown.toString(), "15.2 °C / 8.1 °C" in shown)
        assertTrue(shown.toString(), "76%" !in shown)
    }

    @Test
    fun withoutAForecastItShowsTheHumidity() {
        val forecast = listOf(mapOf("datetime" to iso(0), "condition" to "sunny", "temperature" to 15.2, "templow" to 8.1))
        // show_forecast: false: HA hands its card no forecast, so the humidity shows.
        val shown = texts(card(mapOf("forecast" to forecast), """{"type": "weather-forecast", "entity": "weather.home", "show_forecast": false}"""))
        assertTrue(shown.toString(), "76%" in shown)
        assertTrue(shown.toString(), shown.none { " / " in it })
    }

    @Test
    fun aHumidityReportedAsTextShowsWhenItReadsAsANumber() {
        // A template or custom weather entity: `humidity` as text. It threw ClassCastException on the main thread.
        val noForecast = """{"type": "weather-forecast", "entity": "weather.home", "show_forecast": false}"""
        assertTrue("65%" in texts(card(mapOf("humidity" to "65"), noForecast)))
        // Not a number at all: no humidity line, as when there's none.
        val shown = texts(card(mapOf("humidity" to "humid"), noForecast))
        assertTrue(shown.toString(), shown.none { it.endsWith("%") })
    }

    // ---- Slice 7: HA 20261125.1 weather-forecast options ----

    private fun allViews(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { allViews(g.getChildAt(it)) } } ?: emptyList())

    private fun measureAndLayout(card: View, widthDp: Int, heightDp: Int) {
        val dp = activity.resources.displayMetrics.density
        card.measure(
            View.MeasureSpec.makeMeasureSpec((widthDp * dp).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((heightDp * dp).toInt(), View.MeasureSpec.EXACTLY),
        )
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
    }

    private fun forecastRowOf(card: View): ViewGroup =
        allViews(card).filterIsInstance<HorizontalScrollView>().single().getChildAt(0) as ViewGroup

    private fun iconUsesMoon(icon: WeatherIconView): Boolean {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        icon.measure(View.MeasureSpec.makeMeasureSpec(64, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(64, View.MeasureSpec.EXACTLY))
        icon.layout(0, 0, 64, 64)
        icon.draw(Canvas(bmp))
        val moon = 0xFFFCF497.toInt()
        val sun = 0xFFFDD93C.toInt()
        var moonPx = 0
        var sunPx = 0
        for (y in 0 until 64) for (x in 0 until 64) {
            when (bmp.getPixel(x, y)) {
                moon -> moonPx++
                sun -> sunPx++
            }
        }
        return moonPx > 0 && sunPx == 0
    }

    private fun cardWithSub(
        config: String,
        attributes: Map<String, Any?> = emptyMap(),
        now: () -> Long = { FIXED_NOW },
    ): Pair<WeatherCardView, Pair<MutableList<String>, ((List<ForecastDay>) -> Unit)?>> {
        val store = EntityStore()
        store.putLocal(
            EntityState(
                "weather.home", "sunny",
                mapOf(
                    "friendly_name" to "Home",
                    "temperature" to 14.6,
                    "temperature_unit" to "°C",
                    "dew_point" to 7.8,
                    "humidity" to 82,
                    "pressure" to 1018.2,
                    "pressure_unit" to "hPa",
                    "wind_speed" to 12.4,
                    "wind_speed_unit" to "km/h",
                    "wind_bearing" to 210.0,
                    "ozone" to 295.4,
                    "visibility" to 10.0,
                    "visibility_unit" to "km",
                    "precipitation_unit" to "mm",
                ) + attributes,
            ),
        )
        val subscribedTypes = ArrayList<String>()
        var push: ((List<ForecastDay>) -> Unit)? = null
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = now,
            subscribeForecast = { _, type, onForecast -> subscribedTypes += type; push = onForecast; {} },
        )
        val card = WeatherCardView(ctx, LovelaceParser.parseCard(JSONObject(config)))
        return card to (subscribedTypes to push)
    }

    private fun isoAt(daysFromNow: Int, hour: Int, from: Long = FIXED_NOW): String {
        val c = Calendar.getInstance(TimeZone.getDefault()).apply {
            timeInMillis = from
            add(Calendar.DAY_OF_MONTH, daysFromNow)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(c.time).let { it.substring(0, 22) + ":" + it.substring(22) }
    }

    private fun parseFc(iso: String, condition: String, temp: Double?, low: Double? = null, isDaytime: Boolean? = null): ForecastDay {
        val o = JSONObject().put("datetime", iso).put("condition", condition)
        if (temp != null) o.put("temperature", temp)
        if (low != null) o.put("templow", low)
        if (isDaytime != null) o.put("is_daytime", isDaytime)
        return ForecastDay.parse(o)
    }

    @Test
    fun hourlyForecastUsesNormalSpaceTimeLabelsNightIconsAndOmitsMissingLow() {
        val (card, sub) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "hourly"}""")
        val (types, push) = sub
        assertEquals(listOf("hourly"), types)
        push!!(
            listOf(
                parseFc(isoAt(0, 13), "sunny", 15.4, null, true),
                parseFc(isoAt(0, 14), "partlycloudy", 16.0, null, true),
                parseFc(isoAt(0, 22), "partlycloudy", 10.2, null, false),
                parseFc(isoAt(0, 23), "clear-night", 9.4, null, false),
            ),
        )
        ShadowLooper.idleMainLooper()
        measureAndLayout(card, 500, 184)
        val shown = texts(card)
        // ICU's U+202F narrow no-break space must be replaced with an ASCII space.
        assertTrue("expected '1:00 PM' with ASCII space, got $shown", "1:00 PM" in shown)
        assertTrue("expected no U+202F in labels: $shown", shown.none { '\u202F' in it })
        // Hourly entries without templow emit no em-dash placeholder.
        assertTrue("hourly without templow should not show em-dash: $shown", "—" !in shown && "–" !in shown)
        // Nighttime partlycloudy uses the moon SVG.
        val forecastIcons = allViews(forecastRowOf(card)).filterIsInstance<WeatherIconView>()
        assertEquals(4, forecastIcons.size)
        assertFalse("daytime partlycloudy should use sun", iconUsesMoon(forecastIcons[1]))
        assertTrue("nighttime partlycloudy should use moon", iconUsesMoon(forecastIcons[2]))
    }

    @Test
    fun twiceDailyTallGroupsByDayWithBoldHeadersDayNightLabelsAndEmDashForMissingLow() {
        HaText.install("en", mapOf("ui.card.weather.day" to "Day", "ui.card.weather.night" to "Night"))
        try {
            val (card, sub) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "twice_daily"}""")
            val (types, push) = sub
            assertEquals(listOf("twice_daily"), types)
            measureAndLayout(card, 500, 248) // tall (>= 235 CSS px) -> showDayHeader = true
            push!!(
                listOf(
                    parseFc(isoAt(0, 12), "sunny", 16.0, null, true),
                    parseFc(isoAt(0, 23), "partlycloudy", 11.0, 8.0, false),
                    parseFc(isoAt(1, 12), "rainy", 13.0, null, true),
                    parseFc(isoAt(1, 23), "clear-night", 9.0, 5.0, false),
                ),
            )
            ShadowLooper.idleMainLooper()
            measureAndLayout(card, 500, 248)
            val row = forecastRowOf(card)
            // Grouped into 2 `.forecast-day` containers (not 4 flat items).
            assertEquals("twice_daily tall groups slots by day", 2, row.childCount)
            val shown = texts(card)
            assertTrue("expected Day label in $shown", "Day" in shown)
            assertTrue("expected Night label in $shown", "Night" in shown)
            // Missing templow on twice_daily shows HA's em-dash "—".
            assertTrue("expected em-dash for missing templow in $shown", "—" in shown)
            // Day header appears once per day group with bold weight.
            val todayDay = SimpleDateFormat("EEE", Locale.US).format(Calendar.getInstance().apply { timeInMillis = FIXED_NOW }.time)
            val tomorrowDay = SimpleDateFormat("EEE", Locale.US).format(Calendar.getInstance().apply { timeInMillis = FIXED_NOW; add(Calendar.DAY_OF_MONTH, 1) }.time)
            assertEquals("today header appears once", 1, shown.count { it == todayDay })
            assertEquals("tomorrow header appears once", 1, shown.count { it == tomorrowDay })
            val headerTv = allViews(row).filterIsInstance<TextView>().first { it.text.toString() == todayDay }
            assertEquals("day header is bold (700)", 700, headerTv.typeface.weight)
            // Night partlycloudy uses moon icon.
            val forecastIcons = allViews(row).filterIsInstance<WeatherIconView>()
            assertEquals(4, forecastIcons.size)
            assertTrue("nighttime partlycloudy uses moon", iconUsesMoon(forecastIcons[1]))
        } finally {
            HaText.reset()
        }
    }

    @Test
    fun twiceDailyShortShowsInlineDayLabelsSkippingToday() {
        HaText.install("en", mapOf("ui.card.weather.day" to "Day", "ui.card.weather.night" to "Night"))
        try {
            val (card, sub) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "twice_daily"}""")
            val (_, push) = sub
            measureAndLayout(card, 500, 184) // short (< 235 CSS px) -> showInlineDayLabel = true
            push!!(
                listOf(
                    parseFc(isoAt(0, 12), "sunny", 16.0, null, true),
                    parseFc(isoAt(0, 23), "partlycloudy", 11.0, 8.0, false),
                    parseFc(isoAt(1, 12), "rainy", 13.0, null, true),
                    parseFc(isoAt(1, 23), "clear-night", 9.0, 5.0, false),
                ),
            )
            ShadowLooper.idleMainLooper()
            measureAndLayout(card, 500, 184)
            val row = forecastRowOf(card)
            // 4 forecast items + 1 inline day label before tomorrow = 5 direct children (today has no inline label).
            assertEquals("4 slots + 1 inline tomorrow label", 5, row.childCount)
            val todayDay = SimpleDateFormat("EEE", Locale.US).format(Calendar.getInstance().apply { timeInMillis = FIXED_NOW }.time)
            val tomorrowDay = SimpleDateFormat("EEE", Locale.US).format(Calendar.getInstance().apply { timeInMillis = FIXED_NOW; add(Calendar.DAY_OF_MONTH, 1) }.time)
            val shown = texts(card)
            assertFalse("today's inline label is skipped: $shown", todayDay in shown)
            assertTrue("tomorrow's inline label is shown: $shown", tomorrowDay in shown)
            assertTrue("Day/Night shown: $shown", "Day" in shown && "Night" in shown)
        } finally {
            HaText.reset()
        }
    }

    @Test
    fun forecastSlotsSlicesToConfiguredCountInsteadOfHardcodedFive() {
        val days = (0 until 8).map { i -> parseFc(isoAt(i, 12), "sunny", 10.0 + i, 5.0 + i) }
        val (card2, sub2) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "daily", "forecast_slots": 2}""")
        sub2.second!!(days)
        ShadowLooper.idleMainLooper()
        measureAndLayout(card2, 500, 248)
        assertEquals("forecast_slots: 2 shows 2 slots", 2, forecastRowOf(card2).childCount)

        val (card7, sub7) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "daily", "forecast_slots": 7}""")
        sub7.second!!(days)
        ShadowLooper.idleMainLooper()
        measureAndLayout(card7, 320, 248)
        val row7 = forecastRowOf(card7)
        assertEquals("forecast_slots: 7 shows 7 slots", 7, row7.childCount)
        assertTrue("7 slots overflow 320dp card horizontally for scroll", row7.width > card7.width)
    }

    @Test
    fun showCurrentFalseHidesCurrentConditionsWhenForecastPresentAndFallsBackWithoutForecast() {
        val days = (0 until 4).map { i -> parseFc(isoAt(i, 12), "sunny", 14.0 + i, 8.0 + i) }
        val (card, sub) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "daily", "show_current": false}""")
        sub.second!!(days)
        ShadowLooper.idleMainLooper()
        measureAndLayout(card, 500, 184)
        val shown = texts(card)
        assertFalse("current state hidden when show_current: false and forecast shown: $shown", "Sunny" in shown)
        assertFalse("current name hidden when show_current: false and forecast shown: $shown", "Home" in shown)
        assertTrue("forecast temps visible: $shown", "14°" in shown)
        val forecastBox = allViews(card).filterIsInstance<HorizontalScrollView>().single().parent as View
        assertEquals("no topMargin on .forecast when .content is hidden", 0, (forecastBox.layoutParams as LinearLayout.LayoutParams).topMargin)

        // When no forecast is available, HA still renders current weather (`weather = !forecast || show_current !== false`).
        val (noFc, _) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "show_current": false, "show_forecast": false}""")
        ShadowLooper.idleMainLooper()
        measureAndLayout(noFc, 500, 120)
        assertTrue("current weather shown when forecast absent", "Sunny" in texts(noFc))
    }

    @Test
    fun secondaryInfoAttributeFormatsWindWithBearingPressureRoundedDewPointAndPlainAttributes() {
        val wind = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "show_forecast": false, "secondary_info_attribute": "wind_speed"}""").first
        ShadowLooper.idleMainLooper()
        assertTrue("expected wind with bearing '12.4 km/h (SSW)', got ${texts(wind)}", "12.4 km/h (SSW)" in texts(wind))

        val pressure = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "show_forecast": false, "secondary_info_attribute": "pressure", "round_temperature": true}""").first
        ShadowLooper.idleMainLooper()
        assertTrue("pressure not rounded by round_temperature: ${texts(pressure)}", "1,018.2 hPa" in texts(pressure))

        val dewRounded = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "show_forecast": false, "secondary_info_attribute": "dew_point", "round_temperature": true}""").first
        ShadowLooper.idleMainLooper()
        assertTrue("dew_point rounded by round_temperature: ${texts(dewRounded)}", "8 °C" in texts(dewRounded))

        val ozone = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "show_forecast": false, "secondary_info_attribute": "ozone"}""").first
        ShadowLooper.idleMainLooper()
        assertTrue("plain attribute without icon formatted: ${texts(ozone)}", "295.4" in texts(ozone))
    }

    @Test
    fun roundTemperatureRoundsCurrentTemperatureTodaysExtremaAndForecastTemperatures() {
        val (card, sub) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "daily", "round_temperature": true}""")
        sub.second!!(
            listOf(
                parseFc(isoAt(0, 12), "partlycloudy", 14.7, 9.1),
                parseFc(isoAt(1, 12), "rainy", 12.5, 8.7),
                parseFc(isoAt(2, 12), "cloudy", 11.2, 6.4),
            ),
        )
        ShadowLooper.idleMainLooper()
        val shown = texts(card)
        assertTrue("current temp 14.6 rounds to 15: $shown", shown.any { it.trim() == "15" })
        assertTrue("extrema 14.7/9.1 round to 15 °C / 9 °C: $shown", "15 °C / 9 °C" in shown)
        assertTrue("forecast temps round: $shown", "15°" in shown && "9°" in shown && "13°" in shown)
        assertFalse("no fractional forecast temp remains: $shown", "14.7°" in shown)
    }

    @Test
    fun withoutForecastTypeDoesNotSubscribeAndHidesEmptyForecastBox() {
        val (card, sub) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home"}""")
        ShadowLooper.idleMainLooper()
        assertTrue("no forecast subscription without forecast_type: ${sub.first}", sub.first.isEmpty())
        val forecastBox = allViews(card).filterIsInstance<HorizontalScrollView>().single().parent as View
        assertEquals("empty forecastBox is GONE so current weather stays centered", View.GONE, forecastBox.visibility)
        assertTrue("humidity shown when no forecast: ${texts(card)}", "82%" in texts(card))

        // Legacy forecast attribute with > 2 entries IS shown when forecast_type is omitted (or "legacy").
        val legacy3 = (0 until 3).map { i ->
            mapOf("datetime" to isoAt(i, 12), "condition" to "sunny", "temperature" to (14.0 + i), "templow" to (8.0 + i))
        }
        val (withLegacy, subLegacy) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home"}""", mapOf("forecast" to legacy3))
        ShadowLooper.idleMainLooper()
        assertTrue("legacy path does not subscribe", subLegacy.first.isEmpty())
        assertTrue("3-entry legacy forecast renders: ${texts(withLegacy)}", "14°" in texts(withLegacy))

        // Legacy forecast attribute with <= 2 entries is NOT shown (HA's getLegacyForecast requires length > 2).
        val (withShortLegacy, _) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home"}""", mapOf("forecast" to legacy3.take(2)))
        ShadowLooper.idleMainLooper()
        val shortBox = allViews(withShortLegacy).filterIsInstance<HorizontalScrollView>().single().parent as View
        assertEquals("<= 2 legacy entries keep forecastBox GONE", View.GONE, shortBox.visibility)

        // Empty forecast_type ("") does not subscribe and shows neither modern nor legacy forecast.
        val (emptyType, subEmpty) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": ""}""", mapOf("forecast" to legacy3))
        ShadowLooper.idleMainLooper()
        assertTrue("empty forecast_type does not subscribe", subEmpty.first.isEmpty())
        val emptyBox = allViews(emptyType).filterIsInstance<HorizontalScrollView>().single().parent as View
        assertEquals("empty forecast_type hides forecastBox even with legacy attr", View.GONE, emptyBox.visibility)
    }

    @Test
    fun todaysExtremaUsesSlicedForecastToMatchHomeAssistant() {
        // HA's hui-weather-forecast-card.ts:315-318 slices forecastData.forecast to forecast_slots before passing
        // that sliced array to getSecondaryWeatherAttribute (line 464-470) -> getWeatherExtrema (data/weather.ts:302-307).
        val hours = listOf(
            parseFc(isoAt(0, 11), "partlycloudy", 16.0, null, isDaytime = true),
            parseFc(isoAt(0, 12), "sunny", 18.0, null, isDaytime = true),
            parseFc(isoAt(0, 13), "rainy", 25.0, null, isDaytime = true),
            parseFc(isoAt(0, 14), "cloudy", 5.0, null, isDaytime = true),
        )
        val (card, sub) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "hourly", "forecast_slots": 2}""")
        sub.second!!(hours)
        ShadowLooper.idleMainLooper()
        val shown = texts(card)
        assertTrue("extrema use the 2 sliced slots (18 °C / 16 °C), got $shown", "18 °C / 16 °C" in shown)
        assertFalse("unsliced tail (25 °C / 5 °C) does not leak into extrema: $shown", "25 °C / 5 °C" in shown)
    }

    @Test
    fun clockWeatherCardPreservesConfiguredForecastType() {
        val (hourlyCard, hourlySub) = cardWithSub("""{"type": "custom:clock-weather-card", "entity": "weather.home", "forecast_type": "hourly"}""")
        assertEquals("clock-weather-card with forecast_type: hourly subscribes to hourly", listOf("hourly"), hourlySub.first)
        hourlySub.second!!(
            listOf(
                parseFc(isoAt(0, 13), "sunny", 16.0, null, isDaytime = true),
                parseFc(isoAt(0, 14), "cloudy", 15.0, null, isDaytime = true),
                parseFc(isoAt(0, 15), "rainy", 14.0, null, isDaytime = true),
            ),
        )
        ShadowLooper.idleMainLooper()
        assertTrue("clock-weather-card hourly renders time labels: ${texts(hourlyCard)}", "1:00 PM" in texts(hourlyCard))

        val (_, twiceSub) = cardWithSub("""{"type": "custom:clock-weather-card", "entity": "weather.home", "forecast_type": "twice_daily"}""")
        assertEquals("clock-weather-card with forecast_type: twice_daily subscribes to twice_daily", listOf("twice_daily"), twiceSub.first)

        val (_, defaultSub) = cardWithSub("""{"type": "custom:clock-weather-card", "entity": "weather.home"}""")
        assertEquals("clock-weather-card without forecast_type defaults to daily", listOf("daily"), defaultSub.first)
    }

    @Test
    fun emptySecondaryInfoAttributeRendersUnknownToMatchHomeAssistant() {
        // HA checks `this._config.secondary_info_attribute !== undefined` (hui-weather-forecast-card.ts:414), so an
        // empty string enters the attribute branch and formatEntityAttributeValue returns "Unknown" rather than humidity.
        val (card, _) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "show_forecast": false, "secondary_info_attribute": ""}""")
        ShadowLooper.idleMainLooper()
        val shown = texts(card)
        assertTrue("empty secondary_info_attribute renders Unknown to match HA: $shown", "Unknown" in shown)
        assertFalse("empty secondary_info_attribute does not fall back to humidity: $shown", "82%" in shown)
    }

    private companion object {
        // 2026-11-12 10:08 local-ish fixed instant.
        const val FIXED_NOW = 1_794_499_680_000L
    }
}
