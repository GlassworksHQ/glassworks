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
 * - An SVG by URL ([isSvg]), never, until Vitro draws one.
 * - One whose load ended with no picture less than [BACKOFF_MS] ago ([failed]): a timeout, a cut-short body, a 404, a
 *   captive portal's page. Each is transient: the card asks again after the backoff, so a fast sensor's card, rebuilt
 *   on every update, doesn't ask Home Assistant for a missing picture every second. At most [MAX_FAILED] are held, and
 *   only under the sign-in they failed with: after a sign-in change ([VitroImageCache.clear]) each is asked for at once.
 */
internal object PictureFallback {
    /**
     * An SVG picture by URL (its path ends `.svg` or `.svgz`): HA's state-badge, tile and area card draw it whole, and
     * Vitro's picture loader decodes bitmaps only (Vitro draws one in 1.1.1, #1811: this is the one check it changes).
     */
    fun isSvg(url: String): Boolean =
        url.trim().substringBefore('#').substringBefore('?').lowercase().let { it.endsWith(".svg") || it.endsWith(".svgz") }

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

    /** Whether a card leaves [url] unfetched now: an SVG, or one that failed within [BACKOFF_MS] under this sign-in. */
    fun skip(url: String): Boolean = isSvg(url) || synchronized(failedAt) {
        failedAt[url]?.let { it.gen == VitroImageCache.generation && SystemClock.elapsedRealtime() - it.at < BACKOFF_MS } ?: false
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
    fun failed(url: String) { synchronized(failedAt) { failedAt[url] = Failure(SystemClock.elapsedRealtime(), VitroImageCache.generation) } }

    /** [url]'s picture came: nothing held against it. */
    fun loaded(url: String) { synchronized(failedAt) { failedAt.remove(url) } }

    /** Tests: forgets what failed. */
    internal fun forgetForTests() = synchronized(failedAt) { failedAt.clear() }
}
