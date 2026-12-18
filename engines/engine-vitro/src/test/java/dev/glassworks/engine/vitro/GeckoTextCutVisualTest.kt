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

    @Test
    fun hebrewAndArabicAreRightToLeftLatinAndDigitsAreNot() {
        assertTrue(GeckoTextCut.hasRtl("Kitchen מנורה"))
        assertTrue(GeckoTextCut.hasRtl("مصباح"))
        assertFalse(GeckoTextCut.hasRtl("Kitchen lamp 21.5 °C"))
    }
}
