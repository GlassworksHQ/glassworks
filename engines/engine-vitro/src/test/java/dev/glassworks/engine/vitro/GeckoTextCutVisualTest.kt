/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.ui.GeckoTextCut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The clusters Gecko keeps from a line's visual start before its "…" ([GeckoTextCut.visualPrefix]), on advances in app
 * units: every char 600 here, so the room says how many fit. #3045: a left-to-right line keeps from the left; a
 * right-to-left menu (More Info, `rtlEllipsis`) from the right, as it did.
 */
class GeckoTextCutVisualTest {
    private fun widths(text: String) = IntArray(text.length) { 600 }

    private fun cut(text: String, fit: Int, rtl: Boolean) = GeckoTextCut.visualPrefix(text, widths(text), fit * 600L, rtl)

    @Test
    fun aLeftToRightLineKeepsAHebrewNamesLastLetters() {
        // "מנורת המטבח" in a left-to-right line is drawn right to left: its last word on the left, which is what stays.
        assertEquals("\u200Fהמטבח", cut("מנורת המטבח", 5, rtl = false))
        assertEquals("\u200Fורת המטבח", cut("מנורת המטבח", 9, rtl = false))
    }

    @Test
    fun aRightToLeftLineKeepsAHebrewNamesFirstLetters() {
        assertEquals("מנורת", cut("מנורת המטבח", 5, rtl = true))
    }

    @Test
    fun aLeftToRightLineKeepsItsLatinStartAndAHebrewRunsVisualLeft() {
        // "Kitchen " first, then the Hebrew word's left end: its last letters, behind a mark that keeps them right to left.
        assertEquals("Kitchen \u200Fרה", cut("Kitchen מנורה", 10, rtl = false))
        assertEquals("Kitch", cut("Kitchen מנורה", 5, rtl = false))
    }

    @Test
    fun aRightToLeftMenuKeepsAnEnglishRunsEndAsItDid() {
        // The right-to-left menu's case: the English run's suffix, behind a left-to-right mark.
        assertEquals("\u200eurbo 2", cut("Turbo 2", 6, rtl = true))
    }

    @Test
    fun nothingWithInkFitsGivesNothing() {
        assertEquals("", cut("מנורת המטבח", 0, rtl = false))
        assertEquals("", cut("  מנורה", 2, rtl = false))
    }

    /**
     * #3035 review: whether a "…" shows is the visual start's call. In "מנורת" the last letter, on the visual left, is
     * 3000 app units wide and the others 600. With room for 1000 the logical first letter would fit, but no cluster fits
     * from the left: Gecko clips the line bare, with no "…".
     */
    @Test
    fun noClusterFittingFromTheVisualLeftClipsBare() {
        val text = "מנורת"
        val widths = intArrayOf(600, 600, 600, 600, 3000)
        assertEquals(GeckoTextCut.CLIP to null, GeckoTextCut.ltrCut(text, widths, 1000, 1, GeckoTextCut.CLIP))
        // After inline content (an icon) the "…" stays: the keep the caller made for that case.
        assertEquals(0 to null, GeckoTextCut.ltrCut(text, widths, 1000, 1, 0))
        // Room for the wide last letter and one more: those two, from the left.
        assertEquals(0 to "\u200Fרת", GeckoTextCut.ltrCut(text, widths, 4000, 3, GeckoTextCut.CLIP))
        // A line that fits whole stays whole.
        assertEquals(GeckoTextCut.WHOLE to null, GeckoTextCut.ltrCut(text, widths, 10_000, GeckoTextCut.WHOLE, GeckoTextCut.CLIP))
    }

    /**
     * #3035 review: a zero-width format character (a direction mark, a zero-width space) that leads the text fits in any
     * room but shows nothing. It's no cluster with ink: when no letter fits, the line is clipped bare.
     */
    @Test
    fun aLeadingFormatCharacterIsNoInk() {
        for (lead in listOf('\u200E', '\u200B')) {
            assertEquals("U+${lead.code.toString(16)}", GeckoTextCut.CLIP to null, GeckoTextCut.ltrCut("${lead}אב", intArrayOf(0, 600, 600), 100, 0, GeckoTextCut.CLIP))
        }
    }

    /** #3035 review: a right-to-left letter outside the BMP (Adlam U+1E900, a surrogate pair) counts too. */
    @Test
    fun aRightToLeftLetterOutsideTheBmpIsRightToLeft() {
        assertTrue(GeckoTextCut.hasRtl("Kitchen \uD83A\uDD00"))
    }

    @Test
    fun hebrewAndArabicAreRightToLeftLatinAndDigitsAreNot() {
        assertTrue(GeckoTextCut.hasRtl("Kitchen מנורה"))
        assertTrue(GeckoTextCut.hasRtl("مصباح"))
        assertFalse(GeckoTextCut.hasRtl("Kitchen lamp 21.5 °C"))
    }
}
