/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A late dismissal never ends the next call: only the owner closing the card that's up does. */
class CardDismissalsTest {
    private val cards = CardDismissals()

    @Test fun `the owner closing the card that's up ends the call`() {
        val first = cards.shown()
        assertTrue(cards.dismissed(first))
        assertFalse("once", cards.dismissed(first))
    }

    @Test fun `the intercom taking its own card down isn't the owner closing it`() {
        val first = cards.shown()
        cards.dismissedByUs()
        assertFalse(cards.dismissed(first))
    }

    @Test fun `a call that rings right after one timed out keeps ringing (S1 run, 2026-12-13)`() {
        // The first call stops ringing: the intercom takes its card down; Core will say so later, on the main thread.
        val first = cards.shown()
        cards.dismissedByUs()
        // The door rings again 0.3 s later: a new card goes up before that late dismissal arrives.
        val second = cards.shown()
        assertFalse("the first card's late dismissal leaves the second call ringing", cards.dismissed(first))
        // The owner can still close the new card.
        assertTrue(cards.dismissed(second))
    }

    @Test fun `a late dismissal of an older card owner-closed long ago changes nothing`() {
        val first = cards.shown()
        val second = cards.shown() // replaced without a dismissal of ours (an update that became a new card)
        assertFalse(cards.dismissed(first))
        assertTrue(cards.dismissed(second))
    }
}
