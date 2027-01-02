/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.graphics.RectF

/**
 * Where a control goes when something over the player sits on its usual place, [home]: the nearest spot on [screen] that
 * is [gap] clear of everything in [taken], and of [soft] too if there is one. It stays at [home] when that's free of
 * [taken], and when nowhere is.
 */
internal fun freeSpot(home: RectF, screen: RectF, taken: List<RectF>, soft: List<RectF>, gap: Float): RectF {
    if (taken.none { RectF.intersects(it, home) }) return home
    return nearest(home, screen, taken + soft, gap) ?: nearest(home, screen, taken, gap) ?: home
}

/** A spot beside, over or under one of [taken] is the nearest there can be, so only those are tried. */
private fun nearest(home: RectF, screen: RectF, taken: List<RectF>, gap: Float): RectF? {
    val w = home.width()
    val h = home.height()
    val lefts = taken.flatMap { listOf(it.left - gap - w, it.right + gap) } + home.left
    val tops = taken.flatMap { listOf(it.top - gap - h, it.bottom + gap) } + home.top
    var best: RectF? = null
    var bestAway = Float.MAX_VALUE
    for (x in lefts) for (y in tops) {
        val spot = RectF(x, y, x + w, y + h)
        val away = (x - home.left) * (x - home.left) + (y - home.top) * (y - home.top)
        if (away >= bestAway || !screen.contains(spot)) continue
        val room = RectF(x - gap + 0.5f, y - gap + 0.5f, x + w + gap - 0.5f, y + h + gap - 0.5f)
        if (taken.any { RectF.intersects(it, room) }) continue
        best = spot
        bestAway = away
    }
    return best
}
