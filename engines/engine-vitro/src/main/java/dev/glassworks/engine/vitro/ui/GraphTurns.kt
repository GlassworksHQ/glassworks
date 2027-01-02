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
import kotlin.math.max

/**
 * When the graphs of a page draw the data that comes in (#4436). Building a chart again takes a slow panel several frames,
 * and sensors that report every second had each of a page's graphs do it in the middle of a scroll. So while anything in
 * the window scrolls, they wait, and once it rests they take turns: one graph a frame, those on the screen first. A graph
 * that asks again while it waits keeps its turn, and draws the newest data once.
 *
 * A long scroll, or what scrolls by itself all the time, such as a long title, holds a graph up for [MOST_MS], and a little
 * more where many wait: from then on one of them draws every [APART_MS], not one a frame, which would be the hitch they wait
 * to avoid. A view that's being built goes first ([frames]). A finger that slides along a graph or zooms it doesn't scroll the page, so nothing waits for it.
 *
 * One per page ([VitroSession]), whose cards are all in one window, its pop-ups' too: Vitro's dialogs with a window of their
 * own hold no cards. So the first graph's listener hears for all of them. Main thread.
 */
internal class GraphTurns(private val main: Handler) {
    /** [draw] is told whether the page still moves. */
    private class Turn(val since: Long, val draw: (moves: Boolean) -> Unit)

    private val waiting = LinkedHashMap<View, Turn>()
    private val here = HashSet<View>()
    private var movedAt = NEVER
    private var drewAt = NEVER

    /** The page's frames, which its builds use too; null for cards without a page (tests). */
    var frames: BuildScheduler? = null

    /** Cancels the frame that's asked for; null when none is. */
    private var unframe: (() -> Unit)? = null

    private val scrolled = ViewTreeObserver.OnScrollChangedListener { movedAt = SystemClock.uptimeMillis() }
    private val later = Runnable(::plan)
    private val turn = Runnable {
        unframe = null
        next()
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

    /** [graph] has new data to [draw]: now, if nothing moves or is being built and no other graph has this frame, else when it's its turn. */
    fun ask(graph: View, draw: (moves: Boolean) -> Unit) {
        val now = SystemClock.uptimeMillis()
        if (waiting.isEmpty() && !moving && frames?.buildInProgress != true && now - drewAt >= FRAME_MS) {
            drewAt = now
            return draw(false)
        }
        waiting[graph] = Turn(waiting[graph]?.since ?: now, draw)
        plan()
    }

    /** The graphs still to be drawn for the first time while the page moves. */
    private val firsts = LinkedHashMap<View, () -> Unit>()
    private var looking = false
    private val look = Choreographer.FrameCallback {
        looking = false
        drawAFirst()
        lookAgain()
    }
    private val pageMoves: Boolean get() = moving || frames?.hand?.moving == true

    /**
     * [graph] has its first data. Its first drawing takes a slow panel most of a frame, and so does a card that's just being made: while
     * the page moves, one that's in sight gets a frame without a step of the build ([HandPace]), the others wait until it rests.
     */
    fun askFirst(graph: View, draw: () -> Unit) {
        if (firsts.isEmpty() && !pageMoves) return draw()
        firsts[graph] = draw
        lookAgain()
    }

    private fun lookAgain() {
        if (looking || firsts.isEmpty()) return
        looking = true
        Choreographer.getInstance().postFrameCallback(look)
    }

    private fun drawAFirst() {
        val still = !pageMoves
        val graph = firsts.keys.firstOrNull { it.getGlobalVisibleRect(Rect()) } ?: firsts.keys.firstOrNull()?.takeIf { still } ?: return
        val hand = frames?.hand?.takeIf { frames?.buildInProgress == true && !still }
        if (hand == null || hand.graphHasFrame) {
            hand?.graphHasFrame = false
            firsts.remove(graph)?.invoke()
        } else hand.graphAsks = true
    }

    /** [graph] has nothing to draw any more, or has just drawn. True when it was waiting. */
    fun drop(graph: View): Boolean {
        val waited = (firsts.remove(graph) != null) or (waiting.remove(graph) != null)
        if (waiting.isEmpty()) stop()
        return waited
    }

    /** Nobody waits: no frame is asked for, and nothing posted. */
    private fun stop() {
        main.removeCallbacks(later)
        unframe?.invoke()
        unframe = null
    }

    private fun plan() {
        main.removeCallbacks(later)
        if (unframe != null || waiting.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        val wait = if (moving) minOf(movedAt + QUIET_MS, max(waiting.values.minOf { it.since } + MOST_MS, drewAt + APART_MS)) - now else 0
        if (wait > 0) {
            main.postDelayed(later, wait)
        } else {
            unframe = frames?.afterFrame(turn) ?: { main.removeCallbacks(turn) }.also { main.post(turn) }
        }
    }

    private fun next() {
        val now = SystemClock.uptimeMillis()
        val moves = moving
        val due = waiting.entries.filter { !moves || now - it.value.since >= MOST_MS && now - drewAt >= APART_MS }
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

        /** How long a graph waits while something keeps moving, and how far apart those due then draw. */
        const val MOST_MS = 2_000L
        const val APART_MS = 400L

        private const val FRAME_MS = 16L
        private const val NEVER = -10_000L
    }
}
