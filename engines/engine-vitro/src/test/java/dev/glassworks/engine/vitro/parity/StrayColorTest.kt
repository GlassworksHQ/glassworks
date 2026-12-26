/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import dev.glassworks.testing.RepoFiles
import java.io.File
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** [StrayColor] on Home Assistant's own pictures of three cases, with one thing in them recolored, and moved. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StrayColorTest {
    private val density = 1.5

    private fun picture(case: String): Bitmap =
        BitmapFactory.decodeFile(File(RepoFiles.root, "engines/engine-vitro/src/test/parity/refs/s1/$case.png").path)

    private fun pixels(b: Bitmap) = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
    private fun bitmap(px: IntArray, like: Bitmap) = Bitmap.createBitmap(px, like.width, like.height, Bitmap.Config.ARGB_8888)

    /** [b] with [from] in [to], its edges on the card (#1c1c1c) with it. */
    private fun recolored(b: Bitmap, from: Int, to: Int): Bitmap {
        val card = intArrayOf(28, 28, 28)
        val f = intArrayOf(Color.red(from), Color.green(from), Color.blue(from))
        val t = intArrayOf(Color.red(to), Color.green(to), Color.blue(to))
        val length = (0..2).sumOf { (f[it] - card[it]).toDouble() * (f[it] - card[it]) }
        var changed = 0
        val out = pixels(b).also { px ->
            for (i in px.indices) {
                val p = intArrayOf(Color.red(px[i]), Color.green(px[i]), Color.blue(px[i]))
                val share = (0..2).sumOf { (p[it] - card[it]).toDouble() * (f[it] - card[it]) } / length
                if (share < 0.1 || (0..2).any { Math.abs(card[it] + share * (f[it] - card[it]) - p[it]) > 6 }) continue
                changed++
                px[i] = Color.rgb((card[0] + share * (t[0] - card[0])).roundToInt().coerceIn(0, 255),
                    (card[1] + share * (t[1] - card[1])).roundToInt().coerceIn(0, 255), (card[2] + share * (t[2] - card[2])).roundToInt().coerceIn(0, 255))
            }
        }
        assertTrue("something was recolored: $changed px", changed > 50)
        return bitmap(out, b)
    }

    /** [b] moved [by] device px right and down. */
    private fun moved(b: Bitmap, by: Int): Bitmap {
        val px = pixels(b)
        val w = b.width
        return bitmap(IntArray(px.size) { i -> px[maxOf(0, i / w - by) * w + maxOf(0, i % w - by)] }, b)
    }

    private fun stray(ha: Bitmap, vitro: Bitmap, masks: List<Rect> = emptyList()) =
        ParityDiff.compare(ha, vitro, (ha.width / density).roundToInt(), (ha.height / density).roundToInt(), masks)

    private fun check(what: String, case: String, from: Int, to: Int) {
        val ha = picture(case)
        val wrong = stray(ha, recolored(ha, from, to))
        assertTrue("$what in another color: ${wrong.stray.delta}", wrong.stray.delta > StrayColor.LIMIT)
        assertEquals("$what, the other way round", wrong.stray.delta, stray(recolored(ha, from, to), ha).stray.delta, 0.02)
        assertEquals("$what is what it should be", 0.0, stray(ha, picture(case)).stray.delta, 0.0)
        // 2 CSS px: a card a little lower, its colors all still near.
        assertTrue("$what moved by 2 px: ${stray(ha, moved(ha, 3)).stray.delta}", stray(ha, moved(ha, 3)).stray.delta < StrayColor.LIMIT / 2)
        val at = wrong.stray.at!!
        val masked = stray(ha, recolored(ha, from, to), listOf(Rect(0, at.top - 60, 2000, at.bottom + 200)))
        assertTrue("$what under a mask isn't read: ${masked.stray.at}", masked.stray.at == null || !Rect.intersects(masked.stray.at!!, at))
    }

    @Test
    fun aSquareAnywhereCounts() {
        // The smallest fill that counts, at the edges and at even and odd places.
        val w = 41
        val h = 30
        val black = IntArray(w * h) { Color.BLACK }
        for ((x, y) in listOf(0 to 0, w - 3 to 0, 0 to h - 3, w - 3 to h - 3, 18 to 14, 19 to 14, 18 to 15, 19 to 15)) {
            val b = IntArray(w * h) { i -> if (i % w in x until x + 3 && i / w in y until y + 3) Color.MAGENTA else Color.BLACK }
            for ((one, other) in listOf(black to b, b to black)) {
                val (stray, at) = StrayColor.worst(one, other, w, h)
                assertEquals("($x, $y)", Math.sqrt(ParityDiff.yiq(Color.MAGENTA, Color.BLACK)), stray, 1e-9)
                assertEquals("($x, $y)", Rect(x, y, x + 3, y + 3), at)
            }
        }
    }

    @Test
    fun aThinShapeHalfAPixelOffIsTheSameColor() {
        // A bullet, or the bar in a switch's icon: 3 px on one side, 2 px and two half ones on the other.
        val w = 41
        val h = 30
        fun shape(sharp: Boolean) = IntArray(w * h) { i ->
            fun share(at: Int) = when { sharp -> if (at in 0..2) 1.0 else 0.0; at in 1..2 -> 1.0; at == 0 || at == 3 -> 0.5; else -> 0.0 }
            val v = (255 * share(i % w - 18) * share(i / w - 14)).roundToInt()
            Color.rgb(v, v, v)
        }
        assertEquals(0.0, StrayColor.worst(shape(true), shape(false), w, h).delta, 0.0)
        assertEquals(0.0, StrayColor.worst(shape(false), shape(true), w, h).delta, 0.0)
    }

    @Test
    fun aColorNearEnoughExcusesAFill() {
        val w = 60
        val h = 40
        fun square(x: Int, y: Int) = IntArray(w * h) { i -> if (i % w in x until x + 4 && i / w in y until y + 4) Color.MAGENTA else Color.BLACK }
        assertEquals("12 px each way", 0.0, StrayColor.worst(square(20, 14), square(32, 26), w, h).delta, 0.0)
        assertTrue("15 px away it's another thing", StrayColor.worst(square(20, 14), square(35, 14), w, h).delta > StrayColor.LIMIT)
    }

    @Test fun aBarInAnotherColorIsSeen() = check("a bar card's bar", "bar-card", Color.rgb(34, 197, 94), Color.rgb(245, 158, 11))

    @Test fun aDotInAnotherColorIsSeen() = check("a calendar's dot", "calendar-list-events", Color.rgb(66, 105, 208), Color.rgb(255, 114, 92))

    @Test fun anIconInAnotherColorIsSeen() = check("a tile's icon", "tile-cover", Color.rgb(33, 150, 243), Color.rgb(0, 0, 255))
}
