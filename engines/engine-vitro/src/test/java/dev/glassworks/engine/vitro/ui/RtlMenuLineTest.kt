/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which right-to-left menu values get HA's RTL paragraph mark (#2292). */
class RtlMenuLineTest {
    @Test
    fun aNumberBeforeAnyLatinLetterGetsTheMark() {
        // Gecko draws "2 Turbo" as "Turbo 2" in a right-to-left line, and "1 2" as "2 1".
        assertTrue(needsRtlMark("2 Turbo"))
        assertTrue(needsRtlMark("1 2"))
        // A lone number draws the same either way; it's marked on purpose, as any text that starts with a digit is.
        assertTrue(needsRtlMark("25"))
    }

    @Test
    fun arabicIndicDigitsGetTheMarkAfterALatinLetterToo() {
        // W7 turns European numbers after a Latin letter left to right, but not Arabic-Indic ones.
        assertTrue(needsRtlMark("Auto \u0661 \u0662"))
        // A lone Arabic-Indic digit draws the same either way; marked on purpose, as every Arabic-Indic digit is.
        assertTrue(needsRtlMark("\u0663"))
    }

    @Test
    fun persianDigitsAfterALatinLetterDrawTheSameWithoutIt() {
        // U+06F0–U+06F9 are class EN, as European digits are: W7 turns them left to right after a Latin letter.
        assertFalse(needsRtlMark("Auto \u06F1\u06F2"))
    }

    @Test
    fun aModifierLetterOfANeutralClassGetsTheMark() {
        // "ˈ" (U+02C8) and "ˆ" (U+02C6) are letters (Lm) of bidi class ON: Gecko moves them to the line's other end (#3090).
        assertTrue(needsRtlMark("\u02C8Auto"))
        assertTrue(needsRtlMark("Auto\u02C6"))
    }

    @Test
    fun latinFirstAlphanumericTextDrawsTheSameWithoutIt() {
        assertFalse(needsRtlMark("Auto"))
        assertFalse(needsRtlMark("Turbo 2"))
        assertFalse(needsRtlMark("Level 1 2"))
    }

    @Test
    fun hebrewAndPunctuationStillGetTheMark() {
        assertTrue(needsRtlMark("מאוורר"))
        assertTrue(needsRtlMark("Auto!"))
        assertTrue(needsRtlMark("Turbo 2 (מהירות)"))
    }
}
