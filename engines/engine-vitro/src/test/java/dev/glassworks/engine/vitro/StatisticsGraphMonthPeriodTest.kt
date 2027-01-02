/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import dev.glassworks.engine.vitro.cards.ECharts
import dev.glassworks.engine.vitro.cards.TimeAxis
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.StatisticsChartData
import dev.glassworks.engine.vitro.cards.StatisticsGraphCardView
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroSession
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import org.junit.Rule

/** `statistics-graph` `period: month` axis interval and month-label formatting (#3358). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StatisticsGraphMonthPeriodTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val prevTz = TimeZone.getDefault()
    private val prevLocale = Locale.getDefault()

    @Before
    fun setUp() {
        Locale.setDefault(Locale.US)
        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        HaLocale.deviceZoneChanged(null)
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(prevTz)
        Locale.setDefault(prevLocale)
        HaLocale.deviceZoneChanged(null)
    }

    private fun ms(year: Int, monthZeroBased: Int, day: Int): Long =
        Calendar.getInstance(TimeZone.getTimeZone("America/Chicago")).apply {
            clear()
            set(year, monthZeroBased, day, 0, 0, 0)
        }.timeInMillis

    private fun prepareMonthData(starts: List<Long>, nowMs: Long, period: String?): StatisticsChartData.Prepared {
        val rows = JSONArray()
        for (i in 0 until starts.size - 1) {
            rows.put(
                JSONObject()
                    .put("start", starts[i])
                    .put("end", starts[i + 1])
                    .put("mean", 20.0 + i),
            )
        }
        val result = JSONObject().put("sensor.temp", rows)
        val input = StatisticsChartData.Input(
            ids = listOf("sensor.temp"),
            result = result,
            statTypes = listOf("mean"),
            hideLegend = false,
            names = mapOf("sensor.temp" to "Temp"),
            current = emptyMap(),
            statUnits = mapOf("sensor.temp" to "°C"),
            unit = "°C",
            colors = listOf(Color.BLUE),
            nowMs = nowMs,
            minYAxis = null,
            maxYAxis = null,
            fitYData = false,
            period = period,
        )
        return StatisticsChartData.prepare(input, 468f, 1.5f)
    }

    @Test
    fun shortWindowWithPeriodMonthUsesMonthIntervalAndMonthLabels() {
        // 30 days (< 89 days): without period="month" this draws day ticks ("Nov 2"); with period="month"
        // statistics-chart sets minInterval = 28d and getAxisLabel("month"), yielding "November".
        val start = ms(2026, Calendar.OCTOBER, 13)
        val nov = ms(2026, Calendar.NOVEMBER, 1)
        val end = ms(2026, Calendar.NOVEMBER, 12)
        val prepared = prepareMonthData(listOf(start, nov, end, end + ECharts.DAY), nowMs = end, period = "month")
        val spec = prepared.spec(233f)

        assertEquals(28 * ECharts.DAY, spec.minInterval)
        assertEquals("month", spec.timeAxisPeriod)

        val scene = HaLineChart.scene(spec, 468f, chartTestContext(end))
        val xLabels = scene.texts.filter { it.align == Paint.Align.CENTER }
        assertEquals(listOf("November" to false), xLabels.map { it.text to it.bold })
    }

    @Test
    fun periodMonthCrossingJanuaryFormatsJanuaryBoldWithYear() {
        // 75 days (< 89 days) crossing Dec -> Jan -> Feb: period="month" still forces month labels,
        // with January formatted bold as "January 2026" and neighboring months regular.
        val nov = ms(2025, Calendar.NOVEMBER, 15)
        val dec = ms(2025, Calendar.DECEMBER, 1)
        val jan = ms(2026, Calendar.JANUARY, 1)
        val feb = ms(2026, Calendar.FEBRUARY, 1)
        val end = ms(2026, Calendar.FEBRUARY, 15)
        val prepared = prepareMonthData(listOf(nov, dec, jan, feb, end), nowMs = end, period = "month")
        val spec = prepared.spec(233f)

        val scene = HaLineChart.scene(spec, 468f, chartTestContext(end))
        val xLabels = scene.texts.filter { it.align == Paint.Align.CENTER }.map { it.text to it.bold }
        assertTrue(xLabels.toString(), ("December" to false) in xLabels)
        assertTrue(xLabels.toString(), ("January 2026" to true) in xLabels)
        assertTrue(xLabels.toString(), ("February" to false) in xLabels)
    }

    @Test
    fun periodMonthOnSinglePointOrFewDayWindowStillDrawsMonthTicks() {
        // One monthly bucket (minX == maxX, as in s-statistics-graph-period-month) expands by ±1 day to a 48 h
        // extent; with minInterval = 28d and no month/day boundary inside [Oct 2 17:00, Oct 4 17:00] PDT, ECharts
        // descends to 12 h ticks and HA formats each as the month name.
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
        HaLocale.deviceZoneChanged(null)
        val bucketStart = 1791072000000L // 2026-10-04T00:00:00Z = 2026-10-03 17:00 PDT
        val bucketEnd = 1793664000000L
        val nowMs = 1793700000000L
        val prepared = prepareMonthData(listOf(bucketStart, bucketEnd), nowMs = nowMs, period = "month")
        assertEquals(bucketStart, prepared.minX)
        assertEquals(bucketStart, prepared.maxX)

        val spec = prepared.spec(146f)
        val scene = HaLineChart.scene(spec, 291f, chartTestContext(nowMs))
        val xLabels = scene.texts.filter { it.align == Paint.Align.CENTER }
        assertEquals(listOf("October", "October", "October", "October"), xLabels.map { it.text })
        assertTrue(xLabels.all { !it.bold })

        // A short 2-day window without a month or day-17 boundary (Oct 2 17:00..Oct 4 17:00 PDT) gets the same 4 ticks.
        val shortTicks = TimeAxis.timeTicks(bucketStart - ECharts.DAY, bucketStart + ECharts.DAY, minInterval = 28 * ECharts.DAY)
        val niceTicks = shortTicks.filter { !it.notNice }
        assertEquals(4, niceTicks.size)
        assertTrue(shortTicks.first().notNice)
        assertTrue(shortTicks.last().notNice)
    }

    @Test
    fun statisticsGraphCardRequestsMonthPeriodFromRecorder() = withGraphWork {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val wsCalls = ArrayList<JSONObject>()
        val session = VitroSession(
            haBase = "http://homeassistant.local:8123",
            store = EntityStore(),
            accessToken = { "test-token" },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { _, _ -> {} },
            callWs = { msg, done ->
                wsCalls += msg
                if (msg.optString("type") == "recorder/get_statistics_metadata") {
                    done(true, JSONArray(), null)
                } else {
                    done(true, JSONObject(), null)
                }
            },
        )
        val ctx = VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), dark = true), ViewBuildTag()))
        val card = StatisticsGraphCardView(
            ctx,
            LovelaceParser.parseCard(
                JSONObject("""{"type":"statistics-graph","entities":["sensor.temp"],"period":"month","days_to_show":180}"""),
            ),
        )
        activity.setContentView(card)
        shadowOf(Looper.getMainLooper()).idle()

        val statsReq = wsCalls.single { it.optString("type") == "recorder/statistics_during_period" }
        assertEquals("month", statsReq.optString("period"))
    }

    /** A blank period is as none (frontend#57214): the recorder refuses it as it is (#2441). */
    @Test
    fun aBlankPeriodAsksForHours() = withGraphWork {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        for ((period, sent) in listOf("" to "hour", "\"period\": null," to "hour", "\"period\": \"\"," to "hour", "\"period\": \"auto\"," to "hour", "\"period\": \"day\"," to "day", "\"period\": \"5minute\"," to "5minute")) {
            val asked = ArrayList<JSONObject>()
            val session = testSession(callWs = { msg, done -> asked += msg; done(true, if (msg.optString("type") == "recorder/get_statistics_metadata") JSONArray() else JSONObject(), null) })
            val ctx = VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), dark = true), ViewBuildTag()))
            val raw = JSONObject("""{"type":"statistics-graph",$period"entities":["sensor.temp"]}""")
            activity.setContentView(StatisticsGraphCardView(ctx, LovelaceParser.parseCard(raw)))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(period, sent, asked.single { it.optString("type") == "recorder/statistics_during_period" }.opt("period"))
            assertTrue(period, NativeOptions.cardReasons("statistics-graph", raw).isEmpty())
        }
    }

    @Test
    fun nativeOptionsAcceptsPeriodMonthAndRejectsUnknown() {
        val monthLine = JSONObject("""{"type":"statistics-graph","entities":["sensor.temp"],"period":"month"}""")
        val badPeriod = JSONObject("""{"type":"statistics-graph","entities":["sensor.temp"],"period":"year"}""")
        assertTrue(NativeOptions.cardReasons("statistics-graph", monthLine).isEmpty())
        assertFalse(NativeOptions.cardReasons("statistics-graph", badPeriod).isEmpty())
    }
}
