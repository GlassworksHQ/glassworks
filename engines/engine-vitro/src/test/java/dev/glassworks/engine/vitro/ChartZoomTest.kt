/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.ChartZoom
import dev.glassworks.engine.vitro.cards.ChartZoom.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The window of a zoomed chart (`ha-chart-base.ts`, `ha-chart-zoom-slider.ts`, ECharts' `InsideZoomView.ts`, #3783). */
class ChartZoomTest {
    private fun assertZoom(start: Double, end: Double, z: ChartZoom) {
        assertEquals("start of $z", start, z.start, 1e-9)
        assertEquals("end of $z", end, z.end, 1e-9)
    }

    @Test fun twoTapsShowThirtyPercentAroundThemAndTwoMoreAllOfIt() {
        assertFalse(ChartZoom.WHOLE.isZoomed)
        val z = ChartZoom.WHOLE.doubleTapped(0.5)
        assertZoom(35.0, 65.0, z)
        assertTrue(z.isZoomed)
        assertEquals(ChartZoom.WHOLE, z.doubleTapped(0.9))
        // Near an end it moves in; before 2026.11 it was cut there.
        assertZoom(0.0, 30.0, ChartZoom.WHOLE.doubleTapped(0.05))
        assertZoom(70.0, 100.0, ChartZoom.WHOLE.doubleTapped(1.0))
        assertZoom(0.0, 20.0, ChartZoom.WHOLE.doubleTapped(0.05, within = false))
        assertZoom(85.0, 100.0, ChartZoom.WHOLE.doubleTapped(1.0, within = false))
    }

    @Test fun aPinchKeepsTheTimeUnderIt() {
        assertZoom(25.0, 75.0, ChartZoom.WHOLE.pinched(2.0, 0.5))
        assertZoom(12.5, 62.5, ChartZoom.WHOLE.pinched(2.0, 0.25))
        // Out again, past the ends: the whole axis, never more.
        assertZoom(0.0, 100.0, ChartZoom(40.0, 60.0).pinched(0.1, 0.5))
        assertZoom(10.0, 70.0, ChartZoom(10.0, 40.0).pinched(0.5, 0.0))
        assertZoom(0.0, 60.0, ChartZoom(10.0, 40.0).pinched(0.5, 1.0 / 3))
        // As narrow as it gets, still around the fingers.
        val least = ChartZoom(40.0, 60.0).pinched(1e9, 0.25)
        assertEquals(ChartZoom.MIN_PINCH, least.end - least.start, 1e-9)
        assertTrue(45.0 in least.start..least.end)
        assertEquals(least, least.pinched(2.0, 0.5))
        for (odd in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) assertZoom(40.0, 60.0, ChartZoom(40.0, 60.0).pinched(odd, 0.5))
    }

    @Test fun aDragMovesItWithinTheAxis() {
        // The plot goes with the finger: to the right, earlier times come in.
        assertZoom(30.0, 50.0, ChartZoom(40.0, 60.0).panned(0.5))
        assertZoom(0.0, 20.0, ChartZoom(10.0, 30.0).panned(3.0))
        assertZoom(80.0, 100.0, ChartZoom(70.0, 90.0).panned(-3.0))
        assertEquals("nothing to move", ChartZoom.WHOLE, ChartZoom.WHOLE.panned(0.4))
    }

    @Test fun theBarsEndsKeepOnePercentBetweenThem() {
        val z = ChartZoom(40.0, 60.0)
        assertZoom(59.0, 60.0, z.moved(Part.START, 50.0))
        assertZoom(0.0, 60.0, z.moved(Part.START, -50.0))
        assertZoom(40.0, 41.0, z.moved(Part.END, -50.0))
        assertZoom(40.0, 100.0, z.moved(Part.END, 50.0))
        assertZoom(80.0, 100.0, z.moved(Part.RANGE, 50.0))
        assertZoom(0.0, 20.0, z.moved(Part.RANGE, -50.0))
        // A pinch made it narrower than that: an end can go out, not in.
        val narrow = ChartZoom(40.0, 40.5)
        assertEquals(narrow, narrow.moved(Part.START, 5.0))
        assertZoom(39.0, 40.5, narrow.moved(Part.START, -1.0))
        assertEquals(narrow, narrow.moved(Part.END, -5.0))
        assertZoom(40.0, 42.5, narrow.moved(Part.END, 2.0))
    }

    /** ECharts' `minSpan` (`InsideZoomView`, `sliderMove`): the start stays where the fingers put it, the end is moved out. */
    @Test fun aBarChartShowsAtLeastAQuarter() {
        val least = ChartZoom.MIN_BARS
        assertZoom(25.0, 75.0, ChartZoom.WHOLE.pinched(2.0, 0.5, least))
        assertZoom(45.0, 70.0, ChartZoom.WHOLE.pinched(10.0, 0.5, least))
        assertZoom(75.0, 100.0, ChartZoom.WHOLE.pinched(10.0, 1.0, least))
        assertZoom(0.0, 25.0, ChartZoom.WHOLE.pinched(1e9, 0.0, least))
        assertZoom(0.0, 50.0, ChartZoom(0.0, 25.0).pinched(0.5, 0.0, least))
        val z = ChartZoom(40.0, 80.0)
        assertZoom(55.0, 80.0, z.moved(Part.START, 50.0, least))
        assertZoom(40.0, 65.0, z.moved(Part.END, -50.0, least))
        assertZoom(60.0, 100.0, z.moved(Part.RANGE, 50.0, least))
        assertZoom(75.0, 100.0, ChartZoom(90.0, 95.0).widened(least))
        assertZoom(10.0, 35.0, ChartZoom(10.0, 12.0).widened(least))
        assertEquals(z, z.widened(least))
    }

    @Test fun aPressBesideTheRangeCentersItThere() {
        assertZoom(10.0, 30.0, ChartZoom(40.0, 60.0).centeredOn(20.0))
        assertZoom(80.0, 100.0, ChartZoom(40.0, 60.0).centeredOn(99.0))
    }

    @Test fun itsTimes() {
        val (lo, hi) = ChartZoom(40.0, 60.0).times(1_794_412_800_000, 1_794_499_200_000)
        // As Home Assistant 2026.12.2's own History panel had them, zoomed to 40-60 %.
        assertEquals(1_794_447_360_000.0, lo, 0.0)
        assertEquals(1_794_464_640_000.0, hi, 0.0)
    }
}
