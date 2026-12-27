/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import android.view.View
import dev.glassworks.engine.vitro.ui.ImageBody
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.SizedPicture
import dev.glassworks.engine.vitro.ui.VitroImageCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class ThinWallsTest {
    private val png = File("src/test/parity/fixtures/images/thin-walls.png").readBytes()
    private fun box(w: Int) = PictureBox(w, 0, true, 1440, filterPng = true)
    private fun read(w: Int, bytes: ByteArray = png) = checkNotNull(ImageBody.decodeBytes(bytes, box = box(w)))

    @Test fun thinWallsRemainContinuousAtBothDensities() {
        for ((w, h, y) in listOf(Triple(223, 125, 59), Triple(148, 83, 39))) {
            val b = read(w)
            assertEquals(1920 to 1080, VitroImageCache.naturalSize(b))
            val seen = Bitmap.createScaledBitmap(b, w, h, true)
            for (x in w / 10 until w * 2 / 5) {
                val red = (y..y + 1).maxOf { Color.red(seen.getPixel(x, it)) }
                assertTrue("width $w at $x was $red", red in 70..135)
            }
            assertEquals(w to h, b.width to b.height)
        }
    }

    @Test fun differentSizesShareOnlyWhenTheyReallyMatch() {
        val url = "/local/walls.png"
        val b = read(223)
        val key = VitroImageCache.boxKey(url, box(223), b)
        assertEquals(key, VitroImageCache.boxKey(url, box(223)))
        assertNotEquals(key, VitroImageCache.boxKey(url, box(148)))
        assertNotEquals(key, VitroImageCache.boxKey(url, null))
        assertEquals(480, ImageBody.decodeBytes(png, box = box(223), still = false)!!.width)
        assertEquals(1024, read(1000).width)
    }

    @Test fun transparentWhiteEdgesStayWhite() {
        val src = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        for (y in 515..520) src.setPixels(IntArray(1920) { Color.WHITE }, 0, 1920, 0, y, 1920, 1)
        val bytes = ByteArrayOutputStream().also { src.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        src.recycle()
        val b = read(223, bytes)
        assertTrue(b.hasAlpha())
        assertEquals(0, Color.alpha(b.getPixel(40, 20)))
        for (y in 59..60) {
            val c = b.getPixel(40, y)
            assertTrue("partial white", Color.alpha(c) in 30..200 && Color.red(c) >= 250)
        }
    }

    @Test fun underPressureTheUsualCopyIsStillThere() {
        val before = ImageBody.largestRead
        try {
            ImageBody.largestRead = 1
            assertEquals(480, read(223).width)
        } finally {
            ImageBody.largestRead = before
        }
    }

    @Test fun resizeKeepsTheLastResultAndCoalescesTheDrag() {
        Robolectric.buildActivity(Activity::class.java).setup().use { a ->
            val view = View(a.get())
            a.get().setContentView(view)
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            var w = 223
            val seen = ArrayList<Int>()
            val picture = SizedPicture(testContext(a.get()), view) { box(w) }
            picture.load("data:image/png;base64," + Base64.getEncoder().encodeToString(png)) { seen += it?.width ?: 0 }
            awaitCondition("first picture", tick = { main.idle() }) { seen.isNotEmpty() }
            assertEquals(listOf(223), seen)
            for (width in 224..248) {
                val old = w
                w = width
                picture.onLayoutChange(view, 0, 0, width, 125, 0, 0, old, 125)
                main.idleFor(Duration.ofMillis(16))
            }
            assertEquals(listOf(223), seen)
            main.idleFor(Duration.ofMillis(300))
            awaitCondition("last size", tick = { main.idle() }) { seen.size > 1 }
            assertEquals(listOf(223, 248), seen)
            picture.clear()
        }
    }
}
