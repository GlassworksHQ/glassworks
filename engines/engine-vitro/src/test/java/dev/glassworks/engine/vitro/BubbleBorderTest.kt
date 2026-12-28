/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import dev.glassworks.engine.vitro.cards.BubbleLook
import dev.glassworks.engine.vitro.cards.over
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.min
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class BubbleBorderTest {
    @Test fun thickRing() = verify(11, 9)
    @Test fun equalRadiusAndWidth() = verify(8, 8)
    @Test fun nearlySquare() = verify(2, 8)
    @Test fun oval() = verify(0, 6, oval = true)
    @Test fun translucentOverBlue() = verify(14, 8, alpha = 128)
    @Test fun sheetWithSquareBottom() = verify(12, 8, topOnly = true)
    @Test fun ordinaryBorder() = verify(11, 1)
    @Test fun pillClampsBeforeInset() = verify(999, 8)

    private fun verify(radius: Int, width: Int, oval: Boolean = false, topOnly: Boolean = false, alpha: Int = 255) {
        for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
            val w = (if (oval) 80 * dp else 36 * dp).roundToInt()
            val h = (36 * dp).roundToInt()
            val r = radius * dp
            val inset = (width * dp).toInt()
            val round: GradientDrawable.() -> Unit = {
                if (oval) shape = GradientDrawable.OVAL
                else if (topOnly) cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                else cornerRadius = r
            }
            val fill = GradientDrawable().apply { round(); setColor(Color.BLUE) }
            val ring = BubbleLook.Border(width.toFloat(), Color.argb(alpha, 255, 0, 0)).over(fill, dp, round)
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            ring.setBounds(0, 0, w, h)
            ring.draw(Canvas(bitmap))
            val painted = Color.rgb(alpha, 0, 255 - alpha)
            val label = "radius=$radius width=$width dp=$dp oval=$oval topOnly=$topOnly"
            // The straight edge includes the first pixel, even at a single device pixel wide.
            for (y in 0..inset) assertEquals(label, if (y < inset) painted else Color.BLUE, bitmap.getPixel(w / 2, y))
            // Classify pixel centers against both CSS boxes. Skip only the antialiased fringe of each arc.
            fun inside(x: Float, y: Float, pad: Int, margin: Float): Boolean {
                val dx = min(x, w - x) - pad
                val dy = min(y, h - y) - pad
                if (dx < margin || dy < margin) return false
                val corner = if (topOnly && y > h / 2f) 0f else min(r, h / 2f)
                val rx = (if (oval) w / 2f else corner) - pad
                val ry = (if (oval) h / 2f else corner) - pad
                if (dx >= rx || dy >= ry) return true
                val a = (rx - dx) / (rx - margin)
                val b = (ry - dy) / (ry - margin)
                return a * a + b * b <= 1f
            }
            for (i in 0 until w) for (j in 0 until h) {
                val x = i + 0.5f
                val y = j + 0.5f
                val expected = when {
                    !inside(x, y, 0, -1f) -> Color.TRANSPARENT
                    inside(x, y, inset, 1f) -> Color.BLUE
                    inside(x, y, 0, 1f) && !inside(x, y, inset, -1f) -> painted
                    else -> continue
                }
                val actual = bitmap.getPixel(i, j)
                if (actual != expected) assertEquals("$label at ($i,$j)", expected, actual)
            }
            if (radius == 11 && width == 9 && dp == 1.5f) {
                val start = (0 until w).first { bitmap.getPixel(it, 2) == Color.RED }
                assertEquals("HA's 324px avatar ring at y=2", 8f, start.toFloat(), 1f)
            }
        }
    }
}
