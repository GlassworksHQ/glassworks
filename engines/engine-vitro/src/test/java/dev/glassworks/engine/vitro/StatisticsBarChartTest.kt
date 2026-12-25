/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Color
import android.graphics.PathMeasure
import android.graphics.RectF
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.StatisticsBarChart
import dev.glassworks.engine.vitro.cards.StatisticsChartData
import dev.glassworks.engine.vitro.cards.barColumns
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.energy.EnergyRange
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDateTime
import java.time.ZoneId

/** `statistics-graph` with `chart_type: bar` (#3954), against `statistics-chart-data.ts` and ECharts 6.1.0's `barGrid.ts`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StatisticsBarChartTest {
    private val hour = 3_600_000L
    private val start = 1_790_000_000_000L / hour * hour
    private val blue = 0xFF4269D0.toInt()

    private fun row(i: Int, vararg values: Pair<String, Double?>, step: Long = hour) =
        JSONObject().put("start", start + i * step).put("end", start + (i + 1) * step).also { for ((k, v) in values) it.put(k, v ?: JSONObject.NULL) }

    private fun input(
        rows: List<JSONObject>, types: List<String>, now: Long, period: String? = "hour", hideLegend: Boolean = false,
        current: Double? = null, min: Double? = null, max: Double? = null, bars: Boolean = true, unit: String = "kWh",
    ) = StatisticsChartData.Input(
        ids = listOf("sensor.t"), result = JSONObject().put("sensor.t", JSONArray(rows)), statTypes = types, hideLegend = hideLegend,
        names = mapOf("sensor.t" to "T"), current = mapOf("sensor.t" to current), statUnits = mapOf("sensor.t" to unit), unit = unit,
        colors = listOf(blue), nowMs = now, minYAxis = min, maxYAxis = max, fitYData = false, period = period, bars = bars,
    )

    private fun prepare(input: StatisticsChartData.Input, width: Float = 466f) = StatisticsChartData.prepare(input, width, 1.5f)
    private fun chart(input: StatisticsChartData.Input) = prepare(input).bars!!
    private fun scene(input: StatisticsChartData.Input) = chart(input).scene(466f, 233f, chartTestContext(input.nowMs))
    private fun box(f: ChartScene.Fill) = RectF().also { @Suppress("DEPRECATION") f.path.computeBounds(it, true) }

    @Test
    fun anHoursBarStandsInItsMiddleAndADaysAtItsStart() {
        val rows = (0 until 3).map { row(it, "change" to 1.0 + it) }
        val now = start + 5 * hour
        assertArrayEquals(DoubleArray(3) { start + (it + 0.5) * hour }, chart(input(rows, listOf("change"), now)).series.single().xs, 0.0)
        assertArrayEquals(DoubleArray(3) { start + it.toDouble() * hour }, chart(input(rows, listOf("change"), now, period = "day")).series.single().xs, 0.0)
    }

    /** `minmax` can keep as many as there were and still not all of them: two alike in a frame are the first of them twice. */
    @Test
    fun asManyBarsAreNotTheSameBars() {
        val all = StatisticsBarChart.Bars(DoubleArray(600) { it.toDouble() }, DoubleArray(600) { (it / 2 % 7).toDouble() }, blue, blue)
        val kept = all.sampled(300f)
        assertEquals(600, kept.xs.size)
        assertArrayEquals(DoubleArray(600) { (it / 2 * 2).toDouble() }, kept.xs, 0.0)
        // All of them are the same ones, without a copy.
        assertTrue(all.sampled(1_000f) === all && all.within(0, 600) === all)
    }

    @Test
    fun theStateNowIsABarOfItsOwnOnlyRightAfterTheLastBucketBegan() {
        val rows = (0 until 3).map { row(it, "mean" to 20.0, "sum" to 5.0 + it) }
        val began = start + 2 * hour
        fun last(now: Long, type: String) = chart(input(rows, listOf(type), now, current = 21.5)).series.single().let { it.xs.size to it.ys.last() }
        assertEquals(4 to 21.5, last(began + 600_000, "mean"))
        assertEquals(3 to 20.0, last(began + 600_001, "mean"))
        // A sum isn't the entity's state.
        assertEquals(3 to 2.0, last(began + 600_000, "sum"))
    }

    @Test
    fun colorsFollowTheTypesShown() {
        val rows = (0 until 3).map { row(it, "min" to 1.0, "mean" to 2.0, "max" to 3.0, "state" to 1.0, "change" to 1.0) }
        fun colors(vararg types: String, hide: Boolean = false) =
            chart(input(rows, types.toList(), start + 9 * hour, hideLegend = hide)).series.map { Color.alpha(it.fill) to Color.alpha(it.border) }
        assertEquals(listOf(0x7F to 0xFF), colors("mean"))
        // Two of the three: a band's edges are paler inside.
        assertEquals(listOf(0x3F to 0xFF, 0x3F to 0xFF), colors("max", "min"))
        assertEquals(listOf(0x3F to 0x7F, 0x7F to 0xFF, 0x3F to 0x7F), colors("max", "mean", "min"))
        assertEquals(listOf(0x3F to 0, 0x7F to 0xFF, 0x3F to 0), colors("max", "mean", "min", hide = true))
        // Next to the state, what it changed by has the paler border.
        assertEquals(listOf(0x7F to 0x7F, 0x7F to 0xFF), colors("change", "state"))
        assertEquals(listOf(0x7F to 0xFF), colors("change"))
        // The legend's dots are the bars' insides.
        assertEquals(listOf(0x3F, 0x7F, 0x3F), prepare(input(rows, listOf("max", "mean", "min"), start + 9 * hour)).legend.map { Color.alpha(it.color) })
    }

    @Test
    fun linesOfWhatChangedArePalerNextToTheState() {
        val rows = (0 until 3).map { row(it, "state" to 1.0, "change" to 1.0, "sum" to 2.0) }
        fun colors(vararg types: String, hide: Boolean = false) =
            prepare(input(rows, types.toList(), start + 9 * hour, hideLegend = hide, bars = false)).lines.map { Color.alpha(it.color) }
        assertEquals(listOf(0x7F, 0xFF, 0x7F), colors("change", "state", "sum"))
        assertEquals("hidden with the legend", listOf(0, 0xFF, 0), colors("change", "state", "sum", hide = true))
        assertEquals("on their own", listOf(0xFF, 0xFF), colors("change", "sum"))
    }

    @Test
    fun barsStandOnZeroAndHangBelowIt() {
        val s = scene(input(listOf(row(0, "change" to 4.0), row(1, "change" to -2.0), row(2, "change" to null), row(3, "change" to 0.0)), listOf("change"), start + 9 * hour))
        val b = box(s.fills.single())
        val zero = s.texts.single { it.text == "0" }.cy
        val four = s.texts.single { it.text == "4" }.cy
        val two = s.texts.single { it.text == "−2" || it.text == "-2" }.cy
        // Each inside its column by half its 1.5 px border.
        assertEquals(four + 0.75f, b.top, 0.01f)
        assertEquals(two - 0.75f, b.bottom, 0.01f)
        assertTrue(zero in b.top..b.bottom)
        assertTrue(s.strokes.last().miter)
    }

    @Test
    fun barsNoWiderThanTheirBorderAreAllDrawn() {
        val rows = (0 until 30).map { row(it, "change" to 1.0 + it % 7, "mean" to 2.0 + it % 5) }
        val input = input(rows, listOf("change", "mean"), start + 99 * hour)
        for (width in 90..130) {
            val s = chart(input).scene(width.toFloat(), 233f, chartTestContext(input.nowMs))
            val boxes = s.strokes.filter { it.miter }.sumOf { b -> PathMeasure(b.path, false).let { m -> var n = 1; while (m.nextContour()) n++; n } }
            val drawn = boxes + s.order.filterIsInstance<ChartScene.Lines>().sumOf { it.points.size / 4 }
            assertEquals("$width px", 60, drawn)
        }
    }

    @Test
    fun aBarIsCutToAnAxisThatDoesNotStartAtZero() {
        val s = scene(input(listOf(row(0, "mean" to 60.0), row(1, "mean" to 90.0), row(2, "mean" to 10.0)), listOf("mean"), start + 9 * hour, min = 40.0, max = 70.0))
        val b = box(s.fills.single())
        assertEquals(s.texts.single { it.text == "40" }.cy, b.bottom, 0.01f)
        assertEquals(s.texts.single { it.text == "70" }.cy, b.top, 0.01f)
    }

    @Test
    fun aLoneBarTakesMostOfTheAxis() {
        val s = scene(input(listOf(row(0, "change" to 4.0)), listOf("change"), start + 9 * hour, period = "day"))
        val b = box(s.fills.single())
        // 0.8 of the grid is its place, and 31% of that stays empty; the energy charts' 50 px at most isn't here.
        assertTrue("${b.width()}", b.width() > 200f)
    }

    @Test
    fun overAPickedPeriodTheAxisEndsWhereTheLastBarStands() {
        val zone = ZoneId.of("America/Chicago")
        fun at(s: String) = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()
        val range = EnergyRange(at("2026-11-01T00:00"), at("2026-11-30T23:59:59.999"))
        fun end(period: Any) = StatisticsBarChart.toLastPlace(range, period, zone).end
        assertEquals(at("2026-11-30T23:30"), end("hour"))
        assertEquals(at("2026-11-30T00:00"), end("day"))
        assertEquals(at("2026-11-30T00:00"), end("week"))
        assertEquals(at("2026-11-01T00:00"), end("month"))
        assertEquals(range.end, end("5minute"))
    }

    @Test
    fun columnsShareAPlaceAsEChartsDividesIt() {
        assertEquals(0f, barColumns(100f, 0).first, 0f)
        val (one, at) = barColumns(100f, 1)
        assertEquals(69f, one, 1e-3f)
        assertEquals(-34.5f, at[0], 1e-3f)
        val (two, both) = barColumns(100f, 2)
        assertEquals(73f / 2.1f, two, 1e-3f)
        assertEquals(1.1f * two, both[1] - both[0], 1e-3f)
        assertEquals(50f, barColumns(1000f, 1, widest = 50f).first, 0f)
        // Never thinner than a pixel, even past their place.
        assertEquals(1f, barColumns(0.2f, 3).first, 0f)
    }

    @Test
    fun moreBarsThanPixelsKeepEachFramesEnds() {
        val v = DoubleArray(100) { (it % 7).toDouble() }
        assertArrayEquals(IntArray(100) { it }, StatisticsBarChart.minmaxIndices(v, 80f))
        val keep = StatisticsBarChart.minmaxIndices(v, 25f)
        assertEquals(50, keep.size)
        assertEquals(listOf(0, 3, 6, 7), keep.take(4))
        // A frame of one value gives it twice, as ECharts does.
        assertEquals(listOf(0, 0), StatisticsBarChart.minmaxIndices(DoubleArray(40), 10f).take(2))
    }

    @Test
    fun aRowWithNothingAskedForLeavesTheAxesBlank() {
        val out = prepare(input(listOf(row(0, "change" to 4.0)), listOf("mean"), start + 9 * hour))
        assertTrue(out.empty)
        assertNull(out.bars)
        assertNotNull(prepare(input(listOf(row(0, "mean" to 4.0)), listOf("mean"), start + 9 * hour)).bars)
    }

    @Test
    fun onlyLinesAndPlainBarsAreNative() {
        fun reasons(more: String) = NativeOptions.cardReasons("statistics-graph", JSONObject("""{"type":"statistics-graph","entities":["sensor.t"],$more}"""))
        assertEquals(emptyList<String>(), reasons(""""chart_type":"bar""""))
        assertEquals(emptyList<String>(), reasons(""""chart_type":"line""""))
        for (type in listOf("bar-stack", "line-stack")) assertEquals(1, reasons(""""chart_type":"$type"""").size)
        assertEquals(1, reasons(""""chart_type":"bar","logarithmic_scale":true""").size)
    }

    /** What a month of hourly values of four entities costs next to the same data as lines; prints, doesn't judge. */
    @Test
    fun buildTimeNextToTheLines() {
        val ids = List(4) { "sensor.t$it" }
        val now = start + 720 * hour
        val result = JSONObject()
        for ((k, id) in ids.withIndex()) result.put(id, JSONArray((0 until 720).map { row(it, "min" to 10.0 + k + it % 5, "mean" to 15.0 + k + it % 7, "max" to 20.0 + k + it % 11) }))
        fun input(bars: Boolean) = StatisticsChartData.Input(
            ids = ids, result = result, statTypes = listOf("min", "mean", "max"), hideLegend = false, names = emptyMap(), current = emptyMap(),
            statUnits = emptyMap(), unit = "kWh", colors = List(4) { blue }, nowMs = now, minYAxis = null, maxYAxis = null, fitYData = false, period = "hour", bars = bars,
        )
        val ctx = chartTestContext(now)
        fun median(f: () -> Unit) = List(30) { val t = System.nanoTime(); f(); (System.nanoTime() - t) / 1e6 }.drop(10).sorted()[10]
        val (lines, bars) = input(false) to input(true)
        val l = prepare(lines); val b = prepare(bars).bars!!
        println("BUILD off the frame: lines %.2f ms, bars %.2f ms".format(median { prepare(lines) }, median { prepare(bars) }))
        println("BUILD scene: lines %.2f ms, bars %.2f ms".format(median { HaLineChart.scene(l.spec(233f), 466f, ctx) }, median { b.scene(466f, 233f, ctx) }))
        val s = b.scene(466f, 233f, ctx)
        // Bars a pixel wide are lines, in one call for each series: as paths they took an S1 0.3 s.
        val thin = s.order.filterIsInstance<ChartScene.Lines>()
        assertEquals(12, thin.size)
        // Twelve columns of a pixel are wider than an hour's place: at both ends some stand past the grid, which cuts them.
        val all = b.series.sumOf { it.xs.size }
        assertTrue("${thin.sumOf { it.points.size / 4 }} of $all", thin.sumOf { it.points.size / 4 } in all - 100..all)
        assertEquals(0, s.fills.size)
    }
}
