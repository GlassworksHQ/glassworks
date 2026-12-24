/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import dev.glassworks.notifications.NotificationStore

/**
 * Which cards are in view (#118): a low or normal card folds into the list after
 * `Delivery.foldAfterS` seconds *on screen*. Its time counts only while it is shown (one of the
 * [IN_VIEW] newest cards, not under the critical alert) and the screen is on, and adds up across
 * the gaps: a card that came in the dark, or was half-read before the screen went off, is there when
 * the panel wakes. A card the person opened from the list stays until they close it, and so does one whose dashboard view
 * they use, through its updates.
 *
 * Pure: the overlay calls [update] on every change, when the screen turns on or off, and when
 * [View.nextFoldAt] falls. Main thread.
 */
class Folds {
    private val shownMs = HashMap<Long, Long>()
    private val since = HashMap<Long, Long>()
    private val folded = HashSet<Long>()
    private val pinned = HashSet<Long>()
    private var last = emptyList<NotificationStore.Entry>()

    class View(val cards: List<NotificationStore.Entry>, val nextFoldAt: Long?)

    /**
     * [cards] newest first. [covered]: the critical alert covers the cards, so none of them is seen.
     * Returns the cards not folded, and when the next one folds if nothing changes.
     */
    fun update(cards: List<NotificationStore.Entry>, screenOn: Boolean, now: Long, covered: Boolean = false): View {
        val ids = cards.map { it.id }.toSet()
        // An update of a card with a view in it takes its place, with an id of its own.
        for (old in last) if (old.id in pinned && old.id !in ids) cards.firstOrNull { updates(it, old) }?.let { pinned += it.id }
        last = cards
        for (m in listOf(shownMs.keys, since.keys, folded, pinned)) m.retainAll(ids)
        // Time up to now counts for the cards that were being seen since the last update.
        for ((id, from) in since) shownMs[id] = (shownMs[id] ?: 0L) + (now - from)
        since.clear()

        // First fold the ones whose time is up, then see which are shown now: a card behind them moves
        // into the stack and starts its own clock at once.
        for (c in cards) {
            val after = c.delivery.foldAfterS ?: continue
            if (c.id !in pinned && (shownMs[c.id] ?: 0L) >= after * 1000L) folded += c.id
        }
        val unfolded = cards.filter { it.id !in folded }
        val seen = if (covered || !screenOn) emptyList() else unfolded.take(IN_VIEW)
        var next: Long? = null
        for (c in seen) {
            val after = c.delivery.foldAfterS ?: continue
            if (c.id in pinned) continue
            since[c.id] = now
            val at = now + after * 1000L - (shownMs[c.id] ?: 0L)
            next = minOf(next ?: at, at)
        }
        return View(unfolded, next)
    }

    private fun updates(new: NotificationStore.Entry, old: NotificationStore.Entry): Boolean {
        val a = new.notification
        val b = old.notification
        return a.tag != null && a.tag == b.tag && a.url != null && a.url == b.url && a.size == ViewSize.CARD && b.size == ViewSize.CARD
    }

    /** Opened from the list, or its view is used: back in view, and it stays. */
    fun pin(id: Long) {
        folded -= id
        pinned += id
    }

    /** Out of view at once, into the list. */
    fun fold(id: Long) {
        pinned -= id
        folded += id
    }

    fun isFolded(id: Long) = id in folded

    companion object {
        /** The stack shows the newest three. */
        const val IN_VIEW = 3
    }
}
