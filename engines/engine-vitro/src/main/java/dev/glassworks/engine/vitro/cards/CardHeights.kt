/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import kotlin.math.max

/*
 * What a card's exact height ([dev.glassworks.engine.vitro.ui.ExactHeight], #3469) is made of: GeckoView's line boxes,
 * a fraction of a device px at 1.5x, in place of the views' whole ones. Read after a measure. A card made taller than its
 * content (a stretched cell) still gives its own height, so none of them read the card's measured one.
 */

/** This text's height with its paddings, each of its lines [linePx] device px: an empty one has none, as an empty block. */
internal fun TextView.exactTextPx(linePx: Float): Float =
    compoundPaddingTop + compoundPaddingBottom + if (hasNoLine) 0f else lineCount * linePx

/**
 * A vertical column's height from its shown children: [of] gives a child's exact height, or null for its measured one. A [CssColumn]'s
 * paddings, margins and fixed heights count as they were before they were cut to whole px.
 */
internal inline fun LinearLayout.exactColumnPx(of: (View) -> Float?): Float {
    var px = (this as? CssColumn)?.uncutPaddingsPx ?: (paddingTop + paddingBottom).toFloat()
    for (i in 0 until childCount) {
        val c = getChildAt(i)
        if (c.visibility == View.GONE) continue
        val lp = c.layoutParams as ViewGroup.MarginLayoutParams
        val css = lp as? CssColumn.RowParams
        val own = css?.heightPx?.takeIf { !it.isNaN() && it.toInt() == c.measuredHeight } ?: c.measuredHeight.toFloat()
        px += (of(c) ?: own) + lp.topMargin + lp.bottomMargin + (css?.run { lostAbovePx + lostBelowPx } ?: 0f)
    }
    return px
}

/**
 * Makes this view, whose bottom is the card's, reach it in a card [extra] px taller than it measured: a grid lays a card
 * whose exact height rounds up a px taller, and doesn't measure it again (#3305). A picture would leave that px bare.
 * Called after the view is placed at its measured height, which stays its own: a card that only moves is laid out again
 * without a measure, and must come out the same each time.
 */
internal fun View.reachDown(extra: Int) {
    if (extra > 0) endLower(extra)
}

/** Makes this view end at [bottom] in its parent, which its exact height rounds to from the card's exact top: a px from where its own does. */
internal fun View.endAt(bottom: Int) = endLower(bottom - top - measuredHeight)

/** Places the view [extra] px taller (or shorter, less than 0) than it measured, its own measure kept. */
private fun View.endLower(extra: Int) {
    if (extra == 0 || visibility == View.GONE) return
    val own = measuredHeight
    fun measureAt(h: Int) = measure(View.MeasureSpec.makeMeasureSpec(measuredWidth, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
    measureAt(own + extra) // for what's inside it
    layout(left, top, right, top + own + extra)
    measureAt(own)
}

/** The x-height of [text]'s font from its glyph's outline, device px, unrounded (getTextBounds rounds the ink). */
internal fun xHeightPx(text: TextView): Float {
    val path = Path().also { text.paint.getTextPath("x", 0, 1, 0f, 0f, it) }
    return RectF().also { @Suppress("DEPRECATION") path.computeBounds(it, true) }.let { -it.top }
}

/**
 * The line an inline `ha-icon` makes in a block of [text]'s font: [text]'s own line ([linePx]) and the icon's box ([iconPx]
 * square), its middle half an x-height over the baseline (`vertical-align: middle`), whichever reaches further each way.
 */
internal fun iconLinePx(text: TextView, linePx: Float, iconPx: Float): Float {
    val fm = text.paint.fontMetrics
    val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, text.textSize, linePx)
    val half = xHeightPx(text) / 2f
    val line = max(above, iconPx / 2f + half) + max(linePx - above, iconPx / 2f - half)
    // GeckoView's lines are whole app units; the outline's x-height isn't.
    val au = GeckoTextCut.appUnitsPerDevPx(text.resources.displayMetrics.density)
    return Math.round(line * au).toFloat() / au
}
