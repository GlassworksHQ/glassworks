/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.text.Spanned
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.ExactOrigin
import kotlin.math.abs

/**
 * A Markdown block's params: its collapsed margins unrounded ([exactTop], [exactBottom], device px), beside the
 * rounded [topMargin] and [bottomMargin] a plain [LinearLayout] would stack it with.
 */
internal class MdBlockParams(width: Int, height: Int) : LinearLayout.LayoutParams(width, height) {
    var exactTop = 0f
    var exactBottom = 0f
}

/** A column of Markdown blocks that stacks them as GeckoView does ([MdStack]): [MdBox], and [MdColumn] at the root. */
interface MdStacked {
    val stack: MdStack
}

/**
 * GeckoView stacks a Markdown card's blocks unrounded, margins and padding included, and draws each where its exact
 * top falls (#2647). HA's list item is 23.07 CSS px tall (its bullet makes the line taller than 22.4), 34.6 device px
 * at 1.5x: three of them are 103.8 px, not 3 x 34, and the link under them lands 2 px lower than whole-px blocks put
 * it. After its column's own measure, this sums its blocks' exact heights ([exactOf]: a box's own, a text's lines,
 * else its whole px) and margins, gives each block the fraction of its exact top (a text snaps its baselines from it,
 * [CssLineBoxSpan.origin]), and moves each to that top rounded half up; the column is as tall as its exact bottom.
 */
class MdStack {
    /** The fraction of the column's own exact top, which its parent column gives it: in [-0.5, 0.5). */
    var origin = 0f

    /** The column's padding and borders over and under its blocks, unrounded; NaN: its whole-px padding. */
    var padTop = Float.NaN
    var padBottom = Float.NaN

    /** The column's exact height at its last measure, device px. */
    var exactHeight = Float.NaN
        private set

    private var tops = IntArray(0)

    /**
     * Right after [group]'s own measure at [heightSpec]: each block given its exact top's fraction (measured again when
     * it changes) and the column's height from its exact bottom. Returns the height to measure the column at.
     */
    fun measured(group: LinearLayout, heightSpec: Int): Int {
        val n = group.childCount
        if (tops.size < n) tops = IntArray(n)
        var y = origin.toDouble() + if (padTop.isNaN()) group.paddingTop.toFloat() else padTop
        for (i in 0 until n) {
            val c = group.getChildAt(i)
            if (c.visibility == View.GONE) continue
            val lp = c.layoutParams as LinearLayout.LayoutParams
            y += (lp as? MdBlockParams)?.exactTop ?: lp.topMargin.toFloat()
            val top = ExactOrigin.roundHalfUp(y)
            if (give(c, (y - top).toFloat())) {
                val pad = group.paddingTop + group.paddingBottom + lp.topMargin + lp.bottomMargin
                c.measure(
                    View.MeasureSpec.makeMeasureSpec(c.measuredWidth, View.MeasureSpec.EXACTLY),
                    ViewGroup.getChildMeasureSpec(heightSpec, pad, lp.height),
                )
            }
            tops[i] = top
            y += exactOf(c)
            y += (lp as? MdBlockParams)?.exactBottom ?: lp.bottomMargin.toFloat()
        }
        y += if (padBottom.isNaN()) group.paddingBottom.toFloat() else padBottom
        exactHeight = (y - origin).toFloat()
        return ExactOrigin.roundHalfUp(y)
    }

    /** Right after [group]'s own layout: each block moved to its exact top ([measured]). Moves only. */
    fun place(group: LinearLayout) {
        for (i in 0 until minOf(group.childCount, tops.size)) {
            val c = group.getChildAt(i)
            if (c.visibility == View.GONE) continue
            val by = tops[i] - c.top
            if (by != 0) c.offsetTopAndBottom(by)
        }
    }

    companion object {
        /** The [CssLineBoxSpan] that lays [v]'s lines out, if it has one. */
        fun span(v: TextView): CssLineBoxSpan? =
            (v.text as? Spanned)?.let { it.getSpans(0, it.length, CssLineBoxSpan::class.java).singleOrNull() }

        /**
         * [v]'s exact height at its last measure, device px: a column's ([MdStacked]), a text's lines ([CssLineBoxSpan.exactHeight])
         * and padding, a list item's content's; else (or when that's a px or more off its measured height) its whole px.
         */
        fun exactOf(v: View): Double {
            val whole = v.measuredHeight
            val exact: Float? = when (v) {
                is MdStacked -> v.stack.exactHeight
                is TextView -> span(v)?.exactHeight?.let { it + v.compoundPaddingTop + v.compoundPaddingBottom }
                is FrameLayout -> v.getChildAt(0)?.takeIf { it.measuredHeight + v.paddingTop + v.paddingBottom == whole }
                    ?.let { exactOf(it).toFloat() + v.paddingTop + v.paddingBottom }
                else -> null
            }
            return if (exact == null || exact.isNaN() || abs(exact - whole) > 1f) whole.toDouble() else exact.toDouble()
        }

        /**
         * Gives [v] the fraction [f] of its exact top: a column's [MdStack.origin], a text's line boxes', a list item's
         * content's. Whether it changed, so that [v] is measured again. A text is laid out again with the same text and
         * spans; a cut one ([MdLineText], which sets its own text) keeps a fraction of 0.
         */
        fun give(v: View, f: Float): Boolean = when (v) {
            is MdStacked -> (v.stack.origin != f).also { if (it) v.stack.origin = f }
            is MdLineText -> false
            is TextView -> span(v)?.takeIf { it.origin != f }?.let { s ->
                s.origin = f
                v.text = v.text
                true
            } ?: false
            is FrameLayout -> v.getChildAt(0)?.let { give(it, f + v.paddingTop) } ?: false
            else -> false
        }
    }
}

/**
 * The margin over (or under) a block, device px, unrounded where the block's params carry it ([MdBlockParams]), taken
 * off the block: a first (or last) block's margin that escapes its box to collapse with the box's own.
 */
internal fun LinearLayout.LayoutParams.takeTopMargin(): Float =
    ((this as? MdBlockParams)?.exactTop?.also { exactTop = 0f } ?: topMargin.toFloat()).also { topMargin = 0 }

internal fun LinearLayout.LayoutParams.takeBottomMargin(): Float =
    ((this as? MdBlockParams)?.exactBottom?.also { exactBottom = 0f } ?: bottomMargin.toFloat()).also { bottomMargin = 0 }

/** The root of a Markdown render of more than one block: a plain column that stacks them as GeckoView ([MdStack]). */
internal class MdColumn(context: Context) : LinearLayout(context), MdStacked {
    override val stack = MdStack()

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        stack.origin = ExactOrigin.ofY(this)
        val h = stack.measured(this, heightMeasureSpec)
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY) setMeasuredDimension(measuredWidth, resolveSize(h, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        stack.place(this)
    }

    companion object {
        /**
         * [column]'s blocks into [into]: the column itself when it holds more than one, else its one block as it is (a
         * single block has nothing to stack, and stays where callers look for it).
         */
        fun adopt(into: LinearLayout, column: MdColumn) {
            if (column.childCount > 1) {
                into.addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                return
            }
            val only = column.getChildAt(0) ?: return
            column.removeView(only)
            into.addView(only, only.layoutParams)
        }
    }
}
