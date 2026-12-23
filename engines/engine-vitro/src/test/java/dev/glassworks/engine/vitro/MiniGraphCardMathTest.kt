/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.MiniGraphColors
import dev.glassworks.engine.vitro.cards.MiniGraphConfig
import dev.glassworks.engine.vitro.cards.MiniGraphData
import dev.glassworks.engine.vitro.cards.MiniGraphGraph
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.testing.RepoFiles
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.TimeZone

/**
 * mini-graph-card 0.13.0's graph math against what the card itself drew in Home Assistant's frontend, from the
 * corpus's own history (the reference's recorded `GET /api/history/period` answers) at the reference's instant. The
 * expected numbers were read off the card's SVG and labels with `tools/vitro-parity/debug/mini-graph-probe.mjs`
 * (2026-12-05, frontend 20261125.1, mini-graph-card v0.13.0's release bundle).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MiniGraphCardMathTest {
    private val refs = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/refs/s1")

    /** The reference's instant and each entity's history, as the card's REST reads got them. */
    private fun history(case: String): Pair<Double, Map<String, List<HistoryPoint>>> {
        val ref = JSONObject(File(refs, "$case.json").readText())
        val out = LinkedHashMap<String, List<HistoryPoint>>()
        val ws = ref.getJSONArray("ws")
        for (i in 0 until ws.length()) {
            val call = ws.getJSONObject(i)
            if (call.getJSONObject("request").optString("type") != "rest/history/period") continue
            val rows = call.getJSONArray("result").getJSONArray(0)
            val id = rows.getJSONObject(0).getString("entity_id")
            out[id] = (0 until rows.length()).mapNotNull { k ->
                val p = rows.getJSONObject(k)
                p.optString("state").toDoubleOrNull()?.let { HistoryPoint(EntityStore.parseTimestamp(p.opt("last_changed")), it) }
            }
        }
        return ref.getLong("now").toDouble() to out
    }

    /** The graphs of [card] fed [case]'s history, with the axes' bounds set as `updateData` sets them. */
    private class Drawn(val mg: MiniGraphConfig, val graphs: List<MiniGraphGraph>, val bound: DoubleArray, val secondary: DoubleArray)

    private fun draw(card: String, case: String): Drawn {
        val mg = MiniGraphConfig(JSONObject(card))
        val (now, hist) = history(case)
        val graphs = MiniGraphData.graphs(mg)
        mg.entities.forEachIndexed { i, e -> MiniGraphData.update(graphs[i], e, hist.getValue(e.entity), now) }
        val (b, s) = MiniGraphData.bounds(mg, graphs, doubleArrayOf(0.0, 0.0), doubleArrayOf(0.0, 0.0))
        mg.entities.forEachIndexed { i, e -> (if (e.secondary) s else b).let { graphs[i].min = it[0]; graphs[i].max = it[1] } }
        return Drawn(mg, graphs, b, s)
    }

    /** The numbers of an SVG path's `d`, in order (its commands left out). */
    private fun numbers(d: String): List<Double> = Regex("""-?\d+(\.\d+)?(e-?\d+)?""").findAll(d).map { it.value.toDouble() }.toList()

    private fun pathNumbers(p: MiniGraphGraph.Path): List<Double> = p.args.toList()

    @Test
    fun theSmoothedLineAndItsFillAreTheCardsPointForPoint() {
        // corpus/mini-graph-card.json: 24 hours at the default 0.5 points an hour, filled, line_width 5.
        val d = draw("""{"type": "custom:mini-graph-card", "entities": ["sensor.living_room_temperature"], "name": "Living room", "hours_to_show": 24}""", "mini-graph-card")
        val g = d.graphs[0]
        val coords = g.drawnCoords()
        val line = g.path(coords)
        val expected = numbers(LINE_D)
        val got = pathNumbers(line)
        assertEquals(expected.size, got.size)
        for (i in expected.indices) assertEquals("number $i of the line", expected[i], got[i], 1e-9)
        // M p0, L p0, then a Q per point: control at the point, end at the midpoint to the next.
        assertEquals(listOf(MiniGraphGraph.MOVE, MiniGraphGraph.LINE) + List(12) { MiniGraphGraph.QUAD }, line.ops.toList())
        val fill = g.fill(line, coords)
        val fillExpected = numbers("$LINE_D L 500, 100 L 0, 100 z")
        val fillGot = pathNumbers(fill)
        for (i in fillExpected.indices) assertEquals("number $i of the fill", fillExpected[i], fillGot[i], 1e-9)
        assertEquals(MiniGraphGraph.CLOSE, fill.ops.last())
    }

    @Test
    fun theSmoothedPointsAreTheMidpointsTheCardPuts() {
        val d = draw("""{"type": "custom:mini-graph-card", "entities": ["sensor.living_room_temperature"], "hours_to_show": 24}""", "mini-graph-card")
        val g = d.graphs[0]
        val pts = g.points(g.drawnCoords())
        assertEquals(POINTS.size, pts.size)
        POINTS.forEachIndexed { i, (x, y) ->
            assertEquals("x of point $i", x, pts.x[i], 1e-9)
            assertEquals("y of point $i", y, pts.y[i], 1e-9)
        }
    }

    @Test
    fun withoutSmoothingTheLineRunsThroughEachIntervalAndMarginsTheEnds() {
        // The probe's sink2: no fill, so the line keeps `line_width` (3) from each side; 12 hours at 2 an hour.
        val d = draw(
            """{"type": "custom:mini-graph-card", "hours_to_show": 12, "points_per_hour": 2, "line_width": 3, "height": 80,
            "smoothing": false, "show": {"fill": false}, "entities": [{"entity": "sensor.sensor_temperature", "show_state": true},
            {"entity": "sensor.house_humidity", "show_state": true, "color": "#e74c3c"}]}""",
            "x-census-mini-graph-card-two-axes-labels",
        )
        val pts = d.graphs[1].points(d.graphs[1].drawnCoords())
        // 24 points, the first at x = line_width, then every 494 / 23.
        assertEquals(24, pts.size)
        assertEquals(3.0, pts.x[0], 1e-9)
        assertEquals(24.47826086956522, pts.x[1], 1e-9)
        assertEquals(14.012425686894119, pts.y[0], 1e-9)
        assertEquals(16.197632692410693, pts.y[1], 1e-9)
        val primary = d.graphs[0].points(d.graphs[0].drawnCoords())
        assertEquals(74.0, primary.y[0], 1e-9)
        assertEquals(73.80454537339547, primary.y[1], 1e-9)
    }

    @Test
    fun theBoundLabelsAndExtremaAreTheCards() {
        // The card's times are in the browser's zone, which the capture set to the home's (home.json).
        val zone = HaLocale.deviceTimeZone
        HaLocale.deviceTimeZone = { TimeZone.getTimeZone("America/Chicago") }
        try { boundLabelsAndExtrema() } finally { HaLocale.deviceTimeZone = zone }
    }

    private fun boundLabelsAndExtrema() {
        val card = """{"type": "custom:mini-graph-card", "name": "Sink", "hours_to_show": 24, "points_per_hour": 1, "hour24": true,
            "entities": [{"entity": "sensor.sensor_temperature", "name": "Temp"}, {"entity": "sensor.house_humidity", "name": "Hum", "y_axis": "secondary"}],
            "show": {"extrema": true, "average": true, "labels": true, "labels_secondary": true}}"""
        val d = draw(card, "x-census-mini-graph-card-two-axes-labels")
        fun label(v: Double) = MiniGraphColors.formatState(v, null, "en")
        assertEquals(listOf("20.12", "22.58"), d.bound.map(::label))
        assertEquals(listOf("58.5", "73.33"), d.secondary.map(::label))
        val (_, hist) = history("x-census-mini-graph-card-two-axes-labels")
        val ex = MiniGraphData.extrema(hist.getValue("sensor.sensor_temperature"))!!
        val locale = HaLocale.current.copy(timeFormat = "24", timeZone = "local")
        assertEquals("19.98", label(ex.min.value))
        assertEquals("16:50", HaFormat.formatTime((ex.min.epochSec * 1000).toLong(), locale))
        assertEquals("21.34", label(ex.avg))
        assertEquals("22.72", label(ex.max.value))
        assertEquals("04:50", HaFormat.formatTime((ex.max.epochSec * 1000).toLong(), locale))
    }

    @Test
    fun minBoundRangeWidensTheAxesAsTheCardDoes() {
        // corpus/x-census-mini-graph-card-two-axes-labels.json: min_bound_range 5 and 2, both labeled.
        val d = draw(File(RepoFiles.root, "engines/engine-vitro/src/test/parity/corpus/x-census-mini-graph-card-two-axes-labels.json")
            .readText().let { JSONObject(it).getJSONObject("card").toString() }, "x-census-mini-graph-card-two-axes-labels")
        fun label(v: Double) = MiniGraphColors.formatState(v, null, "en")
        assertEquals(listOf("18.85", "23.85"), d.bound.map(::label))
        assertEquals(listOf("58", "74"), d.secondary.map(::label))
    }

    @Test
    fun theThresholdGradientIsTheCards() {
        // corpus/x-census-mini-graph-card-thresholds-24h.json: four thresholds, lower_bound 15.
        val card = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/corpus/x-census-mini-graph-card-thresholds-24h.json")
            .readText().let { JSONObject(it).getJSONObject("card") }
        val d = draw(card.toString(), "x-census-mini-graph-card-thresholds-24h")
        val colors = MiniGraphColors(d.mg) { css -> dev.glassworks.engine.vitro.cards.ButtonCardCss.color(css) }
        val stops = colors.gradient(d.graphs[0].min, d.graphs[0].max)
        val expected = listOf(
            -28.35472578763127 to 0xFF997C00.toInt(), -5.017502917152855 to 0xFF896B00.toInt(),
            41.65694282380397 to 0xFF009900.toInt(), 88.3313885647608 to 0xFF006699.toInt(),
        )
        assertEquals(expected.size, stops.size)
        expected.forEachIndexed { i, (offset, color) ->
            assertEquals("offset of stop $i", offset, stops[i].offset, 1e-9)
            assertEquals("color of stop $i", Integer.toHexString(color), Integer.toHexString(stops[i].color))
        }
    }

    /** [history] as Home Assistant gives it from [startMs]: the state it opens with stands at its start. */
    private fun window(history: List<HistoryPoint>, startMs: Double): List<HistoryPoint> {
        val opened = history.indexOfLast { it.epochSec * 1000 <= startMs }
        return if (opened < 0) history else listOf(HistoryPoint(startMs / 1000, history[opened].value)) + history.drop(opened + 1)
    }

    /** [draw]ed over the window the card reads: to the next midnight or hour in Chicago, the capture's own zone. */
    private fun grouped(card: String, case: String): Drawn {
        val mg = MiniGraphConfig(JSONObject(card))
        val (now, hist) = history(case)
        val end = MiniGraphData.windowEnd(mg.groupBy, now.toLong(), CHICAGO).toDouble()
        val graphs = MiniGraphData.graphs(mg)
        mg.entities.forEachIndexed { i, e -> MiniGraphData.update(graphs[i], e, window(hist.getValue(e.entity), end - mg.hours * 3_600_000), end) }
        val (b, s) = MiniGraphData.bounds(mg, graphs, doubleArrayOf(0.0, 0.0), doubleArrayOf(0.0, 0.0))
        graphs.forEach { it.min = b[0]; it.max = b[1] }
        return Drawn(mg, graphs, b, s)
    }

    /** What `graph.js`' own `getBars` gave for the same history, run in Node: x, y, height, width and value. */
    private fun bar(b: MiniGraphGraph.Bars, i: Int) = listOf(b.x[i], b.y[i], b.height[i], b.width, b.v[i])

    private fun assertBar(expected: List<Double>, got: List<Double>) = expected.forEachIndexed { k, v -> assertEquals("$got", v, got[k], 1e-9) }

    @Test
    fun aBarADayRunsFromMidnightToMidnight() {
        // corpus/x-census-mini-graph-card-weekly-bars.json: a week's daily maximum.
        val card = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/corpus/x-census-mini-graph-card-weekly-bars.json").readText().let { JSONObject(it).getJSONObject("card").toString() }
        val d = grouped(card, "x-census-mini-graph-card-weekly-bars")
        assertEquals(listOf(0.0, 18.0), d.bound.toList())
        val b = d.graphs[0].bars(0, 1, d.mg.barSpacing)
        assertEquals(listOf(12.0, 15.0, 0.0, 9.0, 18.0, 0.0, 14.0), b.v.toList())
        assertBar(listOf(4.0, 36.66666666666667, 63.33333333333333, 66.85714285714286, 12.0), bar(b, 0))
        assertBar(listOf(145.71428571428572, 90.0, 10.0, 66.85714285714286, 0.0), bar(b, 2))
        assertBar(listOf(429.14285714285717, 27.77777777777778, 72.22222222222223, 66.85714285714286, 14.0), bar(b, 6))
    }

    @Test
    fun twoEntitiesBarsStandSideBySideAnHour() {
        val d = grouped(
            """{"type": "custom:mini-graph-card", "entities": ["sensor.sensor_temperature", "sensor.house_humidity"], "hours_to_show": 24,
            "group_by": "hour", "bar_spacing": 2, "line_width": 3, "height": 80, "show": {"graph": "bar", "fill": false}}""",
            "x-census-mini-graph-card-two-axes-labels",
        )
        val (temperature, humidity) = d.graphs.mapIndexed { i, g -> g.bars(i, 2, d.mg.barSpacing) }
        assertEquals(24, temperature.size)
        assertBar(listOf(2.0, 72.89793473119975, 7.102065268800246, 8.25, 20.998333333333335), bar(temperature, 0))
        assertBar(listOf(473.5, 72.38120763045877, 7.618792369541225, 8.25, 21.4), bar(temperature, 23))
        assertBar(listOf(12.25, 8.572915024436384, 71.42708497556362, 8.25, 71.0), bar(humidity, 0))
        assertBar(listOf(483.75, 13.718745073309158, 66.28125492669085, 8.25, 67.0), bar(humidity, 23))
    }

    @Test
    fun aGraphHasNoMoreThan96Bars() {
        // 24 hours at 4 points an hour for two entities would be 192.
        val d = grouped(
            """{"type": "custom:mini-graph-card", "entities": ["sensor.sensor_temperature", "sensor.house_humidity"], "points_per_hour": 4, "show": {"graph": "bar"}}""",
            "x-census-mini-graph-card-two-axes-labels",
        )
        assertEquals(2.0, d.mg.pointsPerHour, 0.0)
        val b = d.graphs[1].bars(1, 2, d.mg.barSpacing)
        assertEquals(48, b.size)
        assertBar(listOf(494.83333333333337, 18.89932637043445, 81.10067362956555, 1.166666666666667, 68.0), bar(b, 47))
        assertEquals("a line has as many points as it asks for", 4.0, MiniGraphConfig(JSONObject("""{"entities": ["sensor.a", "sensor.b"], "points_per_hour": 4}""")).pointsPerHour, 0.0)
    }

    @Test
    fun aGroupsWindowEndsWithTheClocksDayOrHour() {
        fun end(group: String, at: String) = java.time.Instant.ofEpochMilli(MiniGraphData.windowEnd(group, java.time.Instant.parse(at).toEpochMilli(), CHICAGO)).toString()
        assertEquals("2026-11-13T06:00:00Z", end("date", "2026-11-12T16:08:00Z"))
        assertEquals("2026-11-12T17:00:00Z", end("hour", "2026-11-12T16:08:00Z"))
        assertEquals("2026-11-12T16:08:00Z", end("interval", "2026-11-12T16:08:00Z"))
        assertEquals("the day the clocks go back is 25 hours", "2026-11-02T06:00:00Z", end("date", "2026-11-01T05:30:00Z"))
        // `new Date("2026-11-01T06:30:00Z")` with `setHours(getHours() + 1)` and `setMinutes(0, 0)`, run in Node in Chicago.
        assertEquals("the first 1:30 of that night", "2026-11-01T08:00:00Z", end("hour", "2026-11-01T06:30:00Z"))
        assertEquals("the second", "2026-11-01T08:00:00Z", end("hour", "2026-11-01T07:30:00Z"))
        assertEquals("the hour before", "2026-11-01T06:00:00Z", end("hour", "2026-11-01T05:30:00Z"))
        assertEquals("the hour the clocks skip in March", "2026-03-08T08:00:00Z", end("hour", "2026-03-08T07:30:00Z"))
    }

    @Test
    fun aDenseGraphIsBuiltInPrimitiveArrays() {
        // The densest config native-options.json accepts: 744 hours at 120 points an hour, some 89,000 intervals, with
        // a state in each. Built in primitive arrays it needs about 14 MB here (the coords, the path, the fill and the
        // points, 8 bytes a number); a boxed Double per state and per path number (16 bytes each, plus a reference and
        // a list per interval) needs about twice that, on a 32-bit panel whose heap the browser engine shares.
        val mg = MiniGraphConfig(JSONObject("""{"type": "custom:mini-graph-card", "entities": ["sensor.a"], "hours_to_show": 744,
            "points_per_hour": 120, "show": {"points": true}}"""))
        val g = MiniGraphData.graphs(mg)[0]
        val n = 744 * 120
        val end = 1_794_499_680_000.0
        val times = DoubleArray(n) { end - (n - it - 0.5) * 30_000.0 }
        val states = DoubleArray(n) { 20.0 + kotlin.math.sin(it / 500.0) }
        val bean = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val id = Thread.currentThread().id
        val before = bean.getThreadAllocatedBytes(id)
        g.update(times, states, end)
        g.min = 19.0
        g.max = 21.0
        val coords = g.drawnCoords()
        val line = g.path(coords)
        val fill = g.fill(line, coords)
        val points = g.points(coords)
        val bytes = bean.getThreadAllocatedBytes(id) - before
        println("dense mini-graph: $n intervals, ${bytes / 1_000_000} MB allocated")
        assertEquals(n, coords.size)
        assertEquals(n - 1, points.size)
        assertEquals(4 * n + 4 + 4, fill.args.size)
        assertTrue("a dense graph allocated ${bytes / 1_000_000} MB (more than 18 MB: boxed numbers?)", bytes < 18_000_000)
    }

    @Test
    fun aThresholdColorIsResolvedOnceForAnyNumberOfPoints() {
        val mg = MiniGraphConfig(JSONObject("""{"entities": ["sensor.a", "sensor.b"], "line_color": ["red", "blue"],
            "color_thresholds": [{"value": 10, "color": "#0000ff"}, {"value": 20, "color": "#00ff00"}, {"value": 30, "color": "#ff0000"}]}"""))
        var resolved = 0
        val colors = MiniGraphColors(mg) { css -> resolved++; dev.glassworks.engine.vitro.cards.ButtonCardCss.color(css) }
        for (i in 0 until 10_000) colors.color(i / 250.0, 0)
        assertTrue("$resolved colors read for 10,000 points", resolved <= 5)
        assertEquals("half way between two", 0xFF008080.toInt(), colors.color(15.0, 0))
        assertEquals("as the state's own text gives it", colors.color("15", 0), colors.color(15.0, 0))
    }

    @Test
    fun aStateIsFormattedAsTheCardFormatsIt() {
        assertEquals("19.72", MiniGraphColors.formatState(MiniGraphColors.parseFloatJs("19.72"), null, "en"))
        assertEquals("2,026.3", MiniGraphColors.formatState(MiniGraphColors.parseFloatJs("2026.3"), null, "en"))
        assertEquals("21.4", MiniGraphColors.formatState(MiniGraphColors.parseFloatJs("21.40"), null, "en"))
        assertEquals("12.0", MiniGraphColors.formatState(12.0, 1, "en"))
        assertEquals("NaN", MiniGraphColors.formatState(MiniGraphColors.parseFloatJs("unavailable"), null, "en"))
    }

    private companion object {
        val CHICAGO: java.time.ZoneId = java.time.ZoneId.of("America/Chicago")

        /** The card's line in HA's frontend (the probe's `path.line`'s `d`). */
        const val LINE_D = "M0,90 0,90 Q 0,90 22.727272727272727,87.57831008160034 Q 45.45454545454545,85.15662016320067 " +
            "68.18181818181819,78.3663164947712 Q 90.9090909090909,71.57601282634172 113.63636363636364,62.551628418961826 " +
            "Q 136.36363636363637,53.52724401158193 159.0909090909091,43.22979731508288 Q 181.8181818181818,32.93235061858382 " +
            "204.54545454545453,24.172150565938313 Q 227.27272727272725,15.411950513292808 250,12.705975256646404 " +
            "Q 272.72727272727275,10 295.4545454545455,12.727033429849861 Q 318.1818181818182,15.454066859699722 " +
            "340.9090909090909,20.852616717317783 Q 363.6363636363636,26.251166574935844 386.3636363636364,37.31245064490646 " +
            "Q 409.09090909090907,48.373734714877074 431.81818181818176,58.047093732800455 Q 454.5454545454545,67.72045275072384 " +
            "477.27272727272725,76.44810835387301 Q 500,85.17576395702217 500,85.17576395702217"

        /** The card's points (the probe's `circle`s' `cx`, `cy`). */
        val POINTS = listOf(
            22.727272727272727 to 87.57831008160034, 68.18181818181819 to 78.3663164947712, 113.63636363636364 to 62.551628418961826,
            159.0909090909091 to 43.22979731508288, 204.54545454545453 to 24.172150565938313, 250.0 to 12.705975256646404,
            295.4545454545455 to 12.727033429849861, 340.9090909090909 to 20.852616717317783, 386.3636363636364 to 37.31245064490646,
            431.81818181818176 to 58.047093732800455, 477.27272727272725 to 76.44810835387301,
        )
    }
}
