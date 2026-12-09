/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import dev.glassworks.engine.vitro.device.IslandRecheck.Slot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #1721: CI's `b135-1` (a mini-media-player at 498 and 150 px, on a screen of its own after a crash split): the island
 * wait found no island on the screen and ended at once ("0 of 0 drawn when the island wait ended: no islands"), the
 * cards became islands afterwards, and the capture had them composited down to a line. Twice: the redraw did the same.
 * A capture whose dump shows islands the wait never counted waits for them again before its last capture.
 */
class IslandRecheckTest {
    private val island = Slot(island = true, shown = 1)

    @Test
    fun islandsTheWaitNeverCountedAreWaitedForAgain() {
        // The wait ended with none; the capture's dump has two.
        assertTrue(IslandRecheck.waitAgain(waited = 0, captured = listOf(island, island)))
        // Or with fewer than the capture shows.
        assertTrue(IslandRecheck.waitAgain(waited = 1, captured = listOf(island, island)))
    }

    @Test
    fun islandsTheWaitCountedAreNot() {
        assertFalse(IslandRecheck.waitAgain(waited = 2, captured = listOf(island, island)))
        // A screen of native cards has none to wait for.
        assertFalse(IslandRecheck.waitAgain(waited = 0, captured = listOf(Slot(island = false, shown = 0), Slot(island = false, shown = 0))))
    }

    @Test
    fun anIslandACondtionHidesIsntOneToWaitFor() {
        // As the island wait counts them: a slot whose islands are all hidden has no page to wait for.
        assertEquals(1, IslandRecheck.shown(listOf(island, Slot(island = true, shown = 0))))
        assertFalse(IslandRecheck.waitAgain(waited = 1, captured = listOf(island, Slot(island = true, shown = 0))))
    }
}
