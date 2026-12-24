/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.SystemClock
import dev.glassworks.engine.vitro.ui.VitroImageCache

/**
 * When a card's picture by URL (an entities row's `state-badge`, a tile's `show_entity_picture`, an area card's picture)
 * isn't fetched: the card shows what it shows with no picture (the icon, the look without one).
 *
 * One whose load ended with no picture less than [BACKOFF_MS] ago ([failed]): a timeout, a cut-short body, a 404, a
 * captive portal's page, or an SVG Vitro's check sends away (#1811: the loader draws the others, and short-circuits a
 * recorded one with no fetch). The card asks again after the backoff, so a fast sensor's card, rebuilt on every update,
 * doesn't ask Home Assistant for a missing picture every second. At most [MAX_FAILED] are held, and only under the
 * sign-in they failed with: after a sign-in change ([VitroImageCache.clear]) each is asked for at once. A view never
 * leaves for HA's frontend over such a picture: only a card's own `image` names an SVG as its view's reason
 * (`ui/SvgFallback`).
 */
internal object PictureFallback {
    /** How long a picture that failed isn't asked for again. */
    const val BACKOFF_MS = 60_000L

    /** The most failed pictures remembered; the least recently failed goes first. */
    private const val MAX_FAILED = 256

    /** When a picture last failed ([SystemClock.elapsedRealtime]), and under which sign-in ([VitroImageCache.generation]). */
    private class Failure(val at: Long, val gen: Int)

    /** Each picture that failed, as it last did. */
    private val failedAt = object : LinkedHashMap<String, Failure>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Failure>) = size > MAX_FAILED
    }

    /** Whether a card leaves [url] unfetched now: one that failed within [BACKOFF_MS] under this sign-in. */
    fun skip(url: String): Boolean = waitMs(url) > 0

    /** How long until [url] is asked for again ([skip]): 0 for one asked for now, as after a sign-in change. */
    fun waitMs(url: String): Long = synchronized(failedAt) {
        failedAt[url]?.takeIf { it.gen == VitroImageCache.generation }?.let { (BACKOFF_MS - (now() - it.at)).coerceAtLeast(0L) } ?: 0L
    }

    /** The picture cache's generation as a load starts: a sign-in change since ends what was in flight ([ended]). */
    fun started(): Int = VitroImageCache.generation

    /**
     * [url]'s load, [started] at [gen], ended with [bmp]: a picture clears what failed, and a null is a failure unless a
     * sign-in change since cut it off (the loader delivers nothing across one), which a card asks for again at once.
     */
    fun ended(url: String, gen: Int, bmp: android.graphics.Bitmap?) {
        if (bmp != null) loaded(url) else if (gen == VitroImageCache.generation) failed(url)
    }

    /** [url]'s load ended with no picture. */
    fun failed(url: String) { synchronized(failedAt) { failedAt[url] = Failure(now(), VitroImageCache.generation) } }

    /** [url]'s picture came: nothing held against it. */
    fun loaded(url: String) { synchronized(failedAt) { failedAt.remove(url) } }

    /** Tests: time the device spent in deep sleep, which elapsed realtime counts and uptime doesn't. */
    @Volatile private var sleptMs = 0L
    internal fun sleptForTests(ms: Long) { sleptMs = ms }
    private fun now() = SystemClock.elapsedRealtime() + sleptMs

    /** Tests: forgets what failed, and earlier tests' cards waiting on a sign-in change ([VitroImageCache.onClear]). */
    internal fun forgetForTests() { synchronized(failedAt) { failedAt.clear() }; VitroImageCache.forgetClearListenersForTests() }
}
