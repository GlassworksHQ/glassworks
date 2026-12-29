/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import dev.glassworks.testing.RepoFiles
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Real Inter on Android 8–9 (API 26–28) via [android.graphics.Typeface.Builder] (#2664):
 * safe temp+rename copy, app-update invalidation, damaged-file recovery, fallback on I/O errors,
 * no whole-font memory buffer retained, CJK/emoji system fallback, and API 29+ unchanged.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class InterAndroid8Test {

    @get:Rule val tmp = TemporaryFolder()

    private val app get() = RuntimeEnvironment.getApplication()
    private val interBytes by lazy { RepoFiles.file("core/src/main/res/font/inter.ttf").readBytes() }

    private fun clearInMemoryCaches() {
        for (name in listOf("cache", "byWeightAndSize")) {
            val f = Inter::class.java.getDeclaredField(name).apply { isAccessible = true }
            (f.get(Inter) as MutableMap<*, *>).clear()
        }
        Inter::class.java.getDeclaredField("cachedFile").apply { isAccessible = true }.set(Inter, null)
        Inter::class.java.getDeclaredField("failed").apply { isAccessible = true }.setBoolean(Inter, false)
    }

    private fun heldBuffer(): Any? =
        Inter::class.java.getDeclaredField("data").apply { isAccessible = true }.get(Inter)

    @Before fun setUp() {
        Inter.resetForTest()
    }

    @After fun tearDown() {
        Inter.resetForTest()
    }

    @Test
    @Config(sdk = [26, 27, 28])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun copiesOnceReusesAcrossColdStartAndKeepsNoBufferInMemory() {
        val dir = File(tmp.root, "fonts")
        var reads = 0
        Inter.fontDir = { dir }
        Inter.appStamp = { "v1" }
        Inter.load = { reads++; interBytes }

        val thin = Inter.typeface(app, 200, 46f, opticalSize = 14)
        val regular = Inter.typeface(app, Inter.REGULAR, 16f)
        val medium = Inter.typeface(app, Inter.MEDIUM, 16f)
        val bold = Inter.typeface(app, Inter.BOLD, 24f)

        assertNotNull(thin); assertNotNull(regular); assertNotNull(medium); assertNotNull(bold)
        assertEquals("copied once across all variants", 1, reads)
        assertNull("no whole-font ByteBuffer held on API ${Build.VERSION.SDK_INT}", heldBuffer())
        assertTrue("copy duration recorded", Inter.lastCopyNs > 0L)
        System.err.println("INTER_COPY_MS sdk=${Build.VERSION.SDK_INT} ms=${"%.2f".format(Inter.lastCopyNs / 1_000_000.0)}")

        val fontFile = File(dir, "inter.ttf")
        val stampFile = File(dir, "inter.stamp")
        assertTrue("inter.ttf written", fontFile.isFile && fontFile.length() == interBytes.size.toLong())
        assertTrue("inter.stamp written", stampFile.isFile)
        assertTrue("no leftover temp files", dir.listFiles().orEmpty().none { ".tmp." in it.name })

        // Verify variable weight actually renders differently (real Inter, not collapsed fallback).
        val pThin = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = thin; textSize = 69f }
        val pBold = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = bold; textSize = 69f }
        assertTrue(
            "bold should be wider than thin: thin=${pThin.measureText("Glassworks")} bold=${pBold.measureText("Glassworks")}",
            pBold.measureText("Glassworks") > pThin.measureText("Glassworks") + 5f,
        )

        // Simulated cold start: in-memory caches cleared, disk file intact -> reused without re-reading resource.
        clearInMemoryCaches()
        val again = Inter.typeface(app, 200, 46f, opticalSize = 14)
        assertNotNull(again)
        assertEquals("valid disk copy reused on next cold start", 1, reads)
    }

    @Test
    @Config(sdk = [27])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun appUpdateRewritesCachedFontFile() {
        val dir = File(tmp.root, "fonts")
        var reads = 0
        var stamp = "100:1000:876576:1000"
        Inter.fontDir = { dir }
        Inter.appStamp = { stamp }
        Inter.load = { reads++; interBytes }

        Inter.typeface(app, 200, 46f, opticalSize = 14)
        assertEquals(1, reads)
        assertTrue(File(dir, "inter.stamp").readLines().first().startsWith("100:1000:876576:1000"))

        clearInMemoryCaches()
        stamp = "101:2000:880000:2000"
        Inter.typeface(app, 200, 46f, opticalSize = 14)
        assertEquals("app update must rewrite cached font", 2, reads)
        assertTrue(File(dir, "inter.stamp").readLines().first().startsWith("101:2000:880000:2000"))
        assertTrue("no leftover temp files", dir.listFiles().orEmpty().none { ".tmp." in it.name })
    }

    @Test
    @Config(sdk = [27])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun missingShortOrDamagedFontFileIsRewritten() {
        val dir = File(tmp.root, "fonts")
        var reads = 0
        Inter.fontDir = { dir }
        Inter.appStamp = { "v1" }
        Inter.load = { reads++; interBytes }

        Inter.typeface(app, 200, 46f, opticalSize = 14)
        assertEquals(1, reads)
        val fontFile = File(dir, "inter.ttf")
        val stampFile = File(dir, "inter.stamp")

        // 1. Short / truncated file.
        RandomAccessFile(fontFile, "rw").use { it.setLength(128) }
        clearInMemoryCaches()
        Inter.typeface(app, 200, 46f, opticalSize = 14)
        assertEquals("truncated file rewritten", 2, reads)
        assertEquals(interBytes.size.toLong(), fontFile.length())

        // 2. Damaged content with identical file length (caught by CRC32).
        RandomAccessFile(fontFile, "rw").use {
            it.seek(4096)
            val b = it.read()
            it.seek(4096)
            it.write(b xor 0xFF)
        }
        clearInMemoryCaches()
        Inter.typeface(app, 200, 46f, opticalSize = 14)
        assertEquals("bit-flipped file rewritten", 3, reads)

        // 3. Corrupted SFNT magic.
        RandomAccessFile(fontFile, "rw").use {
            it.seek(0)
            it.write("JUNK".toByteArray())
        }
        clearInMemoryCaches()
        Inter.typeface(app, 200, 46f, opticalSize = 14)
        assertEquals("bad header rewritten", 4, reads)

        // 4. Missing font file while stamp exists.
        assertTrue(fontFile.delete())
        clearInMemoryCaches()
        Inter.typeface(app, 200, 46f, opticalSize = 14)
        assertEquals("missing file rewritten", 5, reads)
        assertTrue(fontFile.isFile)

        // 5. Damaged stamp file.
        stampFile.writeText("corrupt")
        clearInMemoryCaches()
        Inter.typeface(app, 200, 46f, opticalSize = 14)
        assertEquals("bad stamp rewritten", 6, reads)
    }

    @Test
    @Config(sdk = [27])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun unwritableDirNoSpaceOrBadPayloadFallsBackWithoutCrash() {
        // 1. Unwritable directory (parent path is a regular file, mkdirs fails).
        val blocker = tmp.newFile("not-a-dir")
        Inter.fontDir = { File(blocker, "fonts") }
        Inter.load = { interBytes }
        assertNotNull(Inter.typeface(app, 200, 46f, opticalSize = 14))
        assertNotNull(Inter.typeface(app, Inter.BOLD, 20f))

        // 2. I/O error (e.g. ENOSPC) while copying: fallback cleanly, leave no temp files.
        Inter.resetForTest()
        val dir = File(tmp.root, "enospc")
        Inter.fontDir = { dir }
        Inter.load = { throw IOException("No space left on device") }
        assertNotNull(Inter.typeface(app, Inter.REGULAR, 16f))
        assertTrue("no orphan temp files after ENOSPC", dir.listFiles().orEmpty().none { ".tmp." in it.name })
        assertFalse("inter.ttf not left behind", File(dir, "inter.ttf").exists())

        // 3. Corrupt font bytes: Typeface.Builder returns null and Inter falls back to sans-serif cleanly.
        Inter.resetForTest()
        val badDir = File(tmp.root, "bad-font")
        Inter.fontDir = { badDir }
        Inter.load = { ByteArray(64) { 0x42 } }
        assertNotNull(Inter.typeface(app, Inter.MEDIUM, 16f))
        assertTrue("no orphan temp files", badDir.listFiles().orEmpty().none { ".tmp." in it.name })
        assertTrue("marked failed after parse failure", Inter::class.java.getDeclaredField("failed").apply { isAccessible = true }.getBoolean(Inter))
    }

    @Test
    @Config(sdk = [27])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun chineseAndEmojiRenderViaSystemFallbackOnApi27() {
        val dir = File(tmp.root, "fonts-fallback")
        Inter.fontDir = { dir }
        Inter.load = { interBytes }
        val tf = Inter.typeface(app, Inter.REGULAR, 24f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = tf
            textSize = 36f
            color = Color.WHITE
        }
        // Inter has Latin; Chinese and emoji are not in Inter and must fall back cleanly without crashing or zero width.
        for (sample in listOf("Glassworks", "客厅灯光", "🏠")) {
            val w = paint.measureText(sample)
            assertTrue("positive advance for '$sample': $w", w > 0f)
            val bmp = Bitmap.createBitmap(200, 80, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.BLACK)
            c.drawText(sample, 10f, 55f, paint)
            var lit = 0
            for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
                if (Color.red(bmp.getPixel(x, y)) > 16 || Color.green(bmp.getPixel(x, y)) > 16 || Color.blue(bmp.getPixel(x, y)) > 16) lit++
            }
            System.err.println("FALLBACK_GLYPH sample='$sample' width=${"%.1f".format(w)} litPx=$lit hasGlyph=${paint.hasGlyph(sample)}")
            assertTrue("rendered pixels for '$sample' (lit=$lit)", lit > 0)
        }
    }

    @Test
    @Config(sdk = [29, 34])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun api29AndUpStaysOnFontBuilderWithoutTouchingDisk() {
        val dir = File(tmp.root, "fonts-api29")
        Inter.fontDir = { dir }
        Inter.load = { interBytes }

        val tf = Inter.typeface(app, 200, 46f, opticalSize = 14)
        assertNotNull(tf)
        assertFalse("API ${Build.VERSION.SDK_INT} must not copy font to disk", File(dir, "inter.ttf").exists())
        assertNotNull("API ${Build.VERSION.SDK_INT} keeps shared ByteBuffer", heldBuffer())
    }

    @Test
    @Config(sdk = [25])
    fun belowApi26KeepsFallbackWithoutTouchingDisk() {
        val dir = File(tmp.root, "fonts-api25")
        Inter.fontDir = { dir }
        Inter.load = { interBytes }

        assertNotNull(Inter.typeface(app, 200, 46f, opticalSize = 14))
        assertFalse("API 25 must not copy font to disk", File(dir, "inter.ttf").exists())
        assertNull("API 25 keeps no ByteBuffer", heldBuffer())
    }
}
