/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.panels.LogbookFeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Logbook panel's rows as `ha-logbook`'s `_processStreamMessage` keeps them for a range, and the budget under them
 * (#1736).
 */
class LogbookFeedTest {
    private fun e(id: String, at: Double) = LogbookEntry(entityId = "light.$id", name = null, message = null, state = "on", whenSec = at)

    private fun ids(feed: LogbookFeed) = feed.entries?.map { it.entityId!!.removePrefix("light.") }

    private fun big() = LogbookFeed(Long.MAX_VALUE)

    @Test
    fun theFirstMessageIsTheRowsNewestFirst() {
        val feed = big()
        assertNull("loading until HA answers", feed.entries)
        assertTrue(feed.take(listOf(e("a", 1.0), e("b", 2.0), e("c", 3.0))))
        assertEquals(listOf("c", "b", "a"), ids(feed))
    }

    @Test
    fun anEmptyFirstMessageIsNothingFoundAndALaterOneChangesNothing() {
        val feed = big()
        feed.take(emptyList())
        assertEquals(emptyList<String>(), ids(feed))
        feed.take(listOf(e("a", 1.0)))
        feed.take(emptyList())
        assertEquals(listOf("a"), ids(feed))
    }

    @Test
    fun newerRowsGoOnTopOlderUnderAndOverlappingOnesAreSortedIn() {
        val feed = big()
        feed.take(listOf(e("b", 2.0), e("c", 3.0)))
        // A live row, newer than all: on top.
        feed.take(listOf(e("d", 4.0)))
        assertEquals(listOf("d", "c", "b"), ids(feed))
        // An older part of the history (HA sends a long range's recent part first): under them.
        feed.take(listOf(e("a", 1.0)))
        assertEquals(listOf("d", "c", "b", "a"), ids(feed))
        // One in between: sorted in.
        feed.take(listOf(e("x", 2.5)))
        assertEquals(listOf("d", "c", "x", "b", "a"), ids(feed))
    }

    @Test
    fun aRowSentTwiceIsKeptTwiceAsHasIs() {
        val feed = big()
        feed.take(listOf(e("a", 1.0)))
        feed.take(listOf(e("a", 1.0)))
        assertEquals(listOf("a", "a"), ids(feed))
    }

    @Test
    fun overTheBudgetNothingIsKeptAndItStaysOver() {
        // Room for three rows.
        val feed = LogbookFeed(3 * LogbookFeed.BYTES_PER_ROW)
        assertTrue(feed.take(listOf(e("a", 1.0), e("b", 2.0))))
        assertTrue(feed.take(listOf(e("c", 3.0))))
        assertEquals(listOf("c", "b", "a"), ids(feed))
        assertFalse("a fourth row is past it", feed.take(listOf(e("d", 4.0))))
        assertTrue(feed.overBudget)
        assertNull("what was parsed is let go", feed.entries)
        assertFalse(feed.take(emptyList()))
        assertNull(feed.entries)
    }

    @Test
    fun theBudgetIsAQuarterOfTheHeapAtMostAndHalfOfWhatsLeft() {
        val budget = LogbookFeed.budget()
        val rt = Runtime.getRuntime()
        assertTrue(budget > 0)
        assertTrue(budget <= rt.maxMemory() / 4)
    }
}
