/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** Below Android 10 a see-through card's border and fill take no path (#4227, #2800), and look as they did with one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardRingWithoutPathTest {
    private class Counting(b: Bitmap) : Canvas(b) {
        var paths = 0
        override fun drawPath(path: Path, paint: Paint) { paths++; super.drawPath(path, paint) }
    }

    private fun card(fill: Int, stroke: Int, width: Int, radius: Float) = HaCardDrawable().apply {
        setColor(fill)
        setStroke(width, stroke)
        cornerRadius = radius
        setBounds(3, 3, 123, 83)
    }

    private fun blank() = Bitmap.createBitmap(126, 86, Bitmap.Config.ARGB_8888).apply { eraseColor(PAGE) }

    /** As it was: the fill and the even-odd ring, each a path; [times] as large. */
    private fun withPaths(fill: Int, stroke: Int, width: Int, radius: Float, times: Int = 1): Bitmap {
        val b = Bitmap.createBitmap(126 * times, 86 * times, Bitmap.Config.ARGB_8888).apply { eraseColor(PAGE) }
        val box = RectF(3f, 3f, 123f, 83f)
        val canvas = Canvas(b).apply { scale(times.toFloat(), times.toFloat()) }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        if (Color.alpha(fill) > 0) canvas.drawPath(Path().apply { addRoundRect(box, radius, radius, Path.Direction.CW) }, paint.apply { color = fill })
        val ring = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRoundRect(box, radius, radius, Path.Direction.CW)
            val inner = (radius - width).coerceAtLeast(0f)
            addRoundRect(RectF(box).apply { inset(width.toFloat(), width.toFloat()) }, inner, inner, Path.Direction.CW)
        }
        canvas.drawPath(ring, paint.apply { color = stroke })
        return b
    }

    /** Red, green and blue of each px, as exact as it gets: each the mean of 64. */
    private fun exact(fill: Int, stroke: Int, width: Int, radius: Float): FloatArray {
        val n = 8
        val large = withPaths(fill, stroke, width, radius, n)
        val px = IntArray(large.width * large.height).also { large.getPixels(it, 0, large.width, 0, 0, large.width, large.height) }
        return FloatArray(126 * 86 * 3) { i ->
            val (x, y) = i / 3 % 126 to i / 3 / 126
            val shift = 16 - 8 * (i % 3)
            var sum = 0
            for (dy in 0 until n) for (dx in 0 until n) sum += px[(y * n + dy) * large.width + x * n + dx] shr shift and 0xFF
            sum / 64f
        }
    }

    /** How far [b] is from [exact] at most, and on the mean of the px where that isn't 0. */
    private fun off(b: Bitmap, exact: FloatArray): Pair<Float, Float> {
        val all = exact.indices.map { i -> abs((b.getPixel(i / 3 % 126, i / 3 / 126) shr (16 - 8 * (i % 3)) and 0xFF) - exact[i]) }
        return all.max() to all.filter { it > 0.5f }.average().toFloat().let { if (it.isNaN()) 0f else it }
    }

    @Test fun noPathAndAsGoodAPicture() {
        val report = StringBuilder()
        var worse = false
        for (fill in listOf(Color.TRANSPARENT, 0x4D000000, 0x80FF0000.toInt())) for (width in listOf(1, 2, 5)) for (radius in listOf(0f, 12f, 18f, 27f)) {
            val b = blank()
            val canvas = Counting(b)
            card(fill, RING, width, radius).draw(canvas)
            val what = "fill ${Integer.toHexString(fill)}, $width px, radius $radius"
            assertEquals(what, 0, canvas.paths)
            val truth = exact(fill, RING, width, radius)
            val (now, nowMean) = off(b, truth)
            val (then, thenMean) = off(withPaths(fill, RING, width, radius), truth)
            report.append("$what: now $now, mean $nowMean; with paths $then, mean $thenMean\n")
            if (now > maxOf(then + 3f, 8f)) worse = true
        }
        println("ZZRING\n$report")
        assertTrue(report.toString(), !worse)
    }

    /** What a stroke can't draw the same keeps its path: a corner smaller than the border, or corners that differ. */
    @Test fun anotherRingKeepsItsPath() {
        fun paths(d: HaCardDrawable) = Counting(blank()).also(d::draw).paths
        assertEquals("a corner of 2 px in a border of 5", 1, paths(card(Color.TRANSPARENT, RING, 5, 2f)))
        assertEquals("two round corners", 1, paths(card(Color.TRANSPARENT, RING, 1, 0f).apply { cornerRadii = floatArrayOf(12f, 12f, 12f, 12f, 0f, 0f, 0f, 0f) }))
    }

    @Config(sdk = [29])
    @Test fun fromAndroid10OnItIsAsBefore() {
        val canvas = Counting(blank())
        card(0x4D000000, RING, 1, 18f).draw(canvas)
        assertEquals("the fill's; the ring is Skia's own", 1, canvas.paths)
    }

    private companion object {
        const val PAGE = 0xFF204060.toInt()
        const val RING = 0x38EAEBEE
    }
}
