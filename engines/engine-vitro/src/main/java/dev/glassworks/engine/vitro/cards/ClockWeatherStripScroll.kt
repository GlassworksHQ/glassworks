/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import dev.glassworks.engine.vitro.ui.rtlByHand

/** Keeps an overflowing RTL strip anchored at its right edge initially and across refills/resizes (#3112). */
internal class RtlStripScroll(context: Context, private val stripRow: View) : HorizontalScrollView(context) {
    private var rtlAnchored = false
    private var rightOffset = 0
    private var syncing = false
    private var lastMax = -1
    private var lastWidth = -1

    init {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
        addView(stripRow, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    private fun maxScroll(): Int = (stripRow.width - (width - paddingLeft - paddingRight)).coerceAtLeast(0)

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (!syncing && rtlAnchored && rtlByHand(this)) {
            rightOffset = (maxScroll() - l).coerceAtLeast(0)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val prevScrollX = scrollX
        // HorizontalScrollView.onLayout can clamp scrollX during resize; ignore that clamp as user scrolling.
        syncing = true
        try { super.onLayout(changed, l, t, r, b) } finally { syncing = false }
        if (!rtlByHand(this)) {
            rtlAnchored = false
            rightOffset = 0
            lastMax = -1
            lastWidth = -1
            return
        }
        val max = maxScroll()
        if (!rtlAnchored) {
            rtlAnchored = true
            rightOffset = 0
        }
        val target = (max - rightOffset).coerceIn(0, max)
        val geometryChanged = max != lastMax || width != lastWidth || scrollX != prevScrollX || scrollX != target
        lastMax = max
        lastWidth = width
        if (geometryChanged) {
            syncing = true
            try {
                if (scrollX != target) scrollTo(target, scrollY)
                // Stop any running OverScroller on resize/clamp: Android 12+ can absorb fling(0) during an edge
                // stretch. Two zero-delta calls hit abortAnimation() unconditionally.
                smoothScrollBy(0, 0)
                smoothScrollBy(0, 0)
            } finally {
                syncing = false
            }
        }
    }
}
