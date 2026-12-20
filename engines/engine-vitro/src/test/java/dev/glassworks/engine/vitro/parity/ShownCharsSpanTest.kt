/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import dev.glassworks.engine.vitro.device.ShownChars
import dev.glassworks.engine.vitro.ui.ExactTextClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * #3124 review: [ShownChars.span] measures a surrogate pair (an emoji) as one char, on a right-to-left line and at a
 * wrapped line's end, where measuring each half alone could put one at a caret with no width.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShownCharsSpanTest {
    private val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { textSize = 30f }

    private fun layout(text: String, width: Int): Layout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width).setIncludePad(false).build()

    private fun assertWhole(layout: Layout, line: Int, at: Int) {
        val text = layout.text
        assertEquals(2, ShownChars.Graphemes(text).units(at, layout.getLineEnd(line)))
        val (l, r) = ShownChars.span(layout, line, at, 0f, 0f, null, bidi = true, count = 2)
        val w = Layout.getDesiredWidth(text, at, at + 2, paint)
        assertTrue("a pair has its glyph's width ($l to $r, $w)", w > 0f && abs((r - l) - w) < 1f)
    }

    @Test
    fun aClipReadsTheWholeGraphemeAtItsMiddle() {
        val flag = "\uD83C\uDDE8\uD83C\uDDE6"
        val coder = "\uD83D\uDC69\u200D\uD83D\uDCBB"
        for (cluster in listOf(flag, coder, "\uD83D\uDC4D\uD83C\uDFFD", "\u2764\uFE0F", "e\u0301")) {
            val text = "A$cluster!"
            val count = ShownChars.Graphemes(text).units(1, text.length)
            assertEquals(cluster, cluster.length, count)
            val exact = object : ExactTextClip {
                override val textShiftPx = 0f
                override val clipRightPx = 20f
                override fun drawnSpan(offset: Int) = if (offset == 2) 10f to 30f else 10f to 10f
            }
            val (l, r) = ShownChars.span(layout(text, 500), 0, 1, 0f, 0f, exact, count = count)
            assertEquals(cluster, 10f to 30f, l to r)
            val edge = ShownChars.Edges(0, 20, exact.clipRightPx)
            assertTrue(edge.shows(l, r))
            assertFalse(edge.sure(l, r))
            assertTrue(edge.may(l, r))
            assertFalse(ShownChars.Edges(0, 19, 19f).may(l, r))
        }
    }

    /**
     * The API 29 image's ICU 63: a grapheme is a char and the marks (and joiners) after it, so it breaks a conjunct
     * after its virama, and before a mark its Unicode 11 doesn't know (Telugu's nukta). This test's Robolectric ICU
     * already joins a conjunct as Unicode 15.1 does, so it stands in for the device's.
     */
    private fun icu63(text: String): (Int) -> Int = { from ->
        var i = from + Character.charCount(text.codePointAt(from))
        while (i < text.length && (text[i] == '\u200D' || text[i] == '\u200C' || Character.getType(text[i]).let {
                it == Character.NON_SPACING_MARK.toInt() || it == Character.COMBINING_SPACING_MARK.toInt()
            })) i++
        i
    }

    private fun units(text: String, offset: Int, end: Int, icu: Boolean = false) =
        (if (icu) ShownChars.Graphemes(text) else ShownChars.Graphemes(text, icu63(text))).units(offset, end)

    /**
     * A conjunct (consonant, virama, consonant) is one grapheme, as the web's Intl.Segmenter reads it (Unicode 15.1),
     * though the API 29 image's ICU 63 breaks after the virama (#3157). API 34's ICU 72 joins it, as CLDR's rule does.
     */
    @Test
    fun aConjunctIsOneGraphemeAsOnTheWeb() {
        for (icu in listOf(false, true)) {
            val on = if (icu) "this ICU" else "ICU 63"
            assertEquals("क्ष on $on", 3, units("क्ष", 0, 3, icu))
            // कक्षा: क, then क्षा, its vowel sign included.
            assertEquals("कक्षा on $on", 4, units("कक्षा", 1, 5, icu))
            // A nukta between the consonant and its virama: क़्ष.
            assertEquals("nukta on $on", 4, units("क\u093C\u094Dष", 0, 4, icu))
            assertEquals("ক্ষ on $on", 3, units("ক্ষ", 0, 3, icu))
            // A joiner after the virama keeps it a conjunct.
            assertEquals("ZWJ on $on", 4, units("क्\u200Dष", 0, 4, icu))
            // Telugu's nukta, which ICU 63 doesn't know: క఼్ష.
            assertEquals("Telugu nukta on $on", 4, units("క\u0C3C\u0C4Dష", 0, 4, icu))
            // A combining accent (InCB=Extend) between: क्́ष.
            assertEquals("accent on $on", 4, units("क्\u0301ष", 0, 4, icu))
            // A supplementary character before or after the cluster is a grapheme of its own.
            assertEquals("emoji before on $on", 3, units("\uD83D\uDE00क्ष", 2, 5, icu))
            assertEquals("emoji after on $on", 3, units("क्ष\uD83D\uDE00", 0, 5, icu))
            // Never through a run's end, the clip's ellipsis or the next line.
            assertEquals("end on $on", 2, units("क्ष", 0, 2, icu))
        }
    }

    /**
     * Where Unicode 15.1 joins nothing, neither does the device: Tamil's virama, a virama before a space or a
     * non-joiner, one that ends the text, and two consonants with no virama between them (#3157).
     */
    @Test
    fun aViramaThatJoinsNothingOnTheWebJoinsNothingHere() {
        for (icu in listOf(false, true)) {
            assertEquals("कष", 1, units("कष", 0, 2, icu))
            assertEquals("க்ஷ", 2, units("க்ஷ", 0, 3, icu))
            assertEquals("space", 2, units("क् ष", 0, 4, icu))
            // A non-joiner after the virama asks for no conjunct: क्‌ then ष.
            assertEquals("ZWNJ", 3, units("क्\u200Cष", 0, 4, icu))
            // A vowel sign isn't InCB=Extend, though a non-spacing mark: कु्ष is कु् then ष.
            assertEquals("vowel sign", 3, units("कु्ष", 0, 4, icu))
            // A supplementary character after the virama ends the cluster: क्😀ष.
            assertEquals("emoji between", 2, units("क्\uD83D\uDE00ष", 0, 5, icu))
            // A virama that ends the text: कक् is क then क्.
            assertEquals("trailing virama", 2, units("कक्", 1, 3, icu))
        }
    }

    @Test
    fun aPairOnARightToLeftLineIsMeasuredWhole() {
        val text = "אבג \uD83D\uDCA1 דהו"
        assertWhole(layout(text, 2000), 0, text.indexOf('\uD83D'))
    }

    @Test
    fun aPairEndingAWrappedRightToLeftLineIsMeasuredWhole() {
        val text = "אבג\uD83D\uDCA1דהוזחט"
        val first = Layout.getDesiredWidth(text, 0, 5, paint)
        val l = layout(text, kotlin.math.ceil(first).toInt() + 1)
        assertTrue("wrapped after the emoji", l.lineCount > 1 && l.getLineEnd(0) == 5)
        assertWhole(l, 0, 3)
    }
}
