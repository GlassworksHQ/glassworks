/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import dev.glassworks.engine.vitro.ui.ImageBody
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.PictureColors
import dev.glassworks.engine.vitro.ui.VitroImageCache
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/** Photos at two bytes a pixel without bands, and small pictures at the size they're drawn at (#4039). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PictureColorsTest {
    private fun picture(w: Int, h: Int, color: (Int, Int) -> Int): Bitmap =
        Bitmap.createBitmap(IntArray(w * h) { color(it % w, it / w) }, w, h, Bitmap.Config.ARGB_8888).also { it.setHasAlpha(false) }

    /** From a dark blue down to orange. */
    private fun sky(w: Int, h: Int) = picture(w, h) { x, y ->
        val t = y / (h - 1f)
        Color.rgb((58 + 190 * t + 6f * x / w).toInt(), (92 + 110 * t).toInt(), (150 - 40 * t).toInt())
    }

    /** Dark rooms, some nearly the same, and light walls. */
    private fun plan(w: Int, h: Int) = picture(w, h) { x, y ->
        val rooms = listOf(Color.rgb(30, 36, 44), Color.rgb(26, 34, 40), Color.rgb(28, 38, 42), Color.rgb(34, 40, 50))
        if (x % (w / 4) < 4 || y % (h / 3) < 4) Color.rgb(200, 205, 210) else rooms[x / (w / 4)]
    }

    private fun bytes(b: Bitmap, format: Bitmap.CompressFormat, quality: Int = 95) = ByteArrayOutputStream().also { b.compress(format, quality, it) }.toByteArray()

    private fun px(b: Bitmap) = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

    /** How far the means of 8 x 8 px are apart at most, of 255. */
    private fun apart(a: Bitmap, b: Bitmap): Double {
        assertEquals(a.width to a.height, b.width to b.height)
        val (p, q) = px(a) to px(b)
        var most = 0.0
        for (y in 0 until a.height - 7 step 8) for (x in 0 until a.width - 7 step 8) for (shift in listOf(16, 8, 0)) {
            var sum = 0
            for (j in 0 until 8) for (i in 0 until 8) ((y + j) * a.width + x + i).let { sum += (p[it] shr shift and 0xFF) - (q[it] shr shift and 0xFF) }
            most = maxOf(most, abs(sum / 64.0))
        }
        return most
    }

    @Test fun aSkyKeepsItsColorAtTwoBytesAPixel() {
        val png = bytes(sky(640, 360), Bitmap.CompressFormat.PNG)
        val whole = ImageBody.decodeBytes(png, fullColor = true)!!
        val photo = ImageBody.decodeBytes(png)!!
        assertEquals(Bitmap.Config.RGB_565, photo.config)
        val before = ImageBody.decodeBytes(png, still = false)!!
        assertTrue("bands before: ${apart(whole, before)}", apart(whole, before) > 3)
        assertTrue("and none now: ${apart(whole, photo)}", apart(whole, photo) < 1.2)
        assertArrayEquals("the same bytes each time", px(photo), px(ImageBody.decodeBytes(png)!!))
    }

    /** Black, white and full red stay as they are, pattern or not. */
    @Test fun whatNeedsNoPatternGetsNone() {
        for (c in listOf(Color.BLACK, Color.WHITE, Color.RED)) {
            val out = PictureColors.lighter(picture(16, 16) { _, _ -> c }, soft = true)
            assertEquals(setOf(c), px(out).toSet())
        }
    }

    /** 16 bits tint its dark rooms: it's in full color while there's room ([BigPicturesTest]), and without a pattern else. */
    @Test fun aDrawingWithFewColorsKeepsThemAndHasNoPattern() {
        val plan = plan(640, 360)
        assertFalse(PictureColors.isSoft(plan))
        assertTrue(PictureColors.isSoft(sky(640, 360)))
        assertTrue("one that's nearly dark too: ten steps from top to bottom", PictureColors.isSoft(picture(640, 360) { _, y -> Color.rgb(20 + y / 36, 20 + y / 36, 24 + y / 36) }))
        for (format in listOf(Bitmap.CompressFormat.PNG, Bitmap.CompressFormat.JPEG)) {
            val read = ImageBody.decodeBytes(bytes(plan, format))!!
            assertEquals("$format", Bitmap.Config.ARGB_8888, read.config)
            assertFalse("$format", read.hasAlpha())
            if (format == Bitmap.CompressFormat.PNG) assertArrayEquals(px(plan), px(read))
            val out = PictureColors.dimmed(read)!!
            assertEquals("$format", Bitmap.Config.RGB_565, out.config)
            val room = (40 until 80).flatMap { y -> (40 until 120).map { x -> out.getPixel(x, y) } }.toSet()
            assertEquals("$format", 1, room.size)
            // (30, 36, 44) by its nearest: Android's cut gave (25, 36, 41).
            assertTrue("$format", room.single().let { maxOf(abs(Color.red(it) - 30), abs(Color.green(it) - 36), abs(Color.blue(it) - 44)) } <= 4)
        }
    }

    /** However it's read: strip by strip, scaled in one go, or as it is. */
    @Test fun aLargeDrawingKeepsItsColors() {
        val large = plan(1920, 1080)
        val box = PictureBox(1440, 0, fills = false, most = 1440)
        for (format in listOf(Bitmap.CompressFormat.PNG, Bitmap.CompressFormat.JPEG)) {
            val file = bytes(large, format)
            val got = ImageBody.decodeBytes(file, box = box)!!
            assertEquals("$format", 1440 to Bitmap.Config.ARGB_8888, got.width to got.config)
            assertTrue("$format can do without them", PictureColors.canDim(got))
            assertTrue("$format", apart(ImageBody.decodeBytes(file, fullColor = true, box = box)!!, got) < 1.5)
        }
    }

    @Test fun aDrawingWithNothingSeeThroughSaysSo() {
        val full = plan(64, 48).also { it.setHasAlpha(true) }
        PictureColors.lookThrough(full)
        assertTrue(PictureColors.canDim(full))
        val hole = plan(64, 48).copy(Bitmap.Config.ARGB_8888, true).also { it.setHasAlpha(true); it.setPixel(63, 47, 0xFEFFFFFF.toInt()) }
        PictureColors.lookThrough(hole)
        assertFalse(PictureColors.canDim(hole))
    }

    /** A PNG goes through whole, as Android reads no strips of it quickly; one too large for that keeps its 16 bits as before. */
    @Test fun aLargePngIsDitheredWhileTheresRoomToReadIt() {
        val png = bytes(sky(1920, 1080), Bitmap.CompressFormat.PNG)
        val box = PictureBox(1440, 0, fills = false, most = 1440)
        val whole = ImageBody.decodeBytes(png, fullColor = true, box = box)!!
        val room = ImageBody.largestRead
        try {
            assertTrue(apart(whole, ImageBody.decodeBytes(png, box = box)!!) < 1.5)
            ImageBody.largestRead = 5L * 1024 * 1024
            val tight = ImageBody.decodeBytes(png, box = box)!!
            assertEquals(1440 to Bitmap.Config.RGB_565, tight.width to tight.config)
            assertTrue("bands: ${apart(whole, tight)}", apart(whole, tight) > 3)
        } finally {
            ImageBody.largestRead = room
        }
    }

    /** A JPEG in passes is read in one go: each strip would take as long as all of it. */
    @Test fun aPhotoInPassesIsDitheredInOneGo() {
        val photo = checkNotNull(javaClass.getResourceAsStream("/pictures/sky-in-passes.jpg")).use { it.readBytes() }
        assertTrue(PictureColors.inPasses(photo))
        assertFalse(PictureColors.inPasses(bytes(sky(64, 64), Bitmap.CompressFormat.JPEG)))
        assertTrue("one that doesn't say", PictureColors.inPasses(photo.copyOf(30)))
        fun head(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
        assertFalse("after markers without a length", PictureColors.inPasses(head(0xFF, 0xD8, 0xFF, 0x01, 0xFF, 0xD0, 0xFF, 0xFF, 0xC0, 0, 11)))
        val box = PictureBox(1440, 0, fills = false, most = 1440)
        val whole = ImageBody.decodeBytes(photo, fullColor = true, box = box)!!
        val got = ImageBody.decodeBytes(photo, box = box)!!
        assertEquals(Bitmap.Config.RGB_565, got.config)
        assertTrue("${apart(whole, got)}", apart(whole, got) < 1.5)
        val room = ImageBody.largestRead
        try {
            ImageBody.largestRead = 5L * 1024 * 1024
            assertTrue("no room for it: as before", apart(whole, ImageBody.decodeBytes(photo, box = box)!!) > 3)
        } finally {
            ImageBody.largestRead = room
        }
    }

    /** One that's small itself is in full color: stretched over a card, a pattern would be too. A small copy of a larger one isn't. */
    @Test fun aPictureThatsSmallItselfHasFullColor() {
        assertEquals(Bitmap.Config.ARGB_8888, ImageBody.decodeBytes(bytes(sky(320, 180), Bitmap.CompressFormat.JPEG))!!.config)
        assertEquals("a camera's is as before", Bitmap.Config.RGB_565, ImageBody.decodeBytes(bytes(sky(320, 180), Bitmap.CompressFormat.JPEG), still = false)!!.config)
        assertEquals(Bitmap.Config.RGB_565, ImageBody.decodeBytes(bytes(sky(1280, 720), Bitmap.CompressFormat.JPEG))!!.also { assertEquals(640, it.width) }.config)
    }

    @Test fun seeThroughPicturesStayWhole() {
        // Larger than the few pixels that are in full color anyway.
        val half = bytes(picture(1920, 1080) { x, y -> Color.argb(if (x < 960) 128 else 255, y / 5, 100, 100) }.also { it.setHasAlpha(true) }, Bitmap.CompressFormat.PNG)
        for (box in listOf(null, PictureBox(1440, 0, fills = false, most = 1440))) {
            val got = ImageBody.decodeBytes(half, box = box)!!
            assertEquals("$box", Bitmap.Config.ARGB_8888, got.config)
            assertEquals("$box", 128, Color.alpha(got.getPixel(got.width / 4, 100)))
        }
    }

    /** A large photo is read strip by strip: every row, those at a strip's edge too, is the one the whole picture has. */
    @Test fun aLargePhotoInStripsIsTheSamePicture() {
        // As it is, and at half its size first.
        for (across in listOf(2560, 3840)) {
            val high = across * 9 / 16
            val sky = sky(across, high)
            // Waves ten rows apart as it's shown: a row that's missing, or there twice, moves all below it.
            val waves = picture(across, high) { x, y ->
                val c = sky.getPixel(x, y)
                val up = (30 * kotlin.math.sin(y * 504.0 / high)).toInt()
                Color.rgb((Color.red(c) + up).coerceIn(0, 255), Color.green(c) + up, Color.blue(c) + up)
            }
            val jpeg = bytes(waves, Bitmap.CompressFormat.JPEG)
            val box = PictureBox(1440, 0, fills = false, most = 1440)
            val whole = ImageBody.decodeBytes(jpeg, fullColor = true, box = box)!!
            val before = PictureColors.stripped
            val strips = ImageBody.decodeBytes(jpeg, box = box)!!
            assertEquals("$across: read in strips", before + 1, PictureColors.stripped)
            assertEquals(Bitmap.Config.RGB_565, strips.config)
            assertEquals(across to high, VitroImageCache.naturalSize(strips))
            assertTrue("$across: ${apart(whole, strips)}", apart(whole, strips) < 1.5)
            // The same pattern on both: what differs is the reading.
            val same = PictureColors.lighter(whole, soft = true)
            val rows = (0 until strips.height).map { y -> rowsApart(same, strips, y) }
            val worst = rows.indices.maxByOrNull { rows[it] }!!
            assertTrue("$across: row $worst is ${rows[worst]} off, on average ${rows.average()}", rows[worst] < 2)
            assertTrue("a row's shift would show", (100 until 120).maxOf { rowsApart(same, strips, it, it + 1) } > 4)
        }
    }

    /** How far row [y] of [a] is from row [z] of [b], a channel on average, of 255. */
    private fun rowsApart(a: Bitmap, b: Bitmap, y: Int, z: Int = y): Double {
        val (p, q) = listOf(a to y, b to z).map { (of, at) -> IntArray(of.width).also { of.getPixels(it, 0, of.width, 0, at, of.width, 1) } }
        return p.indices.sumOf { i -> listOf(16, 8, 0).sumOf { abs((p[i] shr it and 0xFF) - (q[i] shr it and 0xFF)) } } / (3.0 * p.size)
    }

    @Test fun aSmallPictureIsReadAtOneToTwoTimesItsSizeInFullColor() {
        val portrait = bytes(sky(512, 512), Bitmap.CompressFormat.JPEG)
        fun at(w: Int, h: Int = w) = ImageBody.decodeBytes(portrait, box = PictureBox(w, h, fills = true, most = 720, small = true))!!
        for ((side, read) in listOf(40 to 64, 64 to 64, 65 to 128, 72 to 128, 128 to 128, 129 to 256, 300 to 512, 700 to 512)) {
            val got = at(side)
            assertEquals("drawn at $side", read, got.width)
            assertEquals(Bitmap.Config.ARGB_8888, got.config)
        }
        // Covering a square, a wide one's short side counts.
        val wide = bytes(sky(1600, 400), Bitmap.CompressFormat.PNG)
        assertEquals(400 to 100, ImageBody.decodeBytes(wide, box = PictureBox(72, 72, fills = true, most = 720, small = true))!!.let { it.width to it.height })
    }
}
