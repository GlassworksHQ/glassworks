/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.MeasuresFromOriginY
import dev.glassworks.engine.vitro.ui.VitroCardContext

/** The header, plot and legend share a vertical origin, even in a stack that starts between pixels. */
@SuppressLint("ViewConstructor")
internal class EnergyChartColumn(
    ctx: VitroCardContext, title: String?, chips: Chips, private val host: ZoomableChart,
    private val legend: ChartLegendView, private val chartDp: Float,
) : LinearLayout(ctx.context), MeasuresFromOriginY {
    private val header = title?.let { energyChartHeader(ctx, it, chips) }
    private val inset = 16f * ctx.dp
    private val content = LinearLayout(ctx.context).apply {
        orientation = VERTICAL
        setPadding(ctx.px(16f), if (title == null) ctx.px(16f) else 0, ctx.px(16f), ctx.px(16f))
        addView(host, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(legend, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private val plotTop get() = header?.exactHeightPx ?: inset
    private val plotHeight get() = host.chart.heightCss * chartDp
    var fixedHeight = false
    val exactHeightPx: Float
        get() = if (fixedHeight || getChildAt(childCount - 1) !== content) Float.NaN
        else plotTop + plotHeight + legend.exactHeightPx + inset

    init {
        orientation = VERTICAL
        if (header != null) addView(header, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(content, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        legend.origin = { ExactOrigin.fraction(ExactOrigin.ofY(this).toDouble() + plotTop + plotHeight) }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // The last inset can cross a pixel too. Keep the card's own height in step with its grid row.
        val exact = exactHeightPx
        if (!exact.isNaN() && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            setMeasuredDimension(measuredWidth, ExactOrigin.snap(ExactOrigin.ofY(this), exact.toDouble()))
        }
    }

    override fun measureChildWithMargins(child: View, widthSpec: Int, widthUsed: Int, heightSpec: Int, heightUsed: Int) {
        if (child === content) {
            // At 1.5x a 73.2 px header followed by a 348.35 px plot needs 422 px, not 421.
            val start = ExactOrigin.ofY(this).toDouble() + plotTop
            val top = ExactOrigin.roundHalfUp(start)
            val height = if (fixedHeight) -1 else ExactOrigin.roundHalfUp(start + plotHeight) - top
            val shift = if (fixedHeight) 0 else top - (header?.measuredHeight ?: content.paddingTop)
            (content.layoutParams as LayoutParams).topMargin = shift
            if (host.chart.snappedHeightPx != height) {
                host.chart.snappedHeightPx = height
                host.chart.forceLayout()
                host.forceLayout()
                content.forceLayout()
            }
        }
        super.measureChildWithMargins(child, widthSpec, widthUsed, heightSpec, heightUsed)
    }
}
