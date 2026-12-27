/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.os.SystemClock
import android.view.View

/**
 * Moves [view] now and then, on a screen that may stay up for days: a movement of [lastsMs], redrawn every [stepMs], then
 * nothing until the next one. That comes [everyMs] later by itself, or without it when the view asks ([play]).
 *
 * Every redraw is a whole frame, which costs a slow panel 8 to 19 ms: an endless loop of them took a quarter of an Aqara
 * S1 Plus's core. So count the redraws a minute before making one longer, finer or more frequent.
 *
 * It rests while the view's window isn't shown, as with the screen off; a view that is only covered says so with [on].
 * The view calls [sync] when it is attached and when its window's visibility changes, and [stop] when it is detached.
 */
internal class SlowBeat(private val view: View, private val lastsMs: Long, private val stepMs: Long, private val everyMs: Long? = null) {
    var on = false
        set(v) { if (field != v) { field = v; sync() } }

    private var startedAt: Long? = null

    /** How far the movement under way is, from 0 to 1, or null at rest. */
    val at: Float? get() = startedAt?.let { ((SystemClock.uptimeMillis() - it) / lastsMs.toFloat()).coerceIn(0f, 1f) }

    private val next = Runnable { play() }

    private val step = object : Runnable {
        override fun run() {
            view.invalidate()
            if ((at ?: 1f) < 1f) { view.postDelayed(this, stepMs); return }
            startedAt = null
            rest()
        }
    }

    /** Moves once, now. False where nothing may move: off, unseen, or with animations off. */
    fun play(): Boolean {
        if (!allowed()) return false
        view.removeCallbacks(next)
        view.removeCallbacks(step)
        startedAt = SystemClock.uptimeMillis()
        view.postDelayed(step, stepMs)
        return true
    }

    fun sync() {
        stop()
        if (allowed()) rest()
    }

    /** At rest at once, with nothing left waiting. */
    fun stop() {
        view.removeCallbacks(next)
        view.removeCallbacks(step)
        if (startedAt == null) return
        startedAt = null
        view.invalidate()
    }

    private fun rest() { everyMs?.let { view.postDelayed(next, it) } }

    private fun allowed() = on && view.isAttachedToWindow && view.windowVisibility == View.VISIBLE && Motion.animatorsOn(view.context)
}
