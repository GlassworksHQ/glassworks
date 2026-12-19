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
        assertTrue(needsRtlMark("25"))
    }

    @Test
    fun arabicIndicDigitsGetTheMarkAfterALatinLetterToo() {
        // W7 turns European numbers after a Latin letter left to right, but not Arabic-Indic ones.
        assertTrue(needsRtlMark("Auto \u0661 \u0662"))
        assertTrue(needsRtlMark("\u0663"))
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
