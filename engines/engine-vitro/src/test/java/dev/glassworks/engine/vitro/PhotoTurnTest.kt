/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import dev.glassworks.engine.vitro.ui.ImageBody
import dev.glassworks.engine.vitro.ui.PhotoTurn
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/** A photo stored turned is shown as it was taken, as a browser shows it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoTurnTest {
    private val names = mapOf(Color.RED to "red", Color.GREEN to "green", Color.BLUE to "blue", Color.WHITE to "white")

    /** A [w] x [h] JPEG as the file has it: red, green over blue, white, top left first; with [exif] as its EXIF block. */
    private fun jpeg(w: Int = 160, h: Int = 80, exif: ByteArray? = null): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        listOf(Color.RED, Color.GREEN, Color.BLUE, Color.WHITE).forEachIndexed { i, color ->
            val (x, y) = i % 2 * w / 2f to i / 2 * h / 2f
            c.drawRect(x, y, x + w / 2f, y + h / 2f, Paint().apply { this.color = color })
        }
        val out = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
        if (exif == null) return out
        val size = exif.size + 2
        return out.copyOf(2) + byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (size shr 8).toByte(), size.toByte()) + exif + out.copyOfRange(2, out.size)
    }

    /** An EXIF block with the camera's name before the orientation, as phones write them. */
    private fun exif(orientation: Int, little: Boolean = false): ByteArray {
        fun u(v: Int, n: Int) = ByteArray(n) { (v shr 8 * (if (little) it else n - 1 - it)).toByte() }
        val entries = listOf(u(0x010F, 2) + u(2, 2) + u(4, 4) + "abc\u0000".toByteArray(), u(0x0112, 2) + u(3, 2) + u(1, 4) + u(orientation, 2) + u(0, 2))
        val tiff = (if (little) "II" else "MM").toByteArray() + u(42, 2) + u(8, 4) + u(entries.size, 2) + entries[0] + entries[1] + u(0, 4)
        return "Exif\u0000\u0000".toByteArray() + tiff
    }

    /** The color in each quarter, top left first. */
    private fun Bitmap.quarters(): List<String> = listOf(1 to 1, 3 to 1, 1 to 3, 3 to 3).map { (x, y) ->
        val p = getPixel(width * x / 4, height * y / 4)
        names.entries.minByOrNull { (c, _) -> listOf(16, 8, 0).sumOf { kotlin.math.abs((p shr it and 0xFF) - (c shr it and 0xFF)) } }!!.value
    }

    /** What a browser shows for each orientation (checked with Pillow's `exif_transpose`). */
    private val seen = mapOf(
        1 to "red green blue white", 2 to "green red white blue", 3 to "white blue green red", 4 to "blue white red green",
        5 to "red blue green white", 6 to "blue red white green", 7 to "white green blue red", 8 to "green white red blue",
    ).mapValues { it.value.split(' ') }

    @Test fun everyOrientationIsShownAsTaken() {
        for ((o, want) in seen) for (little in listOf(false, true)) {
            val natural = IntArray(2)
            val bmp = ImageBody.decodeBytes(jpeg(exif = exif(o, little)), naturalSizeOut = natural)!!
            val size = if (o >= 5) 80 to 160 else 160 to 80
            assertEquals("$o, little $little", want, bmp.quarters())
            assertEquals("$o: laid out by the size it's seen at", size, bmp.width to bmp.height)
            assertEquals("$o", size, natural[0] to natural[1])
            assertEquals("$o", size, VitroImageCache.naturalSize(bmp))
            assertEquals("$o: no more memory than an upright one", ImageBody.decodeBytes(jpeg(exif = exif(1, little)))!!.config, bmp.config)
        }
    }

    /** Decoded smaller (#4081), the long side counts before and after the turn. */
    @Test fun aTurnedPhotoIsDecodedAsSmallAsAnUprightOne() {
        val bmp = ImageBody.decodeBytes(jpeg(1600, 800, exif(6)), maxDim = 400)!!
        assertEquals(200 to 400, bmp.width to bmp.height)
        assertEquals("its own size stays the file's, turned", 800 to 1600, VitroImageCache.naturalSize(bmp))
        assertEquals(seen.getValue(6), bmp.quarters())
    }

    /** One too large to be held is read from a file ([ImageBody.decode]). */
    @Test fun aPhotoReadFromAFileIsTurnedToo() {
        val bytes = jpeg(exif = exif(3))
        val bmp = ImageBody.decode(bytes.inputStream(), bytes.size.toLong(), ApplicationProvider.getApplicationContext<Application>().cacheDir, max = 100, fullColor = false, reserve = 0)!!
        assertEquals(seen.getValue(3), bmp.quarters())
    }

    @Test fun aPhotoEmbeddedInMarkdownIsTurnedToo() {
        val e = VitroCardContext.decodeEmbeddedRaster("data:image/jpeg;base64," + Base64.encodeToString(jpeg(exif = exif(6)), Base64.NO_WRAP))!!
        assertEquals(80 to 160, e.width to e.height)
        assertEquals(seen.getValue(6), e.bitmap.quarters())
    }

    /** No memory for the turned copy: the photo as it's stored, laid out by the size it's stored at, rather than none. */
    @Test fun withoutMemoryForTheTurnThePhotoShowsAsStored() {
        PhotoTurn.copy = { _, _ -> throw OutOfMemoryError("test") }
        try {
            val natural = IntArray(2)
            val bmp = ImageBody.decodeBytes(jpeg(exif = exif(6)), naturalSizeOut = natural)!!
            assertEquals(seen.getValue(1), bmp.quarters())
            assertEquals(160 to 80, bmp.width to bmp.height)
            assertEquals(160 to 80, natural[0] to natural[1])
            assertEquals(160 to 80, VitroImageCache.naturalSize(bmp))
            val e = VitroCardContext.decodeEmbeddedRaster("data:image/jpeg;base64," + Base64.encodeToString(jpeg(exif = exif(6)), Base64.NO_WRAP))!!
            assertEquals(160 to 80, e.width to e.height)
            assertEquals(seen.getValue(1), e.bitmap.quarters())
        } finally {
            PhotoTurn.resetCopy()
        }
    }

    /** No EXIF, one that's cut short, points outside itself, or has no such orientation: the picture as it's stored. */
    @Test fun anUnreadableOrientationLeavesThePictureAsItIs() {
        val whole = exif(6)
        val far = whole.copyOf().also { it[6 + 4] = 0x7F }
        val cases = mapOf("none" to null, "short" to whole.copyOf(12), "far" to far, "0" to exif(0), "9" to exif(9), "not TIFF" to "Exif\u0000\u0000hello".toByteArray())
        for ((what, block) in cases) {
            val bmp = ImageBody.decodeBytes(jpeg(exif = block))
            assertNotNull(what, bmp)
            assertEquals(what, seen.getValue(1), bmp!!.quarters())
        }
    }
}
