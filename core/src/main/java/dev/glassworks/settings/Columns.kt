/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import dev.glassworks.ui.Glass
import kotlin.math.roundToInt

/**
 * A settings page's rows, two side by side where there's room and one under the other where there isn't (#4449). A wide one takes
 * the whole width, and so does the only one that isn't; the last of an odd number keeps to its column. With [lines], rows side by
 * side are as high as each other, with a hairline between each row and the next. They are read in the order they were added.
 * Main thread.
 */
internal class Columns(context: Context, private val lines: Boolean) : ViewGroup(context) {
    /** [wide]: never beside another. [plain]: no hairline above or below it (a name, a note). */
    private class Cell(val wide: Boolean, val plain: Boolean) : LayoutParams(MATCH_PARENT, WRAP_CONTENT) {
        var x = 0
        var y = 0
        var ruled = false
    }

    private val dp = resources.displayMetrics.density
    private val gap = (GAP_DP * dp).roundToInt()
    private val hair = dp.roundToInt().coerceAtLeast(1)
    private val paint = Paint().apply { color = Glass.BD }

    fun add(v: View, wide: Boolean = false, plain: Boolean = false) = addView(v, Cell(wide, plain))

    private val View.cell get() = layoutParams as Cell

    /** The visible children, one or two to a row. */
    private fun rows(two: Boolean): List<List<View>> {
        val shown = List(childCount) { getChildAt(it) }.filter { it.visibility != GONE }
        val rows = ArrayList<MutableList<View>>()
        for (v in shown) {
            val alone = !two || v.cell.wide || shown.size == 1
            val open = rows.lastOrNull()?.takeIf { !alone && it.size == 1 && !it[0].cell.wide }
            if (open != null) open += v else rows += mutableListOf(v)
        }
        return rows
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val two = width >= TWO_DP * dp
        val half = (width - gap) / 2
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val rows = rows(two)
        // One alone, or with only wide ones, has nothing to stand beside.
        val whole = !two || rows.sumOf { row -> row.count { !it.cell.wide } } == 1
        var y = 0
        rows.forEachIndexed { n, row ->
            var high = 0
            row.forEachIndexed { i, v ->
                val w = if (whole || v.cell.wide) width else half
                v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), free)
                v.cell.x = if (i == 0) 0 else half + gap
                v.cell.y = y
                high = maxOf(high, v.measuredHeight)
            }
            if (lines) for (v in row) if (v.measuredHeight < high)
                v.measure(MeasureSpec.makeMeasureSpec(v.measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(high, MeasureSpec.EXACTLY))
            val next = rows.getOrNull(n + 1)
            for (v in row) v.cell.ruled = lines && next != null && !v.cell.plain && !next[0].cell.plain
            y += high + if (lines) hair else 0
        }
        setMeasuredDimension(width, y)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) getChildAt(i).let { v ->
            if (v.visibility == GONE) return@let
            val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - v.cell.x - v.measuredWidth else v.cell.x
            v.layout(x, v.cell.y, x + v.measuredWidth, v.cell.y + v.measuredHeight)
        }
    }

    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        for (i in 0 until childCount) getChildAt(i).let { v ->
            if (v.visibility != GONE && v.cell.ruled) c.drawRect(v.left.toFloat(), v.bottom.toFloat(), v.right.toFloat(), (v.bottom + hair).toFloat(), paint)
        }
    }

    private companion object {
        /** Room for two rows beside each other, and the space between them. */
        const val TWO_DP = 560f
        const val GAP_DP = 32f
    }
}
