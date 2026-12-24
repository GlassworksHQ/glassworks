/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import dev.glassworks.engine.vitro.cards.ChartLine
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.ECharts
import dev.glassworks.engine.vitro.cards.TimeAxis
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.LineChartSpec
import dev.glassworks.engine.vitro.cards.inWindow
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
        val ticks = TimeAxis.timeTicks(start, end, minInterval = ECharts.DAY).filter { !it.notNice }
        val days = ticks.map { java.util.Calendar.getInstance().apply { timeInMillis = it.value }.let { c -> "${c.get(java.util.Calendar.MONTH) + 1}/${c.get(java.util.Calendar.DAY_OF_MONTH)}" } }
        assertEquals(listOf("10/17", "10/21", "10/25", "10/29", "11/1", "11/2", "11/5", "11/9"), days)
        assertEquals(listOf(0, 0, 0, 0, 1, 0, 0, 0), ticks.map { it.level })
    }

    @Test
    fun aYearsTicksAreEveryOtherMonth() {
        // A sixth of a year is over two of ECharts' months, which are 30 days.
        val zone = java.time.ZoneId.of("America/Chicago")
        fun at(year: Int) = java.time.LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val ticks = TimeAxis.timeTicks(at(2026), at(2027) - 1, minInterval = 28 * ECharts.DAY).filter { !it.notNice }
        assertEquals(listOf(1, 3, 5, 7, 9, 11), ticks.map { java.time.Instant.ofEpochMilli(it.value).atZone(zone).monthValue })
    }

    private fun ms(local: String) = java.time.LocalDateTime.parse(local).atZone(java.time.ZoneId.of("America/Chicago")).toInstant().toEpochMilli()

    /** ECharts' labelled ticks of an axis, as local times with their level. */
    private fun nice(from: String, to: String, minInterval: Long? = null) = TimeAxis.timeTicks(ms(from), ms(to), minInterval = minInterval).filter { !it.notNice }
        .map { java.time.Instant.ofEpochMilli(it.value).atZone(java.time.ZoneId.of("America/Chicago")).toLocalDateTime().toString().substring(5) to it.level }

    /** The expected ticks here are ECharts 6.1.0's own, in America/Chicago. */
    @Test
    fun fourHoursStepByTheHour() {
        // Midnight is a day's tick and an hour's: ECharts counts it for both, and stops before the minutes (#3873).
        assertEquals(listOf("12-22T21:00" to 0, "12-22T22:00" to 0, "12-22T23:00" to 0, "12-23T00:00" to 1), nice("2026-12-22T20:00:07", "2026-12-23T00:00:07"))
    }

    @Test
    fun aDayWithAClockChangeStepsByTheClocksHours() {
        val hours = listOf("00", "04", "08", "12", "16", "20")
        assertEquals("fall back", hours.map { "11-01T$it:00" }, nice("2026-11-01T00:00", "2026-11-01T23:59").map { it.first })
        assertEquals("spring forward", hours.map { "03-08T$it:00" }, nice("2026-03-08T00:00", "2026-03-08T23:59").map { it.first })
    }

    @Test
    fun aDaysFirstMidnightCountsNoMoreThanItsHours() {
        // Both ends are in the same day, so ECharts has no level for days (#3896). The next midnight is one.
        assertEquals(List(6) { 0 }, nice("2026-11-12T00:00", "2026-11-12T23:59").map { it.second })
        assertEquals(listOf(1, 0, 0, 0, 0, 0, 1), nice("2026-11-12T00:00", "2026-11-13T00:00").map { it.second })
    }

    @Test
    fun aHistoryOverTwoDaysHasOneTickADay() {
        val (from, to) = ms("2026-11-09T10:30") to ms("2026-11-12T10:30")
        val ctx = chartTestContext(to)
        fun bottom(s: dev.glassworks.engine.vitro.cards.ChartScene) = s.texts.filter { it.cy == s.texts.maxOf { t -> t.cy } }.map { it.text }
        val line = ChartLine(doubleArrayOf(from.toDouble(), to.toDouble()), doubleArrayOf(20.0, 21.0), Color.BLUE, step = true)
        val spec = LineChartSpec(listOf(line), from, to, "°C", 233f, false)
        assertEquals("line", listOf("Tue", "Wed", "Thu"), bottom(HaLineChart.scene(spec, 466f, ctx)))
        val row = dev.glassworks.engine.vitro.cards.TimelineRow("binary_sensor.occupancy", "Occupancy",
            listOf(dev.glassworks.engine.vitro.cards.TimelineState("off", "Off", from.toDouble())))
        assertEquals("timeline", listOf("Tue", "Wed", "Thu"),
            bottom(dev.glassworks.engine.vitro.cards.HaTimelineChart.scene(listOf(row), emptyMap(), from, to, 0f, 466f, ctx)))
    }

    @Test
    fun aStacksSumHasNoMoreDecimalsThanItsParts() {
        assertEquals(1.2, ECharts.addSafe(0.8, 0.4), 0.0)
        assertEquals(0.3, ECharts.addSafe(0.1, 0.2), 0.0)
        assertEquals(-1.6, ECharts.addSafe(-0.7, -0.9), 0.0)
        // A sensor's mean has every decimal a number holds: the plain sum.
        assertEquals(0.123456789012345 + 0.3, ECharts.addSafe(0.123456789012345, 0.3), 0.0)
        val r = java.util.Random(3)
        repeat(20_000) {
            val a = Math.round(r.nextDouble() * 2e6 - 1e6) / Math.pow(10.0, r.nextInt(7).toDouble())
            val b = Math.round(r.nextDouble() * 2e6 - 1e6) / Math.pow(10.0, r.nextInt(7).toDouble())
            assertEquals("$a + $b", ECharts.roundTo(a + b, maxOf(ECharts.precision(a), ECharts.precision(b))), ECharts.addSafe(a, b), 0.0)
        }
        // So an axis that ends on the sum isn't a step longer.
        assertEquals(1.2, ECharts.valueScale(0.0, ECharts.addSafe(0.8, 0.4), null, null, 0.0).max, 0.0)
        assertEquals(1.4, ECharts.valueScale(0.0, 0.8 + 0.4, null, null, 0.0).max, 0.0)
    }

    @Test
    fun aTextIsCutWhereTheCanvasLibraryGuesses() {
        // Letters 1 wide, but any that isn't ASCII is taken for 2 by the first guess, and the text for what it is after it.
        fun cut(text: String, room: Int) = dev.glassworks.engine.vitro.cards.ZrText.truncate(text, room.toDouble(), { it.length.toDouble() }) { if (it.code > 127) 2.0 else 1.0 }
        assertEquals("Heat pump", cut("Heat pump", 10))
        assertEquals("Heat p...", cut("Heat pump one", 10))
        assertEquals("the guess stops early", "אבג...", cut("אבגדהוזחטיכ", 10))
        assertEquals("no room for the dots either", "He", cut("Heat", 3))
    }

    @Test
    fun aTextWrapsAsTheCanvasLibraryWrapsIt() {
        fun wrap(text: String, room: Int) = dev.glassworks.engine.vitro.cards.ZrText.wrap(text, room.toDouble()) { if (it.code > 0x2FFF) 2.0 else 1.0 }
        assertEquals(listOf("Heat ", "pump"), wrap("Heat pump", 6))
        assertEquals("a word too long for a line is cut where it's full", listOf("Wasch", "masch", "ine"), wrap("Waschmaschine", 5))
        assertEquals("Chinese and Japanese break anywhere", listOf("洗濯", "乾燥", "機"), wrap("洗濯乾燥機", 5))
        assertEquals("and a line may end after these", listOf("Fridge/", "freezer"), wrap("Fridge/freezer", 9))
        assertEquals(listOf("a", "b"), wrap("a\nb", 9))
        assertEquals("a space that doesn't fit starts the next line", listOf("Heat", " pump"), wrap("Heat pump", 4).let { listOf(it[0], it.drop(1).joinToString("")) })
    }

    @Test
    fun theFinalLabelPassDrawsWhatTheEstimateHid() {
        val ticks = TimeAxis.timeTicks(start, end, minInterval = ECharts.DAY)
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

    /** A day's axis as GeckoView labels it on the energy charts at 324 and 150 px: the day gives way to 4:00 AM beside it. */
    @Test
    fun theFirstLabelGivesWayToTheOneItTouches() {
        val day = java.time.LocalDate.of(2026, 11, 12).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val last = day + 24 * 3_600_000L - 1
        fun labels(estimate: Double, final: Double): List<String> {
            fun over(width: Double): (Long) -> Double = { (it - day).toDouble() / (last - day) * width }
            return timeLabels(TimeAxis.timeTicks(day, last), over(final), 1440.0, 0f, Color.WHITE, over(estimate)).map { it.text.replace('\u202F', ' ') }
        }
        assertEquals("324 px", listOf("8:00 AM", "4:00 PM"), labels(288.0, 254.0))
        assertEquals("150 px", listOf("8:00 AM"), labels(114.0, 87.5))
        assertEquals("150 px without values beside it", listOf("8:00 AM", "8:00 PM"), labels(114.0, 109.0))
        assertEquals("with room for it", listOf("Nov 12", "4:00 AM", "8:00 AM", "12:00 PM", "4:00 PM", "8:00 PM"), labels(620.0, 590.0))
    }

    @Test
    fun theStatisticsGraphLabelsItsMonthLikeHa() {
        val ctx = chartTestContext(end)
        val xs = DoubleArray(721) { start + it * 3_600_000.0 }
        val ys = DoubleArray(721) { 21.5 + 1.8 * kotlin.math.sin(it / 3.0) }
        // statistics-chart: containLabel, so the outer bounds always move the grid (its y labels sit left of it).
        val spec = LineChartSpec(listOf(ChartLine(xs, ys, Color.BLUE)), start, end, "°C", 233f, true, minInterval = ECharts.DAY,
            labelMinutes = (end - start) / 60_000.0)
        val texts = HaLineChart.scene(spec, 468f, ctx).texts.map { it.text }
        assertTrue(texts.toString(), "Nov 2" in texts)
        assertFalse(texts.toString(), "Nov 1" in texts)
    }

    @Test
    @Config(sdk = [29], qualifiers = "hdpi")
    fun statisticsTicksKeepTheirMarginAcrossWarmDraws() {
        // #1333, b551: the six values were on the grid line on just one of six wide charts.
        val ctx = chartTestContext(end)
        val xs = DoubleArray(8641) { start + it * 300_000.0 }
        val ys = DoubleArray(xs.size) { 21.5 + 1.8 * kotlin.math.sin(it / 46.0) }
        val spec = LineChartSpec(listOf(ChartLine(xs, ys, Color.BLUE)), start, end, "°C", 319f, true)
        val density = 1.5f
        fun draw(width: Int, height: Float): List<Int> {
            val view = ChartView(ctx.context, density).apply {
                heightCss = height
                setSizedScene { w, h -> HaLineChart.scene(spec, w, ctx, h) }
                layout(0, 0, width, Math.round(height * density))
            }
            val bitmap = Bitmap.createBitmap(width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap))
                val scene = requireNotNull(view.builtScene)
                val left = scene.strokes.first().path.approximate(0.1f)[1]
                val ticks = scene.texts.filter { it.align == Paint.Align.RIGHT }
                assertEquals(listOf("19", "20", "21", "22", "23", "24"), ticks.map { it.text })
                assertEquals(scene.texts, scene.order.takeLast(scene.texts.size))
                return ticks.map { tick ->
                    assertEquals("tick ${tick.text} at width $width", 8f, left - tick.x, 0.001f)
                    val cy = Math.round(tick.cy * density)
                    (0 until Math.round(left * density)).first { x ->
                        (cy - 9..cy + 9).any { y -> Color.alpha(bitmap.getPixel(x, y)) > 150 }
                    }
                }
            } finally {
                bitmap.recycle()
            }
        }
        repeat(4) { draw(958, 319f) }
        for ((width, height) in listOf(697 to 232f, 958 to 319f)) {
            assertEquals(draw(width, height), draw(width, height))
        }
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
        val ctx = chartTestContext(end)
        val divider = ctx.theme.dividerColor
        val xs = DoubleArray(721) { start + it * 3_600_000.0 }
        val ys = DoubleArray(721) { 21.5 + 1.8 * kotlin.math.sin(it / 3.0) }
        val spec = LineChartSpec(listOf(ChartLine(xs, ys, Color.BLUE)), start, end, "°C", 233f, true, minInterval = ECharts.DAY,
            labelMinutes = (end - start) / 60_000.0)
        val line = HaLineChart.scene(spec, 324f, ctx)
        val lineLabels = line.texts.filter { it.cy == line.texts.maxOf { t -> t.cy } }
        assertTrue(lineLabels.size < TimeAxis.timeTicks(start, end, minInterval = ECharts.DAY).size)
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
        // the y axis fixed at 1012 to 1020 and 50 px wide). HA's page in GeckoView puts that grid at y 17.9 (half a
        // 12 px label box, the unit's name's box above it, less ECharts' 0.1 touch threshold) and 20 px above the bottom
        // (8 + a 12 px label box), so 195.1 tall, and draws it into a 699 x 349 px canvas at 1.5x.
        val t0 = 1_794_499_200_000L // 2026-11-12 10:00 CST
        val t1 = t0 + 50 * 60_000L
        val t2 = t0 + 100 * 60_000L
        val tEnd = t0 + 230 * 60_000L
        val ctx = chartTestContext(tEnd)
        val line = ChartLine(
            doubleArrayOf(t0.toDouble(), t1.toDouble(), t2.toDouble(), tEnd.toDouble()),
            doubleArrayOf(1013.0, 1014.0, 1013.0, 1013.0), Color.BLUE, 1.5f, step = true,
        )
        val spec = LineChartSpec(listOf(line), t0, tEnd, "hPa", 233f, false, 1012.0, 1020.0, paddingYAxis = 50f)
        val scene = HaLineChart.scene(spec, 466f, ctx)
        // History uses 5 px from the shared grid edge, even when padding exceeds the widest label.
        val labelXs = scene.texts.filter { it.align == Paint.Align.RIGHT }.map { it.x }.distinct()
        assertEquals(listOf(45f), labelXs)
        val path = scene.strokes.single { it.color == Color.BLUE }.path
        val raw = path.approximate(0.1f)
        val pts = ArrayList<Pair<Float, Float>>()
        for (i in raw.indices step 3) {
            val p = raw[i + 1] to raw[i + 2]
            if (pts.lastOrNull() != p) pts += p
        }
        // step: "end": each value holds until the next sample's own time, then the line turns there.
        assertEquals(pts.toString(), 6, pts.size)
        val ys = pts.map { it.second.toDouble() }
        val y1013 = 17.9 + 7.0 / 8 * 195.1
        val y1014 = 17.9 + 6.0 / 8 * 195.1
        listOf(y1013, y1013, y1014, y1014, y1013, y1013).forEachIndexed { i, y -> assertEquals("y of corner $i", y, ys[i], 0.01) }
        val xs = pts.map { it.first.toDouble() }
        assertEquals(xs[1], xs[2], 1e-3)
        assertEquals(xs[3], xs[4], 1e-3)
        val perMs = (xs[5] - xs[0]) / (tEnd - t0)
        assertEquals(xs[0] + (t1 - t0) * perMs, xs[1], 1e-3)
        assertEquals(xs[0] + (t2 - t0) * perMs, xs[3], 1e-3)
        // The canvas bitmap is 233 * 1.5 = 349.5 rows truncated to 349, shown over the box snapped to 350 device rows:
        // 1013 lands on device row 283.73, not 282.92. The width, 699 px, is whole: no stretch.
        assertEquals(350f / 349f, ECharts.canvasStretch(233f, 1.5f), 1e-6f)
        assertEquals(1f, ECharts.canvasStretch(466f, 1.5f), 0f)
        assertEquals(1f, ECharts.canvasStretch(699f / 1.5f, 1.5f), 0f)
        assertEquals(283.73, y1013 * 1.5 * ECharts.canvasStretch(233f, 1.5f), 0.01)
    }

    @Test
    fun aPointBeforeTheWindowIsDroppedAsEChartsFiltersIt() {
        // s-history-graph-hours_to_show-6: the window opens at 10:08, and the long-term statistics merged before the
        // first state end with an hourly mean of 1013.5 at 10:00. HA's dataZoom filter (ECharts 6.1.0 has no
        // `boundaryFilter`, so `filter`) drops that point, so the line starts at 10:08 at 1014 with no step at the edge,
        // and 1013.5 doesn't widen the value axis.
        val start = 1_794_478_080_000L // 10:08
        val end = start + 6 * 3_600_000L
        val ctx = chartTestContext(end)
        val line = ChartLine(
            doubleArrayOf((start - 480_000L).toDouble(), start.toDouble(), (start + 3_600_000L).toDouble(), end.toDouble()),
            doubleArrayOf(1013.5, 1014.0, 1015.0, 1015.0), Color.BLUE, 1.5f, step = true,
        )
        val kept = line.inWindow(start.toDouble(), end.toDouble())
        assertEquals(listOf(start.toDouble(), start + 3_600_000.0, end.toDouble()), kept.xs.toList())
        assertEquals(listOf(1014.0, 1015.0, 1015.0), kept.ys.toList())
        val spec = LineChartSpec(listOf(line), start, end, "hPa", 233f, false)
        val (scale, _, _) = HaLineChart.yAxis(spec)
        // 1014 to 1015 and 2% either side, nice: 1013.8 to 1015.2 would hold 1013.5 only if the point counted.
        assertTrue("min ${scale.min}", scale.min > 1013.5)
        val path = HaLineChart.scene(spec, 466f, ctx).strokes.single { it.color == Color.BLUE }.path
        val raw = path.approximate(0.1f)
        val xs = (raw.indices step 3).map { raw[it + 1] }
        // Nothing left of the window's first state: the line's first point is at the grid's left edge.
        assertEquals(xs.minOrNull()!!, raw[1], 1e-3f)
        val ys = (raw.indices step 3).map { raw[it + 2] }.distinct()
        assertEquals("one step, 1014 to 1015: $ys", 2, ys.size)
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun aChartInAGridCellTakesTheCellsExactWidth() {
        // A full-width card in a 3-column section at 1.5x: GeckoView lays the section's 36 tracks out 6.05 px each (in
        // 1/60 px units), so the card is 497.8 px and its chart's box 497.8 - 2/1.5 - 32 = 464.47, clientWidth 464. Vitro's
        // card is 747 device px (498), whose 697 px chart alone would read 464.67 and round to 465.
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        assertEquals(1.5f, activity.resources.displayMetrics.density, 0f)
        val grid = dev.glassworks.engine.vitro.ui.HaGridLayout(activity, 36, 12, 12, stretch = true)
        val chart = dev.glassworks.engine.vitro.cards.ChartView(activity, 1.5f).apply { heightCss = 232f }
        var built = 0f
        chart.setScene { w -> built = w; dev.glassworks.engine.vitro.cards.ChartScene() }
        val card = android.widget.FrameLayout(activity).apply {
            setPadding(25, 0, 25, 0)
            addView(android.widget.LinearLayout(activity).apply { orientation = android.widget.LinearLayout.VERTICAL; addView(chart) })
        }
        grid.addView(card, dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(36))
        activity.setContentView(grid)
        grid.measure(android.view.View.MeasureSpec.makeMeasureSpec(747, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
        grid.layout(0, 0, 747, grid.measuredHeight)
        assertEquals(497.8f, (card.layoutParams as dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams).exactWidthCss, 1e-3f)
        assertEquals(697, chart.width)
        assertEquals(464f, built, 0f)
        // A 1-column section's card: 12 tracks of exactly 5.1667 px (310 app units), 150 px whole, its chart 117.
        val narrow = dev.glassworks.engine.vitro.ui.HaGridLayout(activity, 12, 12, 12, stretch = true)
        val cell = android.view.View(activity)
        narrow.addView(cell, dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(12))
        narrow.measure(android.view.View.MeasureSpec.makeMeasureSpec(225, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
        assertEquals(150f, (cell.layoutParams as dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams).exactWidthCss, 1e-4f)
    }

    @Test
    fun theCanvasColumnPastItsContainerDraws() {
        // A 958 px wide chart (638.67 CSS px at 1.5x) is a 639 px canvas shown 959 px wide: the plot's right edge, ECharts'
        // split line at 638.5, lands on the device column past the chart's box, inside the card's 24 px padding.
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val chart = dev.glassworks.engine.vitro.cards.ChartView(activity, 1.5f).apply { heightCss = 200f }
        var built = 0f
        chart.setScene { w ->
            built = w
            dev.glassworks.engine.vitro.cards.ChartScene().apply {
                stroke(dev.glassworks.engine.vitro.cards.ChartScene.Stroke(
                    android.graphics.Path().apply { moveTo(638.5f, 0f); lineTo(638.5f, 200f) }, Color.WHITE, 1f, null))
                // A label past the canvas is cut at its edge, as the canvas cuts it.
                stroke(dev.glassworks.engine.vitro.cards.ChartScene.Stroke(
                    android.graphics.Path().apply { moveTo(645f, 0f); lineTo(645f, 200f) }, Color.WHITE, 2f, null))
            }
        }
        val inner = android.widget.LinearLayout(activity).apply { orientation = android.widget.LinearLayout.VERTICAL; addView(chart) }
        val content = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(24, 0, 24, 0)
            addView(inner)
        }
        val root = android.widget.FrameLayout(activity).apply { addView(content) }
        activity.setContentView(root)
        root.measure(android.view.View.MeasureSpec.makeMeasureSpec(1006, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(400, android.view.View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1006, 400)
        assertEquals(958, chart.width)
        assertEquals(639f, built, 0f)
        val bmp = android.graphics.Bitmap.createBitmap(1006, 400, android.graphics.Bitmap.Config.ARGB_8888)
        root.draw(android.graphics.Canvas(bmp))
        // Column 24 + 958: the canvas' last device column, past the chart's box.
        assertTrue(android.graphics.Color.alpha(bmp.getPixel(24 + 958, 100)) > 200)
        assertTrue(android.graphics.Color.alpha(bmp.getPixel(24 + 957, 100)) < 8)
        // Nothing past the canvas' own edge (959 px).
        for (x in 24 + 959 until 1006) assertEquals("column $x", 0, android.graphics.Color.alpha(bmp.getPixel(x, 100)))
    }

    @Test
    fun aChartIsLaidOutAtItsClientSizeAndStretchedOverWholeDevicePixels() {
        // A history graph on a 672 px card in GeckoView at 1.5x (the device parity run): the card's 1 px border is one
        // device px, so the chart's box is 672 - 2 / 1.5 - 32 = 638.67 px wide and half that tall. zrender sizes the
        // canvas from clientWidth and clientHeight: 639 x 319, a 958 x 478 px bitmap (958.5 and 478.5 truncated) that
        // GeckoView shows over 959 x 479 device px. HA's grid lines drift 0.9 px right and down across the plot.
        assertEquals(639f, ECharts.clientSize(958f / 1.5f), 0f)
        assertEquals(319f, ECharts.clientSize(958f / 1.5f / 2f), 0f)
        assertEquals(959f / 958f, ECharts.canvasStretch(639f, 1.5f), 1e-6f)
        assertEquals(479f / 478f, ECharts.canvasStretch(319f, 1.5f), 1e-6f)
        // Whole CSS px stay whole, and a half rounds up as GeckoView's clientWidth does.
        assertEquals(464f, ECharts.clientSize(464.47f), 0f)
        assertEquals(117f, ECharts.clientSize(116.5f), 0f)
        assertEquals(1f, ECharts.canvasStretch(464f, 1.5f), 0f)
        // 150 px card: 116.67 px box, a 117 px chart, a 175 px bitmap over 176.
        assertEquals(176f / 175f, ECharts.canvasStretch(ECharts.clientSize(175f / 1.5f), 1.5f), 1e-6f)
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
    fun aTurnedOverAxisNameStandsClearOfTheLowestValueLabel() {
        // `s-history-graph-max_y_axis-2` at 324 px (#4068): "1,000.0" ends below the grid, and ECharts moves the unit's name
        // off it (resolveAxisNameOverlapDefault), 1.95 px lower than its 2 px gap alone. GeckoView 159: 166.153 and 178.053.
        val to = 1_794_499_680_000L // 10:08
        val from = to - 24 * 3_600_000L
        val line = ChartLine(
            doubleArrayOf(from.toDouble(), (from + 6 * 3_600_000L).toDouble(), to.toDouble()), doubleArrayOf(1013.0, 1019.0, 1017.0), Color.BLUE, 1.5f, step = true,
        )
        fun texts(height: Float) = HaLineChart.scene(LineChartSpec(listOf(line), from, to, "hPa", height, false, maxYAxis = 2.0, paddingYAxis = 47.275f), 291f, chartTestContext(to)).texts
        val short = texts(200f)
        assertEquals(166.153f, short.single { it.text == "1,000.0" }.cy, 0.01f)
        assertEquals(178.053f, short.single { it.text == "hPa" }.cy, 0.01f)
        // Taller, the label ends higher above the grid's end, and the name keeps its gap.
        val tall = texts(600f)
        val gridEnd = tall.first { it.text.endsWith("PM") }.cy - 14f
        assertEquals(gridEnd + 2f + 6f, tall.single { it.text == "hPa" }.cy, 0.01f)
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
