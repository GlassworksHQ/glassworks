/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

/**
 * What hides the whole page, so it can stop drawing ([dev.glassworks.engine.Page.setCovered]): the photos or a shard's full screen,
 * the black of a panel that sleeps with its display on (#3986), and the opaque settings menu. They come and go in any order, and
 * one going leaves the others: [tell] hears true with the first and false with the last, before it goes. Main thread.
 */
internal class PageCover(private val tell: (Boolean) -> Unit) {
    var photos = false
        set(value) { field = value; follow() }

    var black = false
        set(value) { field = value; follow() }

    var settings = false
        set(value) { field = value; follow() }

    var covered = false
        private set

    private fun follow() {
        val now = photos || black || settings
        if (now == covered) return
        covered = now
        tell(now)
    }
}
