/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup

/**
 * How fast the page in front goes on building while somebody moves it. Its first screen shows long before its last card is
 * made ([SlicedBuild]), so a finger often finds it at work, and each chunk of cards would take the frames the finger needs.
 *
 * While the page moves ([moving]: under a finger, in the fling after it, by a wheel, a key or TalkBack) it goes on in small
 * steps: one card a frame, a long list a few rows at a time ([prepareInHand]). A step is left out
 * - in the frame after one that had no time to spare: always with [READY_SCREENS] of finished cards below what's seen, else
 *   [SKIPS_MAX] times in a row;
 * - for a big card that can't be made in parts (a graph, a map), until the page stands: small ones go past it.
 * None is left out once the end of the finished cards is about to come into view. Once [EMPTY_DP] of the place of one that isn't made
 * are in view, it's the next one, and the page builds as fast as one that stands: a rough frame is better than an empty spot.
 *
 * It ends by itself: a finger that rests, or a page that stands still, for [STILL_MS] gets the rest at full pace, and after
 * [WAIT_MAX] of them no step is left out for what's ready or for a card's size. Main thread only.
 */
internal class HandPace(private val page: VitroView) {
    private var movedAt = NEVER
    private var waited = 0
    private var skipped = 0

    /** The main thread's own work, ms. Not its waiting for the graphics, which takes most of a frame in a glide and leaves it free. */
    var workClock: () -> Long = SystemClock::currentThreadTimeMillis
    private var beganAt = NEVER

    /** A graph that's to be drawn for the first time asks for a frame without a step ([GraphTurns]), and has it. */
    var graphAsks = false
    var graphHasFrame = false

    /** The frame before a step begins. */
    fun frameBegins() {
        beganAt = workClock()
    }

    fun onTouch(ev: MotionEvent) {
        if (ev.actionMasked != MotionEvent.ACTION_CANCEL) moved()
    }

    /** The page moved, or something that moves it came. */
    fun moved() {
        if (!moving) waited = 0
        movedAt = SystemClock.uptimeMillis()
    }

    val moving: Boolean get() = movedAt != NEVER && SystemClock.uptimeMillis() - movedAt < STILL_MS

    /** What [b] may take of this frame, ms: 0 for nothing, null for its usual share. */
    fun share(b: SlicedBuild): Long? {
        val frameMs = if (beganAt == NEVER) 0L else workClock() - beganAt
        beganAt = NEVER
        val scroll = page.currentScroll()
        val empty = movedAt != NEVER && scroll != null && emptyOneFirst(b, scroll)
        if (!moving || empty) {
            skipped = 0
            graphAsks = false
            return null
        }
        if (graphAsks) {
            graphAsks = false
            graphHasFrame = true
            return 0L
        }
        val wait = scroll?.let { leavesOut(b, it.height, ahead(b, it), busy = frameMs >= BUSY_MS) } == true
        skipped = if (wait) skipped + 1 else 0
        return if (wait) 0L else STEP_MS
    }

    /** Whether this frame goes without a step, with [ahead] px of finished cards below the [height] that's seen. */
    private fun leavesOut(b: SlicedBuild, height: Int, ahead: Int, busy: Boolean): Boolean {
        if (ahead <= height / NEAR_PART) return false
        val big = b.steps.firstOrNull()?.big == true && !smallOneFirst(b)
        if (waited < WAIT_MAX && (big || busy && ahead >= height * READY_SCREENS)) {
            waited++
            return true
        }
        return busy && skipped < SKIPS_MAX
    }

    private val CardStep.big: Boolean get() = !card.needsParts() && BuildScheduler.isHeavyCard(card)

    /** The next small card goes ahead of the big one that waits: each has its own place. Not one of a row that comes in one go. */
    private fun smallOneFirst(b: SlicedBuild): Boolean {
        val steps = b.steps
        val at = (1 until minOf(steps.size, LOOK_AT)).firstOrNull { !steps[it].big && !steps[it].joinsNext && !steps[it - 1].joinsNext } ?: return false
        steps.addFirst(steps.removeAt(at))
        return true
    }

    private fun emptyInView(b: SlicedBuild, scroll: ViewGroup) = ahead(b, scroll) <= -EMPTY_DP * page.resources.displayMetrics.density

    /** Nobody has moved the page for a while, no finger is on it, and no card's place in view is empty. */
    val quiet: Boolean get() {
        if (page.session?.stateDraws?.fingerOn == true || movedAt != NEVER && SystemClock.uptimeMillis() - movedAt < QUIET_MS) return false
        val b = page.scheduler.building?.takeIf { it.foreground } ?: return true
        return page.currentScroll()?.let { emptyInView(b, it) } != true
    }

    /** Whether a card's place is in view and empty. The highest one is made next, but for one of a row that comes in one go. */
    private fun emptyOneFirst(b: SlicedBuild, scroll: ViewGroup): Boolean {
        val (at, y) = highest(b, scroll) ?: return false
        if (y - scroll.scrollY - scroll.height > -EMPTY_DP * page.resources.displayMetrics.density) return false
        val steps = b.steps
        if (at > 0 && !steps[at].joinsNext && !steps[at - 1].joinsNext) steps.addFirst(steps.removeAt(at))
        return true
    }

    /** How far below what's seen the first card still to come has its place, px. */
    internal fun ahead(b: SlicedBuild, scroll: ViewGroup): Int =
        highest(b, scroll)?.let { (_, y) -> y - scroll.scrollY - scroll.height } ?: Int.MAX_VALUE

    /** Which of the next steps has the highest place, and its top in the page; null when every one is in a hidden section. */
    private fun highest(b: SlicedBuild, scroll: ViewGroup): Pair<Int, Int>? {
        var bestAt = -1
        var bestTop = Int.MAX_VALUE
        for (i in 0 until minOf(b.steps.size, LOOK_AT)) {
            val y = topOf(b.steps[i], scroll) ?: continue
            if (y < bestTop) {
                bestTop = y
                bestAt = i
            }
        }
        return if (bestAt < 0) null else bestAt to bestTop
    }

    private fun topOf(step: CardStep, scroll: ViewGroup): Int? {
        val content = scroll.getChildAt(0)
        val slot = step.slot
        return if (content == null || slot == null) scroll.scrollY + scroll.height else topIn(content, slot)
    }

    /**
     * Where [slot] is in [content]: one that takes no place yet, under the last card before it that is laid out.
     * Null when a view around [slot] up to [content] is [View.GONE] (a hidden section: its slots have no place).
     */
    private fun topIn(content: View, slot: View): Int? {
        val parent = slot.parent as? ViewGroup ?: return 0
        var ancestorY = 0
        var v: View = parent
        while (v !== content) {
            if (v.visibility == View.GONE) return null
            ancestorY += v.top
            v = v.parent as? View ?: return 0
        }
        val y = if (slot.visibility != View.GONE) slot.top else {
            (parent.indexOfChild(slot) - 1 downTo 0).map(parent::getChildAt).firstOrNull { it.visibility != View.GONE && it.height > 0 }?.bottom ?: 0
        }
        return ancestorY + y
    }

    companion object {
        /** Nothing moved for so long: the finger rests, or the page stands. */
        const val STILL_MS = 120L

        /** So much of a screen ready below what's seen is enough for now. */
        const val READY_SCREENS = 1

        /** So many steps are left out in one go of moving for what's ready or for a card's size: about 2 s. */
        const val WAIT_MAX = 120

        /** A step in a frame that also scrolls. */
        const val STEP_MS = 5L

        /** A frame with so much work had nothing to spare, and how many steps in a row are left out for that. */
        const val BUSY_MS = 10L
        const val SKIPS_MAX = 2

        /** This part of a screen from the end of what's ready, no step is left out. */
        const val NEAR_PART = 4

        /** So much of an empty place is seen as one: less is hardly more than the space between two cards. */
        const val EMPTY_DP = 48

        /** Long enough that it isn't a frame that took its time under a moving finger. */
        const val QUIET_MS = 300L

        /** The steps come down the page: the first ones have the highest places, a column each. */
        private const val LOOK_AT = 12
        private const val NEVER = Long.MIN_VALUE
    }
}

/** Runs [task] once the page is [HandPace.quiet], or after a good 5 s: what builds the whole page again would stop it under the finger. */
internal fun VitroView.onceStill(tries: Int = 40, task: () -> Unit) {
    if (tries == 0 || scheduler.hand.quiet) task() else postDelayed({ onceStill(tries - 1, task) }, HandPace.STILL_MS)
}
