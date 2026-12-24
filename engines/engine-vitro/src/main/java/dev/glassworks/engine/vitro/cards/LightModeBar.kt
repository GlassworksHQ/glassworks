/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.View
import android.view.ViewGroup
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * The light dialog's `ha-icon-button-group`, in the middle of its parent: 48 px buttons, and between their groups a 1 px
 * line with 1 px at each side. At a density of 1.5 that's 4.5 device px, so each child is placed from the row's exact start
 * and only then put on a whole pixel, as Gecko does: rounded one by one, all after a line would be a pixel off (#2244).
 */
internal class LightModeBar(context: Context, private val dp: Float) : ViewGroup(context) {
    private class Line(context: Context) : View(context)

    fun addLine(color: Int) = addView(Line(context).apply { setBackgroundColor(color) })

    private fun widthOf(v: View) = (if (v is Line) 3f else 48f) * dp
    private val exactWidth get() = (0 until childCount).map { widthOf(getChildAt(it)) }.sum()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val side = MeasureSpec.makeMeasureSpec((48 * dp).toInt(), MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(side, side)
        setMeasuredDimension(ceil(exactWidth).toInt(), (48 * dp).toInt())
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val across = (parent as? View)?.width ?: 0
        // Its exact left in its parent, from its own whole one.
        var x = if (across > 0) (across - exactWidth) / 2 - left else 0f
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v is Line) {
                val high = (40 * dp).toInt()
                val top = (height - high) / 2
                v.layout((x + dp).roundToInt(), top, (x + 2 * dp).roundToInt(), top + high)
            } else {
                val at = x.roundToInt()
                v.layout(at, 0, at + v.measuredWidth, v.measuredHeight)
            }
            x += widthOf(v)
        }
    }
}
