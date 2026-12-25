/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.content.Context
import android.text.Spanned
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.displayHeightPx
import kotlin.math.ceil
import kotlin.math.max

/**
 * One text of many lines, all [rowPx] tall, as a column that's as tall as the whole of it and holds only the pieces near the
 * screen ([show]). A piece that comes in is measured and placed by itself, so scrolling lays out neither the others nor the
 * page, and a text of thousands of lines costs what a short one does (#4425).
 */
@SuppressLint("ViewConstructor")
internal class PieceColumn(context: Context, private val rowPx: Float, private val make: (index: Int) -> TextView) : ViewGroup(context) {
    /** The first line of each piece, and after the last one how many there are. */
    private var starts = intArrayOf(0)

    /** The room beside and over the lines, unrounded. */
    var before = 0f
    var after = 0f
    var over = 0f
    var under = 0f

    /** The lines' width. It grows if a piece that comes in turns out wider ([widens]). */
    var content = 0
        private set

    /** Whether a piece can be wider than [content] says: its characters aren't all as wide as a digit. */
    private var widens: (Int) -> Boolean = { false }

    /** What's to be seen of it, and a page more each way. */
    private var from = 0
    private var to = resources.displayHeightPx * 2

    private class Place(val index: Int) : LayoutParams(WRAP_CONTENT, WRAP_CONTENT)

    private fun top(piece: Int) = Math.round(over + starts[piece] * rowPx)

    /** [rows]: how many lines each piece has. The first [kept] pieces are the ones there were. */
    fun set(rows: List<Int>, content: Int, kept: Int, widens: (Int) -> Boolean) {
        starts = rows.runningFold(0) { sum, n -> sum + n }.toIntArray()
        this.content = max(content, if (kept > 0) this.content else 0)
        this.widens = widens
        for (i in childCount - 1 downTo 0) if (place(getChildAt(i)).index >= kept) removeViewAt(i)
        requestLayout()
    }

    private fun place(child: View) = child.layoutParams as Place

    /** The pieces from [from] to [to], in its own px: the ones that are missing come in, the others go. */
    fun show(from: Int, to: Int) {
        this.from = from
        this.to = to
        // The layout that's due does it, with the new sizes.
        if (!isLayoutRequested && width > 0) fill()
    }

    private fun fill() {
        val last = starts.size - 1
        val wanted = (0 until last).filter { top(it + 1) > from && top(it) < to }
        if (wanted.size == childCount && wanted.indices.all { place(getChildAt(it)).index == wanted[it] }) return
        for (i in childCount - 1 downTo 0) if (place(getChildAt(i)).index !in wanted) removeViewInLayout(getChildAt(i))
        for ((at, piece) in wanted.withIndex()) {
            if (at < childCount && place(getChildAt(at)).index == piece) continue
            val v = make(piece)
            // Its lines go on from the exact end of those over it, not from the px that one is rounded to.
            val exact = over + starts[piece] * rowPx
            (v.text as? Spanned)?.getSpans(0, v.text.length, CssLineBoxSpan::class.java)?.forEach { it.origin = exact - Math.round(exact) }
            addViewInLayout(v, at, Place(piece), true)
            put(v)
            if (!widens(piece)) continue
            val wide = v.layout?.let { l -> (0 until l.lineCount).maxOf { ceil(l.getLineMax(it)).toInt() } } ?: 0
            if (wide > content) { content = wide; post(::requestLayout) }
        }
        invalidate()
    }

    private fun put(v: View) {
        val piece = place(v).index
        val left = Math.round(before)
        val height = top(piece + 1) - top(piece)
        v.measure(MeasureSpec.makeMeasureSpec(content, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        v.layout(left, top(piece), left + content, top(piece) + height)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val own = Math.round(before + content + after)
        val given = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) given else own, Math.round(over + starts.last() * rowPx + under))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) put(getChildAt(i))
        fill()
    }
}
