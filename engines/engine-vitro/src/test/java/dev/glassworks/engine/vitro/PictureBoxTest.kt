/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import dev.glassworks.engine.vitro.ui.ImageBody
import dev.glassworks.engine.vitro.ui.PhotoTurn
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.VitroImageCache
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/** A picture is read at the size its card draws it at, not at 720 px or a half of a half (#4153). The screen is an S1's, 1440 px long. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PictureBoxTest {
    private val most = 1440

    @After fun reset() = PhotoTurn.resetCopy()

    private fun cover(w: Int, h: Int) = PictureBox(w, h, fills = true, most = most)
    private fun whole(w: Int, h: Int) = PictureBox(w, h, fills = false, most = most)

    @Test fun anSvgIsDrawnAtTheBoxesPx() {
        fun box(w: Int, h: Int, fills: Boolean = true, across: Float = w.toFloat()) = PictureBox(w, h, fills, 1440, across)
        assertEquals("its height from the exact width", 747 to 466, box(747, 0, across = 746.2f).drawn(1.6f))
        assertEquals("a box of its shape, whole", 747 to 467, box(747, 467, across = 746.2f).drawn(1.6f))
        assertEquals("covered by its width", 400 to 250, box(400, 200).drawn(1.6f))
        assertEquals("covered by its height", 480 to 300, box(400, 300).drawn(1.6f))
        assertEquals("whole in a low box", 320 to 200, box(400, 200, fills = false).drawn(1.6f))
        assertEquals("whole in a high box", 400 to 250, box(400, 300, fills = false).drawn(1.6f))
        assertEquals("never past the screen's long side", 1440 to 900, box(2880, 0).drawn(1.6f))
        assertEquals(null, box(0, 100).drawn(1.6f))
        assertEquals("very flat", 400 to 1, box(400, 0).drawn(5000f))
    }

    @Test fun theSizeFollowsTheBoxAndHowThePictureLiesInIt() {
        assertEquals("a full-width photo in its own shape", 1440, whole(1440, 0).longSide(1920, 1080))
        assertEquals("a quarter of the screen", 384, whole(348, 0).longSide(1920, 1080))
        assertEquals("a portrait photo as wide as a column: its height counts", 640, whole(348, 0).longSide(1080, 1920))
        assertEquals("a portrait photo over a wide box: as wide as the box, and 768 high", 768, cover(420, 200).longSide(1080, 1920))
        assertEquals("a panorama over a wide box: as high as the box, and five times as long", 1024, cover(400, 200).longSide(5000, 1000))
        assertEquals("a panorama whole in that box", 448, whole(400, 200).longSide(5000, 1000))
        assertEquals("never past the screen's long side", most, cover(1440, 600).longSide(6000, 1000))
        assertEquals("never larger than the picture", 800, whole(1440, 0).longSide(800, 450))
        assertEquals("nearly the same boxes share one", cover(330, 180).longSide(1600, 900), cover(345, 190).longSide(1600, 900))
        assertEquals("no box, no size", 0, whole(0, 0).longSide(1920, 1080))
    }

    /** Red, green over blue, white, top left first. */
    private fun photo(w: Int, h: Int, format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG, exif: Int = 1): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        listOf(Color.RED, Color.GREEN, Color.BLUE, Color.WHITE).forEachIndexed { i, color ->
            val (x, y) = i % 2 * w / 2f to i / 2 * h / 2f
            c.drawRect(x, y, x + w / 2f, y + h / 2f, Paint().apply { this.color = color })
        }
        val out = ByteArrayOutputStream().also { bmp.compress(format, 90, it) }.toByteArray()
        if (exif == 1) return out
        val tiff = "MM".toByteArray() + byteArrayOf(0, 42, 0, 0, 0, 8, 0, 1, 1, 0x12, 0, 3, 0, 0, 0, 1, 0, exif.toByte(), 0, 0, 0, 0, 0, 0)
        val block = "Exif\u0000\u0000".toByteArray() + tiff
        val size = block.size + 2
        return out.copyOf(2) + byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (size shr 8).toByte(), size.toByte()) + block + out.copyOfRange(2, out.size)
    }

    private fun size(b: Bitmap?) = b?.let { it.width to it.height }

    @Test fun aFittedJpegEndsAtTheCardsWholePixelsAtEveryDensity() {
        val bytes = java.io.File("src/test/parity/fixtures/images/photo-large.jpg").readBytes()
        for (density in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
            val across = 496 * density
            val box = whole(Math.round(across), 0).copy(across = across, jpegHeight = 0)
            val wanted = box.width to Math.round(across * 9 / 16)
            for (full in listOf(false, true)) {
                val bitmap = ImageBody.decodeBytes(bytes, fullColor = full, box = box)!!
                assertEquals("at $density, full=$full", wanted, size(bitmap))
                val key = VitroImageCache.boxKey("photo", box, bitmap, full)
                assertEquals(key, VitroImageCache.boxKey("photo", box, fullColor = full))
                val next = box.copy(width = box.width + 2, across = across + 2)
                assertFalse(key == VitroImageCache.boxKey("photo", next, fullColor = full))
                bitmap.recycle()
            }
        }
        val rotated = photo(1080, 1920, exif = 6)
        assertEquals(496 to 279, size(ImageBody.decodeBytes(rotated, box = whole(496, 0).copy(jpegHeight = 0))))
        val cropped = cover(496, 124)
        assertEquals(512 to 288, size(ImageBody.decodeBytes(bytes, box = cropped)))
        val fit = whole(496, 0).copy(jpegHeight = 0)
        assertEquals(512 to 288, size(ImageBody.decodeBytes(bytes, box = fit, still = false)))
        assertEquals(496 to 280, size(ImageBody.decodeBytes(bytes, box = fit.copy(jpegHeight = 280))))
        assertEquals(496 to 279, size(ImageBody.decodeBytes(bytes, box = fit.copy(jpegHeight = 500))))
        val png = photo(1920, 1080, Bitmap.CompressFormat.PNG)
        assertEquals(size(ImageBody.decodeBytes(png, box = whole(496, 0))), size(ImageBody.decodeBytes(png, box = fit)))
    }

    @Test fun aPictureIsReadAtExactlyThatSize() {
        for (format in listOf(Bitmap.CompressFormat.JPEG, Bitmap.CompressFormat.PNG)) {
            val photo = photo(1920, 1080, format)
            val sharp = ImageBody.decodeBytes(photo, box = whole(1440, 0))
            assertEquals("$format", 1440 to 810, size(sharp))
            assertEquals("its own size is kept beside it", 1920 to 1080, VitroImageCache.naturalSize(sharp!!))
            assertEquals("$format: as many bytes a pixel as before", ImageBody.decodeBytes(photo)!!.config, sharp.config)
            if (format == Bitmap.CompressFormat.JPEG) assertEquals("four for one of four flat colors", Bitmap.Config.ARGB_8888, sharp.config)
            assertEquals("$format, three quarters", 640 to 360, size(ImageBody.decodeBytes(photo, box = whole(600, 0))))
        }
    }

    /** A PNG's last half is averaged, but not where reading it twice as large would take more than a small panel can spare. */
    @Test fun aLargePngIsReadTwiceAsLargeOnlyWithRoomForIt() {
        val stripes = Bitmap.createBitmap(2880, 1440, Bitmap.Config.ARGB_8888).apply {
            val row = IntArray(2880) { if (it % 2 == 0) Color.BLACK else Color.WHITE }
            for (y in 0 until 1440) setPixels(row, 0, 2880, 0, y, 2880, 1)
        }.let { b -> ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
        fun red() = ImageBody.decodeBytes(stripes, box = whole(1440, 0))!!.also { assertEquals(1440 to 720, size(it)) }.getPixel(700, 300).let(Color::red)
        val most = ImageBody.largestRead
        try {
            assertTrue("averaged: gray", red() in 100..156)
            ImageBody.largestRead = 2880L * 1440 * 2 - 1
            assertTrue("read at its size, by skipping: black or white", red().let { it < 20 || it > 235 })
        } finally { ImageBody.largestRead = most }
        assertEquals("1.5 times what a page may hold", listOf(12L, 18L, 48L), listOf(8L, 12L, 32L).map { dev.glassworks.engine.vitro.ui.BigPictures.largestRead(it) })
    }

    @Test fun anAddressCanChangeFromAnSvgToAPhotoAndBack() {
        val url = "/local/gate"
        val box = whole(320, 0)
        val plan = Bitmap.createBitmap(320, 160, Bitmap.Config.ARGB_8888)
        VitroImageCache.recordDrawn(plan, 2f)
        val photo = Bitmap.createBitmap(480, 270, Bitmap.Config.RGB_565)
        VitroImageCache.recordNaturalSize(photo, 1920, 1080)
        fun store(bitmap: Bitmap) {
            VitroImageCache.putBitmap(url + VitroImageCache.boxKey(url, box, bitmap), bitmap, VitroImageCache.generation)
        }
        fun cached() = VitroImageCache.getBitmap(url + VitroImageCache.boxKey(url, box))
        store(plan)
        store(photo)
        assertEquals("the old plan is still cached but no longer applies", photo, cached())
        store(plan)
        assertEquals(plan, cached())
        // A load without a box forgets the SVG ratio. The earlier photo's shape must not come back.
        VitroImageCache.boxKey(url, null, photo)
        assertFalse("neither the old ratio nor the old shape", VitroImageCache.knowsShape(url))
    }

    /** An address with a fragment that looks like the mark of a picture read for a box is kept as any small one. */
    @Test fun anAddressWithABoxInItIsNoSharpOne() {
        VitroImageCache.clear()
        val b = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        val url = "http://192.0.2.1:8123/local/plan.png#box12"
        VitroImageCache.putBitmap(url, b, VitroImageCache.generation)
        VitroImageCache.forgetSharp(b)
        assertTrue("still there", VitroImageCache.getBitmap(url) === b)
        val sharp = url + VitroImageCache.boxKey(url, whole(1440, 0))
        assertTrue(sharp != url)
        VitroImageCache.putBitmap(sharp, b, VitroImageCache.generation)
        VitroImageCache.forgetSharp(b)
        assertNull("a sharp one goes", VitroImageCache.getBitmap(sharp))
    }

    /** What the usual way reads anyway is read that way: a small card's picture costs what it did. */
    @Test fun aSmallCardsPictureIsReadAsBefore() {
        val photo = photo(1920, 1080)
        val usual = ImageBody.decodeBytes(photo)
        assertEquals(480 to 270, size(usual))
        assertEquals(size(usual), size(ImageBody.decodeBytes(photo, box = whole(300, 0))))
    }

    @Test fun aTurnedPhotoFillsItsBoxUpright() {
        // Stored lying down, seen standing: 1080 px wide, 1920 high.
        val sharp = ImageBody.decodeBytes(photo(1920, 1080, exif = 6), box = cover(640, 400))!!
        assertEquals(648 to 1152, size(sharp))
        assertEquals(1080 to 1920, VitroImageCache.naturalSize(sharp))
        val corner = sharp.getPixel(sharp.width / 4, sharp.height / 4)
        assertTrue("blue is at the top left, as taken: ${Integer.toHexString(corner)}", Color.blue(corner) > 200 && Color.red(corner) < 60)
    }

    /** No memory for the sharp one: the card gets the picture as it did before, never an empty box. */
    @Test fun withoutTheMemoryItsReadAsBefore() {
        PhotoTurn.copy = { _, _ -> throw OutOfMemoryError() }
        // A PNG: a JPEG this large is read in strips, without that copy.
        val got = ImageBody.decodeBytes(photo(1920, 1080, Bitmap.CompressFormat.PNG), box = whole(1200, 0))
        assertNotNull(got)
        assertEquals(480 to 270, size(got))
        assertEquals(1920 to 1080, VitroImageCache.naturalSize(got!!))
    }

    @Test fun whatIsNoPictureStaysNone() = assertNull(ImageBody.decodeBytes(ByteArray(200), box = whole(1440, 0)))

    @Test fun theMatrixTurnsAndScalesInOneStep() {
        var copies = 0
        val copy = PhotoTurn.copy
        PhotoTurn.copy = { b, m: Matrix -> copies++; copy(b, m) }
        ImageBody.decodeBytes(photo(1920, 1080, exif = 6), box = cover(640, 400))
        assertEquals(1, copies)
    }
}
