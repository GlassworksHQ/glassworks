/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.widget.LinearLayout

/**
 * hui-horizontal-stack-card's `#root { display: flex }` with each card `flex: 1 1 0`: every shown card an equal share of
 * the width less the gaps, a fraction of a device px at 1.5x (71 CSS px of 150 is 106.5), each edge rounded where it
 * falls, as GeckoView paints them: 107, then 119 past the 12 px gap (#2206). A LinearLayout's weights floor the first
 * share instead (106, then 118). The gap is whole px ([gapBetweenShown]'s divider), so the LinearLayout's own placement
 * puts each card at its rounded edge once it has the width between them. Under RTL the first card is on the right and
 * its edges round where they fall there ([79.5, 151) is [80, 151) in 151 px), so the widths come from physical edges.
 *
 * The edges are exact: whole numbers of 1/9600 device px ([UNIT]), in which any whole number of app units (1/60 CSS px,
 * as Gecko lays flex out) is whole at 1x, 1.5x, 2x and 3x, and half a px at any scale. A float edge lands just short of
 * a tie (405 px, an 8 px gap and six cards put the third card's end at 198.5, which a float reads as 198.49998). Ties round up, as
 * GeckoView snaps them (the census card's 106.5 and 118.5 are drawn at 107 and 119). A row that spans its section card
 * whole shares the card's exact width (a 497.8 CSS px card is 746.7 device px at 1.5x, not its whole 747: GeckoView's
 * second card there starts at 379, not 380).
 */
internal class HorizontalStackRow(context: android.content.Context, private val gap: Int) : LinearLayout(context), ExactHeight, dev.glassworks.engine.vitro.cards.CssMinContent, HaStack, DrawsInBox {
    override var heightIsDefinite: Boolean? = null

    init { orientation = HORIZONTAL }

    override fun wantMinContent() {
        for (i in 0 until childCount) dev.glassworks.engine.vitro.cards.CssMinContent.find(getChildAt(i))?.wantMinContent()
    }

    override fun minContentWidthPx(): Int = sumIntrinsic { dev.glassworks.engine.vitro.cards.CssMinContent.widthPx(it).toFloat() }.toInt()

    override fun minContentExactPx(): Float = sumIntrinsic { dev.glassworks.engine.vitro.cards.CssMinContent.exactWidthPx(it) }

    override fun maxContentWidthPx(): Int = sumIntrinsic { dev.glassworks.engine.vitro.cards.CssMinContent.maxWidthPx(it).toFloat() }.toInt()

    private fun sumIntrinsic(widthOf: (View) -> Float): Float {
        var total = 0f
        var shown = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v.visibility == GONE) continue
            total += widthOf(v)
            shown++
        }
        return if (shown == 0) 0f else total + gap * (shown - 1) + paddingLeft + paddingRight
    }

    /** Its tallest card's exact height (#3503), read before the row stretches its cards; NaN while one that reports none could be it. */
    override var exactHeightPx = Float.NaN
        private set
    override var mainHeightPx = -1
        private set

    override fun measureChildWithMargins(child: View, widthSpec: Int, widthUsed: Int, heightSpec: Int, heightUsed: Int) {
        val lp = (child.layoutParams as? CarrierParams)?.takeIf { MeasureSpec.getMode(heightSpec) != MeasureSpec.EXACTLY && it.own.stale(child, it.width, heightSpec) }
        super.measureChildWithMargins(child, widthSpec, widthUsed, heightSpec, heightUsed)
        lp?.own?.read(child, lp.width, heightSpec)
    }

    private fun readHeights() {
        val cards = (0 until childCount).map(::getChildAt).filter { it.visibility != GONE }.mapNotNull { (it.layoutParams as? CarrierParams)?.own }
        val pad = paddingTop + paddingBottom
        exactHeightPx = (pad + OwnHeight.tallest(cards)).toFloat()
        val main = pad + (cards.maxOfOrNull { it.main } ?: 0)
        mainHeightPx = if (main == measuredHeight || exactHeightPx.isNaN() && childCount > 1) -1 else main
    }

    // Each card's origin fraction ([ExactOrigin]) rides on its params.
    override fun generateDefaultLayoutParams() = CarrierParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
    override fun generateLayoutParams(p: android.view.ViewGroup.LayoutParams?) = if (p is LayoutParams) CarrierParams(p) else CarrierParams(p ?: generateDefaultLayoutParams())
    override fun checkLayoutParams(p: android.view.ViewGroup.LayoutParams?) = p is CarrierParams

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val rowWidth = MeasureSpec.getSize(widthMeasureSpec)
        val inner = rowWidth - paddingLeft - paddingRight
        var shown = 0
        for (i in 0 until childCount) if (getChildAt(i).visibility != GONE) shown++
        val unbounded = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED || inner <= 0
        val n = shown.toLong().coerceAtLeast(1)
        val innerU = if (unbounded) 0L else exactInner(rowWidth, inner)
        // Each edge times n, in UNITs. Gaps wider than the row leave the cards nothing (CSS shrinks them to 0 and the
        // gaps overflow): never a negative width, which LayoutParams would read as MATCH_PARENT or WRAP_CONTENT.
        val share = (innerU - gap * UNIT * (n - 1)).coerceAtLeast(0L)
        val step = share + gap * UNIT * n
        val den = n * UNIT
        // The row's own fraction ([ExactOrigin.of]): its cards' edges round where they fall on the page, as GeckoView's do.
        val origin = Math.round(ExactOrigin.of(this).toDouble() * den)
        val rtl = pageRtl(this)
        var k = 0L
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v.visibility == GONE) continue
            val lp = v.layoutParams as? LayoutParams ?: continue
            if (unbounded) {
                // No width to share (a parent that measures it unbounded): the plain equal weights, as before.
                lp.width = 0
                lp.weight = 1f
                ExactOrigin.give(v, 0f, Float.NaN)
            } else {
                // Each physical edge, on the page: the row's fraction plus the edge.
                val left = origin + if (rtl) innerU * n - (k * step + share) else k * step
                lp.width = px(left + share, den) - px(left, den)
                lp.weight = 0f
                ExactOrigin.give(v, (left - px(left, den).toLong() * den).toFloat() / den, share.toFloat() / den, innerKnown)
            }
            k++
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY) readHeights()
        // HA lets a card's overflowing content paint into the gap, e.g. narrow inline area controls.
        clipChildren = !cardSpills(this)
        clipToPadding = clipChildren
        // Once every row in the outermost one has measured, so that a title changes hands once, if at all.
        if (!inARow()) giveTitles(this, null)
    }

    private fun inARow(): Boolean {
        var p = parent
        while (p is android.view.ViewGroup && p !is CardSurface && p !is VitroView) {
            if (p is HorizontalStackRow) return true
            p = p.parent
        }
        return false
    }

    /**
     * Who draws the title of each stack in [group]: the outermost row round it that a card spills in, before its cards
     * ([TitledStack]); with none, the stack. A card's own background is over what a row draws first, so a title inside a
     * card stays with it. So does one in a view with an opacity, which CSS paints as one group: they fade together (#3490).
     */
    private fun giveTitles(group: android.view.ViewGroup, around: HorizontalStackRow?) {
        val drawer = around ?: (group as? HorizontalStackRow)?.takeUnless { it.clipChildren }
        for (i in 0 until group.childCount) {
            val v = group.getChildAt(i)
            val outside = drawer.takeUnless { v.alpha < 1f || v in fading }
            if (v is TitledStack) v.titleDrawer = outside
            if (v is android.view.ViewGroup && v !is CardSurface) giveTitles(v, outside)
        }
    }

    /** What fades in or out in this row now, from before its first frame. */
    private val fading = ArrayList<View>(0)

    companion object {
        /** [view]'s opacity starts to change, or is where it stays: the titles in it go to who draws them now. */
        fun fades(view: View, fading: Boolean) {
            val row = generateSequence(view.parent) { it.parent }.takeWhile { it !is VitroView }.filterIsInstance<HorizontalStackRow>()
                .firstOrNull { !it.inARow() } ?: return
            row.fading -= view
            if (fading) row.fading += view
            row.giveTitles(row, null)
        }

        /** 1/9600 device px: an app unit (1/60 CSS px) is 240 of them at 1.5x. */
        private const val UNIT = 9600L

        /** [num] / [den] rounded to the nearest whole, ties up. */
        private fun px(num: Long, den: Long): Int = Math.floorDiv(2 * num + den, 2 * den).toInt()
    }

    /** The titles it draws over its cards' cells, which it only does while one spills. */
    override val drawnBox: android.graphics.Rect?
        get() = if (clipChildren) null else android.graphics.Rect(0, 0, width, height)

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        if (!clipChildren) drawTitles(canvas, this)
        super.dispatchDraw(canvas)
    }

    private fun drawTitles(canvas: android.graphics.Canvas, group: android.view.ViewGroup) {
        for (i in 0 until group.childCount) {
            val v = group.getChildAt(i)
            if (v !is android.view.ViewGroup || v is CardSurface || v.visibility != VISIBLE) continue
            canvas.save()
            canvas.translate(v.x, v.y)
            if (v is TitledStack && v.titleDrawer === this) v.drawTitle(canvas)
            drawTitles(canvas, v)
            canvas.restore()
        }
    }

    /**
     * Whether a card in [group] spills ([CardSurface.contentSpills]), in this row or in a stack or grid inside it, or
     * such a stack's title does: a word wider than the stack ([dev.glassworks.engine.vitro.cards.CssBlockText]).
     */
    private fun cardSpills(group: android.view.ViewGroup): Boolean = (0 until group.childCount).any { i ->
        when (val v = group.getChildAt(i)) {
            is CardSurface -> v.visibility != GONE && v.paintsPastEdges
            is android.view.ViewGroup -> v.visibility != GONE && (v is RunsPastSlot && v.spillsPastSlot || cardSpills(v))
            else -> v.visibility != GONE && v.measuredWidth > group.measuredWidth
        }
    }

    // `display: flex` from the inline start: the first card on the right in a right-to-left page ([mirrorChildren]),
    // inside the row's padding, which a card-mod `padding` sets physically.
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        mirrorChildren(this, withinPadding = true)
        keepToCells()
        // Where the titles are is in this row's own drawing.
        if (!clipChildren) invalidate()
    }

    /** A card wider than its share of the row runs over the next one, as a flex item's content does; it doesn't push it along. */
    private fun keepToCells() {
        var before = 0
        val rtl = pageRtl(this)
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            val cell = v.layoutParams?.width ?: continue
            if (v.visibility == GONE || cell <= 0) continue
            val past = (v.measuredWidth - cell).coerceAtLeast(0)
            // On a right-to-left page the mirror took the card's whole width from the right: back to its cell's left edge,
            // from where the card moves itself ([CardSurface.cellShift]).
            val by = if (rtl) before + past else -before
            if (by != 0) v.offsetLeftAndRight(by)
            before += past
        }
    }

    /** Whether [exactInner] last found an exact width to share, not the row's whole px. */
    private var innerKnown = false

    /**
     * The row's inner width in [UNIT]s: its section card's exact width ([HaGridLayout.LayoutParams.exactWidthCss]), or
     * the share of the horizontal stack it's a card of ([ExactOrigin.WidthCarrier.exactWidthPx]), less
     * the whole-px paddings and margins between them, when the row spans that card whole (they add up to the card's
     * rounded width); else its own whole px.
     */
    private fun exactInner(rowWidth: Int, inner: Int): Long {
        val whole = inner * UNIT
        innerKnown = false
        var insets = (rowWidth - inner).toLong()
        var v: View = this
        while (true) {
            val lp = v.layoutParams
            if (lp is HaGridLayout.LayoutParams) {
                if (lp.exactWidthCss.isNaN()) return whole
                val exact = Math.round(Math.round(lp.exactWidthCss * 60.0) * UNIT.toDouble() / GeckoTextCut.appUnitsPerDevPx(resources.displayMetrics.density))
                // The cell is laid out from both its edges where they fall on the page (its fraction, [ExactOrigin]): at
                // f = -0.5 a 588.9 px cell is 588 px wide, not round_half_up(588.9) (#2921 review).
                val o = Math.round(lp.originFraction.toDouble() * UNIT)
                innerKnown = inner + insets == (px(o + exact, UNIT) - px(o, UNIT)).toLong()
                return if (innerKnown) exact - insets * UNIT else whole
            }
            // A horizontal stack's card (a stack nested in a stack's card, #2921 review) or a layout-card's: the outer row's exact share.
            if (lp is ExactOrigin.WidthCarrier && !lp.exactWidthPx.isNaN()) {
                val exact = Math.round(lp.exactWidthPx.toDouble() * UNIT)
                // From both its edges where they fall on the page, as a section cell's above.
                val o = Math.round(lp.originFraction.toDouble() * UNIT)
                val spans = inner + insets == (px(o + exact, UNIT) - px(o, UNIT)).toLong()
                innerKnown = spans && lp.widthKnown
                return if (spans) exact - insets * UNIT else whole
            }
            if (lp is MarginLayoutParams) insets += lp.leftMargin + lp.rightMargin
            val parent = v.parent as? View ?: return whole
            insets += parent.paddingLeft + parent.paddingRight
            v = parent
        }
    }
}
