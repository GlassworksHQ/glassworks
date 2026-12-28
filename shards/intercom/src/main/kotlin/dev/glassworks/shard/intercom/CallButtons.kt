/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/**
 * The in-call card's buttons, side by side at one width. When a label wouldn't fit its share (a narrow card, a long
 * language), the last one, Hang up, takes a row of its own, and then each does: "Stop video" must never read "Stop".
 * Decided at each measure, as Start and Stop video change a label during the call.
 */
internal class CallButtons(ctx: Context, buttons: List<View>, private val rowHeight: Int, private val gap: Int) : ViewGroup(ctx) {
    private var rows = listOf(buttons)

    private val views = buttons
    private val heights = IntArray(buttons.size)

    init {
        val inset = (context.resources.displayMetrics.density * 12).toInt()
        buttons.forEach {
            it.setPadding(inset, 0, inset, 0)
            addView(it)
        }
    }

    private fun share(width: Int, count: Int) = (width - gap * (count - 1)) / count

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val room = width - paddingLeft - paddingRight
        views.forEach { it.measure(free, free) }
        rows = buttonRows(views.map { it to it.measuredWidth }) { share(room, it) }
        var height = paddingTop + paddingBottom
        rows.forEachIndexed { i, row ->
            val each = MeasureSpec.makeMeasureSpec(share(room, row.size).coerceAtLeast(1), MeasureSpec.EXACTLY)
            var tall = rowHeight
            for (button in row) {
                button.measure(each, free)
                tall = maxOf(tall, button.measuredHeight + gap)
            }
            heights[i] = tall
            height += tall
            row.forEach { it.measure(each, MeasureSpec.makeMeasureSpec(tall, MeasureSpec.EXACTLY)) }
        }
        setMeasuredDimension(width, height + (rows.size - 1) * gap)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        var y = paddingTop
        rows.forEachIndexed { i, row ->
            var x = paddingLeft
            for (button in if (rtl) row.reversed() else row) {
                button.layout(x, y, x + button.measuredWidth, y + heights[i])
                x += button.measuredWidth + gap
            }
            y += heights[i] + gap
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

/** A handset drawn in the button's current ink, including when the host moves it onto the stage. */
internal class Handset(private val label: TextView, private val lifted: Boolean) : Drawable() {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val receiver = Path().apply {
        moveTo(1f, 12f)
        cubicTo(4f, 5f, 20f, 5f, 23f, 12f)
        quadTo(24f, 14f, 22f, 15f)
        lineTo(19f, 16.5f)
        quadTo(17f, 17f, 17f, 15f)
        lineTo(16.5f, 12.5f)
        quadTo(12f, 10.5f, 7.5f, 12.5f)
        lineTo(7f, 15f)
        quadTo(7f, 17f, 5f, 16.5f)
        lineTo(2f, 15f)
        quadTo(0f, 14f, 1f, 12f)
        close()
    }

    override fun draw(canvas: Canvas) {
        val save = canvas.save()
        // TextView pins a compound drawable to the edge. Center the handset and its word as a unit.
        val text = label.layout
        if (text != null && text.lineCount == 1) {
            val space = label.width - label.compoundPaddingLeft - label.compoundPaddingRight - text.getLineWidth(0)
            canvas.translate(if (label.layoutDirection == View.LAYOUT_DIRECTION_RTL) -space / 2 else space / 2, 0f)
        }
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        if (lifted) canvas.rotate(-135f, 12f, 12f)
        ink.color = label.currentTextColor
        ink.alpha = opacity
        canvas.drawPath(receiver, ink)
        canvas.restoreToCount(save)
    }

    private var opacity = 255
    override fun setAlpha(alpha: Int) { opacity = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { ink.colorFilter = filter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
