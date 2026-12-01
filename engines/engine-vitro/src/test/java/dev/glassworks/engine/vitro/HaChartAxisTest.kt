/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Color
import dev.glassworks.engine.vitro.cards.ChartLine
import dev.glassworks.engine.vitro.cards.ECharts
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.LineChartSpec
import dev.glassworks.engine.vitro.cards.timeLabels
import dev.glassworks.engine.vitro.data.HaLocale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

/**
 * The time axis and the lines of HA's ECharts graphs, checked against ECharts 6.1.0 itself: the values below are what
 * `echarts/core` with HA's components (`src/resources/echarts/echarts.ts` at frontend 20261125.1) draws server-side in
 * America/Chicago, the parity home's zone, for the statistics graph's 30-day window of the corpus (#1037, #1038).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HaChartAxisTest {
    private val tz = TimeZone.getDefault()

    @Before
    fun chicago() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        HaLocale.deviceZoneChanged(null)
    }

    @After
    fun restore() {
        TimeZone.setDefault(tz)
        HaLocale.deviceZoneChanged(null)
    }

    /** 2026-10-13 10:00 CDT to 2026-11-12 09:00 CST: the first and last hourly statistic of a 30-day graph. */
    private val start = 1_791_903_600_000L
    private val end = 1_794_495_600_000L

    @Test
    fun aMonthsTicksStepAcrossTheClockChange() {
        // Days step by 4 inside each month, so October's run ends on Nov 2 (Oct 29 + 4 days, across the fall back),
        // and November's starts again on Nov 1, the month's tick (one level up).
        val ticks = ECharts.timeTicks(start, end, minInterval = ECharts.DAY).filter { !it.notNice }
        val days = ticks.map { java.util.Calendar.getInstance().apply { timeInMillis = it.value }.let { c -> "${c.get(java.util.Calendar.MONTH) + 1}/${c.get(java.util.Calendar.DAY_OF_MONTH)}" } }
        assertEquals(listOf("10/17", "10/21", "10/25", "10/29", "11/1", "11/2", "11/5", "11/9"), days)
        assertEquals(listOf(0, 0, 0, 0, 1, 0, 0, 0), ticks.map { it.level })
    }

    @Test
    fun theFinalLabelPassDrawsWhatTheEstimateHid() {
        val ticks = ECharts.timeTicks(start, end, minInterval = ECharts.DAY)
        val minutes = (end - start) / 60_000.0
        // The estimate lays the labels over the grid as configured (1 to 467 px), the final pass over the grid the
        // labels fit in (28.8 to 467 px). Nov 1 and Nov 2 overlap in both.
        val estimate: (Long) -> Double = { 1.0 + (it - start).toDouble() / (end - start) * 466.0 }
        val final: (Long) -> Double = { 28.8 + (it - start).toDouble() / (end - start) * 438.2 }
        // One pass, as when the grid doesn't move: the month's first day wins on its level.
        val once = timeLabels(ticks, final, minutes, 0f, Color.WHITE).map { it.text to it.bold }
        assertTrue(once.toString(), ("Nov 1" to true) in once)
        assertFalse(once.toString(), once.any { it.first == "Nov 2" })
        // Two passes: the estimate hid Nov 2, so the final pass takes it first and Nov 1 gives way, as HA draws it.
        val twice = timeLabels(ticks, final, minutes, 0f, Color.WHITE, estimate).map { it.text }
        assertEquals(listOf("Oct 17", "Oct 21", "Oct 25", "Oct 29", "Nov 2", "Nov 5", "Nov 9"), twice)
    }

    @Test
    fun theStatisticsGraphLabelsItsMonthLikeHa() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val ctx = dev.glassworks.engine.vitro.ui.VitroCardContext(
            context = activity, haBase = "http://192.0.2.1", store = dev.glassworks.engine.vitro.data.EntityStore(),
            theme = dev.glassworks.engine.vitro.theme.ThemeResolver.resolve(dev.glassworks.engine.vitro.theme.ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { end },
        )
        val xs = DoubleArray(721) { start + it * 3_600_000.0 }
        val ys = DoubleArray(721) { 21.5 + 1.8 * kotlin.math.sin(it / 3.0) }
        // statistics-chart: containLabel, so the outer bounds always move the grid (its y labels sit left of it).
        val spec = LineChartSpec(listOf(ChartLine(xs, ys, Color.BLUE)), start, end, "°C", 233f, true, minInterval = ECharts.DAY,
            labelMinutes = (end - start) / 60_000.0)
        val texts = HaLineChart.scene(spec, 468f, ctx).texts.map { it.text }
        assertTrue(texts.toString(), "Nov 2" in texts)
        assertFalse(texts.toString(), "Nov 1" in texts)
    }

    /** The x of each vertical 5 px tick under the lowest grid line in the divider strokes of [scene], and that line's y. */
    private fun timeTickXs(scene: dev.glassworks.engine.vitro.cards.ChartScene, divider: Int): List<Float> {
        val pts = scene.strokes.filter { it.color == divider }.flatMap { st ->
            val raw = st.path.approximate(0.1f)
            (raw.indices step 3).map { raw[it + 1] to raw[it + 2] }
        }
        val bottom = pts.maxOf { it.second }
        return pts.filter { it.second == bottom }.map { it.first }.distinct().sorted()
    }

    @Test
    fun aTickShowsOnlyUnderALabelDrawn() {
        // ECharts hides the tick of every label its overlap rules hid (syncLabelIgnoreToMajorTicks): the extent's
        // ends, whose labels aren't nice, and each label hideOverlap dropped.
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val ctx = dev.glassworks.engine.vitro.ui.VitroCardContext(
            context = activity, haBase = "http://192.0.2.1", store = dev.glassworks.engine.vitro.data.EntityStore(),
            theme = dev.glassworks.engine.vitro.theme.ThemeResolver.resolve(dev.glassworks.engine.vitro.theme.ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { end },
        )
        val divider = ctx.theme.dividerColor
        val xs = DoubleArray(721) { start + it * 3_600_000.0 }
        val ys = DoubleArray(721) { 21.5 + 1.8 * kotlin.math.sin(it / 3.0) }
        val spec = LineChartSpec(listOf(ChartLine(xs, ys, Color.BLUE)), start, end, "°C", 233f, true, minInterval = ECharts.DAY,
            labelMinutes = (end - start) / 60_000.0)
        val line = HaLineChart.scene(spec, 324f, ctx)
        val lineLabels = line.texts.filter { it.cy == line.texts.maxOf { t -> t.cy } }
        assertTrue(lineLabels.size < ECharts.timeTicks(start, end, minInterval = ECharts.DAY).size)
        assertEquals(lineLabels.map { ECharts.subPixel(it.x.toDouble(), 1f) }.sorted(), timeTickXs(line, divider))

        // The timeline over a day: one tick under each label, none at either end of the bar.
        val dayStart = end - 24 * 3_600_000L
        val row = dev.glassworks.engine.vitro.cards.TimelineRow("binary_sensor.occupancy", "Occupancy",
            listOf(dev.glassworks.engine.vitro.cards.TimelineState("off", "Off", dayStart.toDouble())))
        val timeline = dev.glassworks.engine.vitro.cards.HaTimelineChart.scene(listOf(row), emptyMap(), dayStart, end, 0f, 292f, ctx)
        val timeLabels = timeline.texts.filter { it.cy == timeline.texts.maxOf { t -> t.cy } }
        assertTrue(timeLabels.isNotEmpty())
        assertEquals(timeLabels.map { ECharts.subPixel(it.x.toDouble(), 1f) }.sorted(), timeTickXs(timeline, divider))
    }

    @Test
    fun aHistoryStepLineLandsWhereHasCanvasDrawsIt() {
        // A pressure that reads 1013, 1014 at 10:50, 1013 again at 11:40, on the history graph's chart (466 x 233 CSS px,
        // the y axis fixed at 1012 to 1020 and 50 px wide). HA's page puts that grid at y 18.278, 194.47 tall (read
        // from its ECharts instance on the parity home), and draws it into a 699 x 349 px canvas at 1.5x.
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val t0 = 1_794_499_200_000L // 2026-11-12 10:00 CST
        val t1 = t0 + 50 * 60_000L
        val t2 = t0 + 100 * 60_000L
        val tEnd = t0 + 230 * 60_000L
        val ctx = dev.glassworks.engine.vitro.ui.VitroCardContext(
            context = activity, haBase = "http://192.0.2.1", store = dev.glassworks.engine.vitro.data.EntityStore(),
            theme = dev.glassworks.engine.vitro.theme.ThemeResolver.resolve(dev.glassworks.engine.vitro.theme.ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { tEnd },
        )
        val line = ChartLine(
            doubleArrayOf(t0.toDouble(), t1.toDouble(), t2.toDouble(), tEnd.toDouble()),
            doubleArrayOf(1013.0, 1014.0, 1013.0, 1013.0), Color.BLUE, 1.5f, step = true,
        )
        val spec = LineChartSpec(listOf(line), t0, tEnd, "hPa", 233f, false, 1012.0, 1020.0, paddingYAxis = 50f)
        val path = HaLineChart.scene(spec, 466f, ctx).strokes.single { it.color == Color.BLUE }.path
        val raw = path.approximate(0.1f)
        val pts = ArrayList<Pair<Float, Float>>()
        for (i in raw.indices step 3) {
            val p = raw[i + 1] to raw[i + 2]
            if (pts.lastOrNull() != p) pts += p
        }
        // step: "end": each value holds until the next sample's own time, then the line turns there.
        assertEquals(pts.toString(), 6, pts.size)
        val ys = pts.map { it.second.toDouble() }
        val y1013 = 18.278 + 7.0 / 8 * 194.47
        val y1014 = 18.278 + 6.0 / 8 * 194.47
        listOf(y1013, y1013, y1014, y1014, y1013, y1013).forEachIndexed { i, y -> assertEquals("y of corner $i", y, ys[i], 0.01) }
        val xs = pts.map { it.first.toDouble() }
        assertEquals(xs[1], xs[2], 1e-3)
        assertEquals(xs[3], xs[4], 1e-3)
        val perMs = (xs[5] - xs[0]) / (tEnd - t0)
        assertEquals(xs[0] + (t1 - t0) * perMs, xs[1], 1e-3)
        assertEquals(xs[0] + (t2 - t0) * perMs, xs[3], 1e-3)
        // The canvas bitmap is 233 * 1.5 = 349.5 rows truncated to 349, shown 349.5 rows tall: 1013 lands on device row
        // 283.06, not 282.66, as in HA's screenshot. The width, 699 px, is whole: no stretch.
        assertEquals(349.5f / 349f, ECharts.canvasStretch(233f, 1.5f), 1e-6f)
        assertEquals(1f, ECharts.canvasStretch(466f, 1.5f), 0f)
        assertEquals(1f, ECharts.canvasStretch(699f / 1.5f, 1.5f), 0f)
        assertEquals(283.06, y1013 * 1.5 * ECharts.canvasStretch(233f, 1.5f), 0.01)
    }

    @Test
    fun aBoundPastTheDataTurnsTheAxisOver() {
        // max_y_axis: 2 under pressures of 1013 to 1019 (ECharts 6.1.0: extent [0, 1012.88], ticks every 200, the axis
        // inverse); min_y_axis: 2000 over them ([1019.12, 2000]).
        val under = ECharts.valueScale(1013.0, 1019.0, null, 2.0, 0.02)
        assertTrue(under.inverse)
        assertEquals(0.0, under.min, 0.0)
        assertEquals(1012.88, under.max, 1e-9)
        assertEquals(listOf(0.0, 200.0, 400.0, 600.0, 800.0, 1000.0, 1012.88), under.ticks)
        val over = ECharts.valueScale(1013.0, 1019.0, 2000.0, null, 0.02)
        assertTrue(over.inverse)
        assertEquals(1019.12, over.min, 1e-9)
        assertEquals(2000.0, over.max, 0.0)
        assertFalse(ECharts.valueScale(1013.0, 1019.0, null, null, 0.02).inverse)
    }

    @Test
    fun axisLinesSnapToTheHalfPixelAsZrenderDoes() {
        // subPixelOptimize(position, 1, true): a 1 px line centered on a half pixel, rounding half up.
        assertEquals(10.5f, ECharts.subPixel(10.0, 1f), 0f)
        assertEquals(10.5f, ECharts.subPixel(10.2, 1f), 0f)
        assertEquals(10.5f, ECharts.subPixel(10.7, 1f), 0f)
        assertEquals(11.5f, ECharts.subPixel(10.8, 1f), 0f)
        assertEquals(0.5f, ECharts.subPixel(-0.2, 1f), 0f)
        // A 2 px line sits on whole pixels.
        assertEquals(10.0f, ECharts.subPixel(10.2, 2f), 0f)
        assertEquals(11.0f, ECharts.subPixel(10.8, 2f), 0f)
        // No width, no snap.
        assertEquals(10.2f, ECharts.subPixel(10.2, 0f), 1e-6f)
    }

    @Test
    fun aStepLineTurnsAtTheNextSamplesTime() {
        // step: "end" (turnPointsIntoStep): each value holds until the next sample's time, never a sample later.
        val (px, py) = ECharts.stepEnd(doubleArrayOf(0.0, 10.0, 25.0), doubleArrayOf(1.0, 2.0, 3.0))
        assertEquals(listOf(0.0, 10.0, 10.0, 25.0, 25.0), px.toList())
        assertEquals(listOf(1.0, 1.0, 2.0, 2.0, 3.0), py.toList())
        // The history graph's series start each value at its own last change, as HA's pushData does.
        val entity = dev.glassworks.engine.vitro.cards.LineEntity("sensor.pressure", "Pressure", listOf(
            dev.glassworks.engine.vitro.cards.LineState("1013.0", 1_000.0),
            dev.glassworks.engine.vitro.cards.LineState("1014.0", 61_000.0),
            dev.glassworks.engine.vitro.cards.LineState("1013.0", 121_000.0),
        ))
        val theme = dev.glassworks.engine.vitro.theme.ThemeResolver.resolve(dev.glassworks.engine.vitro.theme.ThemeCatalog(), true)
        val series = dev.glassworks.engine.vitro.cards.HaHistoryLines.series(
            entity, 200_000.0, 10_000_000.0, "Pressure", null, true, theme, intArrayOf(0), null,
        ).single()
        assertEquals(listOf(1_000.0, 61_000.0, 121_000.0, 200_000.0), series.xs.toList())
        assertEquals(listOf(1013.0, 1014.0, 1013.0, 1013.0), series.ys.toList())
    }
}
