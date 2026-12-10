/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.SystemClock

/**
 * When a card's picture by URL (an entities row's `state-badge`, a tile's `show_entity_picture`, an area card's picture)
 * isn't fetched: the card shows what it shows with no picture (the icon, the look without one).
 *
 * One whose load ended with no picture less than [BACKOFF_MS] ago ([failed]): a timeout, a cut-short body, a 404, a
 * captive portal's page, or an SVG Vitro's check sends away (#1811: the loader draws the others, and short-circuits a
 * recorded one with no fetch). The card asks again after the backoff, so a fast sensor's card, rebuilt on every update,
 * doesn't ask Home Assistant for a missing picture every second. At most [MAX_FAILED] are held. A view never leaves for
 * HA's frontend over such a picture: only a card's own `image` names an SVG as its view's reason (`ui/SvgFallback`).
 */
internal object PictureFallback {
    /** How long a picture that failed isn't asked for again. */
    const val BACKOFF_MS = 60_000L

    /** The most failed pictures remembered; the least recently failed goes first. */
    private const val MAX_FAILED = 256

    /** When each picture that failed last did ([SystemClock.elapsedRealtime]). */
    private val failedAt = object : LinkedHashMap<String, Long>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>) = size > MAX_FAILED
    }

    /** Whether a card leaves [url] unfetched now: one that failed within [BACKOFF_MS]. */
    fun skip(url: String): Boolean = synchronized(failedAt) {
        failedAt[url]?.let { SystemClock.elapsedRealtime() - it < BACKOFF_MS } ?: false
    }

    /** [url]'s load ended with no picture. */
    fun failed(url: String) { synchronized(failedAt) { failedAt[url] = SystemClock.elapsedRealtime() } }

    /** [url]'s picture came: nothing held against it. */
    fun loaded(url: String) { synchronized(failedAt) { failedAt.remove(url) } }

    /** Tests: forgets what failed. */
    internal fun forgetForTests() = synchronized(failedAt) { failedAt.clear() }
}
