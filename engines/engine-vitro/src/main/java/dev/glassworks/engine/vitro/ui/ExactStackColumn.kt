/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A vertical stack that keeps its cards' exact heights (#2475): HA's vertical stack (`hui-stack-card`'s `#root`, and
 * the column of its title over it) and vertical-stack-in-card's column. A stack of a heading (38.4 px at 1.5x) and two
 * tiles is 228.4 px in GeckoView, where whole px give 228. It reports the 228.4 ([exactHeightPx]), so the section under
 * it starts where GeckoView draws it, and it moves its cards to their exact tops, rounded from its own
 * ([ExactHeight.stack]). A card in it that reports no exact height makes it report none, as on main.
 *
 * Each card gets the fraction of its own exact top ([ExactOrigin.CarrierY]), which a heading or a grid in it rounds
 * from, as a sidebar's sections do (#3009).
 *
 * Its exact height is its cards' whole px, the gaps between them and its paddings, plus its cards' fractions, read
 * from them at every measure. Stretched to a height (a sections cell as tall as its row), it holds the same cards, so it
 * reports the same exact height: a parent compares it with the stack's own height ([ExactHeight.of]).
 */
internal open class ExactStackColumn(context: Context) : LinearLayout(context), ExactHeight, HandsOnOriginY {
    /** A card's params: they carry its exact-top fraction ([ExactOrigin.ofY]). */
    class CardParams : LinearLayout.LayoutParams, ExactOrigin.CarrierY {
        override var originFractionY = 0f
        internal var remeasureY = false

        constructor(source: ViewGroup.LayoutParams) : super(source)
        constructor(source: LinearLayout.LayoutParams) : super(source)
    }

    init {
        orientation = VERTICAL
        // CSS `overflow: visible`, as the grid: what a card paints past its box is clipped where it was before.
        clipChildren = false
        clipToPadding = false
    }

    override fun checkLayoutParams(p: ViewGroup.LayoutParams?): Boolean = p is CardParams
    override fun generateLayoutParams(p: ViewGroup.LayoutParams?): LayoutParams = when (p) {
        is LinearLayout.LayoutParams -> CardParams(p)
        null -> CardParams(generateDefaultLayoutParams())
        else -> CardParams(p)
    }

    final override var exactHeightPx: Float = Float.NaN
        private set

    final override var mainHeightPx: Int = -1
        private set

    override var fractionOnly = false
    private var settlingY = false

    /** The cards a fraction-only pass gave a new fraction without measuring them: [onLayout] lays their readers out again. */
    private val layOutAgainY = ArrayList<View>()

    // Measured again only for a new fraction: a card that doesn't read it keeps the measure it had in this pass. One that
    // reads it only as it lays out ([LaysOutFromOriginY], forced by [ExactOrigin.relayoutY]) is laid out again once placed,
    // not measured again: View.layout skips onLayout at the same bounds for a view not measured since forceLayout.
    override fun measureChildWithMargins(child: View, widthSpec: Int, widthUsed: Int, heightSpec: Int, heightUsed: Int) {
        val lp = child.layoutParams as? CardParams
        if (settlingY) {
            if (lp == null || !lp.remeasureY) return
            lp.remeasureY = false
        } else if (fractionOnly && !readsFractionInMeasure(child)) {
            if (child.isLayoutRequested && child.isLaidOut && child !in layOutAgainY) layOutAgainY += child
            return
        }
        super.measureChildWithMargins(child, widthSpec, widthUsed, heightSpec, heightUsed)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // A new fraction measures its card again, so its height follows it in this pass.
        ExactHeight.settleFractionsY(
            this,
            ExactOrigin.ofY(this),
            onLayOutAgain = { c -> if (c !in layOutAgainY) layOutAgainY += c },
            onRemeasure = { c -> (c.layoutParams as? CardParams)?.remeasureY = true },
        ) {
            settlingY = true
            try {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            } finally {
                settlingY = false
            }
        }
        val content = contentPx()
        val extra = ExactHeight.fractions(this)
        exactHeightPx = if (extra.isNaN()) Float.NaN else (content + extra).toFloat()
        mainHeightPx = -1
        // Stretched, it's the height it's given, as on main.
        fractionOnly = false
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) return
        val whole = measuredHeight
        val grow = ExactHeight.grownBy(this, ExactOrigin.ofY(this))
        if (grow != 0) setMeasuredDimension(measuredWidth, whole + grow)
        val main = whole - ExactHeight.pastMain(this)
        if (main != measuredHeight) mainHeightPx = main
    }

    /**
     * Its shown cards' whole px with their margins, the gaps between them (`SHOW_DIVIDER_MIDDLE`, [LinearLayout]'s divider
     * between two shown cards) and its paddings: its own height, whatever height it's stretched to.
     */
    private fun contentPx(): Int {
        val gap = if (showDividers and SHOW_DIVIDER_MIDDLE != 0) dividerDrawable?.intrinsicHeight ?: 0 else 0
        var px = paddingTop + paddingBottom
        var shown = false
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            if (shown) px += gap
            shown = true
            val lp = c.layoutParams as LayoutParams
            px += c.measuredHeight + lp.topMargin + lp.bottomMargin
        }
        return px
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        ExactHeight.stack(this, ExactOrigin.ofY(this))
        for (i in layOutAgainY.indices) ExactOrigin.layOutReaders(layOutAgainY[i])
        layOutAgainY.clear()
    }
}

/**
 * A card header's [text] (one line or more) in a block that reports its exact height (#2475): [topCss] and [bottomCss]
 * CSS px of padding over and under it, and [linePx] device px a line, as GeckoView stacks them. The stacks'
 * `h1.card-header` has a 28.8 CSS px line (24 px at 1.2), 43.2 device px at 1.5x, where the view's line is 43. Its
 * baselines snap from the block's own exact top (#3502): "Lights" in a card at 0.4 px, its baseline 65.1 px down, is
 * drawn at 65.5, so 66.
 */
internal class ExactTextBlock(
    context: Context,
    val text: TextView,
    private val topCss: Float,
    private val bottomCss: Float,
    private val linePx: Float,
) : FrameLayout(context), ExactHeight, MeasuresFromOriginY {
    init {
        clipChildren = false
        clipToPadding = false
        addView(text, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    override val exactHeightPx: Float
        get() = (topCss + bottomCss) * resources.displayMetrics.density + exactLinesPx(text, linePx)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // From where the view starts its lines to where GeckoView does: the block's fraction, and the padding's own.
        text.startLinesAt(ExactOrigin.ofY(this) + topCss * resources.displayMetrics.density - text.paddingTop)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** Snaps the baselines of a one-block text ([dev.glassworks.engine.vitro.cards.lineBox]) from [px] past its view's own start. Before its measure. */
internal fun TextView.startLinesAt(px: Float) {
    val span = (text as? android.text.Spanned)?.let { it.getSpans(0, it.length, dev.glassworks.engine.vitro.cards.CssLineBoxSpan::class.java).firstOrNull() }
    if (span == null || span.origin == px) return
    span.origin = px
    // Set to itself, it drops the old layout, which keeps the text ([dev.glassworks.engine.vitro.cards.MdStack]).
    breakStrategy = breakStrategy
    forceLayout()
}

/** A text's exact height, device px: [linePx] for each of its lines. NaN when it's GONE or has no lines. */
internal fun exactLinesPx(text: TextView, linePx: Float): Float {
    val lines = text.lineCount
    return if (text.visibility == View.GONE || lines <= 0) Float.NaN else lines * linePx
}
