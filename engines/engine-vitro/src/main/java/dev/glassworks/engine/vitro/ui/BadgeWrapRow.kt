/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * `hui-view-badges`' `.badges` with `--badges-wrap: wrap` (frontend 20261125.1): `display: flex; flex-wrap: wrap;
 * align-items: flex-start; gap: var(--ha-space-2)`, each badge as wide as its content (`min-width: fit-content`). The
 * badges fill a row and go on to the next once the next doesn't fit, [gap] apart both ways, each row placed by
 * [horizontal] (`--badges-aligmnent`: [Gravity.START], [Gravity.CENTER_HORIZONTAL] or [Gravity.END]), from the right
 * in a right-to-left layout as a flex row is. A badge (`.badges > * { min-width: fit-content }`) wider than the row
 * keeps its width and spills past it, on both sides when centered (`justify-content: center`, not `safe`). With
 * [boundChildren] a child is at most the row's width, as a flex item without that rule shrinks to it (the empty-state
 * card's buttons, `flex-shrink: 1`, whose text then wraps).
 */
internal open class BadgeWrapRow(
    context: Context,
    private val gap: Int,
    private val horizontal: Int,
    private val boundChildren: Boolean = false,
) : ViewGroup(context) {
    /** The shown badges, row by row, as the last measure broke them. */
    private val rows = ArrayList<List<View>>()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val bounded = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED
        val room = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        rows.clear()
        var row = ArrayList<View>()
        var x = 0f
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val bound = max(room.coerceAtLeast(0), (c as? FlexMinWidth)?.minContentWidth() ?: 0)
            // A filter's badges wrap within the row (`min-width: fit-content`, of a flex row of its own).
            c.measure(if ((boundChildren || c is EntityFilterBadge) && bounded) MeasureSpec.makeMeasureSpec(bound, MeasureSpec.AT_MOST) else unspecified, unspecified)
            if (row.isNotEmpty() && bounded && x + gap + c.cssWidth() > room + 0.5f) {
                rows += row
                row = ArrayList()
                x = 0f
            }
            x += (if (row.isEmpty()) 0 else gap) + c.cssWidth()
            row += c
        }
        if (row.isNotEmpty()) rows += row
        val widest = rows.maxOfOrNull(::rowWidth)?.roundToInt() ?: 0
        val height = rows.sumOf { r -> r.maxOf { it.measuredHeight } } + gap * max(rows.size - 1, 0)
        setMeasuredDimension(resolveSize(widest + paddingLeft + paddingRight, widthMeasureSpec), height + paddingTop + paddingBottom)
    }

    private fun rowWidth(row: List<View>) = row.sumOf { it.cssWidth().toDouble() }.toFloat() + gap * (row.size - 1)

    /** A badge's width before rounding: in a long row the rounded ones add up to some px. */
    private fun View.cssWidth(): Float = measuredWidth + ((this as? UnroundedWidth)?.widthRest ?: 0f)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val room = r - l - paddingLeft - paddingRight
        val rtl = pageRtl(this)
        var y = paddingTop
        for (row in rows) {
            val free = room - rowWidth(row)
            // From the row's start: its left, or its right right to left (START and END follow the direction).
            var x = when (horizontal) {
                // Empty-state buttons have whole-pixel widths. Leave an odd spare pixel at the end
                // as before the badges began carrying fractional widths across the row.
                Gravity.CENTER_HORIZONTAL -> if (boundChildren) (free / 2).toInt().toFloat() else free / 2
                Gravity.END, Gravity.RIGHT -> free
                else -> 0f
            }
            for (c in row) {
                val at = x.roundToInt()
                val left = if (rtl) r - l - paddingRight - at - c.measuredWidth else paddingLeft + at
                c.layout(left, y, left + c.measuredWidth, y + c.measuredHeight)
                x += c.cssWidth() + gap
            }
            y += row.maxOf { it.measuredHeight } + gap
        }
    }
}

/** A view measured in whole px. [widthRest]: what its CSS width has more (or less) than that. */
internal interface UnroundedWidth {
    val widthRest: Float
}

/** A wrapping flex item's automatic minimum width (`min-width: auto`), e.g. its widest word plus padding. */
internal interface FlexMinWidth {
    fun minContentWidth(): Int
}
