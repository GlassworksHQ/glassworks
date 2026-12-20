/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

/**
 * Which call card a dismissal belongs to (#940). Core tells a shard its overlay went away later, on the main thread
 * (ShardOverlays posts `onDismissed`), so by then the intercom may be showing the next call's card: on the S1, a door
 * that rang again 0.3 s after a ring timed out got its new card hung up by the old card's late dismissal, as if the
 * owner had closed it (486 Busy Here). Each card gets a number; only the owner closing the card that's up now counts.
 * Main thread.
 */
class CardDismissals {
    /** The number of the card up now, or of the last one. */
    private var current = 0
    /** Whether the card [current] is up and the owner closing it would end the call. */
    private var up = false

    /** A new card goes up: its number, for its dismissal callback. */
    fun shown(): Int {
        current++
        up = true
        return current
    }

    /** The intercom takes its own card down: its dismissal, whenever it comes, isn't the owner closing it. */
    fun dismissedByUs() {
        up = false
    }

    /** Core says card [card] went away. True when that's the owner closing the card that's up: end the call. */
    fun dismissed(card: Int): Boolean {
        if (card != current || !up) return false
        up = false
        return true
    }
}
