/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import org.junit.Assert.assertEquals
import org.junit.Test

/** A code dialog is captured where it stands without a keyboard, not where a late one had lifted it. */
class KeyboardDownTest {
    /** The dialog at 500, lifted to 215 while a keyboard shows ([up]) and sinking back for 200 ms after it. */
    private class Screen(private val up: LongRange, private val gone: Boolean = false) {
        var now = 0L
        var holds = 0
        private fun place() = when {
            gone -> null
            now in up -> 215
            !up.isEmpty() && now in up.last..up.last + 200 -> (215 + (now - up.last)).toInt()
            else -> 500
        }
        fun await() = KeyboardDown.await({ now in up }, { holds++ }, ::place, { now }, { now += it })
    }

    @Test
    fun aDialogWithoutAKeyboardIsReadyOnceItsPlaceIsTheSameTwice() {
        val s = Screen(up = LongRange.EMPTY)
        assertEquals(true to 200L, s.await() to s.now)
        assertEquals(1, s.holds)
    }

    @Test
    fun aKeyboardThatComesLateIsWaitedOutAndToldAgain() {
        val s = Screen(up = 100L..900L)
        assertEquals(true, s.await())
        assertEquals("not while the dialog sinks back", true, s.now > 1_100)
        assertEquals("told each time it showed", 10, s.holds)
    }

    @Test
    fun androidsInputServiceSaysWhetherOneShows() {
        val dump = "  mShowRequested=true mShowExplicitlyRequested=false mShowForced=false mInputShown="
        assertEquals(listOf(true, false, false), listOf(dump + "true\n", dump + "false\n", "").map(KeyboardDown::shown))
    }

    @Test
    fun aKeyboardThatStaysOrADialogThatIsGoneEndsTheWaitInTime() {
        for (s in listOf(Screen(up = 0L..60_000L), Screen(up = LongRange.EMPTY, gone = true))) {
            assertEquals(false to KeyboardDown.BUDGET_MS, s.await() to s.now)
        }
    }
}
