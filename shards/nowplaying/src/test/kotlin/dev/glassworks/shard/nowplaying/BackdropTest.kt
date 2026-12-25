/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
class BackdropTest {
    private fun art(color: (x: Int, y: Int) -> Int) = IntArray(Backdrop.SIZE * Backdrop.SIZE) { color(it % Backdrop.SIZE, it / Backdrop.SIZE) }

    private val artworks = mapOf(
        "white" to art { _, _ -> Color.WHITE },
        "black" to art { _, _ -> Color.BLACK },
        "yellow" to art { _, _ -> Color.YELLOW },
        "half white, half red" to art { x, _ -> if (x < Backdrop.SIZE / 2) Color.WHITE else Color.RED },
        "noise" to Random(1).let { r -> art { _, _ -> Color.rgb(r.nextInt(256), r.nextInt(256), r.nextInt(256)) } },
    )

    @Test fun `white text reads everywhere on any artwork, and the accent stands out`() {
        for ((name, pixels) in artworks) {
            val b = Backdrop.of(pixels)
            val worst = b.pixels.minOf { Backdrop.contrast(Color.WHITE, it) }
            assertTrue("$name: $worst", worst >= Backdrop.MIN_CONTRAST)
            val accent = b.pixels.minOf { Backdrop.contrast(b.accent, it) }
            assertTrue("$name's accent: $accent", accent >= 3.0)
        }
    }

    @Test fun `it takes the artwork's color, and white from one without`() {
        val hsv = FloatArray(3)
        Color.colorToHSV(Backdrop.of(art { x, _ -> if (x < 30) Color.GRAY else Color.rgb(20, 60, 220) }).accent, hsv)
        assertEquals("blue", 228f, hsv[0], 12f)
        assertEquals(Color.WHITE, Backdrop.of(artworks.getValue("white")).accent)
        assertEquals(Color.WHITE, Backdrop.of(artworks.getValue("black")).accent)
    }

    @Test fun `a light artwork that changes softly gives a background without contours`() {
        val soft = Backdrop.of(art { x, y -> Color.rgb(255, 255 - x, 255 - x - y) }).pixels
        for (y in 0 until Backdrop.SIZE) for (x in 1 until Backdrop.SIZE) {
            val a = soft[y * Backdrop.SIZE + x]
            val b = soft[y * Backdrop.SIZE + x - 1]
            val step = listOf(Color.red(a) - Color.red(b), Color.green(a) - Color.green(b), Color.blue(a) - Color.blue(b)).maxOf { kotlin.math.abs(it) }
            assertTrue("$x, $y: $step", step <= 1)
        }
    }

    @Test fun `it's blurred, so no edge of the artwork is left behind the text`() {
        val edge = Backdrop.of(artworks.getValue("half white, half red")).pixels
        val y = Backdrop.SIZE / 2 * Backdrop.SIZE
        val steps = (1 until Backdrop.SIZE).map { kotlin.math.abs(Color.green(edge[y + it]) - Color.green(edge[y + it - 1])) }
        assertTrue("$steps", steps.max() <= 12)
    }
}
