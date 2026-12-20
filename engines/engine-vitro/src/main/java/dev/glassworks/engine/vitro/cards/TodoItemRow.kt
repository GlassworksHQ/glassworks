/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.text.SpannableString
import android.text.Spanned
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.HaCheckbox
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.roundToInt

/** One item of a `todo.*` list, as `todo/item/subscribe` sends it. */
/** [pending]: added here and not yet listed by Home Assistant (its [uid] is made up; a real one can look alike). */
/** [due]: a date (`2026-11-26`) or a date and time; [description] as HA keeps it. */
data class TodoItem(
    val uid: String,
    val summary: String,
    val completed: Boolean,
    val pending: Boolean = false,
    val due: String? = null,
    val description: String? = null,
)

internal const val TODO_LIST_TOP = 8f

/** HA's empty paragraph sets the origin of the completed rows below it. */
internal fun TextView.emptyTodoMessage(ctx: VitroCardContext, modern: Boolean): TextView = apply {
    text = HaText.ui("ui.panel.lovelace.cards.todo-list.no_unchecked_items")
    if (modern) {
        // HA's p.empty has a 1em margin above and below, and 16px 32px padding.
        val inset = 16f + 14f * ctx.theme.fontScale
        val topAfterListPadding = inset - TODO_LIST_TOP
        setPadding(ctx.px(32f), ctx.px(topAfterListPadding), ctx.px(32f), ctx.px(inset))
        cssWrap()
        lineBox(ctx, this, 14f, 1.6f, cumulative = true, gecko = true)
    } else {
        setPadding(ctx.px(16f), ctx.px(12f), ctx.px(16f), ctx.px(12f))
    }
}

/**
 * Both the section title and the item contents are centered before GeckoView snaps to pixels. The row is a flex row:
 * the checkbox on the right in a right-to-left page ([MirrorLinearLayout], #3104).
 */
internal open class TodoRow(context: Context) : MirrorLinearLayout(context) {
    private var center = Float.NaN
    protected val middle: Float get() = if (center.isNaN()) height / 2f else center

    /** Keep the fraction lost when snapList rounded this row's top. */
    fun snap(top: Float, heightPx: Float) {
        val next = top - top.roundToInt() + heightPx / 2
        if (next == center) return
        center = next
        onCenterChanged()
        requestLayout()
    }

    // A new line count needs a fresh span even if the menu keeps the row the same height.
    protected fun invalidateSnap() { center = Float.NaN }

    protected open fun onCenterChanged() {}

    // The span is relative to the rounded top of the text block, not its first baseline.
    protected fun snapLines(text: TextView, top: Float) {
        if (text.lineCount <= 1) return
        val split = above(text)
        val run = CssLineBoxSpan.Run(0, 0, split, text.textSize * 1.6f - split)
        val first = top - top.roundToInt() + split
        val span = CssLineBoxSpan(emptyList(), run, cumulative = true, baselineAbove = first)
        text.text = SpannableString(text.text.toString()).apply {
            setSpan(span, 0, length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
    }

    protected fun above(text: TextView): Float {
        val fm = text.paint.fontMetrics
        return CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, text.textSize, text.textSize * 1.6f)
    }
}

internal class TodoHeaderRow(context: Context) : TodoRow(context) {
    private val title get() = getChildAt(0) as TextView
    var lines = 1
        private set
    private val blockTop get() = middle - lines * title.textSize * 1.6f / 2

    fun updateLines(): Boolean {
        val count = title.lineCount.coerceAtLeast(1)
        if (count == lines) return false
        lines = count
        invalidateSnap()
        return true
    }

    override fun onCenterChanged() = snapLines(title, blockTop)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val baseline = blockTop + above(title)
        title.offsetTopAndBottom(baseline.roundToInt() - title.top - title.baseline)
    }
}

internal class TodoItemRow(context: Context, completed: Boolean) : TodoRow(context) {
    lateinit var summary: TextView
    var description: TextView? = null
    var due: TextView? = null
    var clock: View? = null
    private val bounds = Rect()
    private val strike = if (completed) Paint() else null

    // At 1.5x a 33.6 px summary and a 28.8 px due line may round in opposite directions
    // within the same 122.4 px row. Keep the column's exact top until placing each baseline.
    private inline fun lines(visit: (TextView, Float) -> Unit) {
        val column = listOfNotNull(summary, description, due)
        var total = 0f
        for (text in column) total += text.lineCount * text.textSize * 1.6f
        var y = middle - total / 2
        for (text in column) {
            val top = y
            y += text.lineCount * text.textSize * 1.6f
            visit(text, top)
        }
    }

    override fun onCenterChanged() {
        // wrapRows has just measured the breaks. Give the second measure the fractional
        // first baseline too, so e.g. 640.65 + 28.8 snaps to 669, not 641 + 29.
        if (summary.lineCount == 0) return
        lines(::snapLines)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val box = getChildAt(0) as HaCheckbox
        val top = middle - box.height / 2f
        box.offsetTopAndBottom(top.roundToInt() - box.top)
        box.topRemainder = top - box.top
        lines { text, lineTop ->
            place(text, (lineTop + above(text)).roundToInt() - text.baseline)
            // Flex centers the clock on the entire time block, including any wrapped lines.
            if (text === due) clock?.let {
                val timeHeight = text.lineCount * text.textSize * 1.6f
                place(it, (lineTop + (timeHeight - it.height) / 2f).roundToInt())
            }
        }
    }

    private fun place(view: View, y: Int) {
        bounds.setEmpty()
        offsetDescendantRectToMyCoords(view, bounds)
        view.offsetTopAndBottom(y - bounds.top)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val ink = strike ?: return
        val layout = summary.layout ?: return
        // .completed .summary uses text-decoration: line-through. In the 1.5x Roboto crop
        // GeckoView draws a solid pixel 5 px above the baseline at 21 px, while Android's
        // strike flag straddles two pixels higher up. Snap the rule to the pixel grid.
        val thickness = (summary.textSize / 20f).roundToInt().coerceAtLeast(1)
        val rise = (summary.textSize / 4f).roundToInt()
        ink.color = summary.currentTextColor
        summary.getDrawingRect(bounds)
        offsetDescendantRectToMyCoords(summary, bounds)
        canvas.save()
        canvas.clipRect(bounds)
        // Where the summary draws its layout: less its scroll, which a right-to-left line cut at its box has (#3104).
        canvas.translate((bounds.left - summary.scrollX).toFloat(), (bounds.top + summary.baseline - layout.getLineBaseline(0) - rise).toFloat())
        for (line in 0 until layout.lineCount) {
            val y = layout.getLineBaseline(line).toFloat()
            canvas.drawRect(layout.getLineLeft(line), y, layout.getLineRight(line), y + thickness, ink)
        }
        canvas.restore()
    }
}
