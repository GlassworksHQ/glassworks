/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.HaGraph
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.cards.StatisticsGraphCardView
import dev.glassworks.engine.vitro.cards.ZoomableChart
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.URLDecoder
import java.time.Duration
import java.time.Instant
import java.util.TimeZone

/**
 * What a graph asks for and how it fits its axis, before Home Assistant 2027.1 and from it. Up to 2026.12
 * hui-history-graph-card.ts counts back with `setHours(getHours() - hours)`, from 2027.1 with `subHours`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GraphReleaseWindowTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val before = "2026.12.4"
    private val january = "2027.1.0"
    private val zone = TimeZone.getDefault()
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val asked = ArrayList<JSONObject>()
    private val opened = ArrayList<String>()

    @Before fun newYork() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        HaLocale.deviceZoneChanged(null)
    }

    @After fun back() {
        TimeZone.setDefault(zone)
        HaLocale.deviceZoneChanged(null)
    }

    /** At [now], [hours] back: where the header's link and the statistics start, before January and from it. */
    private class Case(val what: String, val now: String, val hours: Double, val link: Pair<String, String>, val statistics: Pair<String, String>)

    private val cases = listOf(
        // Clocks go back at 06:00Z on November 1: the day has 25 hours.
        Case("the day clocks go back", "2026-11-01T17:45:00Z", 24.0, "2026-10-31T16:45:00Z" to "2026-10-31T17:45:00Z", "2026-10-31T15:45:00Z" to "2026-10-31T16:45:00Z"),
        // Clocks go forward at 07:00Z on March 14: the day has 23 hours.
        Case("the day clocks go forward", "2027-03-14T16:45:00Z", 24.0, "2027-03-13T17:45:00Z" to "2027-03-13T16:45:00Z", "2027-03-13T16:45:00Z" to "2027-03-13T15:45:00Z"),
        Case("an ordinary day", "2026-06-10T17:45:00Z", 24.0, "2026-06-09T17:45:00Z" to "2026-06-09T17:45:00Z", "2026-06-09T16:45:00Z" to "2026-06-09T16:45:00Z"),
        // 13 - 1.5 is hour 11, 13 - 2.5 hour 10.
        Case("an hour and a half", "2026-06-10T17:45:00Z", 1.5, "2026-06-10T15:45:00Z" to "2026-06-10T16:15:00Z", "2026-06-10T14:45:00Z" to "2026-06-10T15:15:00Z"),
        // At 00:30, 0 - 1.5 is hour -1 and 0 - 2.5 hour -2: `setHours` cuts toward zero.
        Case("an hour and a half after midnight", "2026-06-10T04:30:00Z", 1.5, "2026-06-10T03:30:00Z" to "2026-06-10T03:00:00Z", "2026-06-10T02:30:00Z" to "2026-06-10T02:00:00Z"),
        // At 12:45 EST, 12 - 12.5 is hour 0 and 12 - 13.5 hour -1, both still in EDT.
        Case("a fraction over the change back", "2026-11-01T17:45:00Z", 12.5, "2026-11-01T04:45:00Z" to "2026-11-01T05:15:00Z", "2026-11-01T03:45:00Z" to "2026-11-01T04:15:00Z"),
        // A start in the skipped hour (02:45 on March 14) moves past it; one in the repeated hour (01:45 on November 1) is the first.
        Case("a start clocks skip", "2027-03-14T16:45:00Z", 10.0, "2027-03-14T07:45:00Z" to "2027-03-14T06:45:00Z", "2027-03-14T06:45:00Z" to "2027-03-14T05:45:00Z"),
        Case("a start clocks repeat", "2026-11-01T17:45:00Z", 11.0, "2026-11-01T05:45:00Z" to "2026-11-01T06:45:00Z", "2026-11-01T04:45:00Z" to "2026-11-01T05:45:00Z"),
    )

    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()
    private fun iso(ms: Long) = Instant.ofEpochMilli(ms).toString()

    @Test fun hoursBackFollowTheRelease() {
        for (c in cases) for ((plus, want) in listOf(0 to c.link, 1 to c.statistics)) {
            assertEquals("${c.what} + $plus, before", want.first, iso(HaGraph.hoursBefore(ms(c.now), c.hours + plus, exact = false)))
            assertEquals("${c.what} + $plus, January", want.second, iso(HaGraph.hoursBefore(ms(c.now), c.hours + plus, exact = true)))
        }
    }

    private fun context(version: String, now: Long, statistics: JSONObject = JSONObject(), history: JSONObject? = null): VitroCardContext =
        testContext(activity, store, session = testSession(
            store = store, now = { now }, haConfig = { JSONObject().put("version", version) }, navigate = { opened += it },
            callWs = { msg, done -> asked += msg; done(true, statistics, null) },
            subscribeWs = { msg, onEvent, _ -> if (msg.optString("type") == "history/stream") history?.let(onEvent); {} },
        ))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun show(card: View, until: () -> Boolean) {
        activity.setContentView(FrameLayout(activity).also { it.addView(card, FrameLayout.LayoutParams(500, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            awaitGraphWork(graphWork.before)
            if (until()) return
            if (System.nanoTime() > deadline) error("never came")
            Thread.sleep(5)
        }
    }

    @Test fun aHistoryGraphAsksAndLinksAsItsRelease() {
        store.putLocal(EntityState("sensor.t", "21", mapOf("friendly_name" to "T", "unit_of_measurement" to "°C")))
        for (c in cases) for (version in listOf(before, january)) {
            asked.clear()
            opened.clear()
            val config = """{"type":"history-graph","title":"Office","hours_to_show":${c.hours},"entities":["sensor.t"]}"""
            val card = HistoryGraphCardView(context(version, ms(c.now)), LovelaceParser.parseCard(JSONObject(config)))
            fun request() = asked.firstOrNull { it.optString("type") == "recorder/statistics_during_period" }
            show(card) { request() != null }
            fun Pair<String, String>.here() = if (version == before) first else second
            assertEquals("$version, ${c.what}: the statistics", c.statistics.here(), iso(ms(request()!!.getString("start_time"))))
            assertTrue(all(card).first { it.isShown && it.hasOnClickListeners() }.performClick())
            val start = URLDecoder.decode(opened.single(), "UTF-8").substringAfter("start_date=").substringBefore('&')
            assertEquals("$version, ${c.what}: the link", c.link.here(), iso(ms(start)))
        }
    }

    private fun labels(card: View) = all(card).filterIsInstance<ZoomableChart>().single().chart.builtScene!!.texts.map { it.text }.filter { it.toDoubleOrNull() != null }.toSet()
    private fun drawn(card: View) = all(card).filterIsInstance<ZoomableChart>().singleOrNull()?.chart?.builtScene?.plot != null

    /** Two readings a rounding error apart: `isNegligibleRange` makes them one from January, before only `min === max` is. */
    @Test fun bothGraphsFitRoundingNoiseAsTheirRelease() {
        val now = ms("2026-06-10T17:45:00Z")
        val noise = 21.4 + 1e-11
        store.putLocal(EntityState("sensor.t", "21.4", mapOf("friendly_name" to "T", "unit_of_measurement" to "°C")))
        val hour = 3_600_000L
        val rows = JSONArray((0 until 10).map { i ->
            JSONObject().put("start", now - (10 - i) * hour).put("end", now - (9 - i) * hour).put("mean", if (i % 2 == 0) 21.4 else noise)
        })
        val states = JSONArray((0 until 4).map { i ->
            JSONObject().put("s", (if (i % 2 == 0) 21.4 else noise).toString()).put("lu", (now - (4 - i) * hour) / 1000.0)
        })
        val flat = setOf("10", "15", "20", "25", "30", "35")
        for (version in listOf(before, january)) {
            val history = HistoryGraphCardView(
                context(version, now, history = JSONObject().put("states", JSONObject().put("sensor.t", states))),
                LovelaceParser.parseCard(JSONObject("""{"type":"history-graph","entities":["sensor.t"]}""")),
            )
            show(history) { drawn(history) && labels(history).isNotEmpty() }
            val statistics = StatisticsGraphCardView(
                context(version, now, statistics = JSONObject().put("sensor.t", rows)),
                LovelaceParser.parseCard(JSONObject("""{"type":"statistics-graph","entities":["sensor.t"],"stat_types":["mean"],"days_to_show":1}""")),
            )
            show(statistics) { drawn(statistics) && labels(statistics).isNotEmpty() }
            val want = if (version == before) setOf("21.4") else flat
            assertEquals("$version: history", want, labels(history))
            assertEquals("$version: statistics", want, labels(statistics))
        }
    }
}
