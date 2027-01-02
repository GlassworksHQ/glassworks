/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.drawnBaseline
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.cards.WeatherForecastHelpers
import dev.glassworks.engine.vitro.cards.WeatherIconView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.dashboardContext
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        haVersion: String? = "2026.12.0",
    ): WeatherCardView {
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", state, mapOf("temperature" to 12.2, "temperature_unit" to "°C", "humidity" to 76) + attributes))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = now,
            haConfig = { JSONObject().apply { haVersion?.let { put("version", it) } } },
        )
        return WeatherCardView(ctx, LovelaceParser.parseCard(JSONObject(config)))
    }

    /**
     * The device run's `m-weather-current-weather-sunny` (324 CSS px at 1.5x, 180 device px tall): GeckoView's boxes for
     * each text, down from the card's top, as the run read them on the emulator (#4004).
     */
    @Test
    @Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
    fun theInfosLinesSitWhereGeckoViewSnapsThem() {
        val card = card(mapOf("temperature" to 14.2, "humidity" to 82, "friendly_name" to "Home"))
        card.measure(View.MeasureSpec.makeMeasureSpec(486, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY))
        card.layout(0, 0, 486, 180)
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        /** The top of the text's own box, as `Range.getClientRects` has it: its ascent over the baseline. */
        fun top(text: String): Int {
            val t = all(card).filterIsInstance<TextView>().first { it.text.toString().trim() == text }
            val (ascent, _) = CssLineBoxSpan.geckoAscentDescent(-t.paint.fontMetrics.ascent, t.paint.fontMetrics.descent, t.textSize)
            return GeckoSnap.topIn(t, card) + t.baseline - ascent
        }
        assertEquals(listOf(54, 54, 96, 97), listOf(top("Sunny"), top("14.2"), top("Home"), top("82%")))
        // A Hebrew state, whose font is taller than the line, is on the same one (#4102).
        val state = all(card).filterIsInstance<TextView>().first { it.text.toString() == "Sunny" }
        state.text = "בהיר"
        card.measure(View.MeasureSpec.makeMeasureSpec(486, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY))
        card.layout(0, 0, 486, 180)
        val (ascent, _) = CssLineBoxSpan.geckoAscentDescent(-state.paint.fontMetrics.ascent, state.paint.fontMetrics.descent, state.textSize)
        assertEquals(54, GeckoSnap.topIn(state, card) + state.drawnBaseline - ascent)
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
        assertTrue(shown.toString(), "14.7\u00A0°C / 9.1\u00A0°C" in shown)
        assertTrue(shown.toString(), shown.none { "0.4" in it })
    }

    /**
     * A 0° high or low shows on every HA release Vitro supports (#2949). HA's own `getWeatherExtrema` dropped a 0° as
     * "none" (`!tempHigh`) until 20261125.x, and 20261028.8 (HA 2026.11.3) took the fix too: Vitro follows the fix on
     * every release, as it does for HA's logic bugs.
     */
    @Test
    fun aZeroDegreeHighOrLowShowsOnEverySupportedRelease() {
        // As todayIsTheCardsNowNotTheDevicesClock: the forecast attribute on the card's own day, with three entries
        // (HA's getLegacyForecast takes a list of more than two).
        val then = System.currentTimeMillis() + 40L * 86_400_000L
        fun today(t: Double, low: Double?) = listOf(
            mapOf("datetime" to iso(0, then), "condition" to "snowy", "temperature" to t, "templow" to low, "precipitation" to 0.4),
            mapOf("datetime" to iso(1, then), "condition" to "rainy", "temperature" to 12.5, "templow" to 8.7, "precipitation" to 6.1),
            mapOf("datetime" to iso(2, then), "condition" to "cloudy", "temperature" to 11.0, "templow" to 7.0, "precipitation" to 0.0),
        )
        for (version in listOf("2026.11.0", "2026.11.3", "2026.12.0")) {
            // A 0° low, and a 0° high with no low (the high is then the low too).
            val low = texts(card(mapOf("forecast" to today(3.0, 0.0), "precipitation_unit" to "mm"), now = { then }, haVersion = version))
            assertTrue("$version: $low", "3\u00A0°C / 0\u00A0°C" in low)
            val high = texts(card(mapOf("forecast" to today(0.0, null), "precipitation_unit" to "mm"), now = { then }, haVersion = version))
            assertTrue("$version: $high", "0\u00A0°C / 0\u00A0°C" in high)
        }
    }

    @Test
    fun extremaCountZeroAndSkipMissingTemperatures() {
        val now = System.currentTimeMillis()
        fun day(n: Int, t: Double?, low: Double?) = ForecastDay(iso(n, now), "sunny", t, low, null, null)
        fun extrema(vararg days: ForecastDay) = WeatherCardView.extrema(days.toList(), now)
        assertEquals(15.0 to 3.0, extrema(day(0, 12.0, 3.0), day(0, 15.0, 5.0), day(1, 30.0, -9.0)))
        assertEquals(12.0 to 7.0, extrema(day(0, 12.0, null), day(0, 7.0, null)))
        // A 0 °C high (or low) is a value.
        assertEquals(0.0 to 4.0, extrema(day(0, 0.0, 4.0)))
        assertEquals(2.0 to 0.0, extrema(day(0, 2.0, 0.0)))
        // An hour without a temperature is skipped, not taken as the high.
        assertEquals(5.0 to -1.0, extrema(day(0, null, null), day(0, 5.0, -1.0)))
        // Below freezing, a missing hour taken as 0 °C would be the high.
        assertEquals(-3.0 to -6.0, extrema(day(0, null, null), day(0, -3.0, -6.0)))
        assertEquals(null to null, extrema(day(1, 12.0, 3.0)))
    }

    @Test
    fun januaryOmitsOnlyTheDefaultLineAlreadyShownInTodaysDailySlot() {
        fun shown(type: String = "daily", day: Int = 0, high: Double? = 0.0, explicit: Boolean = false, version: String = "2027.1.0"): List<String> {
            val config = JSONObject().put("type", "weather-forecast").put("entity", "weather.home").put("forecast_type", type)
            if (explicit) config.put("secondary_info_attribute", "humidity")
            val (card, sub) = cardWithSub(config, haVersion = version)
            // HA accepts a forecast only once there are at least three entries.
            sub.second!!(List(3) { parseFc(isoAt(day + it, 12), "cloudy", high) })
            ShadowLooper.idleMainLooper()
            return texts(card)
        }
        val january = shown()
        assertTrue(january.toString(), "0°" in january && "82%" !in january && january.none { "°C /" in it })
        assertTrue("0\u00A0°C / 0\u00A0°C" in shown(version = "2026.12.0"))
        assertTrue("82%" in shown(day = 1))
        assertTrue("82%" in shown(high = null))
        assertTrue("82%" in shown(explicit = true))
        assertTrue("0\u00A0°C / 0\u00A0°C" in shown(type = "hourly"))
    }

    @Test
    fun januaryComparesTheFirstSlotWithThePanelsDayEvenWhenLabelsFollowTheServer() {
        val savedZone = HaLocale.deviceTimeZone
        val savedServer = HaLocale.serverTimeZone
        val savedLocale = HaLocale.current
        try {
            HaLocale.deviceTimeZone = { TimeZone.getTimeZone("America/Los_Angeles") }
            HaLocale.set(savedLocale.copy(timeZone = "server"), notify = false)
            HaLocale.applyConfig(JSONObject().put("time_zone", "Asia/Tokyo"))
            fun shown(now: String, first: String): List<String> {
                val config = JSONObject("""{"type":"weather-forecast","entity":"weather.home","forecast_type":"daily"}""")
                val (card, sub) = cardWithSub(config, now = { WeatherForecastHelpers.parseIsoMs(now)!! }, haVersion = "2027.1.0")
                sub.second!!(listOf(first, "2027-01-03T15:01:00Z", "2027-01-04T15:01:00Z").map { parseFc(it, "sunny", 14.0, 8.0) })
                ShadowLooper.idleMainLooper()
                return texts(card)
            }
            // Across midnight in Los Angeles, still January 2 in Tokyo. Tomorrow's slot leaves humidity in the header.
            val tomorrow = shown("2027-01-02T07:59:00Z", "2027-01-02T08:01:00Z")
            assertTrue(tomorrow.toString(), "82%" in tomorrow && "14°" in tomorrow)
            // Across midnight in Tokyo, still January 2 in Los Angeles. The first slot already has today's temperatures.
            val today = shown("2027-01-02T14:59:00Z", "2027-01-02T15:01:00Z")
            assertTrue(today.toString(), "14°" in today && "82%" !in today && today.none { "°C /" in it })
        } finally {
            HaLocale.deviceTimeZone = savedZone
            HaLocale.reset()
            savedServer?.let { HaLocale.applyConfig(JSONObject().put("time_zone", it)) }
            HaLocale.set(savedLocale, notify = false)
        }
    }

    @Test
    fun januaryCentersTheUnavailableWarningInTheWholeSlot() {
        val card = card(mapOf("friendly_name" to "Home"), state = "unavailable", haVersion = "2027.1.0")
        ShadowLooper.idleMainLooper()
        measureAndLayout(card, 500, 248)
        val warning = allViews(card).filterIsInstance<TextView>().single { it.parent === card }
        assertEquals(card.height, warning.top + warning.bottom)
        assertFalse(card.background is android.graphics.drawable.InsetDrawable)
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
        assertTrue(shown.toString(), "15.2\u00A0°C / 8.1\u00A0°C" in shown)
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
        fontScale: Float = 1f,
    ): Pair<WeatherCardView, Pair<MutableList<String>, ((List<ForecastDay>) -> Unit)?>> =
        cardWithSub(JSONObject(config), attributes, now, fontScale)

    private fun cardWithSub(
        configJson: JSONObject,
        attributes: Map<String, Any?> = emptyMap(),
        now: () -> Long = { FIXED_NOW },
        fontScale: Float = 1f,
        haVersion: String = "2026.12.0",
        context: Context = activity,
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
            context = context, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true).copy(fontScale = fontScale), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = now,
            haConfig = { JSONObject().put("version", haVersion) },
            subscribeForecast = { _, type, onForecast -> subscribedTypes += type; push = onForecast; {} },
            // January's card hears of a refusal and an empty answer too.
            subscribeWs = { msg, onEvent, _ ->
                if (msg.optString("type") == "weather/subscribe_forecast") {
                    subscribedTypes += msg.getString("forecast_type")
                    push = { days -> onEvent(JSONObject().put("type", msg.getString("forecast_type")).put("forecast", JSONArray(days.map(::json)))) }
                }
                {}
            },
        )
        val card = WeatherCardView(ctx, LovelaceParser.parseCard(configJson))
        return card to (subscribedTypes to push)
    }

    private fun json(day: ForecastDay) = JSONObject().put("datetime", day.datetime).put("condition", day.condition)
        .put("temperature", day.temperature).put("templow", day.templow)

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

    /** 172 CSS px inside its border: 16, a 48 px icon, 12, then 12, 4, 40, 4, 16 and 4 for an hour, and 16. Cut one by one they were 4 px short at 2.625x. */
    private fun anHourlyCardsSizesAddUp() {
        val page = dashboardContext(activity, null)
        val dp = page.resources.displayMetrics.density
        val (card, sub) = cardWithSub(JSONObject("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "hourly"}"""), context = page)
        sub.second!!((13..17).map { parseFc(isoAt(0, it), "sunny", 15.4) })
        ShadowLooper.idleMainLooper()
        val free = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        card.measure(View.MeasureSpec.makeMeasureSpec((324 * dp).roundToInt(), View.MeasureSpec.EXACTLY), free)
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        assertEquals("$dp", (172 * dp).roundToInt() + card.paddingTop + card.paddingBottom, card.height)
        // The hours end where the card's padding starts, and nothing in them is cut.
        val hour = forecastRowOf(card).getChildAt(0) as ViewGroup
        val top = GeckoSnap.topIn(hour, card)
        assertEquals("$dp, an hour's top", card.paddingTop + 76 * dp, top.toFloat(), 1f)
        assertEquals("$dp, an hour's icon", card.paddingTop + 96 * dp, top + hour.getChildAt(1).top.toFloat(), 1f)
        assertEquals("$dp, its temperature", card.paddingTop + 136 * dp, top + hour.getChildAt(2).top.toFloat(), 1f)
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-mdpi") fun anHourlyCardsSizesAddUpAtOne() = anHourlyCardsSizesAddUp()
    @Test @Config(qualifiers = "w1280dp-h800dp-tvdpi") fun anHourlyCardsSizesAddUpAtOneAndAThird() = anHourlyCardsSizesAddUp()
    @Test @Config(qualifiers = "w1280dp-h800dp-hdpi") fun anHourlyCardsSizesAddUpAtOneAndAHalf() = anHourlyCardsSizesAddUp()
    @Test @Config(qualifiers = "w1280dp-h800dp-xhdpi") fun anHourlyCardsSizesAddUpAtTwo() = anHourlyCardsSizesAddUp()
    @Test @Config(qualifiers = "w1280dp-h800dp-420dpi") fun anHourlyCardsSizesAddUpAtTwoAndFiveEighths() = anHourlyCardsSizesAddUp()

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
        assertTrue("expected wind with bearing '12.4 km/h (SSW)', got ${texts(wind)}", "12.4\u00A0km/h (SSW)" in texts(wind))

        val pressure = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "show_forecast": false, "secondary_info_attribute": "pressure", "round_temperature": true}""").first
        ShadowLooper.idleMainLooper()
        assertTrue("pressure not rounded by round_temperature: ${texts(pressure)}", "1,018.2\u00A0hPa" in texts(pressure))

        val dewRounded = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "show_forecast": false, "secondary_info_attribute": "dew_point", "round_temperature": true}""").first
        ShadowLooper.idleMainLooper()
        assertTrue("dew_point rounded by round_temperature: ${texts(dewRounded)}", "8\u00A0°C" in texts(dewRounded))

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
        assertTrue("extrema 14.7/9.1 round to 15 °C / 9 °C: $shown", "15\u00A0°C / 9\u00A0°C" in shown)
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
        assertTrue("extrema use the 2 sliced slots (18 °C / 16 °C), got $shown", "18\u00A0°C / 16\u00A0°C" in shown)
        assertFalse("unsliced tail (25 °C / 5 °C) does not leak into extrema: $shown", "25\u00A0°C / 5\u00A0°C" in shown)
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

    @Test
    fun rtlForecastMirrorsOrderAndMetricRowStaysLtr() {
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val entries = listOf(
            parseFc(isoAt(0, 12), "sunny", 16.0, 9.0, isDaytime = true),
            parseFc(isoAt(0, 21), "clear-night", 10.0, null, isDaytime = false),
            parseFc(isoAt(1, 12), "rainy", 13.0, 7.0, isDaytime = true),
            parseFc(isoAt(1, 21), "cloudy", 8.0, null, isDaytime = false),
        )
        val (card, sub) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "twice_daily"}""")
        val dp = activity.resources.displayMetrics.density
        val root = FrameLayout(activity).apply {
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            addView(card, FrameLayout.LayoutParams((500 * dp).toInt(), (248 * dp).toInt()))
        }
        activity.setContentView(root)
        sub.second!!(entries)
        ShadowLooper.idleMainLooper()
        measureAndLayout(card, 500, 248)

        val row = forecastRowOf(card)
        assertEquals("forecastRow resolves RTL", View.LAYOUT_DIRECTION_RTL, row.layoutDirection)
        assertEquals("two day groups in tall twice_daily", 2, row.childCount)
        val day0 = row.getChildAt(0) as ViewGroup
        val day1 = row.getChildAt(1) as ViewGroup
        assertTrue(
            "RTL SpaceAroundRow places first day (${day0.left}) to the right of second day (${day1.left})",
            day0.left > day1.left,
        )
        assertTrue(
            "within day0 in RTL, Day (${day0.getChildAt(0).left}) is to the right of Night (${day0.getChildAt(1).left})",
            day0.getChildAt(0).left > day0.getChildAt(1).left,
        )

        val metricText = allViews(card).filterIsInstance<TextView>().first { "16\u00A0°C / 9\u00A0°C" in it.text.toString() }
        val metricRow = metricText.parent as View
        assertEquals("HA .attribute has direction: ltr even inside an RTL card", View.LAYOUT_DIRECTION_LTR, metricRow.layoutDirection)
    }

    @Test
    fun fontScaleScalesConditionTemperatureAndForecastCellsWithoutClipping() {
        val entries = listOf(
            parseFc(isoAt(0, 12), "sunny", 16.0, 9.0, isDaytime = true),
            parseFc(isoAt(0, 21), "clear-night", 10.0, null, isDaytime = false),
            parseFc(isoAt(1, 12), "rainy", 13.0, 7.0, isDaytime = true),
        )
        val (card, sub) = cardWithSub(
            """{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "twice_daily"}""",
            fontScale = 1.5f,
        )
        sub.second!!(entries)
        ShadowLooper.idleMainLooper()
        measureAndLayout(card, 500, 320)

        val dp = activity.resources.displayMetrics.density
        val allTv = allViews(card).filterIsInstance<TextView>()
        val condTv = allTv.first { it.text.toString() == "Sunny" }
        val tempTv = allTv.first { it.text.toString().trim() == "14.6" }
        val expectedBigHeight = (28f * 1.2f * dp * 1.5f).toInt()
        assertTrue("condition height (${condTv.layoutParams.height}) scales with fontScale 1.5 (>= $expectedBigHeight)", condTv.layoutParams.height >= expectedBigHeight - 1)
        assertTrue("temp height (${tempTv.layoutParams.height}) scales with fontScale 1.5 (>= $expectedBigHeight)", tempTv.layoutParams.height >= expectedBigHeight - 1)

        val row = forecastRowOf(card)
        val fcTvs = allViews(row).filterIsInstance<TextView>()
        val labelTv = fcTvs.first { it.text.toString() == "Day" }
        val highTv = fcTvs.first { it.text.toString() == "16°" }
        val lowTv = fcTvs.first { it.text.toString() == "9°" }
        assertTrue("forecast label textSize (${labelTv.textSize}) scales at 1.5x (>= ${12f * dp * 1.45f})", labelTv.textSize >= 12f * dp * 1.45f)
        assertTrue("forecast high height (${highTv.measuredHeight}) fits scaled textSize (${highTv.textSize})", highTv.measuredHeight >= highTv.textSize - 1f)
        assertTrue("forecast low height (${lowTv.measuredHeight}) scales at 1.5x (>= ${14f * 1.6f * dp * 1.45f})", lowTv.measuredHeight >= 14f * 1.6f * dp * 1.45f)
    }

    @Test
    fun endedForecastSubscriptionDropsLatePushAndGuardedCatchesCallbackErrors() {
        val store = EntityStore()
        store.putLocal(EntityState("weather.home", "sunny", mapOf("temperature" to 14.6, "temperature_unit" to "°C", "humidity" to 82)))
        val pushes = ArrayList<(List<ForecastDay>) -> Unit>()
        var unsubs = 0
        var boom = false
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            now = { if (boom) throw IllegalStateException("boom") else FIXED_NOW },
            subscribeForecast = { _, _, onForecast -> pushes += onForecast; { unsubs++ } },
        )
        val initial = (0 until 3).map { i -> parseFc(isoAt(i, 12), "sunny", 14.0 + i, 8.0 + i) }
        val stale = (0 until 3).map { i -> parseFc(isoAt(i, 12), "rainy", 29.0 + i, 20.0 + i) }

        // 1. Late push after endSubscriptions (detach) does not mutate the card.
        val detached = WeatherCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "daily"}""")))
        pushes[0](initial)
        ShadowLooper.idleMainLooper()
        assertTrue("initial forecast rendered: ${texts(detached)}", "14°" in texts(detached))

        detached.endSubscriptions()
        assertEquals("unsubscribe invoked on endSubscriptions", 1, unsubs)
        pushes[0](stale)
        ShadowLooper.idleMainLooper()
        assertFalse("stale push after endSubscriptions must not mutate card: ${texts(detached)}", "29°" in texts(detached))
        assertTrue("initial forecast stays intact: ${texts(detached)}", "14°" in texts(detached))

        // 2. An exception inside the forecast callback is caught by guarded("forecast"), switches to the error tile
        // (ending subscriptions), and ignores later pushes. Capture forecastRow before the failure because
        // showErrorTile() removes every view from guardedCard, so inspecting guardedCard alone would always pass.
        val guardedCard = WeatherCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "daily"}""")))
        val detachedRow = forecastRowOf(guardedCard)
        val unsubsBeforeBoom = unsubs
        boom = true
        pushes[1](initial)
        ShadowLooper.idleMainLooper()
        assertEquals("throwing forecast callback flips card to error tile and unsubscribes", unsubsBeforeBoom + 1, unsubs)
        boom = false
        pushes[1](stale)
        ShadowLooper.idleMainLooper()
        assertEquals("stale push after error tile must not populate detached forecastRow", 0, detachedRow.childCount)
        assertFalse("later push after error tile is ignored: ${texts(detachedRow)}", "29°" in texts(detachedRow))
    }

    @Test
    fun forecastDayParseTreatsJsonNullConditionAndDatetimeAsAbsent() {
        val raw = AndroidJson("""{"datetime": null, "condition": null, "temperature": 15.0}""")
        val parsed = ForecastDay.parse(raw)
        assertEquals("JSON null datetime becomes empty string, not \"null\"", "", parsed.datetime)
        assertNull("JSON null condition becomes null, not \"null\"", parsed.condition)
    }

    @Test
    fun formatWindLocalizesStringCardinalsInNonEnglishLocale() {
        val s = EntityState(
            "weather.home", "sunny",
            mapOf("wind_speed" to 12.4, "wind_speed_unit" to "km/h", "wind_bearing" to "E"),
        )
        try {
            dev.glassworks.engine.vitro.data.HaText.install(
                "de",
                mapOf(
                    "ui.card.weather.cardinal_direction.e" to "O",
                    "ui.card.weather.cardinal_direction.ne" to "NO",
                ),
            )
            assertEquals("string bearing E localizes to O", "12.4\u00A0km/h (O)", WeatherForecastHelpers.formatWind(JSONObject(), s, 12.4, "E"))
            assertEquals("string bearing NE localizes to NO", "12.4\u00A0km/h (NO)", WeatherForecastHelpers.formatWind(JSONObject(), s, 12.4, "NE"))
        } finally {
            dev.glassworks.engine.vitro.data.HaText.reset()
        }
    }

    @Test
    fun secondaryInfoFormatsIsoTimestampNoWrapMetricAndNumericStringTemperature() {
        val (card, _) = cardWithSub(
            """{"type": "weather-forecast", "entity": "weather.home", "show_forecast": false, "secondary_info_attribute": "forecast_date", "round_temperature": true}""",
            attributes = mapOf("temperature" to "14.6", "forecast_date" to "2026-11-12"),
        )
        ShadowLooper.idleMainLooper()
        val shown = texts(card)
        assertTrue("numeric string temperature '14.6' rounds to '15': $shown", shown.any { it.trim() == "15" })
        assertTrue("ISO date attribute formatted as localized date (not raw ISO): $shown", shown.any { "November 12, 2026" in it })
        val metricTv = allViews(card).filterIsInstance<TextView>().first { "November 12, 2026" in it.text.toString() }
        assertEquals("metric TextView has maxLines = 1 for white-space: nowrap", 1, metricTv.maxLines)
    }

    @Test
    fun jsonNullForForecastTypeAndSecondaryInfoAttributeMatchesHaStrictChecks() {
        // Guard against Android's JSONObject.optString turning JSON null into the literal string "null" and reading
        // attributes["null"] (unlike JS where stateObj.attributes[null] coerces to attributes["null"]).
        val (nullAttr, _) = cardWithSub(
            AndroidJson("""{"type": "weather-forecast", "entity": "weather.home", "show_forecast": false, "secondary_info_attribute": null}"""),
            attributes = mapOf("null" to "wrong"),
        )
        ShadowLooper.idleMainLooper()
        val attrTexts = texts(nullAttr)
        assertTrue("secondary_info_attribute: null renders Unknown instead of stringifying null: $attrTexts", "Unknown" in attrTexts)
        assertFalse("secondary_info_attribute: null must not leak Android's \"null\" string into attributes: $attrTexts", "wrong" in attrTexts)
        assertFalse("secondary_info_attribute: null does not fall back to humidity: $attrTexts", "82%" in attrTexts)

        // HA weather.ts:693 (`forecast_type === undefined`): JSON null is not undefined, so no subscription and no legacy forecast.
        val legacy3 = (0 until 3).map { i ->
            mapOf("datetime" to isoAt(i, 12), "condition" to "sunny", "temperature" to (14.0 + i), "templow" to (8.0 + i))
        }
        val (nullType, subNullType) = cardWithSub(
            AndroidJson("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": null}"""),
            attributes = mapOf("forecast" to legacy3),
        )
        ShadowLooper.idleMainLooper()
        assertTrue("forecast_type: null does not subscribe (not even to \"null\"): ${subNullType.first}", subNullType.first.isEmpty())
        val box = allViews(nullType).filterIsInstance<HorizontalScrollView>().single().parent as View
        assertEquals("forecast_type: null hides legacy forecast (HA === undefined is false for null)", View.GONE, box.visibility)
    }

    @Test
    fun unroundedForecastTemperatureKeepsUpToThreeDecimalsLikeIntl() {
        // #1669: when round_temperature is false, HA leaves maximumFractionDigits undefined (Intl default: 3).
        assertEquals("21.125", WeatherForecastHelpers.formatTemperatureNumber(21.125, roundTemperature = false))
        assertEquals("21", WeatherForecastHelpers.formatTemperatureNumber(21.125, roundTemperature = true))
        val (card, sub) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "daily", "round_temperature": false}""")
        sub.second!!(
            listOf(
                parseFc(isoAt(0, 12), "sunny", 21.125, 10.375),
                parseFc(isoAt(1, 12), "cloudy", 19.5, 9.0),
                parseFc(isoAt(2, 12), "rainy", 18.0, 8.0),
            ),
        )
        ShadowLooper.idleMainLooper()
        val shown = texts(card)
        assertTrue("expected 21.125° in $shown", "21.125°" in shown)
        assertTrue("expected 10.375° in $shown", "10.375°" in shown)
    }

    @Test
    fun dayKeysAndTodayExtremaUseDeviceTimeZoneWhileLabelsUseProfileZone() {
        // #1669: HA computes today's extrema and twice_daily day keys in the browser's zone (deviceTimeZone),
        // while date/time labels follow HaLocale.timeZone() (server zone when profile time_zone is "server").
        val savedDevTz = dev.glassworks.engine.vitro.data.HaLocale.deviceTimeZone
        val savedLocale = dev.glassworks.engine.vitro.data.HaLocale.current
        try {
            dev.glassworks.engine.vitro.data.HaLocale.deviceTimeZone = { TimeZone.getTimeZone("UTC") }
            dev.glassworks.engine.vitro.data.HaLocale.set(
                dev.glassworks.engine.vitro.data.FrontendLocale(timeZone = "server"),
                notify = false,
            )
            dev.glassworks.engine.vitro.data.HaLocale.applyConfig(JSONObject().put("time_zone", "Asia/Tokyo"))
            // 2026-11-12T22:00:00Z = Nov 12 in UTC (device), Nov 13 07:00 in Asia/Tokyo (server).
            val nowMs = WeatherForecastHelpers.parseIsoMs("2026-11-12T22:00:00Z")!!
            val items = listOf(
                parseFc("2026-11-12T23:00:00Z", "sunny", 20.0, 10.0), // Nov 12 UTC (today), Nov 13 Tokyo
                parseFc("2026-11-13T01:00:00Z", "cloudy", 30.0, 5.0), // Nov 13 UTC (tomorrow), Nov 13 Tokyo
            )
            val (high, low) = WeatherForecastHelpers.extrema(items, nowMs, roundTemperature = false)
            assertEquals("today's high uses device zone (UTC Nov 12 only)", 20.0, high!!, 0.0)
            assertEquals("today's low uses device zone (UTC Nov 12 only)", 10.0, low!!, 0.0)
            val groups = WeatherForecastHelpers.groupForecastByDay(items)
            assertEquals("UTC Nov 12 and Nov 13 are two day groups in device zone", 2, groups.size)
            // Labels still use server time zone (Asia/Tokyo -> Fri for 2026-11-12T23:00:00Z = Nov 13 08:00 JST).
            assertEquals("Fri", WeatherForecastHelpers.forecastDayLabel(WeatherForecastHelpers.parseIsoMs("2026-11-12T23:00:00Z")!!))
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.deviceTimeZone = savedDevTz
            dev.glassworks.engine.vitro.data.HaLocale.reset()
            dev.glassworks.engine.vitro.data.HaLocale.set(savedLocale, notify = false)
        }
    }

    @Test
    fun forecastSlotsZeroStringAndNegativeMatchJsSliceAndHideCurrentConditions() {
        // #1669: HA uses forecastData.forecast.slice(0, forecast_slots ?? 5).
        val days = (0 until 5).map { i -> parseFc(isoAt(i, 12), "sunny", 10.0 + i, 5.0 + i) }

        // 0: empty forecast row, still hides current conditions when show_current: false.
        val (card0, sub0) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "daily", "forecast_slots": 0, "show_current": false}""")
        sub0.second!!(days)
        ShadowLooper.idleMainLooper()
        measureAndLayout(card0, 500, 184)
        assertEquals("forecast_slots: 0 draws 0 cells", 0, forecastRowOf(card0).childCount)
        assertEquals("forecast_slots: 0 keeps forecastBox visible", View.VISIBLE, (allViews(card0).filterIsInstance<HorizontalScrollView>().single().parent as View).visibility)
        assertFalse("forecast_slots: 0 still hides current conditions when show_current: false", "Sunny" in texts(card0))

        // Non-numeric string: ToIntegerOrInfinity(NaN) == 0 -> empty forecast row, still hides current conditions.
        val (cardStr, subStr) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "daily", "forecast_slots": "abc", "show_current": false}""")
        subStr.second!!(days)
        ShadowLooper.idleMainLooper()
        measureAndLayout(cardStr, 500, 184)
        assertEquals("forecast_slots: \"abc\" draws 0 cells", 0, forecastRowOf(cardStr).childCount)
        assertFalse("forecast_slots: \"abc\" still hides current conditions when show_current: false", "Sunny" in texts(cardStr))

        // Negative: JS slice(0, -2) keeps all but the last 2 entries (5 - 2 = 3).
        val (cardNeg, subNeg) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "daily", "forecast_slots": -2}""")
        subNeg.second!!(days)
        ShadowLooper.idleMainLooper()
        measureAndLayout(cardNeg, 500, 248)
        assertEquals("forecast_slots: -2 shows all but last 2 entries", 3, forecastRowOf(cardNeg).childCount)
        assertTrue("first entry present", "10°" in texts(cardNeg))
        assertTrue("third entry present", "12°" in texts(cardNeg))
        assertFalse("dropped fourth entry absent", "13°" in texts(cardNeg))
    }

    @Test
    fun explicitJsonNullIsDaytimeRendersNightIconWhileAbsentRendersDayIcon() {
        // #1669: hui-weather-forecast-card.ts:681 `!(item.is_daytime || item.is_daytime === undefined)`:
        // explicit JSON null is falsy and not undefined -> night (moon) icon; absent -> day (sun) icon.
        val explicitNull = ForecastDay.parse(AndroidJson("""{"datetime": "${isoAt(0, 12)}", "condition": "clear-night", "temperature": 15.0, "is_daytime": null}"""))
        val absent = ForecastDay.parse(AndroidJson("""{"datetime": "${isoAt(1, 12)}", "condition": "sunny", "temperature": 20.0}"""))
        val explicitTrue = ForecastDay.parse(AndroidJson("""{"datetime": "${isoAt(2, 12)}", "condition": "sunny", "temperature": 21.0, "is_daytime": true}"""))
        val explicitFalse = ForecastDay.parse(AndroidJson("""{"datetime": "${isoAt(3, 12)}", "condition": "partlycloudy", "temperature": 12.0, "is_daytime": false}"""))

        val (card, sub) = cardWithSub("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "twice_daily"}""")
        sub.second!!(listOf(explicitNull, absent, explicitTrue, explicitFalse))
        ShadowLooper.idleMainLooper()
        measureAndLayout(card, 600, 248)
        val icons = allViews(forecastRowOf(card)).filterIsInstance<WeatherIconView>()
        assertEquals(4, icons.size)
        assertTrue("explicit is_daytime: null renders night icon", icons[0].isNight)
        assertFalse("absent is_daytime renders day icon", icons[1].isNight)
        assertFalse("is_daytime: true renders day icon", icons[2].isNight)
        assertTrue("is_daytime: false renders night icon", icons[3].isNight)
    }

    @Test
    fun weatherCardRefreshesExtremaAcrossMidnightAndWhenUnpausedAfterMidnight() {
        val savedZone = HaLocale.deviceTimeZone
        HaLocale.deviceTimeZone = { java.util.TimeZone.getTimeZone("UTC") }
        try {
            // 2026-11-12T23:59:00Z -> 60 s before midnight UTC.
            var now = WeatherForecastHelpers.parseIsoMs("2026-11-12T23:59:00Z")!!
            val config = AndroidJson("""{"type":"weather-forecast","entity":"weather.home","forecast_type":"daily"}""")
            val (card, sub) = cardWithSub(config, now = { now })
            val host = android.widget.FrameLayout(activity).apply { addView(card) }
            activity.setContentView(host)
            sub.second!!(listOf(
                parseFc("2026-11-12T12:00:00Z", "sunny", 15.0, 8.0),
                parseFc("2026-11-13T12:00:00Z", "rainy", 11.0, 4.0),
                parseFc("2026-11-14T12:00:00Z", "cloudy", 19.0, 9.0),
            ))
            ShadowLooper.idleMainLooper()
            assertTrue("shows Nov 12 extrema before midnight: ${texts(card)}", texts(card).any { "15" in it && "8" in it })

            // Cross midnight into Nov 13 while visible: midnight timer fires and drops stale Nov 12 extrema for humidity.
            now += 61_000L
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(61))
            assertTrue("drops stale Nov 12 extrema after midnight: ${texts(card)}", "82%" in texts(card) && texts(card).none { " / " in it })

            // Deliver forecast starting on Nov 14 while still Nov 13, then pause across Nov 14 midnight.
            sub.second!!(listOf(
                parseFc("2026-11-14T12:00:00Z", "cloudy", 19.0, 9.0),
                parseFc("2026-11-15T12:00:00Z", "sunny", 20.0, 10.0),
                parseFc("2026-11-16T12:00:00Z", "rainy", 17.0, 7.0),
            ))
            ShadowLooper.idleMainLooper()
            assertTrue("still humidity on Nov 13", "82%" in texts(card))
            card.setViewHidden(true)
            now = WeatherForecastHelpers.parseIsoMs("2026-11-14T00:05:00Z")!!
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofHours(25))
            assertTrue("did not update while paused", "82%" in texts(card))

            card.setViewHidden(false)
            assertTrue("catches up immediately to Nov 14 extrema on unpause: ${texts(card)}", texts(card).any { "19" in it && "9" in it })
        } finally {
            HaLocale.deviceTimeZone = savedZone
        }
    }

    private companion object {
        // 2026-11-12 10:08 local-ish fixed instant.
        const val FIXED_NOW = 1_794_499_680_000L
    }
}
