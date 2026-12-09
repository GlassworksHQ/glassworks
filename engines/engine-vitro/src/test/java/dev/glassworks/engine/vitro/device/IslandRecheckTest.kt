/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import dev.glassworks.engine.vitro.device.IslandRecheck.Slot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #1721: CI's `b135-1` (a mini-media-player at 498 and 150 px, on a screen of its own after a crash split): the island
 * wait found no island on the screen and ended at once ("0 of 0 drawn when the island wait ended: no islands"), the
 * cards became islands afterwards, and the capture had them composited down to a line. Twice: the redraw did the same.
 * A capture whose dump shows islands the wait never counted waits for them again before its last capture.
 */
class IslandRecheckTest {
    private fun island(vararg ids: String) = Slot(island = true, shown = ids.size, ids = ids.toList())

    @Test
    fun islandsTheWaitNeverCountedAreWaitedForAgain() {
        // The wait ended with none; the capture's dump has two.
        assertTrue(IslandRecheck.waitAgain(waited = emptySet(), captured = listOf(island("a"), island("b"))))
        // Or with only one of them.
        assertTrue(IslandRecheck.waitAgain(waited = setOf("a"), captured = listOf(island("a"), island("b"))))
    }

    @Test
    fun islandsSwappedForOthersAreWaitedForAgainThoughTheirCountIsTheSame() {
        // A card that became another island (its page made anew) has another slot id: the wait never saw that page.
        assertTrue(IslandRecheck.waitAgain(waited = setOf("a", "b"), captured = listOf(island("a"), island("c"))))
    }

    @Test
    fun islandsTheWaitCountedAreNot() {
        assertFalse(IslandRecheck.waitAgain(waited = setOf("a", "b"), captured = listOf(island("a"), island("b"))))
        // A screen of native cards has none to wait for.
        assertFalse(IslandRecheck.waitAgain(waited = emptySet(), captured = listOf(Slot(false, 0, emptyList()), Slot(false, 0, emptyList()))))
    }

    @Test
    fun anIslandAConditionHidesIsntOneToWaitFor() {
        // As the island wait counts them: a slot whose islands are all hidden has no page to wait for.
        val hidden = Slot(island = true, shown = 0, ids = emptyList())
        assertEquals(setOf("a"), IslandRecheck.counted(listOf(island("a"), hidden)))
        assertFalse(IslandRecheck.waitAgain(waited = setOf("a"), captured = listOf(island("a"), hidden)))
    }

    @Test
    fun anIslandWithNoPageIsCountedByItsSlot() {
        // An island with no page (no island server: its placeholder) reports no id: its slot stands for it.
        val placeholder = Slot(island = true, shown = 1, ids = emptyList())
        assertEquals(setOf("a", "#1"), IslandRecheck.counted(listOf(island("a"), placeholder)))
        assertTrue(IslandRecheck.waitAgain(waited = setOf("a"), captured = listOf(island("a"), placeholder)))
    }

    @Test
    fun theWaitAgainEndsWithinTheScreensBudgetLessTheCapturesReserve() {
        // Opened at 0 with a 90 s budget: the capture keeps its 20 s, so the wait ends by 70 s at the latest. (A wait
        // to the budget and past it ran the screen into the driver's watchdog, which stops a screen at 2 x budget + 60 s
        // for both sides together.)
        assertEquals(70_000L, IslandRecheck.deadline(now = 40_000L, t0 = 0L, timeoutMs = 90_000L, maxWaitMs = 60_000L, reserveMs = 20_000L))
        // Early on, the wait's own limit.
        assertEquals(65_000L, IslandRecheck.deadline(now = 5_000L, t0 = 0L, timeoutMs = 90_000L, maxWaitMs = 60_000L, reserveMs = 20_000L))
        // No time left: no wait again (what's undrawn then is reported as before).
        assertNull(IslandRecheck.deadline(now = 70_000L, t0 = 0L, timeoutMs = 90_000L, maxWaitMs = 60_000L, reserveMs = 20_000L))
        assertNull(IslandRecheck.deadline(now = 80_000L, t0 = 0L, timeoutMs = 90_000L, maxWaitMs = 60_000L, reserveMs = 20_000L))
    }
}
