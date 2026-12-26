/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Color
import dev.glassworks.engine.vitro.cards.ChartLine
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.LineChartSpec
import dev.glassworks.engine.vitro.cards.LineEntity
import dev.glassworks.engine.vitro.cards.LineState
import dev.glassworks.engine.vitro.cards.LineUnit
import dev.glassworks.engine.vitro.cards.linesShown
import dev.glassworks.engine.vitro.cards.stateHistoryLineSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Where a line chart's lines start (#4429). Home Assistant's charts keep the nearest point outside the time that shows
 * (`src/resources/echarts/axis-proxy-patch.ts`), so a history longer than the recorder's starts at the chart's left edge
 * and not at the first full hour in it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class GraphLeftEdgeTest {
    private val hour = 3_600_000L
    private val start = 1_794_478_080_000L // 10:08
    private val clock = start - 8 * 60_000L // 10:00, the last full hour before it
    private val ctx by lazy { chartTestContext(start + 168 * hour) }

    private fun states(vararg of: Pair<Long, Any>) = of.map { (at, v) -> LineState("$v", at.toDouble()) }

    private fun spec(vararg of: LineEntity, from: Long = start) =
        stateHistoryLineSpec(ctx, LineUnit("°C", of.toMutableList()), from, start + 168 * hour, 600.0, emptyMap(), emptyMap(), true, null, null, null, false).first

    /** Hourly statistics from 9:00 on, and states of the last three days only. */
    private fun purged(before: Double = 20.0) = LineEntity("sensor.a", "A", states(start + 96 * hour to 23, start + 120 * hour to 22),
        states(clock - hour to 18, clock to before, clock + hour to 21, clock + 2 * hour to 22))

    /** The left ends of the lines drawn, as px in the plot and as a value. */
    private fun ends(s: LineChartSpec): Pair<Float, Double> {
        val scene = HaLineChart.scene(s, 600f, ctx)
        val line = scene.strokes.first { it.color and 0xFFFFFF == s.lines[0].color and 0xFFFFFF }.path.approximate(0.1f)
        val plot = scene.plot!!
        val first = (line.indices step 3).map { line[it + 1] to line[it + 2] }.first()
        val (scale, _, _) = HaLineChart.yAxis(s)
        return maxOf(first.first, plot.left) - plot.left to scale.max - (first.second - plot.top) / plot.height() * (scale.max - scale.min)
    }

    @Test
    fun aLineOfStatisticsStartsAtTheEdgeWithTheHourBeforeIt() {
        val s = spec(purged())
        assertEquals("the nearest point before the start, and none further back", listOf(clock, clock + hour, clock + 2 * hour), s.linesShown().single().xs.take(3).map { it.toLong() })
        val (x, y) = ends(s)
        assertEquals(0f, x, 1.5f)
        assertEquals(20.0, y, 0.2)
    }

    @Test
    fun theValueAxisHasRoomForIt() {
        fun max(before: Double) = HaLineChart.yAxis(spec(purged(before))).first.max
        assertTrue("${max(20.0)}", max(20.0) < 25)
        assertTrue("${max(40.0)}", max(40.0) >= 40)
    }

    /** A recorder that has kept it all: its first state is the one at the moment the history was asked for. */
    @Test
    fun aStateRightAtTheStartIsTheNearestPointOnAnyClock() {
        // The chart is drawn a little later than its history was asked for, at once, or on a clock that was set back.
        for (late in listOf(-20_000L, 0L, 40L, 30 * 60_000L)) {
            val e = LineEntity("sensor.a", "A", states(start to 21, start + 2 * hour to 22), states(clock - hour to 50, clock to 60))
            val shown = spec(e, from = start + late).linesShown().single()
            assertEquals("$late ms", start, shown.xs[0].toLong())
            assertTrue("$late ms: ${HaLineChart.yAxis(spec(e, from = start + late)).first.max}", HaLineChart.yAxis(spec(e, from = start + late)).first.max < 30)
        }
    }

    @Test
    fun eachSensorHasItsOwnStart() {
        val kept = LineEntity("sensor.b", "B", states(start to 19, start + 2 * hour to 20), states(clock - hour to 17, clock to 18))
        val (a, b) = spec(purged(), kept).linesShown()
        assertEquals(clock, a.xs[0].toLong())
        assertEquals(start, b.xs[0].toLong())
    }

    /** The graph stays open, and its start goes past the points one by one. */
    @Test
    fun theStartMovesOnWithTheHours() {
        for ((late, first) in listOf(0L to clock, 51 * 60_000L to clock, 53 * 60_000L to clock + hour, 113 * 60_000L to clock + 2 * hour)) {
            assertEquals("$late ms", first, spec(purged(), from = start + late).linesShown().single().xs[0].toLong())
        }
        val states = LineEntity("sensor.a", "A", states(start to 21, start + hour to 22, start + 2 * hour to 23))
        assertEquals("of its states too only the nearest", start + hour, spec(states, from = start + 90 * 60_000L).linesShown().single().xs[0].toLong())
    }

    /** Nothing's asked for or kept beyond that one point, however long the history. */
    @Test
    fun aLongHistoryKeepsOnePointMore() {
        val n = 10_000
        val line = ChartLine(DoubleArray(n) { (start + (it - n / 2) * 60_000.0) }, DoubleArray(n) { it % 7.0 }, Color.BLUE, 1.5f, step = true)
        val s = LineChartSpec(listOf(line), start, start + 60 * 60_000L, "°C", 200f, false)
        assertEquals("61 in the hour, and one on each side", 63, s.linesShown().single().xs.size)
    }
}
