/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.ComponentCallbacks2
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.ChartLabels

/** A card somebody types in: its view isn't dropped by time while it has text that wasn't sent ([KeptViews]). */
internal interface Draft {
    /** The text, empty without any. */
    var draft: String

    /** Which card it is, as the view is built again: its config. */
    val draftKey: String
}

/**
 * Gives back the memory of built views nobody looks at (docs/research/vitro-what-costs-what.md: 21 MB for a typical one and
 * 45 for a heavy one on the S1). [ViewCache] keeps up to three, so that a tab comes back at once.
 *
 * - The one on screen and the [home] view the panel returns to always stay.
 * - Another goes [KEEP_MS] after it left the screen, long enough that a tab in use is never slow by day. The one visited
 *   last, which somebody may want back, stays. The time the screensaver or a dark screen covers the dashboard doesn't
 *   count ([covered]): nothing can be built then, and the first tap after it should be as quick as before.
 * - One nobody has opened yet ([IdleViewPreparer]) doesn't go by time: it's small, and it's there for that first tap. A
 *   view that goes by time may be prepared again, in that smaller form.
 * - When Android runs low on memory ([lowMemory]) they all go at once, the last visited too. Only then do views with web
 *   cards go: their pages load anew. Android 14 and later tell no app in front, so there it's time alone.
 *
 * One view at a time while the main thread is idle, and never under a finger, a sheet or a build, nor by time while somebody types. Its cards
 * leave the page a few at a time ([takeApart]): a heavy view's in one go took 137 ms on the Shelly XL. A dropped view is
 * built again as it opens, scrolled to where it was, with the text that wasn't sent. What a card remembers by itself (a swipe-card's page, a
 * hidden legend entry) starts over, as it does after a change of theme. Main thread.
 */
internal class KeptViews(private val owner: VitroView) {
    /** The view the panel returns to by itself, if it's on this dashboard. */
    var home: () -> Int? = { null }

    /** The dashboard left last, for a moment longer. */
    val shelf = DashboardShelf(owner)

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
    val hasPendingDrops: Boolean get() = apart.isNotEmpty()
    private val takeApart = Runnable { takeApart() }

    /** The time a slice goes by (tests). */
    internal var clock: () -> Long = SystemClock::uptimeMillis

    /** Since when the screensaver or a dark screen covers the dashboard, [SystemClock.uptimeMillis]; -1 while neither does. */
    private var coveredAt = -1L

    /** The dashboard is covered now, or isn't any more: no view gets older meanwhile. */
    fun covered(covered: Boolean) {
        if (covered == (coveredAt >= 0)) return
        val now = SystemClock.uptimeMillis()
        owner.mainHandler.removeCallbacks(look)
        if (covered) {
            coveredAt = now
            return
        }
        // A view left while it was covered starts from now.
        for (entry in left) entry.setValue(minOf(now, entry.value + now - coveredAt))
        coveredAt = -1
        // Not as the panel wakes: a look goes through every card of the built views.
        if (!stopped) owner.mainHandler.postDelayed(look, BUSY_MS)
    }

    /** View [index] is the one on screen from now on. */
    fun shown(index: Int) {
        if (index == current) return
        if (current >= 0) left[current] = SystemClock.uptimeMillis()
        visited = current
        current = index
        left -= index
        look()
    }

    /**
     * Android's [level] of memory pressure ([ComponentCallbacks2.onTrimMemory]). Two of them only say that the app isn't in
     * front, `UI_HIDDEN` and `BACKGROUND`, the ones Android 14 and later still sends.
     */
    @Suppress("DEPRECATION")
    fun lowMemory(level: Int) {
        ChartLabels.drop()
        val runningLow = level in ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW until ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        if (!runningLow && level < ComponentCallbacks2.TRIM_MEMORY_MODERATE) return
        low = true
        shelf.clear()
        owner.idlePreparer.onLowMemory()
        owner.backdropController.glass.lowMemory()
        owner.shell.dropLayer()
        owner.popUps.sheet?.releaseSlideLayer()
        look()
    }

    /** The page is gone for good: nothing waits for it, and nothing starts to. */
    fun stop() {
        stopped = true
        shelf.stopTimers()
        owner.idlePreparer.stop()
        owner.mainHandler.removeCallbacks(look)
        owner.mainHandler.removeCallbacks(takeApart)
        apart.clear()
    }

    /** Drops built view [index], which opens again as it is now: scrolled to the same place, with the same text typed. */
    fun drop(index: Int) {
        remember(index)
        left -= index
        val trees = owner.forgetView(index, keepIslands = false)
        // All of it stops listening now: a card still on the page could make new ones for a change that comes meanwhile.
        trees.forEach(::releaseBuildListeners)
        apart += trees
        owner.mainHandler.removeCallbacks(takeApart)
        owner.mainHandler.post(takeApart)
    }

    /** Every built view is about to go, to be built in another theme: each comes back scrolled as it is, with the text typed in it. */
    fun rememberAll() = owner.viewCache.keys.toList().forEach(::remember)

    /** Built view [index] goes: where it's scrolled and the text that wasn't sent wait for it to be built again. */
    fun remember(index: Int) {
        val cache = owner.viewCache
        // An unshown prepared view has no user scroll or typed text to save.
        if (index in cache.preparedViews) return
        val key = owner.dashboard?.views?.getOrNull(index)?.let(cache::viewKey) ?: return
        val scroll = scrollOf(cache[index])
        val scrollY = (scroll as? ViewportCull.Scroller)?.restoreTargetY?.takeIf { it > 0 } ?: scroll?.scrollY ?: 0
        if (scrollY > 0) cache.droppedScrolls[key] = scrollY
        // Of a view still being built, nobody can tell yet how many cards are alike ([drafts]).
        if (owner.scheduler.building?.index == index) return
        val drafts = drafts(index).filterValues { it.draft.isNotBlank() }.mapValues { it.value.draft }
        if (drafts.isNotEmpty()) cache.droppedDrafts[key] = drafts
    }

    /** Takes dropped cards off the page for [SLICE_MS], and goes on after the next frame. */
    private fun takeApart() {
        if (owner.session?.stateDraws?.fingerOn == true || owner.scheduler.building != null) {
            if (apart.isNotEmpty()) owner.mainHandler.postDelayed(takeApart, SOON_MS)
            return
        }
        val end = clock() + SLICE_MS
        while (apart.isNotEmpty() && clock() < end) {
            val tree = apart.first()
            val card = lastCard(tree)
            (card.parent as? ViewGroup)?.removeView(card)
            if (card === tree) apart.removeFirst()
        }
        if (apart.isNotEmpty()) owner.mainHandler.postDelayed(takeApart, FRAME_MS)
        else owner.idlePreparer.onDropsFinished()
    }

    /** The last card in [v], or what's left of a layout with none. */
    private fun lastCard(v: View): View =
        if (v is ViewGroup && v !is CardSurface && v.childCount > 0) lastCard(v.getChildAt(v.childCount - 1)) else v

    // A tab switch shouldn't have to walk the view tree looking for the handful of cards that can hold drafts.
    private val editors = java.util.WeakHashMap<Draft, Unit>()
    fun noteEditor(editor: Draft) { editors[editor] = Unit }

    fun startAtTop(index: Int, key: String) {
        val cache = owner.viewCache
        if (!cache.droppedDrafts[key].isNullOrEmpty()) return
        cache.droppedScrolls.remove(key)
        val tree = cache[index] ?: return
        val scroll = scrollOf(tree) as? ViewportCull.Scroller ?: return
        if (scroll.scrollY == 0 && scroll.cancelRestore == null) return
        for (editor in editors.keys) {
            var v = editor as? View
            while (v != null) {
                if (v === tree || v === cache.overlayFrames[index]) {
                    if (editor.draft.isNotBlank()) return
                    break
                }
                v = v.parent as? View
            }
        }
        scroll.startAtTop()
    }

    fun scrollToTop(index: Int) {
        (scrollOf(owner.viewCache[index]) as? ViewportCull.Scroller)?.startAtTop()
    }

    private fun ViewportCull.Scroller.startAtTop() {
        cancelRestore?.invoke()
        scrollTo(0, 0)
    }

    /** View [index] is being built: it goes back to where it was scrolled as it was dropped, as soon as it's tall enough. */
    fun built(index: Int) {
        val y = owner.dashboard?.views?.getOrNull(index)?.let { owner.viewCache.droppedScrolls[owner.viewCache.viewKey(it)] } ?: return
        scrollOf(owner.viewCache[index])?.let { owner.scrollOnLayout(it, y) }
    }

    /** All of view [index] is built: the text comes back, and nothing is kept for it. Until then somebody may leave again. */
    fun finished(index: Int) {
        val key = owner.dashboard?.views?.getOrNull(index)?.let(owner.viewCache::viewKey) ?: return
        owner.viewCache.droppedScrolls -= key
        val texts = owner.viewCache.droppedDrafts.remove(key) ?: return
        for ((card, d) in drafts(index)) if (d.draft.isEmpty()) texts[card]?.let { d.draft = it }
    }

    /** The cards of view [index] somebody types in, by their config and their place among how many with the same one. */
    private fun drafts(index: Int): Map<String, Draft> =
        (drafts(owner.viewCache[index]) + drafts(owner.viewCache.overlayFrames[index])).groupBy { it.draftKey }
            .flatMap { (config, same) -> same.mapIndexed { i, d -> "$i/${same.size} $config" to d } }.toMap()

    private fun drafts(v: View?): List<Draft> =
        if (v is Draft) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { drafts(g.getChildAt(it)) } }.orEmpty()

    private fun mayDrop(index: Int): Boolean =
        index != current && (index != home() || index in owner.viewCache.preparedViews)

    private fun look() {
        owner.mainHandler.removeCallbacks(look)
        if (stopped || coveredAt >= 0 && !low) return
        val next = owner.viewCache.keys.filter(::mayDrop)
            .map { it to dueIn(it) }
            .minWithOrNull(compareBy<Pair<Int, Long>> { it.second }.thenBy { it.first !in owner.viewCache.preparedViews })
        if (next == null || next.second > 0) low = false
        if (next == null || next.second == Long.MAX_VALUE) return
        when {
            next.second > 0 -> owner.mainHandler.postDelayed(look, next.second)
            busy() -> owner.mainHandler.postDelayed(look, BUSY_MS)
            !waiting -> {
                waiting = true
                Looper.myQueue().addIdleHandler {
                    waiting = false
                    if (!stopped && !busy() && mayDrop(next.first) && dueIn(next.first) == 0L && (low || coveredAt < 0)) {
                        drop(next.first)
                        if (!low) owner.idlePreparer.onVisitedDropped()
                    }
                    look()
                    false
                }
            }
        }
    }

    /** In how many ms view [index] may go; [Long.MAX_VALUE]: not by itself. */
    private fun dueIn(index: Int): Long {
        val tree = owner.viewCache[index] ?: return Long.MAX_VALUE
        if (low) return 0
        if (index == visited || index in owner.viewCache.preparedViews) return Long.MAX_VALUE
        if (holds(tree) || owner.viewCache.overlayFrames[index]?.let(::holds) == true) return Long.MAX_VALUE
        val since = SystemClock.uptimeMillis() - left.getOrPut(index) { SystemClock.uptimeMillis() }
        return (KEEP_MS - since).coerceAtLeast(0)
    }

    private fun holds(v: View): Boolean =
        v is dev.glassworks.engine.vitro.cards.IslandCard || (v as? Draft)?.draft?.isNotBlank() == true ||
            v is ViewGroup && (0 until v.childCount).any { holds(v.getChildAt(it)) }

    private fun busy(): Boolean = owner.session?.stateDraws?.fingerOn == true || owner.sheetOpen ||
        owner.scheduler.building != null || !low && owner.typedWithin(BUSY_MS)

    private fun scrollOf(tree: View?): ScrollView? = when (tree) {
        is ScrollView -> tree
        is ViewGroup -> (0 until tree.childCount).firstNotNullOfOrNull { tree.getChildAt(it) as? ScrollView }
        else -> null
    }

    companion object {
        /** Whether the card a draft is kept for was the only one like it. */
        fun onlyOne(draft: String): Boolean = draft.startsWith("0/1 ")

        const val KEEP_MS = 30 * 60_000L
        private const val BUSY_MS = 5_000L
        private const val SOON_MS = 250L
        private const val SLICE_MS = 8L
        private const val FRAME_MS = 16L
    }
}
