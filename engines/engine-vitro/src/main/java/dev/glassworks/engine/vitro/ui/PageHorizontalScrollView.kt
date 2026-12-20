/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.widget.HorizontalScrollView

/**
 * A sideways scroller (`overflow-x: auto`) in the page's direction: in a right-to-left page ([pageRtl]) it opens at its
 * right end, where the row's first item is, and keeps its place counted from that end, as CSS's `scrollLeft` counts a
 * right-to-left box's. Only the reader's own scroll moves that place: a layout's clamping and this placing keep it, so a
 * narrower row (or a loading one) gives the wider one its place back. A left-to-right page scrolls as Android does.
 */
internal open class PageHorizontalScrollView(context: Context) : HorizontalScrollView(context) {
    /** In a right-to-left page, how far the row is scrolled from its right end, px. */
    private var fromEnd = 0
    private var laying = false
    private var lastRange = -1

    private fun maxScroll() = ((getChildAt(0)?.width ?: 0) - width).coerceAtLeast(0)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        laying = true
        try {
            super.onLayout(changed, l, t, r, b)
            if (pageRtl(this)) {
                val max = maxScroll()
                val x = max - fromEnd.coerceAtMost(max)
                if (scrollX != x) scrollTo(x, 0)
                // scrollTo leaves the old absolute fling running on Android 10. Rebase it at the restored
                // position only when the range changes, so an ordinary layout leaves a live fling alone.
                if (lastRange >= 0 && lastRange != max) {
                    // fling() also moves keyboard focus. A zero-distance scroll replaces the animation
                    // without selecting a focus target. In touch mode, finish immediately for the next tap.
                    if (isInTouchMode) fling(0) else smoothScrollBy(0, 0)
                }
                lastRange = max
            }
        } finally {
            laying = false
        }
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (!laying && pageRtl(this)) fromEnd = maxScroll() - l
    }
}
