/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView

/** Reservations are checked again after each layout, when cards and their layers have real sizes. */
internal class PreparedViewMemory(private val owner: VitroView, private val clock: () -> Long = SystemClock::uptimeMillis) {
    /** A view that went as it didn't fit: its size by then, and the room there was for it before it was built. */
    private class Rejected(val size: Long, val room: Long, val at: Long)

    /** The [budget] as a view was about to be built, and when its tree last grew. */
    private class Start(val budget: Long, var at: Long)

    private val rejected = HashMap<Int, Rejected>()
    private val before = HashMap<Int, Start>()

    /** From when the memory of a view that was too large counts as free again. Until then the others look too large as well. */
    var settledAt = 0L
        private set

    fun clear() {
        rejected.clear()
        before.clear()
    }

    /** [index] is built now, with [budget] as it is without it. */
    fun starts(index: Int, budget: IdleViewPreparer.Budget) {
        before[index] = Start(budget.maxBytes, clock())
    }

    /**
     * The room [index] needs to be tried, beside the views that stay. A waiting view takes memory itself, much more than its
     * [estimateTreeBytes]: once it's gone there's as much again as before it was built. So one that didn't fit waits for clearly
     * more room than there was then: more free memory, or fewer views beside it. Or for [AGAIN_MS], as memory may have been short
     * for another reason.
     */
    private fun minimum(index: Int): Long {
        val last = rejected[index] ?: return IdleViewPreparer.MIN_VIEW_BYTES
        val more = if (clock() - last.at < AGAIN_MS) last.room + AGAIN_BYTES else 0L
        return maxOf(IdleViewPreparer.MIN_VIEW_BYTES, last.size, more)
    }

    /** Whether [next] can start beside the waiting views, without the ones in [leaving]. */
    fun fits(next: Int, budget: IdleViewPreparer.Budget, leaving: List<Int>): Boolean {
        val cache = owner.viewCache
        val stay = cache.preparedViews.filter { it != next && it !in leaving }
        val used = stay.sumOf { cache.preparedBytes[it] ?: IdleViewPreparer.MIN_VIEW_BYTES } + owner.shelf.totalBytes
        return stay.size < budget.maxViews && used + minimum(next) <= budget.maxBytes
    }

    /** Drops [index] when the waiting views are over [budget] with it. [again]: walks its tree, not only its last size. */
    fun measure(index: Int, budget: IdleViewPreparer.Budget, again: Boolean = true): Boolean {
        val cache = owner.viewCache
        if (index !in cache.preparedViews || index == owner.currentViewIndex) return false
        val size = cache.preparedBytes[index]?.takeUnless { again } ?: estimateTreeBytes(index)
        cache.preparedBytes[index] = size
        val now = clock()
        if (again) before[index]?.at = now
        val used = cache.preparedViews.sumOf { cache.preparedBytes[it] ?: IdleViewPreparer.MIN_VIEW_BYTES } + owner.shelf.totalBytes
        if (used <= budget.maxBytes && cache.preparedViews.size <= budget.maxViews) {
            rejected -= index
            return true
        }
        if (used > budget.maxBytes) {
            // One that waited for a while goes as memory got short, not for what it took itself: it's back once there's more.
            val start = before[index]?.takeIf { now - it.at < SETTLE_MS }
            rejected[index] = Rejected(size, room = (start?.budget ?: budget.maxBytes) - (used - size), at = now)
            // It used up free memory as it was built. A finished one goes as memory got short, and one too large by its size
            // alone took none from the others: nothing to wait for then.
            if (again && start != null && start.budget > budget.maxBytes) settledAt = now + SETTLE_MS
        }
        owner.keptViews.drop(index)
        return false
    }

    /** Rough memory estimate of built view [index] from its view count, cards, layers, and bitmaps. */
    fun estimateTreeBytes(index: Int, includeLayers: Boolean = true): Long {
        var views = 0
        var cards = 0
        var bitmapBytes = 0L
        var layerBytes = 0L
        fun walk(v: View?) {
            if (v == null) return
            views++
            if (v is CardSurface) cards++
            if (includeLayers && v.layerType == View.LAYER_TYPE_HARDWARE && v.width > 0 && v.height > 0) {
                layerBytes += v.width.toLong() * v.height.toLong() * 4L
            }
            bitmapBytes += drawableBytes(v.background)
            if (v is ImageView) bitmapBytes += drawableBytes(v.drawable)
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(owner.viewCache[index])
        owner.viewCache.unfinished[index]?.steps?.forEach { walk(it.parts?.tree) }
        walk(owner.viewCache.overlayFrames[index])
        val estimated = BASE_TREE_BYTES + views * PER_VIEW_BYTES + cards * PER_CARD_BYTES + layerBytes + bitmapBytes
        return estimated.coerceAtLeast(IdleViewPreparer.MIN_VIEW_BYTES)
    }

    private fun drawableBytes(d: android.graphics.drawable.Drawable?): Long {
        val bmp = (d as? BitmapDrawable)?.bitmap ?: return 0L
        return if (bmp.isRecycled) 0L else bmp.allocationByteCount.toLong()
    }

    private companion object {
        /** What one view fewer frees at least. */
        private const val AGAIN_BYTES = IdleViewPreparer.MIN_VIEW_BYTES
        private const val AGAIN_MS = 60 * 60_000L

        /** Android's free memory follows a tree that was built or dropped within this time. */
        private const val SETTLE_MS = 5_000L
        private const val BASE_TREE_BYTES = 2L shl 20
        private const val PER_VIEW_BYTES = 4L shl 10
        private const val PER_CARD_BYTES = 64L shl 10
    }
}
