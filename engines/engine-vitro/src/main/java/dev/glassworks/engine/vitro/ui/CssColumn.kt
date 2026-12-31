/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.endAt
import kotlin.math.abs

/**
 * A column inside a card, whose rows, gaps and paddings are CSS sizes (#3493). Cut to whole device px one by one, as
 * [VitroCardContext.px] does, each loses a fraction at a density like 1.33 or 2.625, and a column of ten rows is several px short of
 * GeckoView's. This one adds the sizes up uncut ([cssRow], [cssPadding]) and draws each row between its own edges, rounded where they
 * fall, as GeckoView does. A row that ends a px lower for it is laid out to there, so its fill and its touches reach that far.
 *
 * What has no CSS size of its own here (a text, a row as tall as its content) counts as the whole px it measured. Where no size has a
 * fraction it's a plain [LinearLayout]: at 1x, 2x and 3x for every whole size, at 1.5x for every even one. The edges are rounded from the column's own
 * top, wherever its card stands: a card that moves by a part of a px is never measured again for it, unlike a column of cards
 * ([ExactStackColumn]).
 */
internal open class CssColumn(context: Context) : LinearLayout(context), ExactHeight {
    /** A row's params: Android's whole px, and what they were before they were cut. */
    class RowParams(width: Int, height: Int) : LayoutParams(width, height) {
        /** What the margin above and the one below it lost to whole px. */
        internal var lostAbovePx = 0f
        internal var lostBelowPx = 0f

        /** The height it's set to, or its least, before it's cut. NaN: as its content. */
        internal var heightPx = Float.NaN

        /** What sizes inside it that are always part of its height lost to whole px. */
        internal var lostInsidePx = 0f

        /** Where it starts before that's rounded, px from where it's drawn: for what's rounded inside it. Set as it's laid out. */
        internal var startsPx = 0f

        /** Whether it has a height of its own that isn't whole px. */
        internal val isCut: Boolean get() = !heightPx.isNaN() && heightPx != heightPx.toInt().toFloat()
    }

    protected var lostTopPx = 0f
    protected var lostBottomPx = 0f
    private var lostAroundPx = 0f
    private var shiftPx = 0f

    /** Whether the card gives it a height, instead of its rows. */
    protected var stretched = false
        private set

    final override var exactHeightPx = Float.NaN
        private set
    final override var exactAtPx = -1
        private set

    /** Whether its rows stand in the middle: Android 6 has no `getGravity`. */
    private var centred = false

    init { orientation = VERTICAL }

    override fun setGravity(gravity: Int) {
        super.setGravity(gravity)
        centred = gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.CENTER_VERTICAL
    }

    /** Its last height from its rows: exact, as measured, and how wide it was. */
    private var ownPx = Float.NaN
    private var ownAtPx = -1
    private var ownWidth = -1

    /** The paddings above and below in CSS px; the sides are whole, as everywhere. */
    fun cssPadding(ctx: VitroCardContext, left: Int, topCss: Float, right: Int, bottomCss: Float) {
        lostTopPx = topCss * ctx.dp - ctx.px(topCss)
        lostBottomPx = bottomCss * ctx.dp - ctx.px(bottomCss)
        setPadding(left, ctx.px(topCss), right, ctx.px(bottomCss))
    }

    /** Its padding above before it's cut, device px. */
    val uncutTopPx: Float get() = paddingTop + lostTopPx

    /** Its paddings above and below before they're cut, device px. */
    val uncutPaddingsPx: Float get() = paddingTop + paddingBottom + lostTopPx + lostBottomPx

    /**
     * What the margins that hold this column in its card lost to whole px: a tile's reaches [over] px past the card at both ends, and is
     * placed at [near] and [far]. Without it the column would round up on its own, and the card be a px too tall. [lostTop] and [lostBottom]
     * are what the card's own paddings lost.
     */
    fun around(over: Float, near: Int, far: Int, lostTop: Float = 0f, lostBottom: Float = 0f) {
        val px = 2 * over - near - far + lostTop + lostBottom
        val shift = over - near + lostTop
        if (px == lostAroundPx && shift == shiftPx) return
        shiftPx = shift
        lostAroundPx = px
        requestLayout()
    }

    /** [c]'s exact height: its own, or the whole px it measured. */
    protected open fun exactOf(c: View): Double {
        val lp = c.layoutParams as? RowParams
        // The one that takes the room the others leave takes it uncut: they end where the column does.
        if (stretched && c.takesTheRest()) return c.measuredHeight - lostPx(except = c)
        // Its least height only while it's that: a taller content has its own.
        if (lp != null && !lp.heightPx.isNaN() && c.measuredHeight == lp.heightPx.toInt()) return lp.heightPx.toDouble()
        return (ExactHeight.of(c, c.measuredHeight).takeUnless(Double::isNaN) ?: c.measuredHeight.toDouble()) + (lp?.lostInsidePx ?: 0f)
    }

    private fun View.takesTheRest() = (layoutParams as LayoutParams).weight > 0f

    /** What all of the column's sizes lost to whole px, less [except]'s height. */
    protected fun lostPx(except: View? = null): Double {
        var px = (lostTopPx + lostBottomPx + lostAroundPx).toDouble()
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            (c.layoutParams as? RowParams)?.let { px += it.lostAbovePx + it.lostBelowPx }
            if (c !== except) px += exactOf(c) - c.measuredHeight
        }
        return px
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        stretched = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        exactAtPx = -1
        exactHeightPx = measuredHeight.toFloat()
        if (stretched) {
            // Measured a px higher or lower only to end where its exact height does ([endAt]), its rows as they were: that height is still its own.
            if (!isLayoutRequested && measuredWidth == ownWidth && abs(measuredHeight - ownPx) < 2) {
                exactHeightPx = ownPx
                exactAtPx = ownAtPx
            }
            return
        }
        val lost = lostPx()
        if (lost != 0.0) {
            exactHeightPx = (measuredHeight + lost).toFloat()
            setMeasuredDimension(measuredWidth, ExactOrigin.roundHalfUp(measuredHeight + lost))
            exactAtPx = measuredHeight
        }
        ownPx = exactHeightPx
        ownAtPx = exactAtPx
        ownWidth = measuredWidth
    }

    /**
     * How much too low Android puts rows in the middle of a column [height] px high: it halves what their whole px leave, which is more than
     * they do by all they lost. NaN in a height that isn't theirs, where less than a px over and under them cancels out.
     */
    private fun tooLowPx(height: Int): Double {
        var whole = paddingTop + paddingBottom
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility != View.GONE) whole += c.measuredHeight + (c.layoutParams as LayoutParams).run { topMargin + bottomMargin }
        }
        val android = ((height - whole) / 2).toDouble()
        if (!stretched) return android
        val lost = lostPx()
        return if (abs(lost) < 1) Double.NaN else android - (height - whole - lost) / 2
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val low = if (centred) tooLowPx(b - t) else 0.0
        if (low.isNaN()) return
        // The top still shifts when the bottom cancels its rounding error in the total height.
        var lost = lostTopPx.toDouble() + shiftPx - low
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            val lp = c.layoutParams as? RowParams
            lost += lp?.lostAbovePx ?: 0f
            val top = c.top
            val exact = exactOf(c)
            if (lost != 0.0) c.offsetTopAndBottom(ExactOrigin.roundHalfUp(top + lost) - top)
            lp?.startsPx = (top + lost - c.top).toFloat()
            if (exact != c.measuredHeight.toDouble()) c.endAt(ExactOrigin.roundHalfUp(top + lost + exact))
            lost += exact - c.measuredHeight + (lp?.lostBelowPx ?: 0f)
        }
    }
}

/**
 * A row of a [CssColumn], [height] CSS px high (null: as its content), with [top] and [bottom] CSS px of margin: the whole px of today for
 * Android, and what they lost beside them. [least]: the row may be higher, and [height] is its `min-height`. [inside]: the CSS sizes in a
 * row as high as its content that are always part of it, such as its paddings.
 */
internal fun VitroCardContext.cssRow(
    width: Int, height: Float? = null, top: Float = 0f, bottom: Float = 0f, least: Boolean = false, inside: List<Float> = emptyList(),
) =
    CssColumn.RowParams(width, if (height == null || least) WRAP_CONTENT else px(height)).apply {
        topMargin = px(top)
        bottomMargin = px(bottom)
        lostAbovePx = top * dp - topMargin
        lostBelowPx = bottom * dp - bottomMargin
        if (height != null) heightPx = height * dp
        for (css in inside) lostInsidePx += css * dp - px(css)
    }
