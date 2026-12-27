/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.displayHeightPx
import org.json.JSONObject

/**
 * Pure geometry and sizing calculations for [WebIslandCardView]: page view layout params, overflow room within the
 * enclosing dashboard/scroller, sections-grid fractional cell trim, backdrop placement, and capped island heights.
 */
internal object IslandGeometry {
    /**
     * The page view's layout in the island: [heightPx] tall and [bottomPx] more below it, the island's width and
     * [endPx] more past its end. A negative end margin, so the view follows the island's width as it lays out, with
     * nothing to tell the page. The island keeps its own height (its grid slot measures it exactly) and lays the
     * taller view out from its top, so the view runs past its bottom over whatever lies below, which it doesn't push.
     */
    fun pageParams(heightPx: Int, endPx: Int, bottomPx: Int = 0): FrameLayout.LayoutParams =
        FrameLayout.LayoutParams(MATCH_PARENT, if (heightPx > 0 && bottomPx > 0) heightPx + bottomPx else heightPx).apply {
            if (endPx > 0) rightMargin = -endPx
        }

    /**
     * How far below [view] the view it scrolls in reaches, device px: as far as the page's view may go
     * (`overflowBottomPx`). In a scrolling view that is the bottom of what it scrolls, not of the screen, so the reach
     * doesn't change as it scrolls; elsewhere the dashboard's own bottom. A dashboard view makes what it scrolls as tall as its
     * cards need ([dev.glassworks.engine.vitro.ui.ReachingScrollView]). 0 before the island is laid out in a window.
     */
    fun roomBelow(view: View): Int {
        if (!view.isAttachedToWindow || view.height <= 0) return 0
        val ancestors = generateSequence(view.parent) { it.parent }
        val scroller = ancestors.firstOrNull { it is ScrollView || it is VitroView }
        val bound = (scroller as? ScrollView)?.takeIf { it.childCount > 0 }?.getChildAt(0)
            ?: scroller as? View ?: view.rootView ?: return 0
        val mine = IntArray(2)
        val its = IntArray(2)
        view.getLocationInWindow(mine)
        bound.getLocationInWindow(its)
        return (its[1] + bound.height - (mine[1] + view.height)).coerceAtLeast(0)
    }

    /**
     * How far past [view]'s end the dashboard reaches, device px: as far as the page's view may go (`overflowEndPx`),
     * since HA's page shows nothing past the screen. 0 before the island is laid out in a window.
     */
    fun roomPastEnd(view: View): Int {
        if (!view.isAttachedToWindow || view.width <= 0) return 0
        val root = generateSequence(view.parent) { it.parent }.firstOrNull { it is VitroView } as? View
            ?: view.rootView ?: return 0
        val mine = IntArray(2)
        val its = IntArray(2)
        view.getLocationInWindow(mine)
        root.getLocationInWindow(its)
        return (its[0] + root.width - (mine[0] + view.width)).coerceAtLeast(0)
    }

    /**
     * How much narrower than [view] its card's cell is on HA's page, CSS px: the cell's exact width
     * ([HaGridLayout.LayoutParams.exactWidthCss], of the grid child the island fills, less what that child pads around
     * it) short of the island's whole device px, when that's less than one device px. 0 outside a sections grid, for a
     * full-viewport island, for an island beside other cards in its cell (a horizontal stack's: its share of the
     * fraction isn't its own to take), or when the cell and the island differ by more (another layout, not the cell's
     * rounding). apexcharts-card sizes its chart from its box's `clientWidth`, a whole CSS px: in a 497.8 px cell the
     * chart's box is 496.47 px on HA's page, `clientWidth` 496, and was 496.67 in a 498 px island, 497, so the donut was
     * a px wider and 1.6 device px taller (device parity run, `w498/x-census-apexcharts-card-donut-title`).
     */
    fun exactTrimCss(view: View, dp: Float): Float {
        if (view.width <= 0) return 0f
        var v: View = view
        while (true) {
            val lp = v.layoutParams
            if (lp is HaGridLayout.LayoutParams) {
                if (lp.exactWidthCss.isNaN()) return 0f
                val exact = lp.exactWidthCss - (v.width - view.width) / dp
                val trim = view.width / dp - exact
                return if (trim * dp > 0.001f && trim * dp < 1f) Math.round(trim * 1000.0).toFloat() / 1000f else 0f
            }
            val p = v.parent as? ViewGroup ?: return 0f
            // Only padding and margins around it on the way up, never a card beside it.
            val m = v.layoutParams as? ViewGroup.MarginLayoutParams
            if (p.width != v.width + p.paddingLeft + p.paddingRight + (m?.leftMargin ?: 0) + (m?.rightMargin ?: 0)) return 0f
            v = p
        }
    }

    /** A page's backdrop follows the view. Compare device pixels before building a bridge message on pre-draw. */
    class Place {
        private val mine = IntArray(2)
        private val its = IntArray(2)
        private var x = 0
        private var y = 0
        private var width = 0
        private var height = 0
        private var density = Float.NaN

        fun changed(view: View, dp: Float): JSONObject? {
            var parent = view.parent
            while (parent != null && parent !is VitroView) parent = parent.parent
            val root = parent as? VitroView ?: view.rootView ?: return null
            view.getLocationInWindow(mine)
            root.getLocationInWindow(its)
            val dx = mine[0] - its[0]
            val dy = mine[1] - its[1]
            if (dx == x && dy == y && width == root.width && height == root.height && density == dp) return null
            x = dx
            y = dy
            width = root.width
            height = root.height
            density = dp
            return WebIslandBridge.placeMessage(x, y, width, height, dp)
        }
    }

    /**
     * The island's height in pixels for a card [cssHeight] CSS px tall. A card that draws nothing (0) collapses to
     * one pixel, where HA gives it no height: its page stays on screen, so it reports again when it draws (a page
     * with no surface might not). A long card (a calendar, a table) grows to [WebIslandCardView.MAX_SCREENS] screens,
     * at least [WebIslandCardView.MIN_CAP_CSS] CSS px: the island is one browser surface, and its memory grows with
     * its height.
     */
    fun islandHeightPx(context: Context, dp: Float, cssHeight: Double): Int {
        if (cssHeight <= 0) return 1
        val screenCss = context.resources.displayHeightPx / dp
        val cap = maxOf(WebIslandCardView.MIN_CAP_CSS.toFloat(), screenCss * WebIslandCardView.MAX_SCREENS).toInt()
        // To the nearest device pixel, as the browser places the next card under it: the page reports a fraction of a
        // CSS px (a 171.33 px card at density 1.5 is 257 px, not the 258 of 172).
        return maxOf(1, Math.round(cssHeight.coerceAtMost(cap.toDouble()) * dp).toInt())
    }
}

/**
 * An island card's slot in a sections view's grid (`hui-grid-section.ts`): hui-card sets `layout = "grid"` on the card,
 * and a card with a fixed number of rows sits in a slot [heightCss] CSS px tall (`.card.fit-rows`), which the card's
 * own `height: 100%` fills (Mushroom's `ha-card`, centered in it). Null [heightCss]: the row is as tall as the card.
 */
data class IslandGrid(
    val heightCss: Float?,
    /**
     * hui-grid-section's `--row-size` and `--column-size` on the card's slot (the rows and columns HA sized it by; null
     * when HA sets none: `auto` rows, `full` columns), which cards read in their own CSS (Bubble Card's separator is
     * `--row-size` rows of `--row-height` tall).
     */
    val rowSize: Double? = null,
    val columns: Int? = null,
)
