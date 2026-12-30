/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView

/** Reservations are checked again after each layout, when cards and their layers have real sizes. */
internal class PreparedViewMemory(private val owner: VitroView) {
    private val rejected = HashMap<Int, Long>()

    fun clear() = rejected.clear()

    /**
     * What [index] needs to be tried. One that didn't fit needs [AGAIN_BYTES] more than it took then: a waiting page takes memory
     * itself, so there's less free once it's built and more again once it's gone, and it would be built over and over.
     */
    fun minimum(index: Int): Long = rejected[index]?.plus(AGAIN_BYTES) ?: IdleViewPreparer.MIN_VIEW_BYTES

    /** Whether [next] can start beside the waiting views, without the ones in [leaving]. */
    fun fits(next: Int, budget: IdleViewPreparer.Budget, leaving: List<Int>): Boolean {
        val cache = owner.viewCache
        val stay = cache.preparedViews.filter { it != next && it !in leaving }
        val used = stay.sumOf { cache.preparedBytes[it] ?: IdleViewPreparer.MIN_VIEW_BYTES }
        return stay.size < budget.maxViews && used + minimum(next) <= budget.maxBytes
    }

    /** Drops [index] when the waiting views are over [budget] with it. [again]: walks its tree, not only its last size. */
    fun measure(index: Int, budget: IdleViewPreparer.Budget, again: Boolean = true): Boolean {
        val cache = owner.viewCache
        if (index !in cache.preparedViews || index == owner.currentViewIndex) return false
        val size = cache.preparedBytes[index]?.takeUnless { again } ?: estimateTreeBytes(index)
        cache.preparedBytes[index] = size
        val used = cache.preparedViews.sumOf { cache.preparedBytes[it] ?: IdleViewPreparer.MIN_VIEW_BYTES }
        if (used <= budget.maxBytes && cache.preparedViews.size <= budget.maxViews) return true
        rejected[index] = maxOf(rejected[index] ?: 0L, size)
        owner.keptViews.drop(index)
        return false
    }

    /** Rough memory estimate of built view [index] from its view count, cards, layers, and bitmaps. */
    fun estimateTreeBytes(index: Int): Long {
        var views = 0
        var cards = 0
        var bitmapBytes = 0L
        var layerBytes = 0L
        fun walk(v: View?) {
            if (v == null) return
            views++
            if (v is CardSurface) cards++
            if (v.layerType == View.LAYER_TYPE_HARDWARE && v.width > 0 && v.height > 0) {
                layerBytes += v.width.toLong() * v.height.toLong() * 4L
            }
            bitmapBytes += drawableBytes(v.background)
            if (v is ImageView) bitmapBytes += drawableBytes(v.drawable)
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(owner.viewCache[index])
        walk(owner.viewCache.overlayFrames[index])
        val estimated = BASE_TREE_BYTES + views * PER_VIEW_BYTES + cards * PER_CARD_BYTES + layerBytes + bitmapBytes
        return estimated.coerceAtLeast(IdleViewPreparer.MIN_VIEW_BYTES)
    }

    private fun drawableBytes(d: android.graphics.drawable.Drawable?): Long {
        val bmp = (d as? BitmapDrawable)?.bitmap ?: return 0L
        return if (bmp.isRecycled) 0L else bmp.allocationByteCount.toLong()
    }

    private companion object {
        private const val AGAIN_BYTES = 4L shl 20
        private const val BASE_TREE_BYTES = 2L shl 20
        private const val PER_VIEW_BYTES = 4L shl 10
        private const val PER_CARD_BYTES = 64L shl 10
    }
}
