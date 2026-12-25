/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Rect
import android.os.Handler
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.ViewTreeObserver

/**
 * When the graphs of a page draw the data that comes in (#4436). Building a chart again takes a slow panel several frames,
 * and sensors that report every second had each of a page's graphs do it in the middle of a scroll. So while anything in
 * the window scrolls, they wait, and once it rests they take turns: one graph a frame, those on the screen first. A graph
 * that asks again while it waits keeps its turn, and draws the newest data once.
 *
 * What scrolls by itself all the time, such as a long title, holds a graph up for [MOST_MS] at most. A finger that slides
 * along a graph or zooms it doesn't scroll the page, so nothing waits for it.
 *
 * One per page ([VitroSession]). Main thread.
 */
internal class GraphTurns(private val main: Handler) {
    /** [draw] is told whether the page still moves. */
    private class Turn(val since: Long, val draw: (moves: Boolean) -> Unit)

    private val waiting = LinkedHashMap<View, Turn>()
    private val here = HashSet<View>()
    private var movedAt = NEVER
    private var drewAt = NEVER
    private var framed = false

    private val scrolled = ViewTreeObserver.OnScrollChangedListener { movedAt = SystemClock.uptimeMillis() }
    private val turn = Runnable(::next)
    private val frame = Choreographer.FrameCallback {
        framed = false
        // Behind the frame that's being made, which it doesn't hold up.
        main.post(turn)
    }

    /** Whether something scrolls now. */
    val moving: Boolean get() = SystemClock.uptimeMillis() < movedAt + QUIET_MS

    /** [graph] came into the window. */
    fun join(graph: View) {
        if (here.isEmpty()) graph.viewTreeObserver.addOnScrollChangedListener(scrolled)
        here += graph
    }

    /** [graph] leaves the window. True when it was still waiting. */
    fun leave(graph: View): Boolean {
        if (here.remove(graph) && here.isEmpty()) graph.viewTreeObserver.removeOnScrollChangedListener(scrolled)
        return drop(graph)
    }

    /** [graph] has new data to [draw]: now, if nothing moves and no other graph has this frame, else when it's its turn. */
    fun ask(graph: View, draw: (moves: Boolean) -> Unit) {
        val now = SystemClock.uptimeMillis()
        if (waiting.isEmpty() && !moving && now - drewAt >= FRAME_MS) {
            drewAt = now
            return draw(false)
        }
        waiting[graph] = Turn(waiting[graph]?.since ?: now, draw)
        plan()
    }

    /** [graph] has nothing to draw any more, or has just drawn. True when it was waiting. */
    fun drop(graph: View): Boolean = waiting.remove(graph) != null

    private fun plan() {
        main.removeCallbacks(turn)
        if (framed || waiting.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        val wait = if (moving) minOf(movedAt + QUIET_MS, waiting.values.minOf { it.since } + MOST_MS) - now else 0
        if (wait > 0) {
            main.postDelayed(turn, wait)
        } else {
            framed = true
            Choreographer.getInstance().postFrameCallback(frame)
        }
    }

    private fun next() {
        val now = SystemClock.uptimeMillis()
        val moves = moving
        val due = waiting.entries.filter { !moves || now - it.value.since >= MOST_MS }
        val (graph, its) = due.firstOrNull { it.key.getGlobalVisibleRect(Rect()) } ?: due.firstOrNull() ?: return plan()
        waiting -= graph
        drewAt = now
        try {
            its.draw(moves)
        } finally {
            plan()
        }
    }

    companion object {
        /** A page that hasn't scrolled for this long rests: a fling moves it every frame. */
        private const val QUIET_MS = 150L

        /** The longest a graph is behind while something keeps moving. */
        const val MOST_MS = 2_000L

        private const val FRAME_MS = 16L
        private const val NEVER = -10_000L
    }
}
