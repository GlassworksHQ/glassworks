/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.Context
import android.view.View
import android.view.ViewGroup

/**
 * The in-call card's buttons, side by side at one width. When a label wouldn't fit its share (a narrow card, a long
 * language), the last one, Hang up, takes a row of its own, and then each does: "Stop video" must never read "Stop".
 * Decided at each measure, as Start and Stop video change a label during the call.
 */
internal class CallButtons(ctx: Context, buttons: List<View>, private val rowHeight: Int, private val gap: Int) : ViewGroup(ctx) {
    private var rows = listOf(buttons)

    init { buttons.forEach(::addView) }

    private val views get() = (0 until childCount).map(::getChildAt)

    private fun share(width: Int, count: Int) = (width - gap * (count - 1)) / count

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val tall = MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY)
        views.forEach { it.measure(free, tall) }
        val room = width - paddingLeft - paddingRight
        rows = buttonRows(views.map { it to it.measuredWidth }) { share(room, it) }
        setMeasuredDimension(width, paddingTop + paddingBottom + rows.size * rowHeight + (rows.size - 1) * gap)
        rows.forEach { row ->
            val each = MeasureSpec.makeMeasureSpec(share(room, row.size), MeasureSpec.EXACTLY)
            row.forEach { it.measure(each, tall) }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        rows.forEachIndexed { i, row ->
            var x = paddingLeft
            val y = paddingTop + i * (rowHeight + gap)
            for (button in if (rtl) row.reversed() else row) {
                button.layout(x, y, x + button.measuredWidth, y + rowHeight)
                x += button.measuredWidth + gap
            }
        }
    }
}

/** [buttons], each with the width its label needs, in the fewest rows they fit. [share]: a button's width with so many in a row. */
internal fun <B> buttonRows(buttons: List<Pair<B, Int>>, share: (Int) -> Int): List<List<B>> {
    // Two buttons stay side by side, as the ringing card's always have.
    val ways = if (buttons.size <= 2) listOf(listOf(buttons)) else
        listOf(listOf(buttons), listOf(buttons.dropLast(1), buttons.takeLast(1)), buttons.map(::listOf))
    val way = ways.firstOrNull { rows -> rows.all { row -> row.all { (_, wanted) -> wanted <= share(row.size) } } } ?: ways.last()
    return way.map { row -> row.map { it.first } }
}
