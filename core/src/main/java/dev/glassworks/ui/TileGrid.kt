/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.content.Context
import android.view.ViewGroup

/**
 * Tiles ([TileView]s) in rows of [asked], or of as many as fit the width it's given ([columns]), each row as tall as
 * its tallest tile. Worked out at each measure, so a turn of the screen that keeps the activity re-flows them, and a
 * phone gets fewer to a row than a panel instead of tiles too narrow for their words. [gap] and [minWidth] in px.
 */
class TileGrid(
    context: Context,
    private val asked: Int,
    private val gap: Int,
    private val minWidth: Int,
    private val singleColumn: (Int) -> Boolean = { false },
) : ViewGroup(context) {
    private var columns = 1
    private var tileWidth = 0

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        columns = if (singleColumn(width)) 1 else columns(asked, width, minWidth, gap)
        tileWidth = (width - gap * (columns - 1)) / columns
        var height = 0
        for (row in shown().chunked(columns)) {
            val exact = MeasureSpec.makeMeasureSpec(tileWidth, MeasureSpec.EXACTLY)
            row.forEach { getChildAt(it).measure(exact, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)) }
            val rowHeight = row.maxOf { getChildAt(it).measuredHeight }
            row.forEach { getChildAt(it).measure(exact, MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY)) }
            height += (if (height > 0) gap else 0) + rowHeight
        }
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        var top = 0
        for (row in shown().chunked(columns)) {
            row.forEachIndexed { c, n ->
                val v = getChildAt(n)
                val start = c * (tileWidth + gap)
                val left = if (rtl) width - start - v.measuredWidth else start
                v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
            }
            top += getChildAt(row.first()).measuredHeight + gap
        }
    }

    /** The children that take a place: a gone one leaves no hole. */
    private fun shown() = (0 until childCount).filter { getChildAt(it).visibility != GONE }

    companion object {
        /** The narrowest a tile gets before its value and unit wrap and clip: "654 MiB free" needs about 110 dp inside it. */
        const val TILE_MIN_DP = 150f

        /**
         * The most tiles, up to [asked], that fit a row [width] wide at [minWidth] each with [gap] between them; one
         * at least.
         */
        fun columns(asked: Int, width: Int, minWidth: Int, gap: Int): Int =
            (asked downTo 1).firstOrNull { n -> n * minWidth + (n - 1) * gap <= width } ?: 1
    }
}
