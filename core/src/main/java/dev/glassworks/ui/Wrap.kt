/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup

/**
 * Lays its children out left to right and wraps to a new line when one doesn't fit; each line's
 * children are centred on it. [end] sits at the right end of the last line. [free]: how much of a line's free width goes before it,
 * from 0 (none) to 1, which puts the lines at the right.
 */
class Wrap(context: Context, private val gapX: Int, private val gapY: Int, private val free: Float = 0f) : ViewGroup(context) {
    var end: View? = null
    private val lines = ArrayList<List<View>>()

    override fun onMeasure(w: Int, h: Int) {
        val max = MeasureSpec.getSize(w)
        lines.clear()
        var line = ArrayList<View>(); var x = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            c.measure(MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (line.isNotEmpty() && x + c.measuredWidth > max) { lines += line; line = ArrayList(); x = 0 }
            line += c
            x += c.measuredWidth + gapX
        }
        if (line.isNotEmpty()) lines += line
        val height = lines.sumOf { l -> l.maxOf { it.measuredHeight } } + gapY * (lines.size - 1).coerceAtLeast(0)
        // A wrap-content group beside a label only takes as much width as its longest line.
        val width = lines.maxOfOrNull { row -> row.sumOf { it.measuredWidth } + gapX * (row.size - 1) } ?: 0
        setMeasuredDimension(resolveSize(width, w), height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var y = 0
        for (line in lines) {
            val lh = line.maxOf { it.measuredHeight }
            var x = ((r - l - line.sumOf { it.measuredWidth + gapX } + gapX) * free).toInt()
            for (c in line) {
                val cx = if (c === end) r - l - c.measuredWidth else x
                val cy = y + (lh - c.measuredHeight) / 2
                c.layout(cx, cy, cx + c.measuredWidth, cy + c.measuredHeight)
                x += c.measuredWidth + gapX
            }
            y += lh + gapY
        }
    }
}
