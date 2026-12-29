/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A row's end of two lines: `hui-event-entity-row`'s `.when` over `.what` ([EntityRowSupport.buildEventControl]) or a
 * climate's state over what it's at ([ClimateRowState]), right-aligned, each on its 22.4 px line. The row puts their baselines where GeckoView does ([EntityRowLayout]).
 */
internal class EventEndBox(
    private val ctx: VitroCardContext,
    private val whenView: TextView,
    private val whatView: TextView,
    /** Whether the lines wrap where the row is narrow, as an event's do. */
    private val wraps: Boolean = true,
) : LinearLayout(ctx.context) {
    /** The lines shown, top to bottom: `.when`, then `.what` when the event has a type. */
    val shownLines: List<TextView> get() = listOf(whenView, whatView).filter { it.visibility != GONE }

    init {
        orientation = VERTICAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        addView(whenView, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.END })
        addView(whatView, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.END })
    }

    fun applyWrap(content: Int, dp: Float) {
        if (!wraps) return
        val (wFull, wWidest) = EntityRowSupport.textWrapWidths(whenView)
        val (tFull, tWidest) = if (whatView.visibility != GONE) EntityRowSupport.textWrapWidths(whatView) else 0 to 0
        val full = max(wFull, tFull)
        val widest = max(wWidest, tWidest)
        val shrunk = EntityRowSupport.shrinkEndWidth(content, dp, full, widest)
        val target = if (EntityRowSupport.tight(content, dp, full) && !pageRtl(this)) RowTextWidth.wrapWidth(shrunk, widest, content, dp, shownLines) else shrunk
        val cap = if (target < full) target else Int.MAX_VALUE
        with(EntityRowSupport) {
            for (tv in listOf(whenView, whatView)) {
                tv.capTo(cap)
                if (target < full) tv.wrapsAsCss()
            }
        }
    }

    fun exactHeight(): Float {
        val linePx = 1.6f * ctx.pageCssPx(PageSize.M) * ctx.dp
        var lines = whenView.lineCount.coerceAtLeast(1)
        if (whatView.visibility != GONE) lines += whatView.lineCount.coerceAtLeast(1)
        return lines * linePx
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // `white-space: nowrap`: lines that don't wrap run on out of a narrow row.
        super.onMeasure(if (wraps) widthMeasureSpec else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), heightMeasureSpec)
        val linePx = 1.6f * ctx.pageCssPx(PageSize.M) * ctx.dp
        var totalH = 0
        for (tv in listOf(whenView, whatView)) {
            if (tv.visibility == GONE) continue
            val cssH = (tv.lineCount.coerceAtLeast(1) * linePx).roundToInt()
            if (tv.measuredHeight != cssH) {
                tv.measure(
                    MeasureSpec.makeMeasureSpec(tv.measuredWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(cssH, MeasureSpec.EXACTLY),
                )
            }
            totalH += cssH
        }
        setMeasuredDimension(measuredWidth, resolveSize(totalH, heightMeasureSpec))
    }
}
