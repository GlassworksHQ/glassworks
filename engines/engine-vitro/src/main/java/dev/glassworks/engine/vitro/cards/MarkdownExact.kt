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
import dev.glassworks.engine.vitro.ui.MeasuresFromOriginY
import kotlin.math.abs

/**
 * A Markdown block's params: its collapsed margins unrounded ([exactTop], [exactBottom], device px), beside the
 * rounded [topMargin] and [bottomMargin] a plain [LinearLayout] would stack it with. A text block's line-box span is
 * kept here once found ([MdStack.spanOf]), for the text it was found in, so a measure looks it up only after the text
 * changes.
 */
internal class MdBlockParams(width: Int, height: Int) : LinearLayout.LayoutParams(width, height) {
    var exactTop = 0f
    var exactBottom = 0f
    var spanIn: CharSequence? = null
    var span: CssLineBoxSpan? = null
}

/** A column of Markdown blocks that stacks them as GeckoView does ([MdStack]): [MdBox], and [MdColumn] at the root. */
interface MdStacked {
    val stack: MdStack
}

/**
 * A Markdown block that knows its unrounded height, device px, at its last measure: a table's rows and spacing
 * ([MdTableView]), a block image's CSS height ([MdImageView]), a rule's borders ([MdRuleView]).
 */
interface MdExactHeight {
    val exactHeightPx: Float
}

/** An `<hr>`: exactly its borders (whole device px, as GeckoView snaps them) and CSS height tall, [exactHeightPx]. */
internal class MdRuleView(context: Context, override val exactHeightPx: Float) : View(context), MdExactHeight {
    private val px = Math.round(exactHeightPx).coerceAtLeast(if (exactHeightPx > 0f) 1 else 0)

    // A plain View would take all the height an AT_MOST spec offers; a rule is exactly its borders.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), px)
}

/**
 * GeckoView stacks a Markdown card's blocks unrounded, margins and padding included, and draws each where its exact
 * top falls (#2647). HA's list item is 23.07 CSS px tall (its bullet makes the line taller than 22.4), 34.6 device px
 * at 1.5x: three of them are 103.8 px, not 3 x 34, and the link under them lands 2 px lower than whole-px blocks put
 * it. After its column's own measure, this sums its blocks' exact heights ([exactOf]: a box's own, a text's lines, a
 * table's, an image's or a rule's, else its whole px) and margins, gives each block the fraction of its exact top (a
 * text snaps its baselines from it, [CssLineBoxSpan.origin]), and moves each to that top rounded half up; the column is
 * as tall as its exact bottom, never less than nothing, its blocks where their margins put them.
 */
class MdStack {
    /** The fraction of the column's own exact top, which its parent column gives it: in [-0.5, 0.5). */
    var origin = 0f

    /** The column's padding and borders over and under its blocks, unrounded; NaN: its whole-px padding. */
    var padTop = Float.NaN
    var padBottom = Float.NaN

    /**
     * Where a table cell's `vertical-align` puts its blocks in the room the cell leaves them: 0 at the top, 0.5 in the
     * middle (a `td`'s default), 1 at the bottom. Only a box measured to an exact height has that room.
     */
    var verticalShare = 0f

    /**
     * How far a table cell's `vertical-align` moves its blocks down, device px: its share of the room its row leaves it,
     * which the table works out from the exact heights it sized the row by ([MdTableView]). NaN: the share of the room
     * its own measured height leaves.
     */
    var shift = Float.NaN

    /** The column's exact height at its last measure, device px, never below 0. */
    var exactHeight = Float.NaN
        private set

    private var tops = IntArray(0)

    /**
     * Right after [group]'s own measure at [heightSpec]: each block given its exact top's fraction (measured again when
     * it changes) and the column's height from its exact bottom. Returns the height to measure the column at. In a cell
     * measured to its row's height ([verticalShare]), the blocks are stacked again that share of the room lower, so
     * their fractions are the ones they're drawn at: GeckoView centres a `vertical-align: middle` cell's exact content,
     * and a 15 px cell beside a 17 px one sits 2.4 device px down its row (#3235's markdown-table).
     */
    fun measured(group: LinearLayout, heightSpec: Int): Int {
        var y = stack(group, heightSpec, 0.0)
        if (verticalShare > 0f && View.MeasureSpec.getMode(heightSpec) == View.MeasureSpec.EXACTLY) {
            // In a table, the table's shift: from the row's exact height, so its tallest cell has none (GeckoView's).
            val by = if (shift.isNaN()) ((View.MeasureSpec.getSize(heightSpec) - (y - origin)) * verticalShare).coerceAtLeast(0.0) else shift.toDouble()
            if (by > 0.0) y = stack(group, heightSpec, by) - by
        }
        // Margins can pull the bottom above the top: the column is then empty, its blocks where they fall.
        exactHeight = maxOf(0.0, y - origin).toFloat()
        return maxOf(0, ExactOrigin.roundHalfUp(y))
    }

    /** Stacks [group]'s blocks from its exact top plus [shift] px, giving each its fraction; returns the exact bottom. */
    private fun stack(group: LinearLayout, heightSpec: Int, shift: Double): Double {
        val n = group.childCount
        if (tops.size < n) tops = IntArray(n)
        var y = origin.toDouble() + shift + if (padTop.isNaN()) group.paddingTop.toFloat() else padTop
        for (i in 0 until n) {
            val c = group.getChildAt(i)
            if (c.visibility == View.GONE) continue
            val lp = c.layoutParams as LinearLayout.LayoutParams
            y += (lp as? MdBlockParams)?.exactTop ?: lp.topMargin.toFloat()
            val top = ExactOrigin.roundHalfUp(y)
            if (give(c, (y - top).toFloat())) {
                // Measured again for its new fraction: a view keeps its last measure at the same specs unless forced.
                c.forceLayout()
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
        return y + if (padBottom.isNaN()) group.paddingBottom.toFloat() else padBottom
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
        private fun lineSpan(t: CharSequence?): CssLineBoxSpan? =
            (t as? Spanned)?.let { it.getSpans(0, it.length, CssLineBoxSpan::class.java).singleOrNull() }

        /**
         * The [CssLineBoxSpan] that laid [v]'s lines out: the laid-out text's, which for a cut text ([MdLineText]) is the
         * cut copy's ([CssLineBoxSpan.cut]), else the text's own. Kept in [v]'s [MdBlockParams] for the text it was found
         * in, so a measure doesn't look it up again.
         */
        fun spanOf(v: TextView): CssLineBoxSpan? {
            val laidOut = v.layout?.text ?: v.text
            val lp = v.layoutParams as? MdBlockParams ?: return lineSpan(laidOut)
            if (lp.spanIn !== laidOut) {
                lp.spanIn = laidOut
                lp.span = lineSpan(laidOut)
            }
            return lp.span
        }

        /**
         * [v]'s exact height at its last measure, device px: a column's ([MdStacked]), a text's lines ([CssLineBoxSpan.exactHeight])
         * and padding, a table's, an image's or a rule's ([MdExactHeight]), a list item's content's; else (or when that's
         * a px or more off its measured height) its whole px.
         */
        fun exactOf(v: View): Double {
            val whole = v.measuredHeight
            val exact: Float? = when (v) {
                is MdStacked -> v.stack.exactHeight
                is MdExactHeight -> v.exactHeightPx
                is TextView -> spanOf(v)?.exactHeight?.let { it + v.compoundPaddingTop + v.compoundPaddingBottom }
                // A list item's content, its marker on the first line of it: a marker that rounds a px taller isn't the item's height.
                is FrameLayout -> v.getChildAt(0)?.let { exactOf(it).toFloat() + v.paddingTop + v.paddingBottom }
                else -> null
            }
            return if (exact == null || exact.isNaN() || abs(exact - whole) > 1f) whole.toDouble() else exact.toDouble()
        }

        /**
         * Gives [v] the fraction [f] of its exact top: a column's [MdStack.origin], a text's line boxes', a list item's
         * content's. Whether it changed, so that [v] is measured again. A text's layout is made again from the text it
         * has (a cut one's too, [MdLineText]): its own span and the laid-out copy's take [f], and its break strategy,
         * set to itself, drops the old layout without setting the text again.
         */
        fun give(v: View, f: Float): Boolean = when (v) {
            is MdStacked -> (v.stack.origin != f).also { if (it) v.stack.origin = f }
            is TextView -> spanOf(v)?.takeIf { it.origin != f }?.let { s ->
                s.origin = f
                lineSpan(v.text)?.origin = f
                v.breakStrategy = v.breakStrategy
                true
            } ?: false
            // Its content too: the frame would take the content's last measure at the same width.
            is FrameLayout -> v.getChildAt(0)?.let { c -> give(c, f + v.paddingTop).also { if (it) c.forceLayout() } } ?: false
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

/**
 * The root of a Markdown render: a plain column that stacks its blocks as GeckoView ([MdStack]), from the fraction of
 * its own exact top where a sections grid or a stack places its card at one ([ExactOrigin.ofY]); one block too, so a
 * card of one block and a card of two snap their lines from the same place.
 */
internal class MdColumn(context: Context) : LinearLayout(context), MdStacked, MeasuresFromOriginY {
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
}
