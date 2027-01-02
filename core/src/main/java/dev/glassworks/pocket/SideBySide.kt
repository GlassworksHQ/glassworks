/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.annotation.SuppressLint
import android.content.Context
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.ceil

/**
 * Two buttons beside each other, equally wide and [gap] px apart, as long as each says all it says in one line. Where that
 * takes more than half for one of them, [shares] gives it what the other has to spare. Else they're under each other, [main]
 * on top.
 */
@SuppressLint("ViewConstructor")
internal class SideBySide(context: Context, private val first: TextView, private val second: TextView, private val main: TextView, private val gap: Int, private val shares: Boolean = false) : LinearLayout(context) {
    private var widths: Pair<Int, Int>? = null

    init {
        for (v in listOf(first, second)) addView(v, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun needs(v: TextView) = ceil(v.paint.measureText(v.text.toString())).toInt() + v.paddingLeft + v.paddingRight + 1

    /** How wide each is in [room] px, or null where they go under each other. */
    private fun split(room: Int): Pair<Int, Int>? {
        val half = room / 2
        val a = needs(first)
        val b = needs(second)
        return when {
            a <= half && b <= half -> half to room - half
            !shares || a + b > room -> null
            else -> (a + (room - a - b) / 2).let { it to room - it }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val now = split(room - gap)
        if (now == null) {
            if (orientation != VERTICAL || widths != null) arrange(null, listOf(main, if (main === first) second else first))
        } else if (orientation != HORIZONTAL || now != widths) arrange(now, listOf(first, second))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun arrange(now: Pair<Int, Int>?, order: List<TextView>) {
        widths = now
        orientation = if (now == null) VERTICAL else HORIZONTAL
        if (order.withIndex().any { (n, v) -> getChildAt(n) !== v }) {
            removeAllViews()
            order.forEach(::addView)
        }
        order[0].layoutParams = LayoutParams(now?.first ?: LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        order[1].layoutParams = LayoutParams(now?.second ?: LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            if (now == null) topMargin = gap else marginStart = gap
        }
    }
}
