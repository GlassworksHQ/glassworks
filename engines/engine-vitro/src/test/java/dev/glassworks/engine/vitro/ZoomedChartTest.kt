/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Paint
import dev.glassworks.engine.vitro.cards.ChartLine
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.ChartZoom
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.HaTimelineChart
import dev.glassworks.engine.vitro.cards.LineChartSpec
import dev.glassworks.engine.vitro.cards.TimeAxis
import dev.glassworks.engine.vitro.cards.TimelineRow
import dev.glassworks.engine.vitro.cards.TimelineState
import dev.glassworks.engine.vitro.cards.inWindow
import dev.glassworks.engine.vitro.data.HaLocale
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A chart drawn for a part of its time axis, as Home Assistant's own zoomed History panel is (2026.12.2, #3783). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w720dp-h1280dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ZoomedChartTest {
    private val ctx by lazy { testContext(Robolectric.buildActivity(Activity::class.java).setup().get()) }
    private val hour = 3_600_000L
    private val start = 1_794_412_800_000L // 2026-11-11T16:00:00Z

    private val zone = TimeZone.getDefault()

    /** The machine's own zone would move the marks. */
    private fun inZone(id: String) {
        TimeZone.setDefault(TimeZone.getTimeZone(id))
        HaLocale.deviceZoneChanged(null)
    }

    @Before fun chicago() = inZone("America/Chicago")
    @After fun restore() = inZone(zone.id)

    private fun line(vararg points: Pair<Int, Double>) =
        ChartLine(DoubleArray(points.size) { (start + points[it].first * hour).toDouble() }, DoubleArray(points.size) { points[it].second }, 0, 1.5f, step = true)

    private fun ChartLine.hours() = xs.map { ((it - start) / hour).toInt() }
    private fun marks(s: ChartScene) = s.texts.filter { it.align == Paint.Align.CENTER }.map { it.text }

    @Test fun aLineKeepsOnePointOutsideEachEnd() {
        val l = line(0 to 1.0, 2 to 2.0, 5 to 3.0, 8 to 4.0, 11 to 5.0, 20 to 6.0)
        val (lo, hi) = start + 6.0 * hour to start + 10.0 * hour
        assertEquals(listOf(8), l.inWindow(lo, hi).hours())
        assertEquals(listOf(5, 8, 11), l.inWindow(lo, hi, edges = true).hours())
        // None out there, and a window between two points.
        assertEquals(listOf(0, 2, 5, 8, 11, 20), l.inWindow(start.toDouble(), start + 24.0 * hour, edges = true).hours())
        assertEquals(listOf(11, 20), l.inWindow(start + 13.0 * hour, start + 15.0 * hour, edges = true).hours())
    }

    @Test fun theValueAxisFitsWhatShowsThePointsOutsideIncluded() {
        val l = line(0 to 19.6, 8 to 22.0, 10 to 21.0, 12 to 22.3, 14 to 20.6, 15 to 20.2, 24 to 19.7)
        fun ticks(zoom: ChartZoom) = HaLineChart.yAxis(LineChartSpec(listOf(l), start, start + 24 * hour, "°C", 300f, false, zoom = zoom)).first.ticks
        val whole = ticks(ChartZoom.WHOLE)
        // 9:36 to 14:24 into it: the 22.0 before and the 20.2 after count, the 19.6 and 19.7 don't.
        val zoomed = ticks(ChartZoom(40.0, 60.0))
        assertTrue("$whole", whole.first() <= 19.6)
        assertTrue("$zoomed", zoomed.first() in 20.0..20.2 && zoomed.last() >= 22.3)
        assertTrue("finer", zoomed[1] - zoomed[0] <= whole[1] - whole[0])
    }

    @Test fun itsTimesAreThePartsWithTheWholeAxisLeastStep() {
        fun scene(days: Int, zoom: ChartZoom) = HaLineChart.scene(
            LineChartSpec(listOf(line(0 to 1.0, 24 * days to 2.0)), start, start + days * 24 * hour, null, 300f, false, zoom = zoom), 600f, ctx)
        val day = marks(scene(1, ChartZoom(40.0, 60.0)))
        assertTrue("$day", day.size >= 4 && day.all { ":" in it || "Nov" in it })
        // Over two days a mark is a day at least (`minInterval`), and stays that when it's zoomed to a few hours.
        val part = ChartZoom(50.0, 53.0)
        assertEquals("10 PM to 3 AM", 1, marks(scene(7, part)).size)
        assertTrue(marks(scene(7, ChartZoom.WHOLE)).size >= 6)
        // Where no midnight is in the part, 4 to 9 AM here, ECharts goes on to hours: these are what 6.1.0 gives for it.
        inZone("UTC")
        val (from, to) = part.axis(start, start + 7 * 24 * hour)
        val ticks = TimeAxis.timeTicks(from, to, minInterval = 24 * hour).filterNot { it.notNice }
        assertEquals((0..10).map { from + it * hour / 2 }, ticks.map { it.value })
        assertTrue(marks(scene(7, part)).size >= 5)
    }

    @Test fun aTimelinesBarIsCutAtTheEndsWithItsWordInside() {
        val rows = listOf(TimelineRow("binary_sensor.door", "Door", listOf(
            TimelineState("off", "Closed", start.toDouble()), TimelineState("on", "Open", start + 12.0 * hour), TimelineState("off", "Closed", start + 13.0 * hour))))
        fun scene(zoom: ChartZoom) = HaTimelineChart.scene(rows, emptyMap(), start, start + 24 * hour, 29f, 600f, ctx, true, insideLabels = true, zoom = zoom)
        val s = scene(ChartZoom(40.0, 60.0))
        assertEquals(3, s.rects.size)
        val plot = s.rects.first().rect.left to s.rects.last().rect.right
        assertEquals("from the plot's start", 29f, plot.first, 0.01f)
        // 9:36 to 14:24 into it, 12:00 is half of that.
        assertEquals((plot.first + plot.second) / 2, s.rects[1].rect.left, 0.5f)
        val words = s.texts.filter { it.text == "Closed" || it.text == "Open" }
        assertEquals(listOf("Closed", "Open", "Closed"), words.map { it.text })
        assertTrue(words.first().x >= plot.first)
        assertEquals("all of it, as before", 3, scene(ChartZoom.WHOLE).rects.size)
    }
}
