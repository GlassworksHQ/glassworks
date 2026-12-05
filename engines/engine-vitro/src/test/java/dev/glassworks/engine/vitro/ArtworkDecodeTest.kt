/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import dev.glassworks.engine.vitro.cards.ArtworkColors
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The media control card's artwork is decoded in full color. The parity corpus's album cover is a dusk gradient: 256
 * levels over 300 rows. RGB_565 keeps 6 bits of green and 5 of red and blue, so the sky the card scales up to 190 CSS
 * px came out in steps a browser's picture doesn't have (the device run's w324 and masonry media cards, banded).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArtworkDecodeTest {
    private fun skyPng(): ByteArray {
        val w = 64
        val h = 300
        val px = IntArray(w * h) { i ->
            val v = (i / w) / (h - 1f)
            Color.rgb(Math.round(38 + (247 - 38) * v), Math.round(30 + (135 - 30) * v), Math.round(92 + (84 - 92) * v))
        }
        val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun rowColors(bmp: Bitmap): Int = (0 until bmp.height).map { bmp.getPixel(bmp.width / 2, it) }.toSet().size

    @Test
    fun aFullColorDecodeKeepsTheGradientsLevels() {
        val png = skyPng()
        val full = VitroCardContext.decodeDownsampled(png, fullColor = true)!!
        assertEquals(Bitmap.Config.ARGB_8888, full.config)
        // The source's red alone has 210 levels over 300 rows: RGB_565 keeps 32 of them.
        val levels = rowColors(full)
        assertTrue("levels: $levels", levels >= 200)
    }

    /**
     * The corpus's album cover, decoded as the card decodes it, gives the colors GeckoView's HA draws on the device
     * (read from its render, 2026-12-02): #2e1f57 behind #f6ca75. Its three biggest swatches are near-tied, and how
     * the picture is scaled to a fifth picks one: Chrome's mipmaps put mauve (#8f535a) first and found no foreground
     * with contrast (white), on the full-color pixels the media control card now decodes.
     */
    @Test
    fun theCorpusAlbumCoverGetsGeckoViewsColors() {
        val png = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/fixtures/images/album.png").readBytes()
        val bmp = VitroCardContext.decodeDownsampled(png, fullColor = true)!!
        val (background, foreground) = ArtworkColors.extract(bmp)
        assertEquals(Color.rgb(46, 31, 87), background)
        assertEquals(Color.rgb(246, 202, 117), foreground)
    }

    private val dark = Color.rgb(44, 32, 76)
    private val mauve = Color.rgb(150, 100, 140)
    private val orange = Color.rgb(215, 120, 58)

    private fun png(px: IntArray, n: Int): ByteArray =
        ByteArrayOutputStream().also { Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    /** What HA's page reads from the whole picture: Gecko's samples of the full-size pixels. */
    private fun fullSizeColors(px: IntArray, n: Int) = ArtworkColors.fromPixels(ArtworkColors.downscale(px, n, n).first)

    /**
     * A 1400 px cover is decoded at 700 px (the 720 px cap, sample 2) and [ArtworkColors.extract] reads that: on a cover of
     * flat areas it picks what the full-size picture does: the dark purple behind the orange, the mauve (as big as the
     * orange, a near-tie) left out.
     */
    @Test
    fun aLargeCoversColorsMatchTheFullSizePictureOnFlatAreas() {
        val n = 1400
        val px = IntArray(n * n) { i ->
            val x = i % n
            val y = i / n
            when {
                y >= (n * 0.55).toInt() && x < n / 2 -> orange
                y >= (n * 0.55).toInt() -> mauve
                else -> dark
            }
        }
        // 55% dark, 22.5% orange, 22.5% mauve: orange and mauve are near-tied, the dark behind them is not.
        val want = fullSizeColors(px, n)
        assertEquals(Pair(Color.rgb(44, 36, 76), Color.rgb(212, 124, 60)), want)
        val cover = VitroCardContext.decodeDownsampled(png(px, n), fullColor = true)!!
        assertEquals(700 to 700, cover.width to cover.height)
        assertEquals(want, ArtworkColors.extract(cover))
    }

    /**
     * A one-pixel dither shows what the cap costs. HA reads the source pixel at 5x + 2, which alternates between the
     * mauve and orange columns, so the band reads half and half and the dark above and below is the most common color,
     * the mauve and orange coming after. The decoder keeps every other pixel of a PNG, so the sampled cover shows the band
     * as all one of them and the cover's colors come out swapped: the orange behind the dark. This pins both, so a change
     * to the cap or to the sampling shows here ([ArtworkColors.downscale] says where the colors still hold).
     */
    @Test
    fun aFineDitherInALargeCoverIsReadFromItsSampledDecode() {
        val n = 1400
        val px = IntArray(n * n) { i ->
            val x = i % n
            val y = i / n
            if (y < n / 5 || y >= n * 4 / 5) dark else if (x % 2 == 0) mauve else orange
        }
        assertEquals(Pair(Color.rgb(44, 36, 76), Color.rgb(212, 124, 60)), fullSizeColors(px, n))
        val cover = VitroCardContext.decodeDownsampled(png(px, n), fullColor = true)!!
        assertEquals(700 to 700, cover.width to cover.height)
        assertEquals(Pair(Color.rgb(212, 124, 60), Color.rgb(44, 36, 76)), ArtworkColors.extract(cover))
    }

    /** A cover that fits the cap is read whole: the same colors whichever way it is asked. */
    @Test
    fun aCoverUnderTheCapIsReadWhole() {
        val n = 600
        val px = IntArray(n * n) { i -> if ((i % n) % 2 == 0) mauve else if (i / n < n / 2) dark else orange }
        val cover = VitroCardContext.decodeDownsampled(png(px, n), fullColor = true)!!
        assertEquals(n to n, cover.width to cover.height)
        assertEquals(fullSizeColors(px, n), ArtworkColors.extract(cover))
    }
}
