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
}
