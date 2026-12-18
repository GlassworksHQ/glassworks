/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.view.ViewGroup
import kotlin.math.abs

/**
 * A view whose CSS height can be a fraction of a device px (#3005): a heading's 25.6 CSS px title line is 38.4 px at
 * 1.5x, where a View is 38. GeckoView keeps the fraction and draws each later edge at its exact position rounded, so the
 * parent that stacks it ([HaGridLayout]) reads the exact height here and rounds the edges after it the same way.
 */
interface ExactHeight {
    /** The view's exact height in device px after its measure, or NaN when its measured height is exact. Layout only. */
    val exactHeightPx: Float

    companion object {
        /**
         * [view]'s exact height, device px, for a [natural] measured height: an [ExactHeight]'s own, inside whole-px
         * wrappers that add only their paddings and margins (a card's visibility wrapper, its containment), when it's
         * within a px of [natural]. NaN when the view reports none (or one a px or more off): the layout keeps main's
         * whole px from it down (#3007: exactness only through a fully exact prefix). Layout only, no allocation.
         */
        fun of(view: View, natural: Int): Double {
            var v: View = view
            var insets = 0
            while (true) {
                if (v is ExactHeight) {
                    val exact = v.exactHeightPx.toDouble() + insets
                    return if (abs(exact - natural) < 1.0) exact else Double.NaN
                }
                val g = v as? ViewGroup ?: return Double.NaN
                if (g.childCount != 1) return Double.NaN
                val c = g.getChildAt(0)
                if (c.visibility == View.GONE) return Double.NaN
                val m = c.layoutParams as? ViewGroup.MarginLayoutParams
                insets += g.paddingTop + g.paddingBottom + (m?.topMargin ?: 0) + (m?.bottomMargin ?: 0)
                v = c
            }
        }

        /**
         * A vertical stack's children (a masonry column's cards, a sections sidebar's sections), laid out top to bottom
         * at whole-px heights, moved to where GeckoView draws them: each at its laid-out top plus the fractions of the
         * [ExactHeight]s above it, rounded half up, while every child above it reports one. From the first that doesn't,
         * the children stay where the stack's own layout put them, as on main. Right after that layout: moves only, no
         * layout, no allocation.
         */
        fun stack(group: ViewGroup) {
            var extra = 0.0
            for (i in 0 until group.childCount) {
                val c = group.getChildAt(i)
                if (c.visibility == View.GONE) continue
                val exact = of(c, c.measuredHeight)
                if (exact.isNaN()) return
                val top = c.top
                val by = ExactOrigin.roundHalfUp(top + extra) - top
                if (by != 0) c.offsetTopAndBottom(by)
                extra += exact - c.measuredHeight
            }
        }

        /**
         * How many px a vertical stack of [ExactHeight] children ([stack]) grows by, after its own measure: its exact
         * bottom rounded half up, never above where [stack] moves its last child, so no child is past its bottom
         * (#3007 review). 0 unless every child reports an exact height. Measure only, no allocation.
         */
        fun grownBy(group: ViewGroup): Int {
            var extra = 0.0
            var lastShift = 0
            for (i in 0 until group.childCount) {
                val c = group.getChildAt(i)
                if (c.visibility == View.GONE) continue
                val exact = of(c, c.measuredHeight)
                if (exact.isNaN()) return 0
                lastShift = ExactOrigin.roundHalfUp(extra)
                extra += exact - c.measuredHeight
            }
            return maxOf(ExactOrigin.roundHalfUp(extra), lastShift)
        }
    }
}
