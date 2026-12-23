/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.SystemClock
import java.util.WeakHashMap

/**
 * Whether someone is likely looking: it's [AWAY_MS] or less since the last touch, or since a dashboard came on screen. A
 * card that would move for as long as it shows (the energy dots) stops once nobody is ([away]) and goes on with the next
 * touch ([onBack]): on a wall panel a dashboard shows all day, and on the S1 any motion at all takes 6 points of the
 * whole panel's CPU (one small dot moved over a still page, 2026-12-22). Main thread.
 */
internal object Attention {
    const val AWAY_MS = 60_000L

    private var last = SystemClock.uptimeMillis()
    private val waiting = WeakHashMap<Any, () -> Unit>()

    /** A finger went down on a dashboard, or one was shown. */
    fun here() {
        last = SystemClock.uptimeMillis()
        if (waiting.isEmpty()) return
        val all = waiting.values.toList()
        waiting.clear()
        all.forEach { it() }
    }

    private val touches = WeakHashMap<Any, () -> Unit>()

    /** A finger came down on the dashboard: someone is [here], and whoever asked for the next one ([onTouch]) hears of it. */
    fun touched() {
        here()
        if (touches.isEmpty()) return
        val all = touches.values.toList()
        touches.clear()
        all.forEach { it() }
    }

    /** Runs [heard] once with the next finger that comes down, before the view under it gets it, unless [owner] is gone or [forget]s it. */
    fun onTouch(owner: Any, heard: () -> Unit) { touches[owner] = heard }

    fun away(): Boolean = SystemClock.uptimeMillis() - last > AWAY_MS

    /** Runs [resume] once with the next [here], unless [owner] is gone or [forget]s it. */
    fun onBack(owner: Any, resume: () -> Unit) { waiting[owner] = resume }

    fun forget(owner: Any) { waiting.remove(owner); touches.remove(owner) }
}
