/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.content.Context
import android.view.View
import android.widget.LinearLayout

/**
 * A row that stands its children one under the other, each as wide as it is, where they don't fit side by side. A child with
 * a weight counts as [share] of the width: a field beside a long button is never squeezed to nothing. [gap] is between them
 * when stacked, in px. [tight] says it otherwise, for children that share the width: whether they have too little of the
 * row's, in px.
 */
class TightRow(context: Context, private val gap: Int, private val share: Float = 0f, private val tight: ((room: Int) -> Boolean)? = null) : LinearLayout(context) {
    private val beside = HashMap<View, LayoutParams>()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val room = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            stack(tight?.invoke(room) ?: (need() > room))
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun kids() = (0 until childCount).map(::getChildAt).filter { it.visibility != GONE }

    /** The width the children take side by side. */
    private fun need(): Int {
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var fixed = 0
        var weighted = false
        for (v in kids()) {
            val lp = beside[v] ?: v.layoutParams as LayoutParams
            fixed += lp.marginStart + lp.marginEnd
            if (lp.weight > 0f) { weighted = true; continue }
            v.measure(free, free)
            fixed += v.measuredWidth
        }
        return if (weighted) (fixed / (1f - share)).toInt() else fixed
    }

    private fun stack(on: Boolean) {
        if (on == (orientation == VERTICAL)) return
        orientation = if (on) VERTICAL else HORIZONTAL
        kids().forEachIndexed { i, v ->
            if (on) {
                beside[v] = v.layoutParams as LayoutParams
                v.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { if (i > 0) topMargin = gap }
            } else beside.remove(v)?.let { v.layoutParams = it }
        }
    }
}
