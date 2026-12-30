/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import dev.glassworks.engine.vitro.cards.ChartPan
import dev.glassworks.engine.vitro.cards.ChartPicture
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.ChartZoom
import dev.glassworks.engine.vitro.cards.EnergyChart
import dev.glassworks.engine.vitro.energy.EnergyAxis
import dev.glassworks.engine.vitro.energy.EnergyColor
import dev.glassworks.engine.vitro.energy.EnergyPoint
import dev.glassworks.engine.vitro.energy.EnergySeries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlin.math.cos
import kotlin.math.sin
import kotlin.system.measureNanoTime

/** What a new layer asks Android to draw. The time is host Skia on a software canvas, never a panel frame time. */
internal class PowerPlotCanvas(w: Int, h: Int) : Canvas(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)) {
    var layerType = -1
    var paths = 0
    var pictures = 0
    private var bytes = 0
    private val elapsed = ArrayList<Long>()
    val refreshes get() = elapsed.size

    override fun drawPath(path: Path, paint: Paint) {
        paths++
        super.drawPath(path, paint)
    }

    override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) {
        pictures++
        bytes = maxOf(bytes, bitmap.byteCount)
        assertTrue(paint?.isFilterBitmap == true)
        super.drawBitmap(bitmap, src, dst, paint)
    }

    fun record(lines: View) {
        layerType = lines.layerType
        save()
        elapsed += measureNanoTime { lines.draw(this) }
        restore()
    }

    fun report(z: ChartZoom, frames: Int, draws: Int, sharp: Bitmap) {
        val pixels = ByteBuffer.allocate(sharp.byteCount).also { sharp.copyPixelsToBuffer(it) }
        val checksum = CRC32().apply { update(pixels.array()) }.value
        println("Power pinch $z moving=$frames/54 updates=$draws paths=$paths bitmaps=$pictures largestBytes=$bytes replayUs=${elapsed.map { it / 1000 }} settled=$checksum")
    }
}

/** A week at five-minute resolution (#4347). Times help compare runs on one JVM host. Only counts and geometry are asserted. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h900dp-hdpi")
class PowerChartZoomTest {
    private val start = 1_800_000_000_000L
    private val end = start + 7 * 86_400_000L
    private val ctx by lazy { chartTestContext(end) }

    private fun week(): EnergyChart {
        val grid = List(2016) { 1.0 + 2 * sin(it / 9.0) }
        val cell = List(2016) { cos(it / 5.0) }
        fun line(id: String, stack: String, z: Int, value: (Int) -> Double) = EnergySeries(
            id, id, stack, EnergyColor(graph = z), false, grid.indices.map { EnergyPoint(start + it * 300_000L + 150_000L, value(it)) },
            if (id == "usage") EnergySeries.Line.USAGE else EnergySeries.Line.POWER, z,
        )
        return EnergyChart(listOf(
            line("cell", "positive", 2) { maxOf(0.0, cell[it]) },
            line("grid", "positive", 1) { maxOf(0.0, grid[it]) },
            line("cell-in", "negative", 4) { minOf(0.0, cell[it]) },
            line("grid-out", "negative", 3) { minOf(0.0, grid[it]) },
            line("usage", "usage", 5) { maxOf(0.0, grid[it] + cell[it]) },
            EnergySeries("zero", "", "zero", null, false, listOf(EnergyPoint(start, 0.0), EnergyPoint(end, 0.0)), EnergySeries.Line.ZERO, 6),
        ), EnergyAxis(start, end, null), "kW")
    }

    @Test fun theMovingGridNeedsNoSeriesButStillKnowsTheReadingsUnderAFinger() {
        val chart = week()
        val z = ChartZoom(3.0, 97.0)
        val axis = chart.at(z).values
        val pan = ChartPan(null, axis)
        val wide = ChartPan(ChartZoom.WHOLE, axis)
        fun layout() = chart.at(z, axis).Layout(446f, 187f, ctx.dp)
        val grid = layout()
        val plain = grid.scene(ctx, pan)
        assertTrue(plain.series.isEmpty())
        assertEquals(2, plain.strokes.size)
        assertEquals(chart.at(z).Layout(446f, 187f, ctx.dp).times, grid.times)
        val scene = grid.scene(ctx, wide)
        val fills = scene.series.filterIsInstance<ChartScene.Fill>()
        val strokes = scene.series.filterIsInstance<ChartScene.Stroke>()
        assertEquals(4, fills.count { it.gradient != null })
        assertEquals(6, strokes.size)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val canvas = Canvas(Bitmap.createBitmap(800, 300, Bitmap.Config.ARGB_8888)).apply {
            scale(ctx.dp, ctx.dp)
            translate(40f, 0f)
        }
        fun draw(items: List<Any>) = items.forEach { ChartScene.paint(canvas, it, paint) }
        val solid = fills.map { ChartScene.Fill(it.path, it.color, it.clip) }
        fun time(name: String, run: () -> Unit) {
            repeat(4) { run() }
            val times = List(15) { measureNanoTime(run) }.sorted()
            println("Power stage $name medianUs=${times[7] / 1000}")
        }
        println("Power points full=${chart.stacked.sumOf { it.points.size }} zoomed=${grid.chart.stacked.sumOf { it.points.size }}")
        time("window+scale") { chart.at(z) }
        time("held-window") { chart.at(z, axis) }
        time("held-grid+labels") { layout().scene(ctx, pan) }
        time("paths+grid") { grid.scene(ctx, wide) }
        time("solid") { draw(solid) }
        time("gradient") { draw(fills) }
        time("stroke") { draw(strokes) }
        time("series") { draw(scene.series) }
        time("picture") { ChartPicture.paint(scene, z, ChartZoom.WHOLE, ctx.dp, ctx.dp, 2048) }
    }

    @Test fun thePictureCoversTheExtraTimeWithinTheTextureAndMemoryLimits() {
        val scene = ChartScene()
        scene.plot = RectF(30f, 21f, 630f, 330f)
        val z = ChartZoom(40.0, 60.0)
        val more = ChartZoom(35.0, 70.0)
        fun paint(dp: Float, limit: Int) = ChartPicture.paint(scene, z, more, dp, dp, limit)
        assertNull(paint(1f, 2048))
        scene.series += ChartScene.Rect(RectF(-120f, 21f, 930f, 330f), android.graphics.Color.BLUE)
        assertNull(paint(1f, 0))
        for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) for (limit in listOf(512, 4096)) {
            val picture = paint(dp, limit)!!
            assertEquals(RectF(-120f, 20f, 930f, 331f), picture.bounds)
            val b = picture.bitmap
            assertTrue(b.width <= limit && b.height <= limit && b.byteCount <= 2 * 1024 * 1024)
            for (x in listOf(0, b.width - 1)) assertEquals(android.graphics.Color.BLUE, b.getPixel(x, b.height / 2))
        }
    }
}
