/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.Handler
import android.os.Looper
import android.view.View

/**
 * One slow clock for everything that keeps moving on the screen (the energy distribution's dots, clock-weather-card's
 * icons), some 15 frames a second: what asked for the [next] frame is drawn again together. On a wall panel a frame costs
 * about the same whatever moves in it, so ten icons each on a clock of its own cost up to ten times one: on the S1 they
 * kept the panel at 45 late frames a second (2026-12-22). Main thread.
 */
internal object SlowTicker {
    /** The fourth 60 Hz frame after the one that asked. */
    const val FRAME_MS = 58L

    private const val TICK = 1
    private val waiting = LinkedHashSet<View>()
    private val callbacks = LinkedHashMap<Any, () -> Unit>()

    /** The tick on its way is its message in the queue: one at a time, however late it comes. */
    private val clock = Handler(Looper.getMainLooper()) {
        val all = waiting.toList()
        waiting.clear()
        val runs = callbacks.values.toList()
        callbacks.clear()
        all.forEach { it.invalidate() }
        runs.forEach { it() }
        true
    }

    /** Draws [view] again with the next tick, once: it asks again as it's drawn. */
    fun next(view: View) {
        waiting += view
        if (!clock.hasMessages(TICK)) clock.sendEmptyMessageDelayed(TICK, FRAME_MS)
    }

    /** Runs [run] on the next shared slow tick, once (keyed by [owner]). */
    fun next(owner: Any, run: () -> Unit) {
        callbacks[owner] = run
        if (!clock.hasMessages(TICK)) clock.sendEmptyMessageDelayed(TICK, FRAME_MS)
    }

    fun drop(owner: Any) {
        if (owner is View) waiting -= owner
        callbacks.remove(owner)
    }
}
