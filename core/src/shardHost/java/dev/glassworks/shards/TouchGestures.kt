/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import dev.glassworks.settings.SettingsMenu
import dev.glassworks.shard.ScreenCorner
import dev.glassworks.shard.SwipeDirection
import dev.glassworks.shard.TouchGesture
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Recognizes the deliberate gestures shards may hear of (#3919) in the activity's touches: taps and holds in the
 * corners, corners tapped in an order, and two or three fingers held or two swiped. It only watches. The page gets
 * every touch, so a gesture must be hard to make by accident: a tap is short and still, fingers land together, and a
 * swipe keeps its two fingers side by side, which a pinch, a turn or a map's drag doesn't.
 *
 * It says which gesture was made and nothing else: a touch that isn't one leaves nothing behind. Main thread.
 */
internal class TouchGestures(
    private val main: Handler = Handler(Looper.getMainLooper()),
    private val made: (TouchGesture) -> Unit,
) {
    /** The screen the touches are on, in pixels, and its density. */
    class Area(val width: Int, val height: Int, val density: Float)

    private class Finger(val id: Int, val startX: Float, val startY: Float) {
        var x = startX
        var y = startY
    }

    private var area = Area(0, 0, 1f)

    /** The fingers of this touch, in the order they landed; empty once the touch can't be a gesture any more. */
    private val fingers = ArrayList<Finger>(MAX_FINGERS)
    private var downAt = 0L
    private var allDownAt = 0L
    private var moved = false

    /** The corner this one-finger touch began in. */
    private var corner: ScreenCorner? = null

    /** The run of taps in one corner that isn't over yet. */
    private var tapCorner: ScreenCorner? = null
    private var taps = 0

    /** The corners tapped one after another so far. */
    private val sequence = ArrayDeque<ScreenCorner>()
    private var lastTapAt = 0L

    private val tapsOver = Runnable { finishTaps() }
    private val held = Runnable { holdDone() }

    /** The next touch of the activity. [watch] false: this touch isn't the dashboard's, so nothing in it is a gesture. */
    fun touch(ev: MotionEvent, area: Area, watch: Boolean) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> down(ev, area, watch)
            MotionEvent.ACTION_POINTER_DOWN -> anotherDown(ev)
            MotionEvent.ACTION_MOVE -> move(ev)
            MotionEvent.ACTION_POINTER_UP -> firstUp(ev)
            MotionEvent.ACTION_UP -> up(ev)
            MotionEvent.ACTION_CANCEL -> notOurs()
        }
    }

    /** Forgets the touch and the runs under way: nothing of them is reported. */
    fun reset() {
        drop()
        endRuns()
    }

    /** The touch under way isn't a gesture's (a card's, or the system took it). The taps before it were a run of their own. */
    fun notOurs() {
        drop()
        finishTaps()
        endRuns()
    }

    private fun down(ev: MotionEvent, area: Area, watch: Boolean) {
        if (!watch) return notOurs()
        drop()
        this.area = area
        downAt = ev.eventTime
        allDownAt = ev.eventTime
        fingers += Finger(ev.getPointerId(0), ev.x, ev.y)
        corner = cornerAt(ev.x, ev.y)
        // A run of taps ends with a touch somewhere else, or one that comes too late.
        if (taps > 0 && (corner != tapCorner || ev.eventTime - lastTapAt > TAP_GAP_MS)) finishTaps()
        main.removeCallbacks(tapsOver)
        if (corner == null || ev.eventTime - lastTapAt > SEQUENCE_GAP_MS) sequence.clear()
        if (corner != null) main.postDelayed(held, HOLD_MS)
    }

    private fun anotherDown(ev: MotionEvent) {
        move(ev)
        if (fingers.isEmpty()) return
        finishTaps()
        sequence.clear()
        corner = null
        main.removeCallbacks(held)
        // Fingers that don't land together, or after one began to drag, are the dashboard's: a pinch, a second scroll.
        if (moved || fingers.size == MAX_FINGERS || ev.eventTime - downAt > TOGETHER_MS) return drop()
        val n = ev.actionIndex
        fingers += Finger(ev.getPointerId(n), ev.getX(n), ev.getY(n))
        allDownAt = ev.eventTime
        main.postDelayed(held, HOLD_MS)
    }

    /** Where the fingers went. A finger that lands or lifts may say so in the same event, before any other. */
    private fun move(ev: MotionEvent) {
        // Android batches moves: each place the fingers were counts, oldest first, or there and back would look still.
        for (n in 0..ev.historySize) {
            if (fingers.isEmpty()) return
            follow(ev, if (n < ev.historySize) n else NOW)
            step()
        }
    }

    /** The fingers are at a new place. */
    private fun step() {
        if (!moved && fingers.any { hypot(it.x - it.startX, it.y - it.startY) > SLOP_DP * area.density }) {
            moved = true
            main.removeCallbacks(held)
            finishTaps() // the taps before a drag were a run of their own
        }
        // Only two fingers may move, and only side by side.
        if (moved && (fingers.size != 2 || !sideBySide())) drop()
    }

    private fun firstUp(ev: MotionEvent) {
        move(ev)
        if (fingers.isEmpty()) return
        val swipe = if (moved && fingers.size == 2 && ev.eventTime - allDownAt <= SWIPE_MS && sideBySide()) swipe() else null
        drop()
        swipe?.let { made(TouchGesture.TwoFingerSwipe(it)) }
    }

    private fun up(ev: MotionEvent) {
        move(ev)
        val at = corner
        val tap = at != null && fingers.size == 1 && !moved && ev.eventTime - downAt <= TAP_MS
        drop()
        if (tap) return tapped(at!!, ev.eventTime)
        finishTaps()
        endRuns()
    }

    private fun tapped(at: ScreenCorner, now: Long) {
        lastTapAt = now
        // Five taps top left open the settings: a shard never hears of taps there, not even two or three.
        if (at == ScreenCorner.TOP_LEFT) {
            taps = 0
        } else {
            tapCorner = at
            taps++
            main.postDelayed(tapsOver, TAP_GAP_MS)
        }
        if (sequence.lastOrNull() == at) sequence.clear()
        sequence += at
        if (sequence.size > MAX_SEQUENCE) sequence.removeFirst()
        if (sequence.size > 1) made(TouchGesture.CornerSequence(sequence.toList()))
    }

    /** The run of taps is over: two or more are a gesture. */
    private fun finishTaps() {
        main.removeCallbacks(tapsOver)
        val at = tapCorner
        val count = taps
        tapCorner = null
        taps = 0
        if (at != null && count > 1) made(TouchGesture.CornerTaps(at, count))
    }

    /** The fingers were still for [HOLD_MS]. What follows of this touch is no other gesture. */
    private fun holdDone() {
        val at = corner
        val count = fingers.size
        finishTaps() // the taps before a hold were a run of their own
        reset()
        if (count > 1) made(TouchGesture.FingerHold(count)) else if (at != null) made(TouchGesture.CornerHold(at))
    }

    /** This touch is no gesture (any more). */
    private fun drop() {
        main.removeCallbacks(held)
        fingers.clear()
        corner = null
        moved = false
    }

    private fun endRuns() {
        main.removeCallbacks(tapsOver)
        tapCorner = null
        taps = 0
        sequence.clear()
    }

    /** Where the fingers are in [ev], or were at its [sample]th batched move. */
    private fun follow(ev: MotionEvent, sample: Int) {
        for (f in fingers) {
            val n = ev.findPointerIndex(f.id)
            if (n < 0) continue
            f.x = if (sample == NOW) ev.getX(n) else ev.getHistoricalX(n, sample)
            f.y = if (sample == NOW) ev.getY(n) else ev.getHistoricalY(n, sample)
        }
    }

    /** Whether the two fingers still are as they landed, one beside the other: neither closer, farther nor turned. */
    private fun sideBySide(): Boolean {
        val (a, b) = fingers
        val drift = hypot((b.x - a.x) - (b.startX - a.startX), (b.y - a.y) - (b.startY - a.startY))
        return drift <= DRIFT_DP * area.density
    }

    /** Which way both fingers went, far and straight enough; null when they didn't. */
    private fun swipe(): SwipeDirection? {
        val ways = fingers.map { f ->
            val dx = f.x - f.startX
            val dy = f.y - f.startY
            val across = abs(dx) > abs(dy)
            val far = minOf(SWIPE_DP * area.density, (if (across) area.width else area.height) * SWIPE_PART)
            when {
                maxOf(abs(dx), abs(dy)) < far || minOf(abs(dx), abs(dy)) * 2 > maxOf(abs(dx), abs(dy)) -> null
                across -> if (dx < 0) SwipeDirection.LEFT else SwipeDirection.RIGHT
                else -> if (dy < 0) SwipeDirection.UP else SwipeDirection.DOWN
            }
        }
        return ways[0].takeIf { it == ways[1] }
    }

    /** The corner ([x], [y]) is in: squares as large as the settings' own, smaller on a small screen. */
    private fun cornerAt(x: Float, y: Float): ScreenCorner? {
        val side = minOf(SettingsMenu.CORNER_DP * area.density, minOf(area.width, area.height) * CORNER_PART)
        val left = x < side
        val top = y < side
        if (!left && x < area.width - side || !top && y < area.height - side) return null
        return when {
            top -> if (left) ScreenCorner.TOP_LEFT else ScreenCorner.TOP_RIGHT
            else -> if (left) ScreenCorner.BOTTOM_LEFT else ScreenCorner.BOTTOM_RIGHT
        }
    }

    companion object {
        /** The longest a finger is down in a tap. */
        const val TAP_MS = 300L

        /** The longest pause between two taps of a run in one corner; the run is reported this long after its last tap. */
        const val TAP_GAP_MS = 400L

        /** The longest pause between two corners of a sequence. */
        const val SEQUENCE_GAP_MS = 1_200L

        /** How long a hold takes: twice a dashboard card's own hold (500 ms). */
        const val HOLD_MS = 1_000L

        /** Two or three fingers land within this. */
        const val TOGETHER_MS = 250L

        /** The longest a two-finger swipe takes: a drag of a map or a page is slower. */
        const val SWIPE_MS = 700L

        const val MAX_FINGERS = 3
        const val MAX_SEQUENCE = 8

        /** How far a finger may wander and still count as still. */
        const val SLOP_DP = 16f

        /** How far each finger of a swipe goes, or [SWIPE_PART] of the screen if that's less. */
        const val SWIPE_DP = 100f
        const val SWIPE_PART = 0.25f

        /** How much two swiping fingers may drift from how they landed. */
        const val DRIFT_DP = 48f

        /** The most of the shorter side a corner takes. */
        const val CORNER_PART = 0.25f

        /** [follow]'s sample for where the fingers are now. */
        private const val NOW = -1
    }
}
