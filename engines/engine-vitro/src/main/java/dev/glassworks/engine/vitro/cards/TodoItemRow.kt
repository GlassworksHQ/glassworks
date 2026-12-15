/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** HA's ha-row-item centers the checkbox and the column of text before GeckoView snaps either to pixels. */
internal class TodoItemRow(context: Context, completed: Boolean) : LinearLayout(context) {
    lateinit var summary: TextView
    var description: TextView? = null
    var due: TextView? = null
    private val bounds = Rect()
    private val strike = if (completed) Paint() else null
    private var center = Float.NaN

    /** Keep the fractional part lost when snapList rounded this row's top. */
    fun snap(top: Float, heightPx: Float) {
        val next = top - top.roundToInt() + heightPx / 2
        if (next != center) {
            center = next
            requestLayout()
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val middle = if (center.isNaN()) height / 2f else center
        val box = getChildAt(0)
        box.offsetTopAndBottom((middle - box.height / 2f).roundToInt() - box.top)

        // Round each baseline independently. For example, at 1.5x a 33.6 px summary and a
        // 28.8 px due line may round in opposite directions within the same 122.4 px row.
        fun heightOf(text: TextView?) = if (text == null) 0f else text.lineCount * text.textSize * 1.6f
        var y = middle - (heightOf(summary) + heightOf(description) + heightOf(due)) / 2
        fun place(text: TextView) {
            val fm = text.paint.fontMetrics
            val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, text.textSize, text.textSize * 1.6f)
            bounds.setEmpty()
            offsetDescendantRectToMyCoords(text, bounds)
            text.offsetTopAndBottom((y + above).roundToInt() - bounds.top - text.baseline)
            y += heightOf(text)
        }
        place(summary)
        description?.let { place(it) }
        due?.let { place(it) }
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
        canvas.translate(bounds.left.toFloat(), (bounds.top + summary.baseline - layout.getLineBaseline(0) - rise).toFloat())
        for (line in 0 until layout.lineCount) {
            val y = layout.getLineBaseline(line).toFloat()
            canvas.drawRect(layout.getLineLeft(line), y, layout.getLineRight(line), y + thickness, ink)
        }
        canvas.restore()
    }
}
