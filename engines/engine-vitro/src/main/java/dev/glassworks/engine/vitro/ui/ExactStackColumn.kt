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
import dev.glassworks.engine.vitro.cards.hasNoLine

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
open class ExactStackColumn(context: Context) : LinearLayout(context), ExactHeight, HandsOnOriginY, HaStack {
    override var heightIsDefinite: Boolean? = null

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

    final override var exactAtPx: Int = -1
        private set

    override var fractionOnly = false
    private var settlingY = false
    private var exactEnabled = true

    /** What the gap between two shown cards (the middle divider) lost to whole px. */
    internal var gapLostPx = 0f

    /** Extra CSS px above the first shown child compared to [paddingTop] (fractional padding). */
    protected open fun paddingTopDeltaPx(): Double = 0.0

    /** Extra CSS px below the last shown child compared to [paddingBottom] (fractional padding). */
    protected open fun paddingBottomDeltaPx(): Double = 0.0

    /** Whether this column can model its exact height (false for unmodelled configs or hidden layout-card children). */
    protected open fun reportsExactHeight(): Boolean = true

    private fun topDelta(child: View): Double {
        val gap = if (gapLostPx == 0f || child === firstShown()) 0.0 else gapLostPx.toDouble()
        val lp = child.layoutParams as? CardParams ?: return gap
        return gap + if (lp.exactTopMarginPx.isNaN()) 0.0 else lp.exactTopMarginPx.toDouble() - lp.topMargin
    }

    private fun firstShown(): View? {
        for (i in 0 until childCount) getChildAt(i).let { if (it.visibility != View.GONE) return it }
        return null
    }

    private fun bottomDelta(child: View): Double {
        val lp = child.layoutParams as? CardParams ?: return 0.0
        return if (lp.exactBottomMarginPx.isNaN()) 0.0 else lp.exactBottomMarginPx.toDouble() - lp.bottomMargin
    }

    /** The cards a fraction-only pass gave a new fraction without measuring them: [onLayout] lays their readers out again. */
    private val layOutAgainY = ArrayList<View>()

    // Measured again only for a new fraction: a card that doesn't read it keeps the measure it had in this pass. One that
    // reads it only as it lays out ([LaysOutFromOriginY]) is laid out again once placed, not measured again: View.layout
    // skips onLayout at the same bounds for a view not measured since forceLayout.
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
        exactAtPx = -1
        exactEnabled = reportsExactHeight()
        val fy = ExactOrigin.ofY(this)
        if (!exactEnabled) {
            // Even when exactness is off (NaN layout-card), rows and columns carry CardParams (CarrierY):
            // forward the enclosing exact-top fraction on every pass so ExactOrigin.ofY matches main.
            val f = ExactOrigin.fraction(fy.toDouble())
            if (giveConstantFraction(f)) {
                settlingY = true
                try {
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                } finally {
                    settlingY = false
                }
            }
            exactHeightPx = Float.NaN
            mainHeightPx = -1
            fractionOnly = false
            return
        }
        // A new fraction measures its card again, so its height follows it in this pass.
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
        if (!exactHeightPx.isNaN()) exactAtPx = measuredHeight
        val main = whole - ExactHeight.pastMain(this)
        if (main != measuredHeight) mainHeightPx = main
    }

    private fun giveConstantFraction(f: Float): Boolean {
        var remeasure = false
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            val p = c.layoutParams as? ExactOrigin.CarrierY ?: continue
            if (p.originFractionY == f) continue
            p.originFractionY = f
            if (readsFractionInMeasure(c)) {
                ExactOrigin.relayoutY(c)
                (c.layoutParams as? CardParams)?.remeasureY = true
                remeasure = true
            } else if (laysOutFromOriginY(c) && c.isLaidOut && c !in layOutAgainY) {
                layOutAgainY += c
            }
        }
        return remeasure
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
                if (readsFractionInMeasure(c)) {
                    ExactOrigin.relayoutY(c)
                    (c.layoutParams as? CardParams)?.remeasureY = true
                    remeasure = true
                } else if (laysOutFromOriginY(c) && c.isLaidOut && c !in layOutAgainY) {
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

/** Whether [v] or anything inside it reads its exact-top fraction during layout ([LaysOutFromOriginY]). */
private fun laysOutFromOriginY(v: View): Boolean =
    v is LaysOutFromOriginY || v is ViewGroup && (0 until v.childCount).any { laysOutFromOriginY(v.getChildAt(it)) }

/**
 * A horizontal row of cards or columns that reports its exact height ([ExactHeight], #3305, #3510):
 * `VerticalStackInCardView` (`horizontal: true`), `LayoutCardView.GridRow` (`stretchToTallest = true`), and
 * `LayoutCardView`'s column row. Measures every child at its natural height (UNSPECIFIED) first, caches each child's
 * natural height / main height / exact height across stretches (so a sibling update never reads a stale NaN from a
 * stretched child's measure cache), honors [fractionOnly] so unchanged stretched siblings aren't remeasured, and
 * reports NaN when a counted visible child reports NaN or when a non-counted filler (a grid [android.widget.Space])
 * decides the row's height.
 */
open class ExactRow(
    context: Context,
    private val stretchToTallest: Boolean = false,
) : LinearLayout(context), ExactHeight, HandsOnOriginY {
    open class RowParams : LinearLayout.LayoutParams {
        internal var naturalWidth = -1
        internal var naturalHeight = -1
        internal var naturalMainHeight = -1
        internal var naturalExact = Double.NaN
        internal var stretchedTo = -1
        internal var lastGone = false
        internal var lastOriginFractionY = Float.NaN

        constructor(width: Int, height: Int) : super(width, height)
        constructor(width: Int, height: Int, weight: Float) : super(width, height, weight)
        constructor(source: ViewGroup.LayoutParams) : super(source)
        constructor(source: LinearLayout.LayoutParams) : super(source)
    }

    init { orientation = HORIZONTAL }

    override fun checkLayoutParams(p: ViewGroup.LayoutParams?): Boolean = p is RowParams
    override fun generateDefaultLayoutParams(): LayoutParams = RowParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
    override fun generateLayoutParams(p: ViewGroup.LayoutParams?): LayoutParams = when (p) {
        is RowParams -> p
        is LinearLayout.LayoutParams -> RowParams(p)
        null -> generateDefaultLayoutParams()
        else -> RowParams(p)
    }

    final override var exactHeightPx: Float = Float.NaN
        private set

    final override var mainHeightPx: Int = -1
        private set

    override var fractionOnly = false

    var overflows = false
        private set

    /** Whether this row should report its exact height (false when an enclosing layout-card is unmodelled/hidden). */
    protected open fun reportsExactHeight(): Boolean = true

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
    private val layOutAgainY = ArrayList<View>()
    private var lastWidthSpec = 0
    private var lastMeasuredWidth = 0
    private var wasRequested = BooleanArray(0)
    private var wasFractionChanged = BooleanArray(0)

    private fun forceThroughWrappers(v: View) {
        v.forceLayout()
        var cur = v
        while (cur !is ExactHeight && cur is ViewGroup && cur.childCount == 1) {
            val child = cur.getChildAt(0)
            if (child.visibility == GONE) break
            child.forceLayout()
            cur = child
        }
    }

    private fun canSkipNormalMeasure(widthMeasureSpec: Int): Boolean {
        if (widthMeasureSpec != lastWidthSpec || childCount == 0) return false
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val lp = c.layoutParams as? RowParams ?: return false
            val gone = c.visibility == GONE
            if (gone != lp.lastGone) return false
            if (gone) continue
            if (lp.naturalWidth < 0 || lp.naturalHeight < 0) return false
            // Before the first layout every child still carries its initial layout-request flag even though
            // it was just measured in this pass; only bail out for a real layout request on a laid-out child.
            if (!readsFractionInMeasure(c) && c.isLaidOut && c.isLayoutRequested) return false
        }
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val only = fractionOnly
        fractionOnly = false
        val rowFy = ExactOrigin.ofY(this)
        val fixedHeight = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        val exactEnabled = reportsExactHeight()
        val fastPath = only && canSkipNormalMeasure(widthMeasureSpec)
        stretched.clear()
        restoreMatchParent.clear()
        if (fastPath) {
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                val lp = c.layoutParams as RowParams
                if (lp.height == LayoutParams.MATCH_PARENT || ((fixedHeight || stretchToTallest) && countsChild(c))) {
                    stretched += c
                }
                if (c.visibility == GONE) continue
                lp.lastOriginFractionY = rowFy
                if (readsFractionInMeasure(c)) {
                    ExactOrigin.relayoutY(c)
                    c.measure(
                        MeasureSpec.makeMeasureSpec(lp.naturalWidth, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                    )
                    lp.naturalHeight = c.measuredHeight
                    lp.naturalMainHeight = ExactHeight.mainOf(c, c.measuredHeight)
                    lp.naturalExact = ExactHeight.of(c, c.measuredHeight)
                    lp.stretchedTo = -1
                } else if (laysOutFromOriginY(c) && c.isLaidOut && c !in layOutAgainY) {
                    layOutAgainY += c
                }
            }
        } else {
            if (wasRequested.size < childCount) wasRequested = BooleanArray(childCount)
            if (wasFractionChanged.size < childCount) wasFractionChanged = BooleanArray(childCount)
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                val lp = c.layoutParams as RowParams
                // Propagate a changed exact-top fraction to visible measure-time readers on the slow path too,
                // including a child that was hidden while the row's fraction changed and is now shown again.
                val changedFraction = c.visibility != GONE &&
                    (only || (!lp.lastOriginFractionY.isNaN() && lp.lastOriginFractionY != rowFy))
                wasFractionChanged[i] = changedFraction
                if (changedFraction && readsFractionInMeasure(c)) {
                    ExactOrigin.relayoutY(c)
                }
                wasRequested[i] = c.isLayoutRequested
                if (c.visibility != GONE && lp.stretchedTo >= 0 && (wasRequested[i] || lp.lastGone)) {
                    forceThroughWrappers(c)
                }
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
            lastWidthSpec = widthMeasureSpec
            lastMeasuredWidth = measuredWidth
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                val lp = c.layoutParams as RowParams
                val wasGone = lp.lastGone
                lp.lastGone = c.visibility == GONE
                if (c.visibility == GONE) continue
                lp.lastOriginFractionY = rowFy
                if (lp.stretchedTo >= 0 && !wasRequested[i] && !wasGone) {
                    // Android's measure cache may answer (w, UNSPECIFIED) without re-running onMeasure, leaving inner
                    // views stretched: keep the cached natural measurements if dimensions match, else force a real one.
                    if (c.measuredWidth != lp.naturalWidth || c.measuredHeight != lp.naturalHeight) {
                        forceThroughWrappers(c)
                        c.measure(
                            MeasureSpec.makeMeasureSpec(c.measuredWidth, MeasureSpec.EXACTLY),
                            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                        )
                        lp.naturalWidth = c.measuredWidth
                        lp.naturalHeight = c.measuredHeight
                        lp.naturalMainHeight = ExactHeight.mainOf(c, c.measuredHeight)
                        lp.naturalExact = ExactHeight.of(c, c.measuredHeight)
                        lp.stretchedTo = -1
                    }
                } else {
                    lp.naturalWidth = c.measuredWidth
                    lp.naturalHeight = c.measuredHeight
                    lp.naturalMainHeight = ExactHeight.mainOf(c, c.measuredHeight)
                    lp.naturalExact = ExactHeight.of(c, c.measuredHeight)
                    lp.stretchedTo = -1
                }
                if (wasFractionChanged[i] && !readsFractionInMeasure(c) && laysOutFromOriginY(c) && c.isLaidOut && c !in layOutAgainY) {
                    layOutAgainY += c
                }
            }
            for (c in restoreMatchParent) c.layoutParams.height = LayoutParams.MATCH_PARENT
        }

        var tallestExact = Double.NaN
        var tallestCardLaidOuter = -1
        var tallestCardMeasured = 0
        var tallestFillerLaidOuter = -1
        var tallestMainOuter = -1
        var exact = true
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as RowParams
            val laidMargin = lp.topMargin + lp.bottomMargin
            val laidOuter = lp.naturalHeight + laidMargin
            val mainOuter = lp.naturalMainHeight + laidMargin
            if (mainOuter > tallestMainOuter) tallestMainOuter = mainOuter
            if (!countsChild(c)) {
                if (laidOuter > tallestFillerLaidOuter) tallestFillerLaidOuter = laidOuter
                continue
            }
            if (laidOuter > tallestCardLaidOuter) tallestCardLaidOuter = laidOuter
            if (lp.naturalHeight > tallestCardMeasured) tallestCardMeasured = lp.naturalHeight
            val e = lp.naturalExact
            if (e.isNaN()) {
                exact = false
            } else {
                val outer = e + childVerticalMarginPx(c)
                if (tallestExact.isNaN() || outer > tallestExact) tallestExact = outer
            }
        }
        val fillerDecides = tallestFillerLaidOuter >= 0 && (tallestCardLaidOuter < 0 || tallestFillerLaidOuter > tallestCardLaidOuter)
        val noVisible = tallestCardLaidOuter < 0 && tallestFillerLaidOuter < 0
        if (fastPath) {
            val baseH = maxOf(
                suggestedMinimumHeight,
                paddingTop + paddingBottom + if (noVisible) 0 else maxOf(tallestCardLaidOuter, tallestFillerLaidOuter),
            )
            setMeasuredDimension(lastMeasuredWidth, baseH)
        }
        exactHeightPx = when {
            !exactEnabled || !exact || fillerDecides -> Float.NaN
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
                setMeasuredDimension(measuredWidth, snapped)
            }
        }
        if (!fixedHeight) {
            val mainRowH = maxOf(
                suggestedMinimumHeight,
                paddingTop + paddingBottom + if (noVisible) 0 else tallestMainOuter,
            )
            if (mainRowH != measuredHeight) mainHeightPx = mainRowH
        }
        val inner = measuredHeight - paddingTop - paddingBottom
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as RowParams
            val isStretched = c in stretched
            val target = if (!isStretched) {
                -1
            } else if (fixedHeight) {
                (inner - lp.topMargin - lp.bottomMargin).coerceAtLeast(0)
            } else {
                tallestCardMeasured
            }
            if (isStretched && lp.naturalHeight < target) {
                if (c.measuredHeight != target) {
                    c.measure(
                        MeasureSpec.makeMeasureSpec(lp.naturalWidth, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(target, MeasureSpec.EXACTLY),
                    )
                }
                lp.stretchedTo = target
            } else if (lp.stretchedTo >= 0) {
                // Previously stretched, now at its natural height: force a real UNSPECIFIED measure so inner views un-stretch.
                forceThroughWrappers(c)
                c.measure(
                    MeasureSpec.makeMeasureSpec(lp.naturalWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                )
                lp.stretchedTo = -1
            }
        }
        overflows = (0 until childCount).any { i ->
            val c = getChildAt(i)
            val lp = c.layoutParams as? MarginLayoutParams
            c.visibility != GONE && c.measuredHeight + (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0) > inner
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        for (i in layOutAgainY.indices) ExactOrigin.layOutReaders(layOutAgainY[i])
        layOutAgainY.clear()
    }
}

/**
 * A card header's [text] (one line or more) in a block that reports its exact height (#2475): [topCss] and [bottomCss]
 * CSS px of padding over and under it, and 1.2 times its size a line, as GeckoView stacks them. The stacks'
 * `h1.card-header` has a 28.8 CSS px line (24 px at 1.2), 43.2 device px at 1.5x, where the view's line is 43. Its
 * baselines snap from the block's own exact top (#3502): "Lights" in a card at 0.4 px, its baseline 65.1 px down, is
 * drawn at 65.5, so 66.
 */
internal class ExactTextBlock(
    context: Context,
    val text: TextView,
    private val topCss: Float,
    private val bottomCss: Float,
) : FrameLayout(context), ExactHeight, MeasuresFromOriginY {
    init {
        clipChildren = false
        clipToPadding = false
        addView(text, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    override val exactHeightPx: Float
        get() = (topCss + bottomCss) * resources.displayMetrics.density + exactLinesPx(text, 1.2f * text.textSize)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // From where the view starts its lines to where GeckoView does: the block's fraction, and the padding's own.
        val dp = resources.displayMetrics.density
        text.startLinesAt(ExactOrigin.ofY(this) + topCss * dp - text.paddingTop)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // Its paddings lose up to 1.4 px at 2.625x, too far from its exact height for what holds it to go on by that (#3493).
        val cut = (topCss + bottomCss) * dp - text.paddingTop - text.paddingBottom > 0.01f
        val exact = if (cut && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY) exactHeightPx else Float.NaN
        if (!exact.isNaN()) setMeasuredDimension(measuredWidth, ExactOrigin.roundHalfUp(exact.toDouble()))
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

/** A text's exact height, device px: [linePx] for each of its lines, none for one that [hasNoLine]. NaN when it's GONE or has no lines. */
internal fun exactLinesPx(text: TextView, linePx: Float): Float {
    val lines = text.lineCount
    return when {
        text.visibility == View.GONE || lines <= 0 -> Float.NaN
        text.text.isNotEmpty() && text.hasNoLine -> 0f
        else -> lines * linePx
    }
}
