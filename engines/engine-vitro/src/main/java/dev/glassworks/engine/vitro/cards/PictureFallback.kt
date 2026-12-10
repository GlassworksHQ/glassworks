/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/**
 * When a card's picture by URL (an entities row's `state-badge`, a tile's `show_entity_picture`, an area card's picture)
 * isn't fetched: the card shows what it shows with no picture (the icon, the look without one).
 */
internal object PictureFallback {
    /**
     * An SVG picture by URL (its path ends `.svg` or `.svgz`): HA's state-badge, tile and area card draw it whole, and
     * Vitro's picture loader decodes bitmaps only (Vitro draws one in 1.1.1, #1811: this is the one check it changes).
     */
    fun isSvg(url: String): Boolean =
        url.trim().substringBefore('#').substringBefore('?').lowercase().let { it.endsWith(".svg") || it.endsWith(".svgz") }

    const val BACKOFF_MS = 60_000L

    /** Whether a card leaves [url] unfetched now. */
    fun skip(url: String): Boolean = isSvg(url)

    /** [url]'s load ended with no picture. */
    fun failed(url: String) = Unit

    /** Tests: forgets what failed. */
    internal fun forgetForTests() = Unit
}
