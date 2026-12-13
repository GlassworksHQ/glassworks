package dev.glassworks.ui

import android.content.Context
import android.view.ViewGroup
import android.widget.TextView
import kotlin.math.ceil
import kotlin.math.max

/**
 * A setting's [name] with its [value] on the right, as one row; or, when the two don't fit across the room, the value
 * under the name (#2144). Never a word broken in the middle: German's "Erfassungsbereich" beside "2,5 m" took more
 * than a phone's row, and the name broke inside the word.
 *
 * Whether they fit is decided with the widest of [widest]'s texts, the values the row can show (a slider's least and
 * most), so dragging doesn't flip the row between one line and two.
 */
class NameValueRow(context: Context, val name: TextView, val value: TextView, private val gapPx: Int, private val stackGapPx: Int) : ViewGroup(context) {
    /** The values the row can show; the widest decides the layout. Defaults to the value's current text. */
    var widest: () -> List<CharSequence> = { listOf(value.text) }

    /** The value is under the name, the room being too narrow for both on one line. */
    var stacked = false
        private set

    init {
        // Beside the name, the value's text sits at the row's end within the widest value's width.
        value.gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
        addView(name)
        addView(value)
    }

    private fun widestValue(): Int {
        val paint = value.paint
        val text = max(widest().maxOfOrNull { ceil(paint.measureText(it, 0, it.length)).toInt() } ?: 0, ceil(paint.measureText(value.text, 0, value.text.length)).toInt())
        return text + value.paddingLeft + value.paddingRight
    }

    private fun nameWidth(): Int = ceil(name.paint.measureText(name.text, 0, name.text.length)).toInt() + name.paddingLeft + name.paddingRight

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val unbounded = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
        val room = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val v = widestValue()
        stacked = !unbounded && nameWidth() + gapPx + v > room
        if (stacked) {
            name.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.EXACTLY), free)
            value.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST), free)
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), paddingTop + name.measuredHeight + stackGapPx + value.measuredHeight + paddingBottom)
        } else {
            val w = if (unbounded) nameWidth() + gapPx + v else room
            value.measure(MeasureSpec.makeMeasureSpec(v, MeasureSpec.EXACTLY), free)
            name.measure(MeasureSpec.makeMeasureSpec(w - gapPx - v, MeasureSpec.EXACTLY), free)
            setMeasuredDimension(if (unbounded) w + paddingLeft + paddingRight else MeasureSpec.getSize(widthMeasureSpec),
                paddingTop + max(name.measuredHeight, value.measuredHeight) + paddingBottom)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val left = paddingLeft
        val right = r - l - paddingRight
        if (stacked) {
            name.layout(left, paddingTop, right, paddingTop + name.measuredHeight)
            val vt = paddingTop + name.measuredHeight + stackGapPx
            value.layout(left, vt, left + value.measuredWidth, vt + value.measuredHeight)
        } else {
            val h = b - t - paddingTop - paddingBottom
            val ny = paddingTop + (h - name.measuredHeight) / 2
            val vy = paddingTop + (h - value.measuredHeight) / 2
            name.layout(left, ny, left + name.measuredWidth, ny + name.measuredHeight)
            value.layout(right - value.measuredWidth, vy, right, vy + value.measuredHeight)
        }
    }
}
