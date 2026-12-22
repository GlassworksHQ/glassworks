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
open class ExactStackColumn(context: Context) : LinearLayout(context), ExactHeight, HandsOnOriginY {
    /** A card's params: they carry its exact-top fraction ([ExactOrigin.ofY]) and optional exact CSS vertical margins. */
    class CardParams : LinearLayout.LayoutParams, ExactOrigin.CarrierY {
        override var originFractionY = 0f
        internal var remeasureY = false
        internal var exactTopMarginPx = Float.NaN
        internal var exactBottomMarginPx = Float.NaN

        constructor(width: Int, height: Int) : super(width, height)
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
        is CardParams -> p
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
    private var exactEnabled = true

    /** Extra CSS px above the first shown child compared to [paddingTop] (fractional padding). */
    protected open fun paddingTopDeltaPx(): Double = 0.0

    /** Extra CSS px below the last shown child compared to [paddingBottom] (fractional padding). */
    protected open fun paddingBottomDeltaPx(): Double = 0.0

    /** Whether this column can model its exact height for [heightMeasureSpec] (false for fixed or unmodelled heights). */
    protected open fun reportsExactHeight(heightMeasureSpec: Int): Boolean = true

    private fun topDelta(child: View): Double {
        val lp = child.layoutParams as? CardParams ?: return 0.0
        return if (lp.exactTopMarginPx.isNaN()) 0.0 else lp.exactTopMarginPx.toDouble() - lp.topMargin
    }

    private fun bottomDelta(child: View): Double {
        val lp = child.layoutParams as? CardParams ?: return 0.0
        return if (lp.exactBottomMarginPx.isNaN()) 0.0 else lp.exactBottomMarginPx.toDouble() - lp.bottomMargin
    }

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
        exactEnabled = reportsExactHeight(heightMeasureSpec)
        if (!exactEnabled) {
            exactHeightPx = Float.NaN
            mainHeightPx = -1
            fractionOnly = false
            return
        }
        // A new fraction measures its card again, so its height follows it in this pass.
        val fy = ExactOrigin.ofY(this)
        var passes = 0
        while (giveFractions(fy)) {
            settlingY = true
            try {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            } finally {
                settlingY = false
            }
            if (++passes > childCount) break
        }
        val content = contentPx()
        val extra = exactExtraPx()
        exactHeightPx = if (extra.isNaN()) Float.NaN else (content + extra).toFloat()
        mainHeightPx = -1
        // Stretched, it's the height it's given, as on main.
        fractionOnly = false
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) return
        val whole = measuredHeight
        val grow = grownByPx(fy)
        if (grow != 0) setMeasuredDimension(measuredWidth, whole + grow)
        val main = whole - ExactHeight.pastMain(this)
        if (main != measuredHeight) mainHeightPx = main
    }

    private fun giveFractions(fy: Float): Boolean {
        var extra = paddingTopDeltaPx()
        var exactRun = true
        var remeasure = false
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            if (exactRun) extra += topDelta(c)
            val exact = if (exactRun) ExactHeight.of(c, c.measuredHeight) else Double.NaN
            if (exact.isNaN()) exactRun = false
            val f = ExactOrigin.fraction(fy + if (exactRun) extra else 0.0)
            val p = c.layoutParams as? ExactOrigin.CarrierY
            if (p != null && p.originFractionY != f) {
                p.originFractionY = f
                val reads = ExactOrigin.relayoutY(c)
                if (readsFractionInMeasure(c)) {
                    (c.layoutParams as? CardParams)?.remeasureY = true
                    remeasure = true
                } else if (reads && c.isLaidOut && c !in layOutAgainY) {
                    layOutAgainY += c
                }
            }
            if (exactRun) extra += (exact - c.measuredHeight) + bottomDelta(c)
        }
        return remeasure
    }

    private fun exactExtraPx(): Double {
        var extra = paddingTopDeltaPx()
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            extra += topDelta(c)
            val exact = ExactHeight.of(c, c.measuredHeight)
            if (exact.isNaN()) return Double.NaN
            extra += (exact - c.measuredHeight) + bottomDelta(c)
        }
        return extra + paddingBottomDeltaPx()
    }

    private fun grownByPx(fy: Float): Int {
        var extra = paddingTopDeltaPx()
        var lastShift = 0
        var lastBottomMargin = 0
        var hasShown = false
        var pastMain = 0
        var broken = false
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            pastMain += c.measuredHeight - ExactHeight.mainOf(c, c.measuredHeight)
            if (broken) continue
            extra += topDelta(c)
            val exact = ExactHeight.of(c, c.measuredHeight)
            if (exact.isNaN()) {
                broken = true
                continue
            }
            hasShown = true
            lastShift = ExactOrigin.snap(fy, extra)
            lastBottomMargin = (c.layoutParams as? MarginLayoutParams)?.bottomMargin ?: 0
            extra += (exact - c.measuredHeight) + bottomDelta(c)
        }
        if (broken) return -pastMain
        extra += paddingBottomDeltaPx()
        val bottomGrow = ExactOrigin.snap(fy, extra)
        return if (!hasShown) bottomGrow else maxOf(bottomGrow, lastShift - lastBottomMargin - paddingBottom)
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
        if (exactEnabled) {
            val fy = ExactOrigin.ofY(this)
            var extra = paddingTopDeltaPx()
            var pastMain = 0
            var exactRun = true
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c.visibility == View.GONE) continue
                if (exactRun) extra += topDelta(c)
                val top = c.top
                val exact = if (exactRun) ExactHeight.of(c, c.measuredHeight) else Double.NaN
                if (exact.isNaN()) exactRun = false
                val by = if (exactRun) ExactOrigin.snap(fy, top + extra) - top else -pastMain
                if (by != 0) c.offsetTopAndBottom(by)
                if (exactRun) extra += (exact - c.measuredHeight) + bottomDelta(c)
                pastMain += c.measuredHeight - ExactHeight.mainOf(c, c.measuredHeight)
            }
        }
        for (i in layOutAgainY.indices) ExactOrigin.layOutReaders(layOutAgainY[i])
        layOutAgainY.clear()
    }
}

/**
 * A horizontal row of cards or columns that reports its exact height ([ExactHeight], #3305, #3510):
 * `VerticalStackInCardView` (`horizontal: true`), `LayoutCardView.GridRow` (`stretchToTallest = true`), and
 * `LayoutCardView`'s column row. Measures every child at its natural height (UNSPECIFIED) first, reads [ExactHeight.of]
 * before any stretch, and reports NaN when a counted visible child reports NaN or when a non-counted filler (a grid
 * [android.widget.Space]) decides the row's height.
 */
open class ExactRow(
    context: Context,
    private val stretchToTallest: Boolean = false,
) : LinearLayout(context), ExactHeight {
    init { orientation = HORIZONTAL }

    final override var exactHeightPx: Float = Float.NaN
        private set

    final override var mainHeightPx: Int = -1
        private set

    var overflows = false
        private set

    /** Whether [child] is a real item of the row (false for a grid [android.widget.Space] filler). */
    protected open fun countsChild(child: View): Boolean = true

    /** Exact CSS vertical margins (top + bottom, device px) around [child] inside the row. */
    protected open fun childVerticalMarginPx(child: View): Double {
        val lp = child.layoutParams as? MarginLayoutParams ?: return 0.0
        return (lp.topMargin + lp.bottomMargin).toDouble()
    }

    /** The cards the row stretches to its height, and whether each originally asked for MATCH_PARENT. */
    private val stretched = ArrayList<View>()
    private val restoreMatchParent = ArrayList<View>()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val fixedHeight = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        stretched.clear()
        restoreMatchParent.clear()
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val lp = c.layoutParams
            if (lp.height == LayoutParams.MATCH_PARENT) {
                stretched += c
                restoreMatchParent += c
                lp.height = LayoutParams.WRAP_CONTENT
            } else if ((fixedHeight || stretchToTallest) && countsChild(c)) {
                stretched += c
            }
        }
        // Measure every child at its natural height (UNSPECIFIED), never constrained by a fixed slot's height
        // (which would shrink children inside a nested vertical-stack to 0).
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        var tallestExact = Double.NaN
        var tallestCardLaidOuter = -1
        var tallestCardMeasured = 0
        var tallestFillerLaidOuter = -1
        var exact = true
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as? MarginLayoutParams
            val laidMargin = (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0)
            val laidOuter = c.measuredHeight + laidMargin
            if (!countsChild(c)) {
                if (laidOuter > tallestFillerLaidOuter) tallestFillerLaidOuter = laidOuter
                continue
            }
            if (laidOuter > tallestCardLaidOuter) tallestCardLaidOuter = laidOuter
            if (c.measuredHeight > tallestCardMeasured) tallestCardMeasured = c.measuredHeight
            val e = ExactHeight.of(c, c.measuredHeight)
            if (e.isNaN()) {
                exact = false
            } else {
                val outer = e + childVerticalMarginPx(c)
                if (tallestExact.isNaN() || outer > tallestExact) tallestExact = outer
            }
        }
        val fillerDecides = tallestFillerLaidOuter >= 0 && (tallestCardLaidOuter < 0 || tallestFillerLaidOuter > tallestCardLaidOuter)
        val noVisible = tallestCardLaidOuter < 0 && tallestFillerLaidOuter < 0
        exactHeightPx = when {
            !exact || fillerDecides -> Float.NaN
            noVisible -> (paddingTop + paddingBottom).toFloat()
            tallestExact.isNaN() -> Float.NaN
            else -> (tallestExact + paddingTop + paddingBottom).toFloat()
        }
        mainHeightPx = -1
        if (fixedHeight) {
            setMeasuredDimension(measuredWidth, MeasureSpec.getSize(heightMeasureSpec))
        } else if (!exactHeightPx.isNaN()) {
            val snapped = ExactOrigin.snap(ExactOrigin.ofY(this), exactHeightPx.toDouble())
            if (kotlin.math.abs(exactHeightPx - measuredHeight) >= 1f && snapped != measuredHeight) {
                mainHeightPx = measuredHeight
                setMeasuredDimension(measuredWidth, snapped)
            }
        }
        val inner = measuredHeight - paddingTop - paddingBottom
        for (c in restoreMatchParent) c.layoutParams.height = LayoutParams.MATCH_PARENT
        for (c in stretched) {
            if (c.visibility == GONE) continue
            val target = if (fixedHeight) {
                val lp = c.layoutParams as? MarginLayoutParams
                (inner - (lp?.topMargin ?: 0) - (lp?.bottomMargin ?: 0)).coerceAtLeast(0)
            } else {
                tallestCardMeasured
            }
            if (c.measuredHeight < target) {
                c.measure(
                    MeasureSpec.makeMeasureSpec(c.measuredWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(target, MeasureSpec.EXACTLY),
                )
            }
        }
        overflows = (0 until childCount).any { i ->
            val c = getChildAt(i)
            val lp = c.layoutParams as? MarginLayoutParams
            c.visibility != GONE && c.measuredHeight + (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0) > inner
        }
    }
}

/**
 * A card header's [text] (one line or more) in a block that reports its exact height (#2475): [padCss] CSS px of
 * padding over and under it, and [linePx] device px a line, as GeckoView stacks them. The stacks' `h1.card-header` has
 * a 28.8 CSS px line (24 px at 1.2), 43.2 device px at 1.5x, where the view's line is 43.
 */
internal class ExactTextBlock(
    context: Context,
    val text: TextView,
    private val padCss: Float,
    private val linePx: Float,
) : FrameLayout(context), ExactHeight {
    init {
        clipChildren = false
        clipToPadding = false
        addView(text, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    override val exactHeightPx: Float
        get() = padCss * resources.displayMetrics.density + exactLinesPx(text, linePx)
}

/** A text's exact height, device px: [linePx] for each of its lines. NaN when it's GONE or has no lines. */
internal fun exactLinesPx(text: TextView, linePx: Float): Float {
    val lines = text.lineCount
    return if (text.visibility == View.GONE || lines <= 0) Float.NaN else lines * linePx
}
