/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import dev.glassworks.engine.vitro.cards.MiniGraphChart
import dev.glassworks.engine.vitro.cards.MiniGraphGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * `line_width: 0`: the card's SVG strokes its line `stroke-width='0'` and its points `r='0'` (main.js:439, 459), which
 * draw nothing, where Android strokes a width of 0 as a one-pixel hairline (Greptile on #1580).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MiniGraphChartStrokeTest {
    /** The pixels a chart of a flat line with one point draws at [lineWidth], unfilled, 500 × 100. */
    private fun inked(lineWidth: Double): Int {
        val chart = MiniGraphChart(RuntimeEnvironment.getApplication(), 0xFF111111.toInt())
        val line = MiniGraphGraph.Path(2, 4).apply { move(0.0, 50.0); line(500.0, 50.0) }
        val point = MiniGraphGraph.Coords(doubleArrayOf(250.0), doubleArrayOf(50.0), doubleArrayOf(1.0))
        chart.setGraph(listOf(MiniGraphChart.Series(line, null, point, 0xFFFF9800.toInt(), null, null)), 100.0, lineWidth, filled = false, fade = false)
        chart.measure(View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        chart.layout(0, 0, chart.measuredWidth, chart.measuredHeight)
        val bitmap = Bitmap.createBitmap(chart.width, chart.height, Bitmap.Config.ARGB_8888)
        chart.draw(Canvas(bitmap))
        val px = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(px, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return px.count { (it ushr 24) != 0 }
    }

    @Test
    fun aZeroWidthLineAndItsPointsDrawNothing() {
        assertEquals("line_width: 0 draws no line and no point", 0, inked(0.0))
    }

    @Test
    fun aLineWithAWidthDraws() {
        assertTrue("line_width: 2 draws its line", inked(2.0) > 500)
    }
}
