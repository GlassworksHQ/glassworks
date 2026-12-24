/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.ComponentCallbacks2
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView

/** A card with text somebody typed and hasn't sent: its view isn't dropped by time ([KeptViews]). */
internal interface Draft {
    val hasDraft: Boolean
}

/**
 * Gives back the memory of built views nobody looks at (docs/research/vitro-what-costs-what.md: 21 MB for a typical one and
 * 45 for a heavy one on the S1). [ViewCache] keeps up to three, so that a tab comes back at once.
 *
 * - The one on screen and the [home] view the panel returns to always stay.
 * - Another goes [KEEP_MS] after it left the screen; the one visited last, which somebody may want back, after [KEEP_LAST_MS].
 * - When Android runs low on memory ([lowMemory]) all go at once but the one visited last. Only then do views with web cards
 *   go: their pages load anew. Android 14 and later tell no app in front, so there it's time alone.
 *
 * One view at a time while the main thread is idle, and never under a finger, a sheet, the keyboard or a build. Its cards
 * leave the page a few at a time ([takeApart]): a heavy view's in one go took 137 ms on the Shelly XL. A dropped view is
 * built again as it opens, scrolled to where it was. What a card remembers by itself (a swipe-card's page, a
 * hidden legend entry) starts over, as it does after a change of theme. Main thread.
 */
internal class KeptViews(private val owner: VitroView) {
    /** The view the panel returns to by itself, if it's on this dashboard. */
    var home: () -> Int? = { null }

    /** When each view left the screen, [SystemClock.uptimeMillis]. */
    private val left = HashMap<Int, Long>()
    private var current = -1
    private var visited = -1
    private var low = false
    private var waiting = false
    private var stopped = false
    private val look = Runnable { look() }

    /** Dropped trees with cards still on them, hidden. */
    private val apart = ArrayDeque<View>()
    private val takeApart = Runnable { takeApart() }

    /** View [index] is the one on screen from now on. */
    fun shown(index: Int) {
        if (index == current) return
        if (current >= 0) left[current] = SystemClock.uptimeMillis()
        visited = current
        current = index
        left -= index
        look()
    }

    /** Android's [level] of memory pressure ([ComponentCallbacks2.onTrimMemory]). */
    @Suppress("DEPRECATION")
    fun lowMemory(level: Int) {
        if (level < ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
        low = true
        look()
    }

    /** The page is gone for good: nothing waits for it, and nothing starts to. */
    fun stop() {
        stopped = true
        owner.mainHandler.removeCallbacks(look)
        owner.mainHandler.removeCallbacks(takeApart)
        apart.forEach(::releaseBuildListeners)
        apart.clear()
    }

    /** Drops built view [index], which opens again where it's scrolled to now. */
    fun drop(index: Int) {
        val view = owner.dashboard?.views?.getOrNull(index)
        val y = scrollOf(owner.viewCache[index])?.scrollY ?: 0
        if (view != null && y > 0) owner.viewCache.droppedScrolls[owner.viewCache.viewKey(view)] = y
        left -= index
        apart += owner.forgetView(index, keepIslands = false)
        owner.mainHandler.removeCallbacks(takeApart)
        owner.mainHandler.post(takeApart)
    }

    /** Takes dropped cards off the page for [SLICE_MS], and goes on after the next frame. */
    private fun takeApart() {
        if (owner.session?.stateDraws?.fingerOn == true || owner.scheduler.building != null) {
            if (apart.isNotEmpty()) owner.mainHandler.postDelayed(takeApart, SOON_MS)
            return
        }
        val end = SystemClock.uptimeMillis() + SLICE_MS
        while (apart.isNotEmpty() && SystemClock.uptimeMillis() < end) {
            val tree = apart.first()
            val card = lastCard(tree)
            releaseBuildListeners(card)
            (card.parent as? ViewGroup)?.removeView(card)
            if (card === tree) apart.removeFirst()
        }
        if (apart.isNotEmpty()) owner.mainHandler.postDelayed(takeApart, FRAME_MS)
    }

    /** The last card in [v], or what's left of a layout with none. */
    private fun lastCard(v: View): View =
        if (v is ViewGroup && v !is CardSurface && v.childCount > 0) lastCard(v.getChildAt(v.childCount - 1)) else v

    /** View [index] was built: it goes back to where it was scrolled as it was dropped. */
    fun built(index: Int) {
        val y = owner.dashboard?.views?.getOrNull(index)?.let { owner.viewCache.droppedScrolls.remove(owner.viewCache.viewKey(it)) } ?: return
        scrollOf(owner.viewCache[index])?.let { owner.scrollOnLayout(it, y) }
    }

    private fun look() {
        owner.mainHandler.removeCallbacks(look)
        if (stopped) return
        val next = owner.viewCache.keys.filter { it != current && it != home() }.map { it to dueIn(it) }.minByOrNull { it.second }
        if (next == null || next.second > 0) low = false
        if (next == null || next.second == Long.MAX_VALUE) return
        when {
            next.second > 0 -> owner.mainHandler.postDelayed(look, next.second)
            busy() -> owner.mainHandler.postDelayed(look, BUSY_MS)
            !waiting -> {
                waiting = true
                Looper.myQueue().addIdleHandler {
                    waiting = false
                    if (!stopped && !busy() && next.first != current && next.first in owner.viewCache) drop(next.first)
                    look()
                    false
                }
            }
        }
    }

    /** In how many ms view [index] may go; [Long.MAX_VALUE]: not by itself. */
    private fun dueIn(index: Int): Long {
        val tree = owner.viewCache[index] ?: return Long.MAX_VALUE
        if (low && index != visited) return 0
        if (holds(tree) || owner.viewCache.overlayFrames[index]?.let(::holds) == true) return Long.MAX_VALUE
        val since = SystemClock.uptimeMillis() - left.getOrPut(index) { SystemClock.uptimeMillis() }
        return ((if (index == visited) KEEP_LAST_MS else KEEP_MS) - since).coerceAtLeast(0)
    }

    private fun holds(v: View): Boolean =
        v is dev.glassworks.engine.vitro.cards.IslandCard || (v as? Draft)?.hasDraft == true ||
            v is ViewGroup && (0 until v.childCount).any { holds(v.getChildAt(it)) }

    private fun busy(): Boolean = owner.session?.stateDraws?.fingerOn == true || owner.sheetOpen ||
        owner.scheduler.building != null || owner.findFocus() is EditText

    private fun scrollOf(tree: View?): ScrollView? = when (tree) {
        is ScrollView -> tree
        is ViewGroup -> (0 until tree.childCount).firstNotNullOfOrNull { tree.getChildAt(it) as? ScrollView }
        else -> null
    }

    companion object {
        const val KEEP_MS = 10 * 60_000L
        const val KEEP_LAST_MS = 30 * 60_000L
        private const val BUSY_MS = 5_000L
        private const val SOON_MS = 250L
        private const val SLICE_MS = 8L
        private const val FRAME_MS = 16L
    }
}
