/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.view.View

/**
 * Redraws [view] ten times a second while [on], for a motion slow enough that it needs no more and that may last for hours.
 * It rests while the view's window isn't shown, as with the screen off; a view that is only covered says so with [on].
 * The view calls [sync] when it is attached and when its window's visibility changes, and [stop] when it is detached.
 */
internal class SlowBeat(private val view: View) {
    var on = false
        set(v) { if (field != v) { field = v; sync() } }

    /** It redraws now. */
    var running = false
        private set

    private val step = object : Runnable {
        override fun run() {
            view.invalidate()
            view.postDelayed(this, STEP_MS)
        }
    }

    fun sync() {
        stop()
        if (!on || !view.isAttachedToWindow || view.windowVisibility != View.VISIBLE || !Motion.animatorsOn(view.context)) return
        running = true
        view.postDelayed(step, STEP_MS)
    }

    fun stop() {
        running = false
        view.removeCallbacks(step)
    }

    private companion object { const val STEP_MS = 100L }
}
