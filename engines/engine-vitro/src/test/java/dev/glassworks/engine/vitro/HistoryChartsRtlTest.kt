/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PathMeasure
import android.graphics.RectF
import dev.glassworks.engine.vitro.cards.ChartLine
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.HaTimelineChart
import dev.glassworks.engine.vitro.cards.LineChartSpec
import dev.glassworks.engine.vitro.cards.TimelineRow
import dev.glassworks.engine.vitro.cards.TimelineState
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.HaGridLayout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

/**
 * In RTL HA languages (Hebrew), `state-history-chart-line` and `state-history-chart-timeline` place the y-axis on the
 * right and swap the grid's left/right margins (`computeRTL`, HA frontend 20261125.5), while keeping the time x-axis
 * running left to right and leaving `statistics-chart` (`containLabel = true`) on the left (#3216).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryChartsRtlTest {
    private val tz = TimeZone.getDefault()
    private val start = 1_794_470_400_000L
    private val end = start + 12 * 3_600_000L

    @Before
    fun chicago() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        HaLocale.deviceZoneChanged(null)
    }

    @After
    fun restore() {
        HaLocale.set(FrontendLocale(), notify = false)
        TimeZone.setDefault(tz)
        HaLocale.deviceZoneChanged(null)
    }

    private fun hebrew() = HaLocale.set(FrontendLocale(language = "he"), notify = false)

    // The canvas fills its rounded CSS width, clipped at its snapped edges. Read back the painted
    // columns, including the column past the container that a left-aligned canvas can occupy.
    private fun canvasInk(widthPx: Int, boxCss: Float = widthPx / 1.5f, insetCss: Float = 0f): IntRange {
        val ctx = chartTestContext(end)
        // The grid supplies exactWidthCss in page units. These pixel ranges were measured at hdpi.
        assertEquals(1.5f, ctx.dp, 0f)
        val chart = ChartView(ctx.context, ctx.dp)
        val grid = HaGridLayout(ctx.context, 12, 12, 12, stretch = true)
        grid.addView(chart, HaGridLayout.LayoutParams(12).apply { exactWidthCss = boxCss })
        chart.setScene { w -> ChartScene().apply { rect(ChartScene.Rect(RectF(0f, 0f, w - insetCss, 8f), Color.WHITE)) } }
        chart.layout(0, 0, widthPx, 12)
        val bitmap = Bitmap.createBitmap(widthPx + 2, 12, Bitmap.Config.ARGB_8888)
        chart.draw(Canvas(bitmap))
        val ink = (0 until bitmap.width).filter { Color.alpha(bitmap.getPixel(it, 4)) > 0 }
        return ink.first()..ink.last()
    }

    @Test @Config(qualifiers = "hdpi")
    fun rtlCanvasSnapsItsHalfPixelLeftEdgeTowardTheRight() {
        // w150, w324, w672 at hdpi. At w672 a 639 CSS px canvas starts at -0.5 and ends at 958.
        hebrew()
        for (width in listOf(175, 436, 958)) assertEquals(0 until width, canvasInk(width))
    }

    @Test @Config(qualifiers = "hdpi")
    fun rtlPlotKeepsItsScaleInsideTheClip() {
        hebrew()
        // A point 11 CSS px from the end of the 639 px canvas lands at (639 - 11) * 1.5 = 942.
        assertEquals(0 until 942, canvasInk(958, insetCss = 11f))
    }

    @Test @Config(qualifiers = "hdpi")
    fun rtlCanvasLeavesTheExtraColumnAtTheLeftOfAFractionalCell() {
        // w498: the grid cell is 497.8 CSS px. After padding and border, its 464 px canvas is
        // 696 device px wide in a 697 px box. The split lines and series start one column later.
        hebrew()
        assertEquals(1..696, canvasInk(697, 497.8f - 50f / 1.5f))
    }

    @Test @Config(qualifiers = "hdpi")
    fun ltrCanvasStillStartsAtTheLeftAndRoundsItsRightEdgeUp() {
        HaLocale.set(FrontendLocale(), notify = false)
        assertEquals(0..958, canvasInk(958))
        assertEquals(0..695, canvasInk(697, 497.8f - 50f / 1.5f))
    }

    private fun lineSpec(containLabel: Boolean = false): LineChartSpec {
        val line = ChartLine(
            doubleArrayOf(start.toDouble(), (start + 6 * 3_600_000L).toDouble(), end.toDouble()),
            doubleArrayOf(1013.0, 1018.0, 1015.0),
            Color.BLUE,
            1.5f,
            step = true,
        )
        return LineChartSpec(listOf(line), start, end, "hPa", 233f, containLabel = containLabel)
    }

    private fun horizontalBounds(scene: ChartScene): Pair<Float, Float> {
        val pts = scene.strokes.first().path.approximate(0.5f)
        val xs = (pts.indices step 3).map { pts[it + 1] }
        return xs.minOrNull()!! to xs.maxOrNull()!!
    }

    @Test
    fun theUnitTakesThePagesParagraphAsEChartsCanvasDoes() {
        // ECharts' canvas inherits the page's direction: in Hebrew `°C` reads `C°`, the sign on the right (device parity,
        // #3222). The unit label is drawn in the page's paragraph; its text stays the unit.
        val ctx = chartTestContext(end)
        HaLocale.set(FrontendLocale(), notify = false)
        assertEquals(false, HaLineChart.scene(lineSpec(), 466f, ctx).texts.single { it.text == "hPa" }.rtl)
        hebrew()
        assertEquals(true, HaLineChart.scene(lineSpec(), 466f, ctx).texts.single { it.text == "hPa" }.rtl)
    }

    /**
     * Sensors without a unit have the unit `" "` (`BLANK_UNIT`, data/history.ts), so their axis has a name of one space and keeps its line over
     * the top label. No unit at all (a statistics graph's) has none.
     */
    @Test
    fun aBlankUnitKeepsItsLineOverThePlot() {
        val ctx = chartTestContext(end)
        fun top(unit: String?, rtl: Boolean): Float {
            if (rtl) hebrew() else HaLocale.set(FrontendLocale(), notify = false)
            val spec = LineChartSpec(lineSpec().lines, start, end, unit, 233f, containLabel = false)
            val pts = HaLineChart.scene(spec, 466f, ctx).strokes.first().path.approximate(0.5f)
            return (pts.indices step 3).minOf { pts[it + 2] }
        }
        for (rtl in listOf(false, true)) {
            assertEquals("as high as with a written one", top("hPa", rtl), top(" ", rtl), 0.01f)
            assertTrue("${top(" ", rtl)} under ${top(null, rtl)}", top(" ", rtl) - top(null, rtl) > 2f)
        }
        val unit = dev.glassworks.engine.vitro.cards.LineUnit(" ", ArrayList())
        val spec = dev.glassworks.engine.vitro.cards.stateHistoryLineSpec(ctx, unit, start, end, 466.0, emptyMap(), emptyMap(), true, null, null, null, false, end) { null }.first
        assertEquals(" ", spec.unit)
    }

    /** Whether the leftmost ink of `°C`, drawn with [rtl], reaches the text's lower half: the C's does, the sign's doesn't. */
    private fun leftGlyphIsTall(rtl: Boolean): Boolean {
        val ctx = chartTestContext(end)
        val chart = ChartView(ctx.context, 1.5f)
        chart.setScene { _ -> ChartScene().apply { text(ChartScene.Text("°C", 4f, 12f, Paint.Align.LEFT, Color.BLACK, false, size = 16f, rtl = rtl)) } }
        chart.layout(0, 0, 90, 40)
        val bitmap = Bitmap.createBitmap(90, 40, Bitmap.Config.ARGB_8888)
        chart.draw(Canvas(bitmap))
        val ink = (0 until 90).flatMap { x -> (0 until 40).filter { y -> Color.alpha(bitmap.getPixel(x, y)) > 64 }.map { x to it } }
        assertTrue("drawn", ink.isNotEmpty())
        val mid = (ink.minOf { it.second } + ink.maxOf { it.second }) / 2
        val left = ink.minOf { it.first }
        return ink.any { (x, y) -> x <= left + 1 && y > mid }
    }

    @Test
    fun aStatisticsGraphWithNothingToDrawTakesThePagesParagraphToo() {
        // statistics-chart with no series still draws its unit: in Hebrew, `°C` reads `C°` there too (#3222 review).
        val ctx = chartTestContext(end)
        HaLocale.set(FrontendLocale(), notify = false)
        assertEquals(false, dev.glassworks.engine.vitro.cards.HaLineChart.blankStatisticsScene("°C", 466f, 233f, ctx).texts.single().rtl)
        hebrew()
        assertEquals(true, dev.glassworks.engine.vitro.cards.HaLineChart.blankStatisticsScene("°C", 466f, 233f, ctx).texts.single().rtl)
    }

    @Test
    fun aHebrewChartDrawsItsUnitAndStillDescribesItAsItIs() {
        // End to end: a Hebrew line chart drawn, its unit leading with a right-to-left mark only where it's drawn; what it
        // says to a screen reader is the unit as written (HaChart's contentDescription joins the texts).
        val ctx = chartTestContext(end)
        hebrew()
        val line = ChartLine(doubleArrayOf(start.toDouble(), end.toDouble()), doubleArrayOf(20.0, 22.0), Color.BLUE, 1.5f)
        val spec = LineChartSpec(listOf(line), start, end, "°C", 233f, containLabel = false)
        val chart = ChartView(ctx.context, 1.5f)
        chart.setScene { w -> HaLineChart.scene(spec, w, ctx) }
        chart.layout(0, 0, 700, 350)
        chart.draw(Canvas(Bitmap.createBitmap(700, 350, Bitmap.Config.ARGB_8888)))
        val said = chart.contentDescription.toString()
        assertTrue(said, said.split(", ").contains("°C") && '\u200F' !in said)
    }

    @Test
    fun aRightToLeftUnitIsDrawnWithItsSignOnTheRight() {
        assertTrue("right to left: C first, the sign on its right", leftGlyphIsTall(rtl = true))
        assertTrue("left to right: the sign first", !leftGlyphIsTall(rtl = false))
    }

    @Test
    fun hebrewLineChartMovesYAxisAndTicksToRightAndKeepsTimeLeftToRight() {
        val ctx = chartTestContext(end)
        val width = 466f
        val spec = lineSpec()

        HaLocale.set(FrontendLocale(), notify = false)
        val ltr = HaLineChart.scene(spec, width, ctx)
        val (ltrLeft, ltrRight) = horizontalBounds(ltr)
        val ltrLabels = ltr.texts.filter { it.align == Paint.Align.RIGHT }
        assertTrue("LTR value labels sit left of plot", ltrLabels.isNotEmpty() && ltrLabels.all { it.x < ltrLeft })
        assertTrue("LTR leaves y-axis room on left (left=$ltrLeft, right=${width - ltrRight})", ltrLeft > 25f && ltrLeft > width - ltrRight)

        hebrew()
        val rtl = HaLineChart.scene(spec, width, ctx)
        val (rtlLeft, rtlRight) = horizontalBounds(rtl)
        val rtlUnit = rtl.texts.single { it.text == "hPa" }
        val rtlLabels = rtl.texts.filter { it.text != "hPa" && it.align == Paint.Align.LEFT }
        assertTrue("RTL puts y-axis room on right (left=$rtlLeft, right=${width - rtlRight})", width - rtlRight > 30f && width - rtlRight > rtlLeft && rtlLeft < 20f)
        assertTrue("RTL value labels sit right of plot (right=$rtlRight, labels=${rtlLabels.map { it.x }})", rtlLabels.isNotEmpty() && rtlLabels.all { it.x > rtlRight })
        assertEquals("RTL unit name stays left-aligned at grid.right", Paint.Align.LEFT, rtlUnit.align)
        assertEquals("RTL unit name starts at grid.right", rtlRight, rtlUnit.x, 0.5f)

        // The first contour is a value tick. It extends out from the axis toward the label.
        val tick = PathMeasure(rtl.strokes[1].path, false)
        val point = FloatArray(2)
        assertTrue(tick.getPosTan(0f, point, null))
        assertEquals(rtlUnit.x, point[0], 0.01f)
        assertTrue(tick.getPosTan(tick.length, point, null))
        assertEquals(rtlUnit.x + 5f, point[0], 0.01f)
        assertTrue(rtlLabels.all { it.x == rtlUnit.x + 5f })

        // X-axis time still runs left to right: the line's first sample is at the plot's left edge.
        val rtlPath = rtl.strokes.single { it.color == Color.BLUE }.path.approximate(0.5f)
        assertEquals("time x-axis starts on the left", rtlLeft, rtlPath[1], 1f)
    }

    @Test
    fun hebrewHistoryFitsALongUnitWithoutChangingTheSharedTickPadding() {
        hebrew()
        val until = 1_794_499_680_000L
        val since = until - 24 * 3_600_000L
        val ctx = chartTestContext(until)
        val line = ChartLine(doubleArrayOf(since.toDouble(), until.toDouble()), doubleArrayOf(1.0, 8.0), Color.BLUE)
        fun axisX(unit: String, padding: Float = 0f): Float {
            val spec = LineChartSpec(listOf(line), since, until, unit, 233f, containLabel = false, paddingYAxis = padding)
            assertEquals("the tick formatter sees only single digits", 25f, HaLineChart.yAxis(spec).third, 0.01f)
            val scene = HaLineChart.scene(spec, 466f, ctx)
            val name = scene.texts.single { it.text == unit }
            assertEquals("the plot ends at the unit", horizontalBounds(scene).second, name.x, 0.5f)
            return name.x
        }

        // HA 20261125.5 keeps the initial 25 px for W. ECharts fits longer names 3 px inside the canvas.
        assertEquals(441f, axisX("W"), 0.01f)
        assertEquals(416f, axisX("µg/m³", padding = 50f), 0.01f)
        // Even an oversized unit leaves a quarter of the configured 440 px plot, starting at x=1.
        assertEquals(111f, axisX("W".repeat(40)), 0.01f)
        for (unit in listOf("µg/m³", "kWh", "m³/h")) {
            assertEquals(unit, 463f, axisX(unit) + ChartView.width(unit), 0.01f)
        }
    }

    @Test
    fun statisticsChartStaysOnLeftInHebrew() {
        hebrew()
        val ctx = chartTestContext(end)
        val width = 466f
        val scene = HaLineChart.scene(lineSpec(containLabel = true), width, ctx)
        val (left, right) = horizontalBounds(scene)
        val labels = scene.texts.filter { it.align == Paint.Align.RIGHT }
        assertTrue("statistics-chart keeps y-axis on left in Hebrew (left=$left, right=${width - right})", left > 30f && left > width - right)
        assertTrue("statistics-chart value labels stay left of plot", labels.isNotEmpty() && labels.all { it.x < left })
        val unit = scene.texts.single { it.text == "hPa" }
        assertEquals("statistics-chart keeps unit at grid.left", left, unit.x, 0.5f)
    }

    @Test
    fun timelineSegmentPaintsNumberedOptionsInPageOrder() {
        val ctx = chartTestContext(end)
        // Exercise both the direct and stretched canvas paths at 1.5× and reuse the chart across a language change.
        for (height in listOf(60, 61)) {
            val view = ChartView(ctx.context, 1.5f)
            view.heightCss = height.toFloat()
            view.layout(0, 0, 798, Math.round(height * 1.5f))
            fun ink(t: ChartScene.Text): Bitmap {
                view.setScene { ChartScene().apply { text(t) } }
                settleChartLabels()
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                return bitmap
            }
            fun check(label: String, visual: String) {
                val row = TimelineRow("select.dryer", "Program", listOf(TimelineState(label, label, start.toDouble())))
                val chart = HaTimelineChart.scene(listOf(row), emptyMap(), start, end, 1f, 532f, ctx, showNames = false)
                val bar = chart.rects.first().rect
                val segment = chart.texts.single { it.cy == bar.centerY() }
                assertEquals(bar.left + 4f, segment.x, 0.01f)
                fun plain(text: String) = ChartScene.Text(text, segment.x, segment.cy, Paint.Align.LEFT, segment.color, false)
                // Prime the stretched cache at this exact position. Localized ticks can otherwise move the grid.
                if (label != visual) ink(plain(label))
                val actual = ink(segment)
                assertEquals(label, view.contentDescription)
                val expected = ink(plain(visual))
                assertTrue("expected $visual in the bar at height $height", expected.sameAs(actual))
            }
            HaLocale.set(FrontendLocale(language = "en"), notify = false)
            check("2. Cotton", "2. Cotton")
            hebrew()
            check("2. Cotton", "Cotton .2")
            check("ערב", "ערב")
            assertEquals("odd CSS height stretches the bitmap", height == 61, view.labelsRasterized > 0)
        }
    }

    @Test
    fun aStandaloneHebrewTimelineKeepsTheInsideLabelMarginWithinTheChart() {
        hebrew()
        val until = 1_794_499_680_000L
        val since = until - 24 * 3_600_000L
        val ctx = chartTestContext(until)
        val row = TimelineRow("binary_sensor.office", "תפוסה", listOf(TimelineState("off", "Off", since.toDouble())))
        fun timeline(names: Boolean) = HaTimelineChart.scene(
            listOf(row), emptyMap(), since, until, 0f, 466f, ctx, showNames = names, insideLabels = true,
        )
        // ECharts 6.1.0 in HA 2026.12.2 reports x=1, width=462 on this 466 CSS px chart, even with grid.right=0.
        val chart = timeline(true)
        assertEquals(463f, chart.texts.single { it.text == row.name }.x, 0.01f)
        assertEquals(463f, chart.rects.last().rect.right, 0.01f)
        assertEquals(466f, timeline(false).rects.last().rect.right, 0.01f)
    }

    @Test
    fun hebrewTimelineChartMirrorsSideAndInsideEntityLabels() {
        hebrew()
        val ctx = chartTestContext(end)
        val width = 466f
        val row = TimelineRow(
            "sensor.door",
            "Front door",
            listOf(
                TimelineState("on", "Open", start.toDouble()),
                TimelineState("off", "Closed", (start + 6 * 3_600_000L).toDouble()),
            ),
        )
        val side = HaTimelineChart.scene(listOf(row), mapOf("sensor.door" to "דלת"), start, end, 40f, width, ctx, showNames = true, insideLabels = false)
        val sideName = side.texts.single { it.text == "דלת" }
        assertEquals("RTL side name aligns LEFT against grid.right + 5", Paint.Align.LEFT, sideName.align)
        assertEquals("side name starts 5 px inside the shared 40 px margin", width - 40f + 5f, sideName.x, 0.01f)

        val inside = HaTimelineChart.scene(listOf(row), mapOf("sensor.door" to "דלת"), start, end, 40f, width, ctx, showNames = true, insideLabels = true)
        val insideName = inside.texts.single { it.text == "דלת" }
        assertEquals("RTL inside label aligns RIGHT against grid.right", Paint.Align.RIGHT, insideName.align)
        assertEquals("inside name ends at the shared plot edge", width - 40f, insideName.x, 0.01f)
    }
}
