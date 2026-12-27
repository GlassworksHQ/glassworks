/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import android.widget.TextView
import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.ForecastLabelsRow
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TileForecastCommon
import dev.glassworks.engine.vitro.cards.TilePrecipitationForecastFeatureView
import dev.glassworks.engine.vitro.cards.TileTemperatureForecastFeatureView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroSession
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TileForecastFeaturesTest {
    private data class WsSub(
        val msg: JSONObject,
        val onEvent: (JSONObject) -> Unit,
        val onError: ((JSONObject?) -> Unit)?,
        var unsubscribed: Boolean = false,
    )

    @After
    fun tearDown() {
        HaLocale.reset()
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun mount(activity: Activity, view: View, widthPx: Int = 360) {
        val root = FrameLayout(activity)
        root.addView(view, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(root)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST),
        )
        root.layout(0, 0, widthPx, root.measuredHeight)
        ShadowLooper.idleMainLooper()
    }

    private fun tile(activity: Activity, store: EntityStore, session: VitroSession, json: String): TileCardView =
        TileCardView(testContext(activity, store, session = session), LovelaceParser.parseCard(JSONObject(json)))

    @Test
    fun wrongDomainOrNoForecastFeatureBitStaysInvisibleWithoutSubscribing() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply {
            putLocal(EntityState("sensor.temp", "20", mapOf("supported_features" to 7, "unit_of_measurement" to "°C")))
            putLocal(EntityState("weather.plain", "sunny", mapOf("supported_features" to 0)))
        }
        val subs = mutableListOf<WsSub>()
        val session = testSession(
            store = store,
            subscribeWs = { msg, onEv, onErr ->
                val sub = WsSub(msg, onEv, onErr)
                subs += sub
                ({ sub.unsubscribed = true })
            },
        )
        for (entity in listOf("sensor.temp", "weather.plain")) {
            val t = tile(
                activity,
                store,
                session,
                """{"type":"tile","entity":"$entity","features":[{"type":"temperature-forecast"},{"type":"precipitation-forecast"}]}""",
            )
            mount(activity, t)
            val temp = all(t).filterIsInstance<TileTemperatureForecastFeatureView>().single()
            val precip = all(t).filterIsInstance<TilePrecipitationForecastFeatureView>().single()
            assertEquals("$entity temperature-forecast must be INVISIBLE", View.INVISIBLE, temp.visibility)
            assertEquals("$entity precipitation-forecast must be INVISIBLE", View.INVISIBLE, precip.visibility)
            assertFalse("temperature-forecast must not capture clicks", temp.isClickable)
            assertFalse("precipitation-forecast must not capture clicks", precip.isClickable)
        }
        assertTrue("must not subscribe when unsupported", subs.isEmpty())
    }

    @Test
    fun resolutionOrderDailyFallbackErrorNoForecastAndResubscribe() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply {
            // Only twice_daily (4) + hourly (2) supported -> configured "daily" falls back to default "twice_daily".
            putLocal(
                EntityState(
                    "weather.home",
                    "cloudy",
                    mapOf("supported_features" to (2 or 4), "temperature" to 18.0, "temperature_unit" to "°C", "precipitation_unit" to "mm"),
                ),
            )
        }
        val subs = mutableListOf<WsSub>()
        val session = testSession(
            store = store,
            now = { 1794499680000L }, // 2026-11-12T16:08:00Z
            subscribeWs = { msg, onEv, onErr ->
                val sub = WsSub(msg, onEv, onErr)
                subs += sub
                ({ sub.unsubscribed = true })
            },
        )
        val t = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"weather.home","features":[{"type":"temperature-forecast","forecast_type":"daily","days_to_show":2},{"type":"precipitation-forecast","forecast_type":"hourly","hours_to_show":6,"precipitation_type":"probability"}]}""",
        )
        mount(activity, t)
        assertEquals(2, subs.size)
        assertEquals("twice_daily", subs[0].msg.optString("forecast_type"))
        assertEquals("hourly", subs[1].msg.optString("forecast_type"))

        val tempView = all(t).filterIsInstance<TileTemperatureForecastFeatureView>().single()
        val precipView = all(t).filterIsInstance<TilePrecipitationForecastFeatureView>().single()

        // Empty forecast -> displays "no_forecast" info message.
        subs[0].onEvent(JSONObject().put("forecast", JSONArray()))
        ShadowLooper.idleMainLooper()
        assertTrue("empty temperature forecast shows info message", !tempView.infoTextForTests.isNullOrEmpty())

        // Valid twice_daily forecast (4 entries = 2 days * 2) -> plots 4 bars, 2 day labels, and draws non-blank pixels.
        val td = JSONArray()
            .put(JSONObject().put("datetime", "2026-11-12T12:00:00Z").put("temperature", 20.0).put("templow", 12.0))
            .put(JSONObject().put("datetime", "2026-11-12T20:00:00Z").put("temperature", 14.0).put("templow", 8.0))
            .put(JSONObject().put("datetime", "2026-11-13T12:00:00Z").put("temperature", 22.0).put("templow", 13.0))
            .put(JSONObject().put("datetime", "2026-11-13T20:00:00Z").put("temperature", 15.0).put("templow", 9.0))
            .put(JSONObject().put("datetime", "2026-11-14T12:00:00Z").put("temperature", 25.0).put("templow", 14.0))
        subs[0].onEvent(JSONObject().put("forecast", td))
        ShadowLooper.idleMainLooper()
        assertNull(tempView.infoTextForTests)
        assertEquals(4, tempView.plottedCountForTests)
        val labels = all(tempView).filterIsInstance<ForecastLabelsRow>().single()
        assertEquals(2, labels.childCount)

        val root = t.parent as View
        root.measure(
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST),
        )
        root.layout(0, 0, 360, root.measuredHeight)
        val bmp = Bitmap.createBitmap(tempView.width, tempView.height, Bitmap.Config.ARGB_8888)
        tempView.draw(Canvas(bmp))
        var nonZero = 0
        for (x in 0 until bmp.width) for (y in 0 until bmp.height) if (bmp.getPixel(x, y) != 0) nonZero++
        assertTrue("temperature forecast bars must draw visible pixels", nonZero > 20)

        // Subscription error on precipitation -> shows failed_to_load message containing error text.
        subs[1].onError?.invoke(JSONObject().put("code", "not_found").put("message", "No provider"))
        ShadowLooper.idleMainLooper()
        assertEquals("No provider", precipView.errorForTests)
        assertTrue("error info must include backend error text", precipView.infoTextForTests?.contains("No provider") == true)

        // When daily support (bit 1) arrives later, configured forecast_type="daily" resubscribes cleanly.
        store.putLocal(
            EntityState(
                "weather.home",
                "cloudy",
                mapOf("supported_features" to (1 or 2 or 4), "temperature" to 18.0, "temperature_unit" to "°C"),
            ),
        )
        ShadowLooper.idleMainLooper()
        assertTrue("old twice_daily subscription was unsubscribed", subs[0].unsubscribed)
        assertEquals("daily", tempView.subscribedTypeForTests)
    }

    @Test
    fun hourlyTemperatureAndPrecipitationPlotWithinWindowAndPaletteFollowsCelsius() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val nowMs = 1794499680000L // 2026-11-12T16:08:00Z
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "weather.home",
                    "rainy",
                    mapOf("supported_features" to 2, "temperature" to 68.0, "temperature_unit" to "°F", "precipitation_unit" to "in"),
                ),
            )
        }
        val subs = mutableListOf<WsSub>()
        val session = testSession(
            store = store,
            now = { nowMs },
            subscribeWs = { msg, onEv, onErr ->
                val sub = WsSub(msg, onEv, onErr)
                subs += sub
                ({ sub.unsubscribed = true })
            },
        )
        val t = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"weather.home","features":[{"type":"temperature-forecast","forecast_type":"hourly","hours_to_show":6,"show_labels":false},{"type":"precipitation-forecast","forecast_type":"hourly","hours_to_show":6,"color":"indigo"}]}""",
        )
        mount(activity, t)
        assertEquals(2, subs.size)
        val hourly = JSONArray()
            .put(JSONObject().put("datetime", "2026-11-12T15:00:00Z").put("temperature", 64.0).put("precipitation", 0.2)) // before now -> skipped
            .put(JSONObject().put("datetime", "2026-11-12T17:00:00Z").put("temperature", 70.0).put("precipitation", 0.05))
            .put(JSONObject().put("datetime", "2026-11-12T18:00:00Z").put("temperature", 72.0).put("precipitation", 0.0))
            .put(JSONObject().put("datetime", "2026-11-12T19:00:00Z").put("temperature", 69.0).put("precipitation", 0.15))
            .put(JSONObject().put("datetime", "2026-11-13T05:00:00Z").put("temperature", 50.0).put("precipitation", 0.9)) // beyond 6h -> skipped
        subs[0].onEvent(JSONObject().put("forecast", hourly))
        subs[1].onEvent(JSONObject().put("forecast", hourly))
        ShadowLooper.idleMainLooper()

        val tempView = all(t).filterIsInstance<TileTemperatureForecastFeatureView>().single()
        val precipView = all(t).filterIsInstance<TilePrecipitationForecastFeatureView>().single()
        // Current temp + 3 in-window forecast entries = 4 points.
        assertEquals(4, tempView.plottedCountForTests)
        // 3 in-window hourly precipitation entries.
        assertEquals(3, precipView.plottedCountForTests)
        assertEquals(View.GONE, all(tempView).filterIsInstance<ForecastLabelsRow>().single().visibility)
        assertEquals(View.VISIBLE, all(precipView).filterIsInstance<ForecastLabelsRow>().single().visibility)

        // Palette cold (-6 C) vs hot (42 C) stops differ cleanly.
        val cold = TileForecastCommon.paletteColor(-6.0)
        val hot = TileForecastCommon.paletteColor(42.0)
        assertNotEquals(cold, hot)
        assertTrue(Color.blue(cold) > Color.red(cold))
        assertTrue(Color.red(hot) > Color.blue(hot))

        // Hourly slot labels: narrow slot pins to col*slotW (never negative), wide slot centers inside the track.
        val labelsRow = all(precipView).filterIsInstance<ForecastLabelsRow>().single()
        labelsRow.measure(
            View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(40, View.MeasureSpec.AT_MOST),
        )
        labelsRow.layout(0, 0, 120, labelsRow.measuredHeight)
        val firstNarrow = labelsRow.getChildAt(0)
        assertEquals("label wider than slot pins to slot start", 0, firstNarrow.left)

        labelsRow.measure(
            View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(40, View.MeasureSpec.AT_MOST),
        )
        labelsRow.layout(0, 0, 900, labelsRow.measuredHeight)
        val firstWide = labelsRow.getChildAt(0)
        assertTrue("label narrower than slot centers inside track", firstWide.left > 10)
    }

    @Test
    fun errorRecoversOnAttachAfterCooldownAndAfterUnavailable() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var nowMs = 1794499680000L
        val store = EntityStore().apply {
            putLocal(EntityState("weather.home", "cloudy", mapOf("supported_features" to 1, "temperature" to 18.0)))
        }
        val subs = mutableListOf<WsSub>()
        val session = testSession(
            store = store,
            now = { nowMs },
            subscribeWs = { msg, onEv, onErr ->
                val sub = WsSub(msg, onEv, onErr)
                subs += sub
                ({ sub.unsubscribed = true })
            },
        )
        val t = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"weather.home","features":[{"type":"temperature-forecast"}]}""",
        )
        mount(activity, t)
        val tempView = all(t).filterIsInstance<TileTemperatureForecastFeatureView>().single()
        assertEquals(1, subs.size)

        // Subscription fails -> error is visible and exposed to TalkBack.
        subs[0].onError?.invoke(JSONObject().put("code", "home_assistant_error").put("message", "Restarting"))
        ShadowLooper.idleMainLooper()
        assertEquals("Restarting", tempView.errorForTests)
        val infoView = all(tempView).filterIsInstance<android.widget.TextView>().first { it.visibility == View.VISIBLE }
        assertTrue("error message must be reachable by TalkBack", infoView.isImportantForAccessibility)
        assertTrue("error text contains backend message", infoView.text.contains("Restarting"))

        // Entity update within 30 s does not hammer retries.
        nowMs += 10_000L
        store.putLocal(EntityState("weather.home", "sunny", mapOf("supported_features" to 1, "temperature" to 19.0)))
        ShadowLooper.idleMainLooper()
        assertEquals(1, subs.size)

        // Entity update at >= 30 s retries cleanly.
        nowMs += 20_000L
        store.putLocal(EntityState("weather.home", "sunny", mapOf("supported_features" to 1, "temperature" to 20.0)))
        ShadowLooper.idleMainLooper()
        assertEquals(2, subs.size)

        // Second error -> detach & re-attach retries immediately even within 30 s.
        subs[1].onError?.invoke(JSONObject().put("code", "timeout").put("message", "Timeout"))
        ShadowLooper.idleMainLooper()
        assertEquals("Timeout", tempView.errorForTests)
        nowMs += 1_000L
        val root = t.parent as ViewGroup
        root.removeView(t)
        root.addView(t)
        ShadowLooper.idleMainLooper()
        assertEquals(3, subs.size)

        // Empty forecast -> "no forecast" message is also exposed to TalkBack.
        subs[2].onEvent(JSONObject().put("forecast", JSONArray()))
        ShadowLooper.idleMainLooper()
        val emptyInfo = all(tempView).filterIsInstance<android.widget.TextView>().first { it.visibility == View.VISIBLE }
        assertTrue("no-forecast message must be reachable by TalkBack", emptyInfo.isImportantForAccessibility)

        // Entity goes unavailable (dropping supported_features, as HA does) and returns -> resubscribes and plots.
        store.putLocal(EntityState("weather.home", "unavailable", emptyMap()))
        ShadowLooper.idleMainLooper()
        assertTrue("previous subscription unsubscribed when unavailable", subs[2].unsubscribed)
        assertEquals(View.INVISIBLE, tempView.visibility)

        store.putLocal(EntityState("weather.home", "cloudy", mapOf("supported_features" to 1, "temperature" to 21.0)))
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, tempView.visibility)
        assertEquals(4, subs.size)
        subs[3].onEvent(
            JSONObject().put(
                "forecast",
                JSONArray().put(JSONObject().put("datetime", "2026-11-12T12:00:00Z").put("temperature", 22.0).put("templow", 12.0)),
            ),
        )
        ShadowLooper.idleMainLooper()
        assertNull(tempView.errorForTests)
        assertEquals(1, tempView.plottedCountForTests)

        // Entity goes unavailable while keeping supported_features and fails, then recovers within 30 s -> retries immediately.
        subs[3].onError?.invoke(JSONObject().put("code", "not_ready").put("message", "Offline"))
        store.putLocal(EntityState("weather.home", "unavailable", mapOf("supported_features" to 1)))
        ShadowLooper.idleMainLooper()
        nowMs += 2_000L
        store.putLocal(EntityState("weather.home", "sunny", mapOf("supported_features" to 1, "temperature" to 23.0)))
        ShadowLooper.idleMainLooper()
        assertEquals("returning from unavailable retries without waiting 30 s", 5, subs.size)
    }

    @Test
    fun fractionalUnderOneFallsBackToDefaultAndHugeHoursToShowStepsDirectly() {
        assertEquals(7, TileForecastCommon.parsePositiveInt(JSONObject().put("days_to_show", 0.5), "days_to_show", 7))
        assertEquals(24, TileForecastCommon.parsePositiveInt(JSONObject().put("hours_to_show", 0.99), "hours_to_show", 24))
        assertEquals(24, TileForecastCommon.parsePositiveInt(JSONObject().put("hours_to_show", "0.5"), "hours_to_show", 24))
        assertEquals(3, TileForecastCommon.parsePositiveInt(JSONObject().put("days_to_show", 3.9), "days_to_show", 7))

        val nowMs = 1794499680000L
        val slots = TileForecastCommon.hourSlotLabels(1_000_000_000, nowMs)
        assertEquals(4, slots.size)
        assertEquals(0, slots[0].first)
        assertEquals(250_000_000, slots[1].first)
        val hours = TileForecastCommon.hourLabels(1_000_000_000, nowMs)
        assertTrue("huge hours_to_show produces <= 5 hour labels", hours.size in 4..5)
    }

    @Test
    fun hugeDaysToShowWithTwiceDailyDoesNotOverflow() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply {
            putLocal(EntityState("weather.home", "cloudy", mapOf("supported_features" to 4, "temperature" to 18.0)))
        }
        val subs = mutableListOf<WsSub>()
        val session = testSession(
            store = store,
            subscribeWs = { msg, onEv, onErr ->
                val sub = WsSub(msg, onEv, onErr)
                subs += sub
                ({ sub.unsubscribed = true })
            },
        )
        val t = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"weather.home","features":[{"type":"temperature-forecast","forecast_type":"twice_daily","days_to_show":2147483647},{"type":"precipitation-forecast","forecast_type":"twice_daily","days_to_show":2147483647}]}""",
        )
        mount(activity, t)
        val td = JSONArray()
            .put(JSONObject().put("datetime", "2026-11-12T12:00:00Z").put("temperature", 20.0).put("templow", 12.0).put("precipitation", 1.5))
            .put(JSONObject().put("datetime", "2026-11-12T20:00:00Z").put("temperature", 14.0).put("templow", 8.0).put("precipitation", 0.0))
            .put(JSONObject().put("datetime", "2026-11-13T12:00:00Z").put("temperature", 22.0).put("templow", 13.0).put("precipitation", 2.0))
        subs[0].onEvent(JSONObject().put("forecast", td))
        subs[1].onEvent(JSONObject().put("forecast", td))
        ShadowLooper.idleMainLooper()
        val tempView = all(t).filterIsInstance<TileTemperatureForecastFeatureView>().single()
        val precipView = all(t).filterIsInstance<TilePrecipitationForecastFeatureView>().single()
        assertEquals(3, tempView.plottedCountForTests)
        assertEquals(3, precipView.plottedCountForTests)
    }

    @Test
    fun rtlForecastBarsAndHourlyLineMirrorWithTheirLabelsWhileLtrStaysUnchanged() {
        val nowMs = 1794499680000L // 2026-11-12T16:08:00Z

        fun topHalfInk(view: View, xStart: Int, xEnd: Int, yEnd: Int): Int {
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            var count = 0
            for (x in xStart.coerceIn(0, bmp.width) until xEnd.coerceIn(0, bmp.width)) {
                for (y in 0 until yEnd.coerceIn(0, bmp.height)) {
                    if (bmp.getPixel(x, y) != 0) count++
                }
            }
            return count
        }

        fun runOrientation(rtl: Boolean) {
            dev.glassworks.engine.vitro.data.HaLocale.set(
                dev.glassworks.engine.vitro.data.FrontendLocale(language = if (rtl) "he" else "en"),
                notify = false,
            )
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val store = EntityStore().apply {
                putLocal(
                    EntityState(
                        "weather.home",
                        "cloudy",
                        mapOf("supported_features" to 7, "temperature" to 30.0, "temperature_unit" to "°C", "precipitation_unit" to "mm"),
                    ),
                )
            }
            val subs = mutableListOf<WsSub>()
            val session = testSession(
                store = store,
                now = { nowMs },
                subscribeWs = { msg, onEv, onErr ->
                    val sub = WsSub(msg, onEv, onErr)
                    subs += sub
                    ({ sub.unsubscribed = true })
                },
            )
            val t = tile(
                activity,
                store,
                session,
                """{"type":"tile","entity":"weather.home","features":[
                    {"type":"temperature-forecast","forecast_type":"daily","days_to_show":5,"color":"#ff0000"},
                    {"type":"precipitation-forecast","forecast_type":"daily","days_to_show":5,"color":"#0000ff"},
                    {"type":"temperature-forecast","forecast_type":"twice_daily","days_to_show":2,"color":"#ff0000"},
                    {"type":"temperature-forecast","forecast_type":"hourly","hours_to_show":6,"color":"#ff0000"},
                    {"type":"precipitation-forecast","forecast_type":"hourly","hours_to_show":6,"color":"#0000ff"}
                ]}""",
            )
            mount(activity, t)

            // Asymmetric daily: day 0 is hot (28..30) and very rainy (10mm); days 1..4 are cold (0..2) and dry (0mm).
            val daily = JSONArray()
                .put(JSONObject().put("datetime", "2026-11-12T12:00:00Z").put("temperature", 30.0).put("templow", 28.0).put("precipitation", 10.0))
                .put(JSONObject().put("datetime", "2026-11-13T12:00:00Z").put("temperature", 2.0).put("templow", 0.0).put("precipitation", 0.0))
                .put(JSONObject().put("datetime", "2026-11-14T12:00:00Z").put("temperature", 2.0).put("templow", 0.0).put("precipitation", 0.0))
                .put(JSONObject().put("datetime", "2026-11-15T12:00:00Z").put("temperature", 2.0).put("templow", 0.0).put("precipitation", 0.0))
                .put(JSONObject().put("datetime", "2026-11-16T12:00:00Z").put("temperature", 2.0).put("templow", 0.0).put("precipitation", 0.0))
            // Asymmetric twice_daily: slot 0 is hot (28..30), slots 1..3 are cold (0..2).
            val twiceDaily = JSONArray()
                .put(JSONObject().put("datetime", "2026-11-12T12:00:00Z").put("temperature", 30.0).put("templow", 28.0))
                .put(JSONObject().put("datetime", "2026-11-12T20:00:00Z").put("temperature", 2.0).put("templow", 0.0))
                .put(JSONObject().put("datetime", "2026-11-13T12:00:00Z").put("temperature", 2.0).put("templow", 0.0))
                .put(JSONObject().put("datetime", "2026-11-13T20:00:00Z").put("temperature", 2.0).put("templow", 0.0))
            // Asymmetric hourly: now is 30C -> drops steeply to 0C; slot 0 (17:00) has 10mm rain, slots 1..5 have 0mm.
            val hourly = JSONArray()
                .put(JSONObject().put("datetime", "2026-11-12T17:00:00Z").put("temperature", 28.0).put("precipitation", 10.0))
                .put(JSONObject().put("datetime", "2026-11-12T18:00:00Z").put("temperature", 4.0).put("precipitation", 0.0))
                .put(JSONObject().put("datetime", "2026-11-12T19:00:00Z").put("temperature", 2.0).put("precipitation", 0.0))
                .put(JSONObject().put("datetime", "2026-11-12T20:00:00Z").put("temperature", 1.0).put("precipitation", 0.0))
                .put(JSONObject().put("datetime", "2026-11-12T21:00:00Z").put("temperature", 0.5).put("precipitation", 0.0))
                .put(JSONObject().put("datetime", "2026-11-12T22:00:00Z").put("temperature", 0.0).put("precipitation", 0.0))
            subs[0].onEvent(JSONObject().put("forecast", daily))
            subs[1].onEvent(JSONObject().put("forecast", daily))
            subs[2].onEvent(JSONObject().put("forecast", twiceDaily))
            subs[3].onEvent(JSONObject().put("forecast", hourly))
            subs[4].onEvent(JSONObject().put("forecast", hourly))
            ShadowLooper.idleMainLooper()

            val root = t.parent as View
            root.measure(
                View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.AT_MOST),
            )
            root.layout(0, 0, 360, root.measuredHeight)

            val tempViews = all(t).filterIsInstance<TileTemperatureForecastFeatureView>()
            val precipViews = all(t).filterIsInstance<TilePrecipitationForecastFeatureView>()
            val cases = listOf(
                "daily temperature" to tempViews[0],
                "daily precipitation" to precipViews[0],
                "twice_daily temperature" to tempViews[1],
                "hourly temperature" to tempViews[2],
                "hourly precipitation" to precipViews[1],
            )
            for ((name, feature) in cases) {
                val chart = all(feature).filterIsInstance<android.widget.FrameLayout>().single().getChildAt(0)
                val labels = all(feature).filterIsInstance<ForecastLabelsRow>().single()
                val label0 = labels.getChildAt(0)
                val labelLast = labels.getChildAt(labels.childCount - 1)
                val w = chart.width
                val topBand = (chart.height * 0.45f).toInt()
                val leftInk = topHalfInk(chart, 0, w / 5, topBand)
                val rightInk = topHalfInk(chart, w - w / 5, w, topBand)
                if (rtl) {
                    assertTrue("$name RTL: day/hour 0 label must sit on the right", label0.left > labelLast.left)
                    assertTrue("$name RTL: day/hour 0 bar/line must draw on the right (right=$rightInk, left=$leftInk)", rightInk > 0)
                    assertEquals("$name RTL: leftmost slot must have no top-half bar/line ink (left=$leftInk, right=$rightInk)", 0, leftInk)
                } else {
                    assertTrue("$name LTR: day/hour 0 label must sit on the left", label0.left < labelLast.left)
                    assertTrue("$name LTR: day/hour 0 bar/line must draw on the left (left=$leftInk, right=$rightInk)", leftInk > 0)
                    assertEquals("$name LTR: rightmost slot must have no top-half bar/line ink (right=$rightInk, left=$leftInk)", 0, rightInk)
                }
            }
        }

        try {
            runOrientation(rtl = true)
            runOrientation(rtl = false)
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(), notify = false)
        }
    }

    /** `.day-label`: a 9 px line in the middle of a 10 px row, its letters where GeckoView's split of the line puts them (#3493). */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aLetterStandsInItsLineAsGeckoViewSplitsIt() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            org.robolectric.RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val dp = activity.resources.displayMetrics.density
            val row = ForecastLabelsRow(testContext(activity, EntityStore(), session = testSession(store = EntityStore()))).apply { setEqual(listOf("T")) }
            mount(activity, row, 300)
            val letter = row.getChildAt(0) as TextView
            val fm = letter.paint.fontMetrics
            // The row ends on a whole px, its 10 px reach up from there.
            val baseline = row.height - 9.5f * dp + CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, letter.textSize, 9f * dp)
            assertEquals("$dpi dpi", baseline, (letter.top + letter.baseline).toFloat(), 0.501f)
        }
    }
}
