/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup

/** Views in a row, on to a next one where they don't fit: buttons, or a name and its badge. A child as wide as the row has one to itself. Pixels. */
internal class FlowRow(context: Context, private val gap: Int, private val lines: Int) : ViewGroup(context) {
    /** This one stands at the end of its row, away from the others there. */
    var last: View? = null

    /** Every row in the middle. */
    var centered = false
        set(v) { if (field != v) { field = v; requestLayout() } }

    init { clipChildren = false }

    private fun kids() = (0 until childCount).map(::getChildAt).filter { it.visibility != View.GONE }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        kids().forEach { it.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), free) }
        setMeasuredDimension(w, place(w) { _, _, _ -> })
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        place(r - l) { v, x, y -> v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight) }
    }

    /** Every child where it goes in a width of [w], and how tall that comes out. */
    private inline fun place(w: Int, put: (View, Int, Int) -> Unit): Int {
        val out = ArrayList<ArrayList<View>>()
        var x = 0
        for (v in kids()) {
            val need = if (out.isEmpty() || x == 0) v.measuredWidth else x + gap + v.measuredWidth
            if (out.isEmpty() || need > w) { out += arrayListOf(v); x = v.measuredWidth } else { out.last().add(v); x = need }
        }
        // The one at the end is never alone down there: the one before it comes along.
        if (!centered && out.size > 1 && out.last().singleOrNull().let { it != null && it === last }) {
            val above = out[out.size - 2]
            if (above.size > 1 && above.last().measuredWidth + gap + last!!.measuredWidth <= w) out.last().add(0, above.removeAt(above.lastIndex))
        }
        var y = 0
        out.forEachIndexed { i, line ->
            if (i > 0) y += lines
            val tall = line.maxOf { it.measuredHeight }
            var at = if (centered) (w - line.sumOf { it.measuredWidth } - gap * (line.size - 1)) / 2 else 0
            for (v in line) {
                if (v === last && !centered && (line.size > 1 || i > 0)) at = w - v.measuredWidth
                put(v, at, y + (tall - v.measuredHeight) / 2)
                at += v.measuredWidth + gap
            }
            y += tall
        }
        return y
    }
}
