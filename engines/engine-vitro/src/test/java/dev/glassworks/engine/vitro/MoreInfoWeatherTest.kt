/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoWeatherView
import dev.glassworks.engine.vitro.cards.WeatherIconView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.text.SimpleDateFormat
import java.time.Duration
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

/** More Info of a weather entity (`more-info-weather`): its rows, its high and low, its forecast types and their subscriptions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoWeatherTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val subscribed = ArrayList<String>()

    private fun sheet(
        features: Int,
        vararg attrs: Pair<String, Any?>,
        days: List<ForecastDay>? = listOf(ForecastDay("2026-12-04T23:00:00+00:00", "sunny", 24.0, 13.0, 0.0, null)),
        fontScale: Float = 1f,
    ): MoreInfoSheet {
        store.putLocal(EntityState(ID, "sunny", mapOf("friendly_name" to "Home", "supported_features" to features,
            "temperature" to 21.5, "temperature_unit" to "°C", "pressure_unit" to "hPa", "wind_speed_unit" to "km/h", "visibility_unit" to "km") + attrs))
        return openSheet(days, fontScale)
    }

    private fun openSheet(days: List<ForecastDay>?, fontScale: Float = 1f): MoreInfoSheet {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true).copy(fontScale = fontScale), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { JSONObject().put("version", "2026.12.0").put("unit_system", JSONObject().put("temperature", "°C").put("length", "km")) },
            subscribeForecast = { id, type, on ->
                subscribed += "$id $type"
                if (days != null) on(days)
                ({ subscribed += "unsubscribed $type" })
            },
        )
        val sheet = MoreInfoSheet(ctx) {}
        activity.setContentView(sheet)
        sheet.show(ID)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return sheet
    }

    private fun layoutWeather(v: MoreInfoWeatherView, widthCss: Float = 532f) {
        val dp = activity.resources.displayMetrics.density
        val w = (widthCss * dp).roundToInt()
        v.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    private fun hourlyForecast(count: Int = 10): List<ForecastDay> {
        val tz = HaLocale.deviceTimeZone()
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply { timeZone = tz }
        val cal = Calendar.getInstance(tz).apply {
            set(2026, Calendar.NOVEMBER, 12, 11, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return (0 until count).map { i ->
            val iso = fmt.format(cal.time)
            cal.add(Calendar.HOUR_OF_DAY, 1)
            ForecastDay(iso, "sunny", 20.5 - i * 0.6, null, 0.0, null)
        }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun MoreInfoSheet.view() = all(this).filterIsInstance<MoreInfoWeatherView>().single()

    @Test
    fun theAttributesTheEntityReportsHaveARowEach() {
        val v = sheet(1, "pressure" to 1013.2, "humidity" to 52, "wind_speed" to 14.4, "wind_bearing" to 225, "visibility" to 10).view()
        assertEquals(listOf("Air pressure = 1,013.2\u00A0hPa", "Humidity = 52%", "Wind speed = 14.4\u00A0km/h (SW)", "Visibility = 10\u00A0km"), v.rowsText())
        assertEquals("21.5 °C", v.temperatureText)
    }

    @Test
    fun aDailyForecastAloneHasNoTabsAndOneSubscription() {
        val v = sheet(1).view()
        assertEquals(0, v.tabCount)
        assertEquals(listOf("$ID daily"), subscribed)
    }

    @Test
    fun theTabsSwitchTheSubscription() {
        val v = sheet(1 or 2).view()
        assertEquals(2, v.tabCount)
        assertEquals("daily", v.shownType)
        v.selectTab(1)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("hourly", v.shownType)
        assertEquals(listOf("$ID daily", "unsubscribed daily", "$ID hourly"), subscribed)
    }

    @Test
    fun theCompassPointsAreHas() {
        assertEquals("N", MoreInfoWeatherView.cardinal(0))
        assertEquals("N", MoreInfoWeatherView.cardinal(354))
        assertEquals("NNE", MoreInfoWeatherView.cardinal(11.25))
        assertEquals("SW", MoreInfoWeatherView.cardinal(225))
        assertEquals("SW", MoreInfoWeatherView.cardinal("230.9"))
        assertEquals("Variable", MoreInfoWeatherView.cardinal("Variable"))
        assertEquals(listOf("daily", "twice_daily", "hourly"), MoreInfoWeatherView.supportedForecasts(EntityState(ID, "sunny", mapOf("supported_features" to 7))))
    }

    /**
     * The high and low stand on a 14 px line, shorter than their letters (`line-height: 1`), which stand past it on both
     * sides and don't push it down (#4409): their middle is the line's, under the temperature's 33.6 px line or in its place.
     */
    @Test
    @Config(qualifiers = "hdpi")
    fun theHighAndLowArentPushedDownByTheirLetters() {
        fun texts(s: MoreInfoSheet): Triple<TextView, TextView, TextView?> {
            val v = s.view().also(::layoutWeather)
            assertEquals("24\u00A0°C / 13\u00A0°C", v.secondaryText)
            val texts = all(v).filterIsInstance<TextView>()
            val line = texts.single { it.text.toString() == v.secondaryText }
            val state = texts.single { it.text.toString() == "Sunny" }
            return Triple(line, state, texts.singleOrNull { it.text.toString().trim() == "21.5" && it.visibility == View.VISIBLE })
        }
        // From middle to middle: a view may be taller than its line.
        fun middle(s: MoreInfoSheet): Float = texts(s).let { (line, state) -> (line.top + line.bottom - state.top - state.bottom) / 2f }
        val dp = activity.resources.displayMetrics.density
        val today = listOf(ForecastDay(SimpleDateFormat("yyyy-MM-dd'T'12:00:00XXX", Locale.US).apply { timeZone = HaLocale.deviceTimeZone() }.format(System.currentTimeMillis()), "sunny", 24.0, 13.0, 0.0, null))
        assertEquals((33.6f / 2 + 7f) * dp, middle(sheet(1, days = today)), 1f)
        assertEquals((7f - 33.6f / 2) * dp, middle(sheet(1, "temperature" to null, days = today)), 1f)
        // A larger font: its line, as tall as the font, starts where the temperature's ends, so their letters don't meet.
        val (line, state, temperature) = texts(sheet(1, days = today, fontScale = 1.5f))
        assertEquals(1.5f * 14f * dp, line.textSize, 0.1f)
        assertEquals(temperature!!.bottom + line.textSize / 2, (line.top + line.bottom) / 2f, 1f)
        assertEquals("both columns start together", state.top, temperature.top)
        assertEquals((1.5f * 14f * dp - state.height) / 2, middle(sheet(1, "temperature" to null, days = today, fontScale = 1.5f)), 1f)
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun tabsHeightMatchesWaTabPaddingAndNormalLineBox() {
        val v = sheet(1 or 2).view()
        layoutWeather(v)
        val daily = all(v).filterIsInstance<TextView>().single { it.text.toString() == "Daily" }
        val tabs = daily.parent as View
        val dp = activity.resources.displayMetrics.density
        val fm = daily.paint.fontMetrics
        val line = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, daily.textSize)[0].toInt()
        val expected = line + (14f * dp).roundToInt() * 2 + (2f * dp).roundToInt()
        assertEquals("ha-tab-group height should match 1em top/bottom padding + normal line box + 2px track", expected, tabs.measuredHeight)
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun hourlyTimeLabelsWrapBetweenTimeAndMeridiem() {
        val prev = HaLocale.current
        HaLocale.set(FrontendLocale(language = "en", timeFormat = "12"), notify = false)
        try {
            val v = sheet(2, days = hourlyForecast()).view()
            layoutWeather(v)
            val onePm = all(v).filterIsInstance<TextView>().single { it.text.toString() == "1:00 PM" }
            val layout = onePm.layout
            assertEquals("1:00 PM should wrap onto two lines in a 40px hourly column", 2, layout.lineCount)
            val line0 = onePm.text.subSequence(layout.getLineStart(0), layout.getLineEnd(0)).toString().trim()
            val line1 = onePm.text.subSequence(layout.getLineStart(1), layout.getLineEnd(1)).toString().trim()
            assertEquals("1:00", line0)
            assertEquals("PM", line1)
        } finally {
            HaLocale.set(prev, notify = false)
        }
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun hourlyWrappedTimeLabelsApplyNormalLineBoxPerLine() {
        val prev = HaLocale.current
        HaLocale.set(FrontendLocale(language = "en", timeFormat = "12"), notify = false)
        try {
            val v = sheet(2, days = hourlyForecast()).view()
            layoutWeather(v)
            val elevenAm = all(v).filterIsInstance<TextView>().single { it.text.toString() == "11:00 AM" }
            val fm = elevenAm.paint.fontMetrics
            val line = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, elevenAm.textSize)[0].toInt()
            assertEquals(2, elevenAm.layout.lineCount)
            assertEquals("Two-line hourly label should stack two Gecko normal line boxes", line * 2, elevenAm.measuredHeight)
        } finally {
            HaLocale.set(prev, notify = false)
        }
    }

    @Test
    fun forecastDayHeaderUsesRegularWeightWhenThemeLeavesSemiBoldUnset() {
        val prev = HaLocale.current
        HaLocale.set(FrontendLocale(language = "en", timeFormat = "12"), notify = false)
        try {
            val hourly = sheet(2, days = hourlyForecast(2)).view()
            val hourlyHeader = all(hourly).filterIsInstance<TextView>().single { it.text.toString() == "Thu" }
            assertEquals("HA 20261125.1 leaves --ha-font-weight-semi-bold undefined, falling back to 400", 400, hourlyHeader.typeface.weight)

            val twiceDaily = sheet(
                4,
                days = listOf(
                    ForecastDay("2026-11-12T12:00:00+00:00", "sunny", 19.0, null, 0.0, null, isDaytime = true),
                    ForecastDay("2026-11-13T12:00:00+00:00", "cloudy", 17.0, null, 0.0, null, isDaytime = true),
                ),
            ).view()
            val headers = all(twiceDaily).filterIsInstance<TextView>().filter { it.text.toString() in setOf("Thu", "Fri") }
            assertTrue("Expected twice-daily weekday headers", headers.isNotEmpty())
            headers.forEach { assertEquals(400, it.typeface.weight) }
        } finally {
            HaLocale.set(prev, notify = false)
        }
    }

    @Test
    fun legacyForecastAttributeFromEntityStoreDrivesFallbackAndRowsWhileSubscriptionIsPending() {
        val prev = HaLocale.current
        HaLocale.set(FrontendLocale(language = "en"), notify = false)
        try {
            val todayIso = SimpleDateFormat("yyyy-MM-dd'T'12:00:00XXX", Locale.US).format(Calendar.getInstance().time)
            // Real HA state JSON arrives via EntityStore.applyStatesArray, which unwraps JSONArrays into Kotlin Lists of Maps.
            store.applyStatesArray(
                JSONArray(
                    """
                    [{
                        "entity_id": "$ID",
                        "state": "partlycloudy",
                        "attributes": {
                            "friendly_name": "Home",
                            "supported_features": 1,
                            "temperature": 21.5,
                            "temperature_unit": "°C",
                            "precipitation_unit": "mm",
                            "forecast": [
                                {"datetime": "$todayIso", "condition": "sunny", "temperature": 24.0, "templow": 13.0, "precipitation": 0.0}
                            ]
                        }
                    }]
                    """.trimIndent(),
                ),
            )
            // Pending subscription (callback not yet delivered): must fall back to the stored legacy forecast attribute.
            val pending = openSheet(days = null).view()
            assertEquals("24\u00A0°C / 13\u00A0°C", pending.secondaryText)
            val texts = all(pending).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue("Expected legacy forecast high in forecast row, got $texts", "24°" in texts)
            assertTrue("Expected legacy forecast low in forecast row, got $texts", "13°" in texts)

            // Older integration with supported_features = 0 and precipitation-only forecast entry.
            store.applyStatesArray(
                JSONArray(
                    """
                    [{
                        "entity_id": "$ID",
                        "state": "rainy",
                        "attributes": {
                            "friendly_name": "Home",
                            "supported_features": 0,
                            "temperature": 16.0,
                            "temperature_unit": "°C",
                            "precipitation_unit": "mm",
                            "forecast": [
                                {"datetime": "$todayIso", "condition": "rainy", "precipitation": 3.4}
                            ]
                        }
                    }]
                    """.trimIndent(),
                ),
            )
            val precip = openSheet(days = null).view()
            assertEquals("3.4\u00A0mm", precip.secondaryText)
        } finally {
            HaLocale.set(prev, notify = false)
        }
    }

    @Test
    fun twiceDailyJsonForecastParsesIsDaytimeAndDrawsNightLabelAndIcon() {
        val prev = HaLocale.current
        HaLocale.set(FrontendLocale(language = "en"), notify = false)
        try {
            val parsed = ForecastDay.parseList(
                JSONArray(
                    """
                    [
                        {"datetime": "2026-11-12T12:00:00+00:00", "condition": "partlycloudy", "temperature": 19.0, "is_daytime": true},
                        {"datetime": "2026-11-12T22:00:00+00:00", "condition": "partlycloudy", "temperature": 11.0, "templow": 7.0, "is_daytime": false}
                    ]
                    """.trimIndent(),
                ),
            )
            assertEquals(2, parsed.size)
            assertEquals(true, parsed[0].isDaytime)
            assertEquals(false, parsed[1].isDaytime)

            val v = sheet(4, days = parsed).view()
            val labels = all(v).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue("Expected Day label, got $labels", "Day" in labels)
            assertTrue("Expected Night label, got $labels", "Night" in labels)

            // First WeatherIconView is the header icon; the next two are the Day and Night forecast entries.
            val forecastIcons = all(v).filterIsInstance<WeatherIconView>().drop(1)
            assertEquals(2, forecastIcons.size)
            assertEquals("partlycloudy", forecastIcons[0].currentCondition)
            assertFalse("Daytime twice-daily icon should not be night", forecastIcons[0].isNight)
            assertEquals("partlycloudy", forecastIcons[1].currentCondition)
            assertTrue("Nighttime twice-daily icon should be night", forecastIcons[1].isNight)
        } finally {
            HaLocale.set(prev, notify = false)
        }
    }

    @Test
    fun reattachRestoresForecastSubscriptionTimeTickerAndLoadingState() {
        val prev = HaLocale.current
        HaLocale.set(FrontendLocale(language = "en"), notify = false)
        try {
            var nowMs = 1_700_000_000_000L
            val lastChangedSec = (nowMs - 5 * 60_000L) / 1000.0
            val todayIso = SimpleDateFormat("yyyy-MM-dd'T'12:00:00XXX", Locale.US).format(Calendar.getInstance().time)
            val entity = EntityState(
                ID,
                "sunny",
                mapOf("friendly_name" to "Home", "supported_features" to 1, "temperature" to 21.5, "temperature_unit" to "°C"),
                lastChanged = lastChangedSec,
                lastUpdated = lastChangedSec,
            )
            val callbacks = ArrayList<(List<ForecastDay>) -> Unit>()
            val ctx = VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = store,
                theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
                navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
                haConfig = { JSONObject().put("version", "2026.12.0").put("unit_system", JSONObject().put("temperature", "°C").put("length", "km")) },
                now = { nowMs },
                subscribeForecast = { id, type, on ->
                    subscribed += "$id $type"
                    callbacks += on
                    ({ subscribed += "unsubscribed $type" })
                },
            )
            // Plain FrameLayout (no MoreInfoSheet clockTick) so only MoreInfoWeatherView's own 60 s ticker can update timeAgo.
            val host = FrameLayout(activity)
            activity.setContentView(host)
            val v = MoreInfoWeatherView(ctx, ID)
            host.addView(v)
            v.update(entity)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            assertEquals(listOf("$ID daily"), subscribed)
            assertTrue("Expected initial relative time", all(v).filterIsInstance<TextView>().any { it.text.toString() == "5 minutes ago" })

            // Deliver a forecast before detaching so we can verify detach doesn't flash a spinner and reattach clears stale rows.
            callbacks.last().invoke(listOf(ForecastDay(todayIso, "sunny", 24.0, 13.0, 0.0, null)))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue("Expected delivered forecast row", "24°" in all(v).filterIsInstance<TextView>().map { it.text.toString() })
            assertTrue("Delivered forecast should clear spinner", all(v).filterIsInstance<HaSpinner>().isEmpty())

            // Detach: unsubscribes without flashing a spinner on dismiss/detach.
            host.removeView(v)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(listOf("$ID daily", "unsubscribed daily"), subscribed)
            assertTrue("Detach/release should not flash a loading spinner", all(v).filterIsInstance<HaSpinner>().isEmpty())

            // Idle 60 s while detached: neither the time ticker nor a forecast subscription may fire.
            nowMs += 60_000L
            shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(60))
            assertTrue("Detached view must not tick relative time", all(v).filterIsInstance<TextView>().any { it.text.toString() == "5 minutes ago" })
            assertEquals("Detached view must not resubscribe", listOf("$ID daily", "unsubscribed daily"), subscribed)

            // Advance the clock further and reattach without a new entity update:
            // must resubscribe, refresh timeAgo immediately, and replace stale forecast rows with the loading spinner.
            nowMs += 2 * 60_000L
            host.addView(v)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals("Reattach should restore the forecast subscription", listOf("$ID daily", "unsubscribed daily", "$ID daily"), subscribed)
            assertTrue("Reattach should refresh relative time immediately", all(v).filterIsInstance<TextView>().any { it.text.toString() == "8 minutes ago" })
            val textsOnReattach = all(v).filterIsInstance<TextView>().map { it.text.toString() }
            assertFalse("Reattach must clear stale forecast rows while resubscribing, got $textsOnReattach", "24°" in textsOnReattach)
            assertEquals("Reattach should show loading spinner until new forecast arrives", 1, all(v).filterIsInstance<HaSpinner>().size)

            // MoreInfoWeatherView's own 60 s ticker must be running again after reattach.
            nowMs += 60_000L
            shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(60))
            assertTrue("View's own 60 s time ticker should update after reattach", all(v).filterIsInstance<TextView>().any { it.text.toString() == "9 minutes ago" })
        } finally {
            HaLocale.set(prev, notify = false)
        }
    }

    /** #1826: the relative time's minute tick runs on the card's guarded handler: one that throws is contained. */
    @Test
    fun aMinuteTickThatThrowsIsContained() {
        var boom = false
        val contained = ArrayList<String>()
        VitroFailures.listener = { where, _, _ -> contained += where }
        try {
            val ctx = VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = store,
                theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
                navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
                now = { if (boom) throw IllegalStateException("clock boom") else 1_700_000_000_000L },
                subscribeForecast = { _, _, _ -> {} },
            )
            val host = FrameLayout(activity)
            activity.setContentView(host)
            val v = MoreInfoWeatherView(ctx, ID)
            host.addView(v)
            v.update(EntityState(ID, "sunny", mapOf("friendly_name" to "Home", "supported_features" to 1), lastChanged = 1_699_999_700.0, lastUpdated = 1_699_999_700.0))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            boom = true
            shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
            assertEquals(listOf("update"), contained)
        } finally {
            VitroFailures.listener = null
        }
    }

    @Test
    fun detachedWeatherViewDoesNotLeakForecastSubscriptionOnStoreUpdateOrClockTick() {
        val prev = HaLocale.current
        HaLocale.set(FrontendLocale(language = "en"), notify = false)
        try {
            var nowMs = 1_700_000_000_000L
            val initial = EntityState(
                ID,
                "sunny",
                mapOf("friendly_name" to "Home", "supported_features" to 1, "temperature" to 21.5, "temperature_unit" to "°C"),
                lastChanged = (nowMs - 5 * 60_000L) / 1000.0,
            )
            store.putLocal(initial)
            val ctx = VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = store,
                theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
                navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
                haConfig = { JSONObject().put("version", "2026.12.0").put("unit_system", JSONObject().put("temperature", "°C").put("length", "km")) },
                now = { nowMs },
                subscribeForecast = { id, type, _ ->
                    subscribed += "$id $type"
                    ({ subscribed += "unsubscribed $type" })
                },
            )

            // Leak 1: a store update already queued on ctx.main runs after MoreInfoSheet detaches (without dismissed=true).
            val sheet1 = MoreInfoSheet(ctx) {}
            activity.setContentView(sheet1)
            sheet1.show(ID)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(listOf("$ID daily"), subscribed)

            // Queue a store update onto ctx.main, detach the sheet before the posted update drains, then drain the looper.
            store.putLocal(initial.copy(state = "cloudy", attributes = initial.attributes + ("temperature" to 19.0)))
            (sheet1.parent as ViewGroup).removeView(sheet1)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(
                "Queued store update after sheet detach must not open a new forecast subscription",
                listOf("$ID daily", "unsubscribed daily"),
                subscribed,
            )

            // Leak 2: MoreInfoSheet's 30 s clockTick calls update() while MoreInfoWeatherView itself is detached.
            subscribed.clear()
            val sheet2 = MoreInfoSheet(ctx) {}
            activity.setContentView(sheet2)
            sheet2.show(ID)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(listOf("$ID daily"), subscribed)

            val v2 = sheet2.view()
            (v2.parent as ViewGroup).removeView(v2)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(listOf("$ID daily", "unsubscribed daily"), subscribed)

            nowMs += 30_000L
            shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
            assertEquals(
                "Sheet clockTick while weather view is detached must not open a new forecast subscription",
                listOf("$ID daily", "unsubscribed daily"),
                subscribed,
            )
        } finally {
            HaLocale.set(prev, notify = false)
        }
    }

    @Test
    fun staleForecastCallbackFromEarlierSubscriptionDoesNotOverwriteCurrentForecast() {
        val prev = HaLocale.current
        HaLocale.set(FrontendLocale(language = "en"), notify = false)
        try {
            val todayIso = SimpleDateFormat("yyyy-MM-dd'T'12:00:00XXX", Locale.US).format(Calendar.getInstance().time)
            store.putLocal(
                EntityState(
                    ID,
                    "sunny",
                    mapOf("friendly_name" to "Home", "supported_features" to (1 or 2), "temperature" to 21.5, "temperature_unit" to "°C"),
                ),
            )
            val callbacks = ArrayList<Pair<String, (List<ForecastDay>) -> Unit>>()
            val ctx = VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = store,
                theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
                navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
                haConfig = { JSONObject().put("version", "2026.12.0").put("unit_system", JSONObject().put("temperature", "°C").put("length", "km")) },
                subscribeForecast = { _, type, on ->
                    callbacks += type to on
                    ({})
                },
            )
            val sheet = MoreInfoSheet(ctx) {}
            activity.setContentView(sheet)
            sheet.show(ID)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            val v = sheet.view()
            // Switch daily (#0) -> hourly (#1) -> daily (#2), so #0 and #2 share the same "$ID-daily" target.
            v.selectTab(1)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            v.selectTab(0)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(listOf("daily", "hourly", "daily"), callbacks.map { it.first })

            // Current daily subscription (#2) delivers fresh forecast.
            callbacks[2].second(listOf(ForecastDay(todayIso, "sunny", 25.0, 15.0, 0.0, null)))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals("25\u00A0°C / 15\u00A0°C", v.secondaryText)
            assertTrue("25°" in all(v).filterIsInstance<TextView>().map { it.text.toString() })

            // Delayed stale callbacks from earlier daily (#0) and hourly (#1) subscriptions must be ignored.
            callbacks[0].second(listOf(ForecastDay(todayIso, "rainy", 9.0, 1.0, 5.0, null)))
            callbacks[1].second(listOf(ForecastDay(todayIso, "cloudy", 7.0, null, 2.0, null)))
            shadowOf(android.os.Looper.getMainLooper()).idle()

            assertEquals("Stale daily callback must not overwrite current daily forecast", "25\u00A0°C / 15\u00A0°C", v.secondaryText)
            val texts = all(v).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue("Fresh forecast temperature should remain shown, got $texts", "25°" in texts)
            assertFalse("Stale forecast temperature should not overwrite current forecast, got $texts", "9°" in texts)
        } finally {
            HaLocale.set(prev, notify = false)
        }
    }

    @Test
    fun pendingHourlyAndTwiceDailySubscriptionsDoNotFallBackToLegacyDailyForecast() {
        val prev = HaLocale.current
        HaLocale.set(FrontendLocale(language = "en"), notify = false)
        try {
            val todayIso = SimpleDateFormat("yyyy-MM-dd'T'12:00:00XXX", Locale.US).format(Calendar.getInstance().time)
            store.applyStatesArray(
                JSONArray(
                    """
                    [{
                        "entity_id": "$ID",
                        "state": "partlycloudy",
                        "attributes": {
                            "friendly_name": "Home",
                            "supported_features": 7,
                            "temperature": 21.5,
                            "temperature_unit": "°C",
                            "humidity": 48,
                            "forecast": [
                                {"datetime": "$todayIso", "condition": "sunny", "temperature": 24.0, "templow": 13.0, "precipitation": 0.0}
                            ]
                        }
                    }]
                    """.trimIndent(),
                ),
            )
            val callbacks = ArrayList<Pair<String, (List<ForecastDay>) -> Unit>>()
            val ctx = VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = store,
                theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
                navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
                haConfig = { JSONObject().put("version", "2026.12.0").put("unit_system", JSONObject().put("temperature", "°C").put("length", "km")) },
                subscribeForecast = { _, type, on ->
                    callbacks += type to on
                    ({})
                },
            )
            val sheet = MoreInfoSheet(ctx) {}
            activity.setContentView(sheet)
            sheet.show(ID)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            val v = sheet.view()
            // Default daily tab: pending subscription may fall back to the legacy daily forecast attribute.
            assertEquals("daily", v.shownType)
            assertEquals("24\u00A0°C / 13\u00A0°C", v.secondaryText)
            assertTrue("Expected daily legacy fallback while daily subscription is pending", "24°" in all(v).filterIsInstance<TextView>().map { it.text.toString() })
            assertTrue("Expected no loading spinner when legacy daily fallback is shown", all(v).filterIsInstance<HaSpinner>().isEmpty())

            // Twice-daily tab while pending: must NOT reuse the legacy daily rows under Day/Night labels.
            v.selectTab(1)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals("twice_daily", v.shownType)
            val twiceDailyTexts = all(v).filterIsInstance<TextView>().map { it.text.toString() }
            assertFalse("Pending twice_daily must not render legacy daily rows, got $twiceDailyTexts", "24°" in twiceDailyTexts)
            assertEquals("Pending twice_daily should show loading spinner", 1, all(v).filterIsInstance<HaSpinner>().size)

            // Hourly tab while pending: must NOT reuse the legacy daily rows under hourly time labels.
            v.selectTab(2)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals("hourly", v.shownType)
            val hourlyTexts = all(v).filterIsInstance<TextView>().map { it.text.toString() }
            assertFalse("Pending hourly must not render legacy daily rows, got $hourlyTexts", "24°" in hourlyTexts)
            assertEquals("Pending hourly should show loading spinner", 1, all(v).filterIsInstance<HaSpinner>().size)

            // Once the hourly subscription responds, the spinner clears and hourly rows appear.
            callbacks.last().second(listOf(ForecastDay(todayIso, "cloudy", 18.0, null, 0.0, null)))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue("Hourly response should clear loading spinner", all(v).filterIsInstance<HaSpinner>().isEmpty())
            assertTrue("18°" in all(v).filterIsInstance<TextView>().map { it.text.toString() })
        } finally {
            HaLocale.set(prev, notify = false)
        }
    }

    @Test
    fun emptyForecastSubscriptionShowsLoadingSpinnerLikeHa() {
        val prev = HaLocale.current
        HaLocale.set(FrontendLocale(language = "en"), notify = false)
        try {
            val todayIso = SimpleDateFormat("yyyy-MM-dd'T'12:00:00XXX", Locale.US).format(Calendar.getInstance().time)
            store.applyStatesArray(
                JSONArray(
                    """
                    [{
                        "entity_id": "$ID",
                        "state": "sunny",
                        "attributes": {
                            "friendly_name": "Home",
                            "supported_features": 1,
                            "temperature": 21.5,
                            "temperature_unit": "°C"
                        }
                    }]
                    """.trimIndent(),
                ),
            )
            var deliver: ((List<ForecastDay>) -> Unit)? = null
            val ctx = VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = store,
                theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
                navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
                haConfig = { JSONObject().put("version", "2026.12.0").put("unit_system", JSONObject().put("temperature", "°C").put("length", "km")) },
                subscribeForecast = { _, _, on ->
                    deliver = on
                    ({})
                },
            )
            val sheet = MoreInfoSheet(ctx) {}
            activity.setContentView(sheet)
            sheet.show(ID)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            val v = sheet.view()
            // Pending subscription: shows loading spinner.
            assertEquals("Pending subscription should show loading spinner", 1, all(v).filterIsInstance<HaSpinner>().size)

            // Non-empty answer replaces spinner with forecast rows.
            deliver!!.invoke(listOf(ForecastDay(todayIso, "sunny", 24.0, 13.0, 0.0, null)))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue("Non-empty forecast should clear loading spinner", all(v).filterIsInstance<HaSpinner>().isEmpty())
            assertTrue("24°" in all(v).filterIsInstance<TextView>().map { it.text.toString() })

            // Empty [] answer matches HA 20261125.1 (`forecast?.length ? ... : <ha-spinner>`): shows loading spinner again.
            deliver.invoke(emptyList())
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals("Empty subscription answer should show loading spinner like HA", 1, all(v).filterIsInstance<HaSpinner>().size)
            assertFalse("Empty subscription answer should clear previous forecast rows", "24°" in all(v).filterIsInstance<TextView>().map { it.text.toString() })
        } finally {
            HaLocale.set(prev, notify = false)
        }
    }

    @Test
    fun forecastIconsExposeTranslatedConditionAsContentDescription() {
        val prev = HaLocale.current
        HaLocale.set(FrontendLocale(language = "en"), notify = false)
        HaDisplay.reset()
        try {
            // Without loaded translations: falls back to a human-readable condition label.
            val fallbackDays = listOf(
                ForecastDay("2026-11-12T12:00:00+00:00", "sunny", 21.0, 12.0, 0.0, null),
            )
            val fallbackIcon = all(sheet(1, days = fallbackDays).view()).filterIsInstance<WeatherIconView>().drop(1).single()
            assertEquals("Sunny", fallbackIcon.contentDescription?.toString())

            // With HA weather translations loaded: exposes the translated condition name for TalkBack.
            HaDisplay.applyTranslations(
                JSONObject().put(
                    "resources",
                    JSONObject()
                        .put("component.weather.entity_component._.state.partlycloudy", "Partly cloudy")
                        .put("component.weather.entity_component._.state.rainy", "Rainy"),
                ),
                component = true,
                requested = listOf("weather"),
            )
            val days = listOf(
                ForecastDay("2026-11-12T12:00:00+00:00", "partlycloudy", 19.0, 11.0, 0.0, null),
                ForecastDay("2026-11-13T12:00:00+00:00", "rainy", 15.0, 9.0, 3.2, null),
            )
            val icons = all(sheet(1, days = days).view()).filterIsInstance<WeatherIconView>().drop(1)
            assertEquals(listOf("Partly cloudy", "Rainy"), icons.map { it.contentDescription?.toString() })
        } finally {
            HaDisplay.reset()
            HaLocale.set(prev, notify = false)
        }
    }

    private companion object {
        const val ID = "weather.home"
    }
}
