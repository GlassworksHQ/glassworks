/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.widget.LinearLayout
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssRow
import dev.glassworks.engine.vitro.ui.span

/** History and Activity round the gap below their heading from their position in the sheet. */
internal interface RecorderSection {
    fun placeContent(fraction: Float)
}

/**
 * More Info's scrolling column. Its first edge is the end of the header. A short dialog wraps its
 * contents. In a tall sheet the two flex gaps share the space left by all the fixed rows, or one
 * child takes the whole remainder and does the sharing itself. Compute that remainder only once.
 */
internal class MoreInfoBody(private val ctx: VitroCardContext) : LinearLayout(ctx.context) {
    private var start = 0f
    private var topCss = 0f
    private var bottomCss = 0f
    private var heights = DoubleArray(0)
    private var flexible = false
    private var share = 0.0

    init {
        orientation = VERTICAL
        // Let a dial's radial glow extend across the body's 24 dp inset; the enclosing ScrollView clips at the viewport.
        clipChildren = false
        clipToPadding = false
    }

    fun insets(side: Float, top: Float, bottom: Float) {
        topCss = top
        bottomCss = bottom
        val x = ctx.span(0f, side)
        setPadding(x, ctx.px(top), x, ctx.px(bottom))
    }

    /** A warning fills the width against the header. Put the body's full inset after it instead. */
    fun warningParams() = ctx.cssRow(LayoutParams.MATCH_PARENT, top = -topCss, bottom = topCss).apply {
        leftMargin = -paddingLeft
        rightMargin = -paddingRight
    }

    /** The scroller's first device pixel has already been rounded by the surface. */
    fun startAt(css: Float) {
        val fraction = ExactOrigin.fraction(css * ctx.dp.toDouble())
        if (fraction == start) return
        start = fraction
        forceLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (heights.size < childCount) heights = DoubleArray(childCount)
        val fill = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        var weight = 0f
        var fixed = start + (topCss + bottomCss) * ctx.dp.toDouble()
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val lp = child.layoutParams as LayoutParams
            fixed += lp.topMargin + lp.bottomMargin
            if (lp is CssColumn.RowParams) fixed += lp.lostAbovePx + lp.lostBelowPx
            if (fill && lp.weight > 0f) {
                weight += lp.weight
                continue
            }
            val exact = ExactHeight.of(child, child.measuredHeight)
            heights[i] = if (exact.isNaN()) child.measuredHeight.toDouble() else exact
            fixed += heights[i]
        }
        flexible = weight > 0f
        if (flexible) share = (measuredHeight - fixed).coerceAtLeast(0.0) / weight
        if (!fill) setMeasuredDimension(measuredWidthAndState, resolveSize(ExactOrigin.roundHalfUp(fixed), heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // A child can move its own baseline during layout (the script queue). Shift its slot by
        // the amount lost to rounding, keeping that adjustment relative to the slot.
        var slot = paddingTop
        var y = start + topCss * ctx.dp.toDouble()
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val lp = child.layoutParams as LayoutParams
            val css = lp as? CssColumn.RowParams
            y += lp.topMargin + (css?.lostAbovePx ?: 0f)
            val top = ExactOrigin.roundHalfUp(y)
            val fraction = (y - top).toFloat()
            slot += lp.topMargin
            if (slot != top) child.offsetTopAndBottom(top - slot)
            y += if (flexible && lp.weight > 0f) share * lp.weight else heights[i]
            child.endAt(child.top + ExactOrigin.roundHalfUp(y) - top)
            if (child is RecorderSection) child.placeContent(fraction)
            slot += child.measuredHeight + lp.bottomMargin
            y += lp.bottomMargin + (css?.lostBelowPx ?: 0f)
        }
    }
}
