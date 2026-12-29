/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import dev.glassworks.testing.RepoFiles
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.abs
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
import org.robolectric.shadows.ShadowLog

/**
 * Real Inter on Android 8–9 (API 26–28) via [android.graphics.Typeface.Builder] (#2664):
 * safe temp+rename copy, stale-temp cleanup, app-update invalidation, damaged-file recovery,
 * 60 s storage-error backoff + recovery, permanent fallback only on parse rejection,
 * OpeningTime marks on both copy and reuse, no whole-font memory buffer retained,
 * non-tofu CJK/emoji system fallback, and API 29+ unchanged.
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
        Inter::class.java.getDeclaredField("retryAfterMs").apply { isAccessible = true }.setLong(Inter, Long.MIN_VALUE)
        Inter::class.java.getDeclaredField("openingMarked").apply { isAccessible = true }.setBoolean(Inter, false)
    }

    private fun heldBuffer(): Any? =
        Inter::class.java.getDeclaredField("data").apply { isAccessible = true }.get(Inter)

    private fun openMarks(): List<String> = ShadowLog.getLogsForTag("Glassworks.Open")
        .map { it.msg.substringBefore(' ') }

    @Before fun setUp() {
        Inter.resetForTest()
        ShadowLog.clear()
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

        ShadowLog.clear()
        val thin = Inter.typeface(app, 200, 46f, opticalSize = 14)
        val regular = Inter.typeface(app, Inter.REGULAR, 16f)
        val medium = Inter.typeface(app, Inter.MEDIUM, 16f)
        val bold = Inter.typeface(app, Inter.BOLD, 24f)

        assertNotNull(thin); assertNotNull(regular); assertNotNull(medium); assertNotNull(bold)
        assertEquals("copied once across all variants", 1, reads)
        assertNull("no whole-font ByteBuffer held on API ${Build.VERSION.SDK_INT}", heldBuffer())
        assertTrue("copy duration recorded", Inter.lastCopyNs > 0L)
        assertEquals("OpeningTime marked once on copy start", listOf("font", "fontReady"), openMarks())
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

        // Simulated cold start: in-memory caches cleared, disk file intact -> CRC32 reuse path runs and marks OpeningTime once.
        clearInMemoryCaches()
        ShadowLog.clear()
        val again = Inter.typeface(app, 200, 46f, opticalSize = 14)
        val again2 = Inter.typeface(app, Inter.BOLD, 24f)
        assertNotNull(again); assertNotNull(again2)
        assertEquals("valid disk copy reused on next cold start", 1, reads)
        assertTrue("reuse CRC32 duration recorded", Inter.lastReuseNs > 0L)
        assertEquals("OpeningTime marked once on reuse start", listOf("font", "fontReady"), openMarks())
        System.err.println("INTER_REUSE_MS sdk=${Build.VERSION.SDK_INT} ms=${"%.2f".format(Inter.lastReuseNs / 1_000_000.0)}")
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

        // 3. Corrupted header bytes (caught by CRC32).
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
    fun storageErrorBacksOffFor60SecondsThenRecoversToInter() {
        val dir = File(tmp.root, "enospc-recover")
        var clock = 10_000L
        var diskFull = true
        var attempts = 0
        Inter.fontDir = { dir }
        Inter.elapsedMs = { clock }
        Inter.load = {
            attempts++
            if (diskFull) throw IOException("No space left on device")
            interBytes
        }

        val sansLight = Typeface.create("sans-serif-light", Typeface.NORMAL)
        val sansLightW = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = sansLight; textSize = 69f }.measureText("Glassworks")

        // First call hits ENOSPC: returns sans-serif fallback, does not cache, does not poison process.
        val first = Inter.typeface(app, 200, 46f, opticalSize = 14)
        assertEquals(1, attempts)
        assertEquals(sansLightW, Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = first; textSize = 69f }.measureText("Glassworks"), 0.5f)
        assertFalse("storage error must not set permanent failed flag", Inter::class.java.getDeclaredField("failed").apply { isAccessible = true }.getBoolean(Inter))
        assertTrue("no orphan temp files after ENOSPC", dir.listFiles().orEmpty().none { ".tmp." in it.name })
        assertFalse("inter.ttf not left behind", File(dir, "inter.ttf").exists())

        // Within 60 s: repeated calls across weights make zero additional copy attempts.
        clock += 59_999L
        assertNotNull(Inter.typeface(app, 200, 46f, opticalSize = 14))
        assertNotNull(Inter.typeface(app, Inter.BOLD, 24f))
        assertEquals("no retry within 60 s backoff window", 1, attempts)

        // After 60 s, space is available again: retries once and loads real Inter.
        diskFull = false
        clock += 1L
        val recoveredThin = Inter.typeface(app, 200, 46f, opticalSize = 14)
        val recoveredBold = Inter.typeface(app, Inter.BOLD, 24f)
        assertEquals("retried once after 60 s", 2, attempts)
        val thinW = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = recoveredThin; textSize = 69f }.measureText("Glassworks")
        val boldW = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = recoveredBold; textSize = 69f }.measureText("Glassworks")
        assertTrue("recovered real Inter differs from sans-serif-light (thin=$thinW sans=$sansLightW)", abs(thinW - sansLightW) > 3f)
        assertTrue("recovered Inter bold wider than thin (thin=$thinW bold=$boldW)", boldW > thinW + 5f)
        assertTrue("inter.ttf installed after recovery", File(dir, "inter.ttf").isFile)
    }

    @Test
    @Config(sdk = [27])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun unwritableDirAndCorruptFontPayloadFallBackWithoutCrash() {
        // 1. Unwritable directory (parent path is a regular file, mkdirs fails): transient fallback, no crash.
        val blocker = tmp.newFile("not-a-dir")
        Inter.fontDir = { File(blocker, "fonts") }
        Inter.load = { interBytes }
        assertNotNull(Inter.typeface(app, 200, 46f, opticalSize = 14))
        assertNotNull(Inter.typeface(app, Inter.BOLD, 20f))
        assertFalse("unwritable dir is transient, not permanent", Inter::class.java.getDeclaredField("failed").apply { isAccessible = true }.getBoolean(Inter))

        // 2. Fresh copy rejected by Typeface.Builder (corrupt font bytes): permanent fallback without crash.
        Inter.resetForTest()
        val badDir = File(tmp.root, "bad-font")
        Inter.fontDir = { badDir }
        Inter.load = { ByteArray(64) { 0x42 } }
        assertNotNull(Inter.typeface(app, Inter.MEDIUM, 16f))
        assertTrue("no orphan temp files", badDir.listFiles().orEmpty().none { ".tmp." in it.name })
        assertTrue("marked failed after fresh parse rejection", Inter::class.java.getDeclaredField("failed").apply { isAccessible = true }.getBoolean(Inter))
    }

    @Test
    @Config(sdk = [27])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun staleTempFilesOlderThanTenMinutesAreDeletedBeforeCopy() {
        val dir = File(tmp.root, "stale-temps").apply { mkdirs() }
        val now = 2_000_000_000L
        val oldFontTmp = File(dir, "inter.ttf.tmp.123.1").apply { writeText("old"); setLastModified(now - 11 * 60_000L) }
        val oldStampTmp = File(dir, "inter.stamp.tmp.123.1").apply { writeText("old"); setLastModified(now - 11 * 60_000L) }
        val recentFontTmp = File(dir, "inter.ttf.tmp.456.2").apply { writeText("new"); setLastModified(now - 2 * 60_000L) }
        val unrelated = File(dir, "other.txt").apply { writeText("keep"); setLastModified(now - 30 * 60_000L) }

        Inter.fontDir = { dir }
        Inter.nowMs = { now }
        Inter.load = { interBytes }

        assertNotNull(Inter.typeface(app, Inter.REGULAR, 16f))
        assertFalse("stale inter.ttf.tmp.* deleted", oldFontTmp.exists())
        assertFalse("stale inter.stamp.tmp.* deleted", oldStampTmp.exists())
        assertTrue("recent temp file preserved", recentFontTmp.exists())
        assertTrue("unrelated file preserved", unrelated.exists())
    }

    @Test
    @Config(sdk = [27])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun chineseAndEmojiRenderViaSystemFallbackNotTofuOnApi27() {
        val dir = File(tmp.root, "fonts-fallback")
        Inter.fontDir = { dir }
        Inter.load = { interBytes }
        val interTf = Inter.typeface(app, Inter.REGULAR, 24f)
        val sansTf = Typeface.create("sans-serif", Typeface.NORMAL)

        fun render(tf: Typeface, text: String): Pair<Float, Bitmap> {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = tf
                textSize = 36f
                color = Color.WHITE
            }
            val w = paint.measureText(text)
            val bmp = Bitmap.createBitmap(260, 80, Bitmap.Config.ARGB_8888)
            Canvas(bmp).apply { drawColor(Color.BLACK); drawText(text, 10f, 55f, paint) }
            return w to bmp
        }

        fun lit(b: Bitmap): Int {
            var n = 0
            for (y in 0 until b.height) for (x in 0 until b.width) {
                val p = b.getPixel(x, y)
                if (Color.red(p) > 16 || Color.green(p) > 16 || Color.blue(p) > 16) n++
            }
            return n
        }

        fun diffPixels(a: Bitmap, b: Bitmap): Int {
            var n = 0
            for (y in 0 until a.height) for (x in 0 until a.width) {
                val p = a.getPixel(x, y); val q = b.getPixel(x, y)
                if (maxOf(abs(Color.red(p) - Color.red(q)), abs(Color.green(p) - Color.green(q)), abs(Color.blue(p) - Color.blue(q))) > 16) n++
            }
            return n
        }

        // Latin renders in Inter itself (differs from sans-serif).
        val (latinInterW, latinInterBmp) = render(interTf, "Glassworks")
        val (latinSansW, latinSansBmp) = render(sansTf, "Glassworks")
        assertTrue("Latin renders in Inter, not sans-serif (diff=${diffPixels(latinInterBmp, latinSansBmp)})", diffPixels(latinInterBmp, latinSansBmp) > 100)
        assertTrue("Latin has positive width $latinInterW vs $latinSansW", latinInterW > 0f)

        // Chinese and emoji are not in Inter: must match plain sans-serif system fallback and differ from U+10FFFF tofu.
        for (sample in listOf("客厅灯光", "🏠")) {
            val (iw, ib) = render(interTf, sample)
            val (sw, sb) = render(sansTf, sample)
            val tofu = "\uDBFF\uDFFF".repeat(sample.codePointCount(0, sample.length))
            val (tw, tb) = render(interTf, tofu)
            val iLit = lit(ib); val sLit = lit(sb); val tLit = lit(tb)
            val vsSans = diffPixels(ib, sb)
            val vsTofu = diffPixels(ib, tb)
            System.err.println(
                "FALLBACK_GLYPH sample='$sample' inter=(w=${"%.1f".format(iw)},lit=$iLit) " +
                    "sans=(w=${"%.1f".format(sw)},lit=$sLit) tofu=(w=${"%.1f".format(tw)},lit=$tLit) " +
                    "diffVsSans=$vsSans diffVsTofu=$vsTofu",
            )
            assertTrue("positive width and ink for '$sample'", iw > 0f && iLit > 0)
            assertEquals("'$sample' width matches sans-serif fallback", sw, iw, 1f)
            assertEquals("'$sample' ink matches sans-serif fallback", sLit.toDouble(), iLit.toDouble(), (sLit * 0.05).coerceAtLeast(10.0))
            assertTrue("'$sample' pixels match sans-serif fallback (diff=$vsSans)", vsSans <= 20)
            assertTrue("'$sample' is not tofu boxes (diffVsTofu=$vsTofu)", vsTofu > 100)
        }
    }

    @Test
    @Config(sdk = [29, 34])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun api29AndUpStaysOnFontBuilderWithoutTouchingDisk() {
        val dir = File(tmp.root, "fonts-api29")
        Inter.fontDir = { dir }
        Inter.load = { interBytes }

        ShadowLog.clear()
        val tf = Inter.typeface(app, 200, 46f, opticalSize = 14)
        assertNotNull(tf)
        assertFalse("API ${Build.VERSION.SDK_INT} must not copy font to disk", File(dir, "inter.ttf").exists())
        assertNotNull("API ${Build.VERSION.SDK_INT} keeps shared ByteBuffer", heldBuffer())
        assertEquals("API ${Build.VERSION.SDK_INT} keeps OpeningTime marks unchanged", listOf("font", "fontReady"), openMarks())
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
