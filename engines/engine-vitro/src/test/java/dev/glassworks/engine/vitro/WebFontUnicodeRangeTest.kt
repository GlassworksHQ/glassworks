/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Paint
import android.graphics.Typeface
import dev.glassworks.engine.vitro.fonts.WebFonts
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.testing.RepoFiles
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** CSS `unicode-range` restricts each `@font-face` even when the font file contains extra glyphs (#2628). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WebFontUnicodeRangeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val fonts = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/fixtures/fonts")
    private val interFile = File(RepoFiles.root, "core/src/main/res/font/inter.ttf")
    private val pacificoFile = File(fonts, "pacifico.ttf")
    private val comicFile = File(fonts, "comic-neue-400.ttf")
    private val base = "http://homeassistant.local:8123"
    private val served = HashMap<String, ByteArray>()
    private val fetched = ArrayList<String>()
    private val queued = ArrayList<Runnable>()
    private val posted = ArrayList<Runnable>()
    private lateinit var cache: File

    private val realFetcher = WebFonts.fetcher
    private val realExecutor = WebFonts.executor
    private val realCheckExecutor = WebFonts.checkExecutor
    private val realPost = WebFonts.postToMain

    @Before
    fun setUp() {
        cache = Files.createTempDirectory("vitro-fonts-ur").toFile()
        fetched.clear()
        WebFonts.reset()
        WebFonts.fetcher = WebFonts.Fetcher { url, max, _ ->
            fetched += url
            served[url]?.takeIf { it.size <= max }?.let { WebFonts.Fetched(it, url) }
        }
        WebFonts.executor = Executor { queued += it }
        WebFonts.checkExecutor = Executor { }
        WebFonts.postToMain = { posted += it }
        VitroFonts.family = VitroFonts.HA_DEFAULT
    }

    @After
    fun tearDown() {
        drain()
        WebFonts.reset()
        WebFonts.fetcher = realFetcher
        WebFonts.executor = realExecutor
        WebFonts.checkExecutor = realCheckExecutor
        WebFonts.postToMain = realPost
        VitroFonts.family = VitroFonts.HA_DEFAULT
        cache.deleteRecursively()
    }

    private fun drain() {
        var guard = 0
        while (queued.isNotEmpty() || posted.isNotEmpty()) {
            check(++guard < 200) { "font loader did not settle" }
            queued.toList().also { queued.clear() }.forEach { it.run() }
            posted.toList().also { posted.clear() }.forEach { it.run() }
        }
    }

    private fun configure(sheet: String) {
        served["$base/local/fonts.css"] = sheet.toByteArray()
        served["$base/local/inter.ttf"] = interFile.readBytes()
        served["$base/local/pacifico.ttf"] = pacificoFile.readBytes()
        served["$base/local/comic.ttf"] = comicFile.readBytes()
        WebFonts.configure(base, listOf(LovelaceResource("/local/fonts.css", "css")), cache)
    }

    private fun resolve(family: String, generic: String = "serif"): Typeface {
        VitroFonts.typeface(activity, 400, 40f, fontFamily = "$family, $generic")
        drain()
        return VitroFonts.typeface(activity, 400, 40f, fontFamily = "$family, $generic")
    }

    private fun width(tf: Typeface, text: String): Float =
        Paint().apply { typeface = tf; textSize = 40f }.measureText(text)

    private fun hasGlyph(tf: Typeface, text: String): Boolean =
        Paint().apply { typeface = tf; textSize = 40f }.hasGlyph(text)

    private fun inter400(): Typeface =
        Typeface.Builder(interFile).setFontVariationSettings("'wght' 400, 'opsz' 40").setWeight(400).build()!!

    @Test
    fun bothDeclarationOrdersKeepLatinFromFirstRangeAndGreekFromSecondRange() {
        val interBytes = interFile.readBytes()
        configure("""
            @font-face {font-family: LatinThenGreek;src:url(pacifico.ttf);font-weight:400;unicode-range:U+0000-00FF}
            @font-face {font-family: LatinThenGreek;src:url(inter.ttf);font-weight:400;unicode-range:U+0370-03FF}
            @font-face {font-family: GreekThenLatin;src:url(inter.ttf);font-weight:400;unicode-range:U+0370-03FF}
            @font-face {font-family: GreekThenLatin;src:url(pacifico.ttf);font-weight:400;unicode-range:U+0000-00FF}
        """.trimIndent())

        val pacifico = Typeface.createFromFile(pacificoFile)
        val inter = inter400()
        // Preconditions: both files contain Latin 'A', and inter also contains Greek 'Ω' and Cyrillic 'Ж'.
        assertTrue(hasGlyph(pacifico, "A"))
        assertTrue(hasGlyph(inter, "A"))
        assertTrue(hasGlyph(inter, "Ω"))
        assertTrue(hasGlyph(inter, "Ж"))
        assertNotEquals(width(pacifico, "A"), width(inter, "A"))
        assertNotEquals(width(inter, "Ω"), width(Typeface.SERIF, "Ω"))
        assertNotEquals(width(inter, "Ж"), width(Typeface.SERIF, "Ж"))

        val expectedA = width(pacifico, "A")
        val expectedOmega = width(inter, "Ω")
        for (family in listOf("LatinThenGreek", "GreekThenLatin")) {
            val tf = resolve(family, "ui-serif")
            assertEquals("$family 'A' must come from pacifico", expectedA, width(tf, "A"), 0f)
            assertEquals("$family 'Ω' must come from inter", expectedOmega, width(tf, "Ω"), 0f)
            assertEquals("$family 'AΩ' width", expectedA + expectedOmega, width(tf, "AΩ"), 0.5f)
            // Cyrillic 'Ж' (U+0416) is outside both ranges even though inter.ttf contains it.
            assertEquals("$family 'Ж' must fall back to serif", width(Typeface.SERIF, "Ж"), width(tf, "Ж"), 0f)
        }
        val monoTf = resolve("LatinThenGreek", "monospace")
        assertEquals(width(Typeface.MONOSPACE, "Ж"), width(monoTf, "Ж"), 0f)

        // Original cached font file on disk must be untouched.
        val cachedInter = File(cache, "vitro-fonts").listFiles()!!
            .firstOrNull { it.isFile && it.length() == interBytes.size.toLong() }
        assertTrue("expected cached inter.ttf file on disk", cachedInter != null)
        assertArrayEquals(interBytes, cachedInter!!.readBytes())
    }

    @Test
    fun overlappingRangesLetTheLastMatchingRuleWin() {
        configure("""
            @font-face {font-family: OverlapLast;src:url(comic.ttf);font-weight:400;unicode-range:U+0000-00FF}
            @font-face {font-family: OverlapLast;src:url(inter.ttf);font-weight:400;unicode-range:U+0041-004F}
            @font-face {font-family: FullLast;src:url(inter.ttf);font-weight:400;unicode-range:U+0041-004F}
            @font-face {font-family: FullLast;src:url(comic.ttf);font-weight:400;unicode-range:U+0000-00FF}
        """.trimIndent())
        val comic = Typeface.createFromFile(comicFile)
        val inter = inter400()
        assertNotEquals(width(comic, "A"), width(inter, "A"))
        assertNotEquals(width(comic, "Z"), width(inter, "Z"))

        val overlap = resolve("OverlapLast", "ui-serif")
        assertEquals("overlapping 'A' comes from last rule (inter)", width(inter, "A"), width(overlap, "A"), 0f)
        assertEquals("non-overlapping 'Z' falls through to comic", width(comic, "Z"), width(overlap, "Z"), 0f)
        assertEquals("outside 'Ω' falls back to serif", width(Typeface.SERIF, "Ω"), width(overlap, "Ω"), 0f)

        val fullLast = resolve("FullLast", "ui-serif")
        assertEquals("last full rule covers 'A'", width(comic, "A"), width(fullLast, "A"), 0f)
        assertEquals("last full rule covers 'Z'", width(comic, "Z"), width(fullLast, "Z"), 0f)
    }

    @Test
    fun singleRestrictedFaceDoesNotLeakExtraGlyphs() {
        configure("""
            @font-face {font-family: OnlyLatin;src:url(inter.ttf);font-weight:400;unicode-range:U+0000-00FF}
        """.trimIndent())
        val inter = inter400()
        val tf = resolve("OnlyLatin", "ui-serif")
        assertEquals(width(inter, "A"), width(tf, "A"), 0f)
        assertEquals(width(Typeface.SERIF, "Ω"), width(tf, "Ω"), 0f)
    }

    @Test
    fun unrestrictedFaceCoversEverythingAndMixesWithRestrictedOverride() {
        configure("""
            @font-face {font-family: Unrestricted;src:url(inter.ttf);font-weight:400}
            @font-face {font-family: Mixed;src:url(pacifico.ttf);font-weight:400}
            @font-face {font-family: Mixed;src:url(inter.ttf);font-weight:400;unicode-range:U+0370-03FF}
        """.trimIndent())
        val inter = inter400()
        val interNoOpsz = Typeface.Builder(interFile).setFontVariationSettings("'wght' 400").setWeight(400).build()!!
        val pacifico = Typeface.createFromFile(pacificoFile)

        val unrestricted = resolve("Unrestricted", "ui-serif")
        assertEquals(width(interNoOpsz, "A"), width(unrestricted, "A"), 0f)
        assertEquals(width(interNoOpsz, "Ω"), width(unrestricted, "Ω"), 0f)
        assertEquals(width(interNoOpsz, "Ж"), width(unrestricted, "Ж"), 0f)

        val mixed = resolve("Mixed", "ui-serif")
        assertEquals(width(pacifico, "A"), width(mixed, "A"), 0f)
        assertEquals(width(inter, "Ω"), width(mixed, "Ω"), 0f)
        assertEquals(width(Typeface.SERIF, "Ж"), width(mixed, "Ж"), 0f)
    }

    @Test
    fun disjointRangesOnSameFileKeepBothRulesAndDownloadOnce() {
        configure("""
            @font-face {font-family: SameFile;src:url(inter.ttf);font-weight:400;unicode-range:U+0041}
            @font-face {font-family: SameFile;src:url(comic.ttf);font-weight:400;unicode-range:U+0042}
            @font-face {font-family: SameFile;src:url(inter.ttf);font-weight:400;unicode-range:U+0370-03FF}
        """.trimIndent())
        val inter = inter400()
        val comic = Typeface.createFromFile(comicFile)
        val tf = resolve("SameFile", "ui-serif")
        assertEquals("'A' must still match earlier inter rule", width(inter, "A"), width(tf, "A"), 0f)
        assertEquals("'B' must match middle comic rule", width(comic, "B"), width(tf, "B"), 0f)
        assertEquals("'Ω' must match later inter rule", width(inter, "Ω"), width(tf, "Ω"), 0f)
        assertEquals("'Z' must fall back to serif", width(Typeface.SERIF, "Z"), width(tf, "Z"), 0f)
        assertEquals("inter.ttf must be downloaded only once", 1, fetched.count { it.endsWith("/inter.ttf") })
    }

    @Test
    fun unsupportedCollectionWithUnicodeRangeFailsSafeInsteadOfLeaking() {
        val realTtc = wrapAsTtc(pacificoFile.readBytes())
        configure("""
            @font-face {font-family: BadColl;src:url(bad.ttc);font-weight:400;unicode-range:U+0041}
            @font-face {font-family: MixedColl;src:url(bad.ttc);font-weight:400;unicode-range:U+0041}
            @font-face {font-family: MixedColl;src:url(inter.ttf);font-weight:400;unicode-range:U+0370-03FF}
        """.trimIndent())
        served["$base/local/bad.ttc"] = realTtc
        val pacifico = Typeface.createFromFile(pacificoFile)
        val inter = inter400()
        assertNotEquals(width(Typeface.SERIF, "A"), width(pacifico, "A"))

        val badTf = resolve("BadColl", "ui-serif")
        // Rejected collection must stay absent instead of falling through to load unrestricted.
        assertEquals(WebFonts.Lookup.Absent, WebFonts.lookup("BadColl", 400, false, "serif", 40f))
        assertEquals(width(Typeface.SERIF, "A"), width(badTf, "A"), 0f)

        val mixedTf = resolve("MixedColl", "ui-serif")
        assertEquals(width(Typeface.SERIF, "A"), width(mixedTf, "A"), 0f)
        assertEquals(width(inter, "Ω"), width(mixedTf, "Ω"), 0f)
    }

    /** Wraps a single SFNT as a valid TTC v1.0 collection so Android's Typeface.createFromFile accepts it. */
    private fun wrapAsTtc(sfnt: ByteArray): ByteArray {
        val shift = 16
        val out = ByteArray(shift + sfnt.size)
        val buf = java.nio.ByteBuffer.wrap(out).order(java.nio.ByteOrder.BIG_ENDIAN)
        buf.put('t'.code.toByte()); buf.put('t'.code.toByte()); buf.put('c'.code.toByte()); buf.put('f'.code.toByte())
        buf.putShort(1); buf.putShort(0); buf.putInt(1); buf.putInt(shift)
        sfnt.copyInto(out, shift)
        val numTables = buf.getShort(shift + 4).toInt() and 0xFFFF
        for (i in 0 until numTables) {
            val offPos = shift + 12 + i * 16 + 8
            buf.putInt(offPos, buf.getInt(offPos) + shift)
        }
        return out
    }
}
