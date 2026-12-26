/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.theme.ThemeBackground
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CssBackgroundDrawable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A page's `background` layer by layer: each with its own position, size, repeat and attachment (#4396). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackgroundLayersTest {
    private val red = "linear-gradient(#ff0000, #ff0000)"
    private val blue = "linear-gradient(#0000ff, #0000ff)"

    private fun drawn(css: String, w: Int = 60, h: Int = 40, scale: Float = 1f): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        CssBackgroundDrawable(CssBackground.parse(css)!!, scale).apply { setBounds(0, 0, w, h) }.draw(Canvas(b))
        return b
    }
    private fun Bitmap.at(x: Int, y: Int) = Integer.toHexString(getPixel(x, y))

    @Test fun whatStandsBehindAGradientDoesntTakeItAway() {
        val opal = CssBackground.parse(
            "radial-gradient(circle at 8% 0%, rgba(124, 156, 255, 0.50) 0%, rgba(124, 156, 255, 0) 45%) fixed,\n radial-gradient(circle at 96% 42%, rgba(45, 212, 191, 0.34) 0%, rgba(45, 212, 191, 0) 40%) fixed, #070B1A",
        )!!
        assertEquals(2, opal.layers.size)
        assertEquals(0xFF070B1A.toInt(), opal.color)
        for (more in listOf("fixed", "scroll", "local", "no-repeat", "repeat", "center", "center / cover", "0 0 / 100% 100%", "top left / auto no-repeat fixed", "border-box", "center / cover no-repeat fixed")) {
            for (css in listOf("$red $more", "$more $red")) assertEquals(css, "ffff0000", drawn("$css, #00ff00").at(30, 20))
        }
    }

    @Test fun aLayerVitroCantDrawIsLeftOutAlone() {
        for (bad in listOf("url('/local/a.png')", "url(a.png) 0 0 / 28px 48px repeat", "repeating-linear-gradient(#fff 0 1px, #000 1px 2px)", "conic-gradient(#fff, #000)", "$blue bogus", "$blue 0 0 / 3vh 3vh", "$blue #123456")) {
            assertEquals(bad, "ffff0000", drawn("$bad, $red").at(30, 20))
            assertEquals("$bad, last", "ffff0000", drawn("$red, ${bad.removeSuffix(" #123456")}").at(30, 20))
        }
        // And with none left the page keeps the color the value ends in.
        for (css in listOf("repeating-conic-gradient(#fff 0% 25%, #000 0% 50%) 0 0 / 2px 2px #123456", "conic-gradient(#fff, #000) fixed, #123456")) {
            assertNull(css, CssBackground.parse(css))
            assertEquals(css, ThemeBackground.Solid(0xFF123456.toInt()), ThemeResolver.parseBackground(css, 0))
        }
    }

    /** Cyber and JI draw a grid of thin lines so. */
    @Test fun aGradientWithASizeRepeats() {
        val b = drawn("linear-gradient(#ff0000 0 1px, transparent 1px) 0 0 / 10px 10px, linear-gradient(90deg, #0000ff 1px, transparent 1px) 0 0/20px 20px, #ffffff")
        assertEquals("a line every 10 px down", listOf("ffff0000", "ffffffff", "ffff0000", "ffffffff", "ffff0000"), listOf(0, 5, 10, 15, 30).map { b.at(7, it) })
        assertEquals("and every 20 px across", listOf("ff0000ff", "ffffffff", "ff0000ff", "ff0000ff"), listOf(0, 10, 20, 40).map { b.at(it, 5) })
        val half = drawn("linear-gradient(#ff0000 0 1px, transparent 1px) 0 0 / 10px 10px, #ffffff", 120, 80, 2f)
        assertEquals("in CSS px", listOf("ffff0000", "ffff0000", "ffffffff", "ffff0000"), listOf(0, 1, 10, 20).map { half.at(7, it) })
    }

    /** At 1.5 px for one, 8 CSS px and 42 rounded differently: JI's lines were twice as thick as GeckoView's, Cyber's weren't. */
    @Test fun aThinLineIsAsThickAsGeckoViews() {
        for (size in listOf(8, 24, 40, 42)) {
            val css = "linear-gradient(#ff0000 1px, transparent 1px) 0 0 / ${size}px ${size}px, linear-gradient(90deg, #ff0000 1px, transparent 1px) 0 0 / ${size}px ${size}px, #ffffff"
            val b = drawn(css, 200, 200, 1.5f)
            val step = size * 3 / 2
            assertEquals("$size", listOf("ffff0000", "ffffffff", "ffff0000", "ffffffff"), listOf(0, 1, step, step + 1).map { b.at(5, it) })
            assertEquals("$size", listOf("ffff0000", "ffffffff", "ffff0000", "ffffffff"), listOf(0, 1, step, step + 1).map { b.at(it, 5) })
        }
    }

    /** A cell isn't always a whole number of px: rounded, a grid of 12 px ones was 10 px off after 20 of them at 2.625. */
    @Test fun aGridDoesntDrift() {
        for ((scale, size) in listOf(2.625f to 12, 2.625f to 7, 1.33f to 12, 1.33f to 8, 1.5f to 7, 1.5f to 13, 1.1f to 9)) {
            val cell = size * scale
            val css = "linear-gradient(#ff0000 1px, transparent 1px) 0 0 / ${size}px ${size}px, linear-gradient(90deg, #ff0000 1px, transparent 1px) 0 0 / ${size}px ${size}px, #ffffff"
            val b = drawn(css, 1000, 1000, scale)
            fun lines(at: (Int) -> String) = (0 until 1000).filter { at(it) != "ffffffff" && (it == 0 || at(it - 1) == "ffffffff") }
            val between = (cell / 2).toInt()
            for ((way, found) in listOf("down" to lines { b.at(between, it) }, "across" to lines { b.at(it, between) })) {
                assertEquals("$size at $scale, $way: as many as fit", (0..1000).count { it * cell < 999f }, found.count { it < 999 })
                for ((n, y) in found.withIndex()) assertEquals("$size at $scale, $way, line $n", n * cell, y.toFloat(), 1f)
            }
        }
    }

    /** With each cell drawn on whole pixels, every fifth of these lines was gone. */
    @Test fun aLineThinnerThanAPixelIsFainterAndNotGone() {
        val b = drawn("linear-gradient(#ff0000 0.6px, transparent 0.6px) 0 0 / 6.6px 6.6px, #000000", 20, 1000, 1.5f)
        fun red(y: Int) = b.getPixel(10, y) shr 16 and 0xFF
        for (n in 0 until 100) assertTrue("line $n", (0..1).maxOf { red((n * 9.9f + 0.001f).toInt() + it) } > 60)
        for ((y, geckoView) in listOf(0 to 255, 9 to 0, 10 to 231, 20 to 207, 30 to 183, 40 to 151, 49 to 255, 50 to 127, 59 to 255, 60 to 104)) {
            // Android blends in 16ths of a pixel.
            assertEquals("row $y", geckoView.toFloat(), red(y).toFloat(), 10f)
        }
    }

    /** A theme's typo costs its layer at most, not the dashboard. CSS draws nothing for a size of 0. */
    @Test fun aSizeOfNothingATinyAndAHugeOne() {
        for (size in listOf("0", "0 0", "0px 0px", "0% 0%", "0 10px", "10px 0", "0 auto")) for (repeat in listOf("", " no-repeat", " repeat-x")) {
            assertEquals("$size$repeat", "ffffffff", drawn("$red 0 0 / $size$repeat, #ffffff").at(0, 0))
        }
        for (size in listOf("0.01px 0.01px", "0.01px 10px", "10px 0.01px", "0.04px 0.04px", "0.3px 0.3px")) for (repeat in listOf("", " no-repeat", " repeat-x", " repeat-y")) for (scale in listOf(1f, 1.5f)) {
            drawn("$red 0 0 / $size$repeat, #ffffff", scale = scale)
        }
        for (size in listOf("200px 200px", "5000px 5000px", "99999999px 99999999px")) for (at in listOf("0 0", "center", "10px 10px")) {
            assertEquals("$at / $size", "ffff0000", drawn("$red $at / $size, #ffffff").at(30, 20))
        }
        assertEquals("before it, the page's color and not a crash", "ffffffff", drawn("$red 10px 10px / 5000px 5000px, #ffffff").at(5, 5))
    }

    /** Where two cells share a pixel, nothing behind them shows. */
    @Test fun aPatternHasNoSeams() {
        val b = drawn("$red 0 0 / 7px 9px, #000000", 300, 300, 1.33f)
        for (i in 0 until 300) for (at in listOf(b.getPixel(i, 150), b.getPixel(150, i))) assertTrue("$i: ${Integer.toHexString(at)}", at shr 16 and 0xFF >= 253)
    }

    @Test fun aGradientThatStandsOnce() {
        val strip = drawn("$red left 0 top 0 / 100% 5px no-repeat, #ffffff".replace("left 0 top 0", "left top"))
        assertEquals(listOf("ffff0000", "ffff0000", "ffffffff", "ffffffff"), listOf(0, 4, 5, 39).map { strip.at(30, it) })
        val corner = drawn("$red right bottom / 20px 10px no-repeat, #ffffff")
        assertEquals(listOf("ffff0000", "ffffffff", "ffffffff"), listOf(corner.at(45, 35), corner.at(35, 35), corner.at(45, 25)))
        val across = drawn("$red 0 10px / 10px 10px repeat-x, #ffffff")
        assertEquals(listOf("ffff0000", "ffffffff", "ffffffff"), listOf(across.at(55, 15), across.at(55, 5), across.at(55, 25)))
    }

    /** What a card is given stays with what every card draws: no size of its own, and nothing that stands on the screen. */
    @Test fun aCardsGradientIsAsBefore() {
        fun strict(css: String) = CssBackground.parse(css, strict = true)
        assertNotNull(strict("$red, $blue"))
        assertNotNull(strict("$red, #123456"))
        assertNotNull(strict("$red #123456"))
        for (css in listOf("$red 0 0 / 10px 10px", "$red fixed", "$red, url(a.png)", "$red bogus", "$red #123456, $blue", "$red,, $blue", "repeating-$red, $blue")) assertNull(css, strict(css))
    }
}
