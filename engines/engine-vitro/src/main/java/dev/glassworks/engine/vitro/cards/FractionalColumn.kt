/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.abs

/** A view whose height HA's layout leaves unrounded, which [FractionalColumn] places to the device px the running total rounds to. */
internal interface FractionalHeight {
    fun fractionalHeight(): Float

    /**
     * The view has been laid out at [top] px in the column, where Gecko's top is the unrounded [exactTop]: what is placed
     * inside it by its own fractional offsets settles here.
     */
    fun placeAt(exactTop: Float, top: Int) {}
}

/**
 * Blocks one under another as a CSS column stacks them: Gecko keeps each block's height unrounded (a 1 px divider is 1.5
 * device px at 1.5, a two-line entities row 67.2, a three-line logbook value 101.8) and snaps every edge to a device px
 * where it falls, so an edge is off by half a px at most however many blocks lie above it. A [LinearLayout] gives each
 * child a whole number of px, and each block that isn't whole moved everything under it: a divider put the entities
 * card's rows under it a px high, seven two-line rows the last one 1.4 px. Each child with an exact height (a
 * [FractionalHeight], or one given [exactHeight]) is given the difference between the running total rounded now and one
 * child before; the rest keep their own heights, and margins count as they are.
 *
 * It also measures its children again when its width changes. [View.measure] answers a width a child was measured at
 * before from its measure cache, without measuring what's inside it (Android measures that before the next layout), so
 * an exact height read from a child's text after a measure would be the other width's: a card that went from one width
 * to another and back laid its rows out by the other width's line counts.
 */
internal open class FractionalColumn(context: Context) : LinearLayout(context) {
    init { orientation = VERTICAL }

    /**
     * How far the column's own top lies below the whole px Vitro placed it at, in px (-0.5 to 0.5 or more): what's above
     * it in whole px where Gecko's isn't. Every rounding starts from there. A layout that finds it changed asks for one
     * more pass ([offset]).
     */
    var originOffset: () -> Float = { 0f }

    /**
     * [originOffset] as the last layout read it. A parent can measure what decides it more than once a pass (a card's
     * header), and the column can be measured between those, so a measure takes the answer a layout found, once it was
     * settled.
     */
    private var offset = 0f

    /**
     * Takes [originOffset] now, for a parent that knows it before it measures the column: a list's item, whose fraction
     * the list carries down from the items above it (#2285). The layout after the measure then finds nothing changed.
     */
    fun settleOrigin() {
        offset = originOffset()
    }

    /**
     * May re-measure this column if its cached width went stale; call from measure or after measure, never from onDraw.
     * The exact height the last measure stacked, px: the children's exact heights (or their own, for the rest), margins
     * and padding, unrounded.
     */
    val exactHeight: Float
        get() {
            if (exactWidth >= 0 && measuredWidth != exactWidth) {
                exactHeightRemeasures++
                forceMeasure(this)
                measure(
                    MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                )
            }
            return measuredExactHeight
        }

    private var measuredExactHeight = 0f
    internal var exactWidth = -1
        private set
    internal var exactHeightRemeasures = 0
        private set

    /** What the paddings and a child's margin above it lost to whole px ([cssPadding], [cssMarginAbove]). */
    private var lostTop = 0f
    private var lostBottom = 0f
    private val lostAbove = HashMap<View, Float>()

    /** The paddings above and below in CSS px, none at the sides. */
    fun cssPadding(ctx: VitroCardContext, top: Float, bottom: Float) {
        lostTop = top * ctx.dp - ctx.px(top)
        lostBottom = bottom * ctx.dp - ctx.px(bottom)
        setPadding(0, ctx.px(top), 0, ctx.px(bottom))
    }

    /** [child]'s margin above it, [css] CSS px. */
    fun cssMarginAbove(ctx: VitroCardContext, child: View, css: Float) {
        val lost = css * ctx.dp - ctx.px(css)
        if (lost == 0f) lostAbove.remove(child) else lostAbove[child] = lost
        val lp = child.layoutParams as LayoutParams
        if (lp.topMargin != ctx.px(css)) { lp.topMargin = ctx.px(css); child.layoutParams = lp }
    }

    /** Whether a gap or a padding isn't whole px here: the children then don't stand where [LinearLayout] puts them. */
    private val moves get() = lostTop != 0f || lostBottom != 0f || lostAbove.isNotEmpty()

    /** Heights given by the column's owner, for children that are plain views. */
    private val given = HashMap<View, () -> Float>()

    /** The height each exact child asked for (its layout params') before the column set its own, and what it set. */
    private val natural = HashMap<View, Int>()
    private val assigned = HashMap<View, Int>()

    /** How many times the last measure measured the children (tests): twice only when a child's height changed. */
    internal var lastPasses = 0
        private set

    /** The width spec of the last measure, so a change measures every child again ([forceMeasure]). */
    private var lastWidthSpec: Int? = null
    private var measuredSinceLayout = false

    /**
     * Gives [child] the unrounded height [height] (px) in this column's stacking. It counts only while it rounds to the
     * height the child measures itself at: a child that grew past it (a bigger font, another control) keeps its own.
     */
    fun exactHeight(child: View, height: () -> Float) { given[child] = height }

    /** The exact height of [c], or null for a child the column leaves at its own height. */
    protected open fun exact(c: View): (() -> Float)? = given[c] ?: (c as? FractionalHeight)?.let { f -> { f.fractionalHeight() } }

    /** A state can arrive after a trial measure, when the row and column are already flagged for layout.
     * Give just that row its own height back before another measure at the same width. */
    fun contentChanged(child: View) {
        if (measuredSinceLayout && child in assigned) restoreHeight(child)
    }

    private fun restoreHeight(child: View) {
        val lp = child.layoutParams ?: return
        // An owner may have changed the height since the column set it.
        if (assigned.remove(child) != lp.height) natural[child] = lp.height
        lp.height = natural[child] ?: lp.height
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val newWidth = lastWidthSpec != widthMeasureSpec
        if (lastWidthSpec != null && newWidth) {
            for (i in 0 until childCount) forceMeasure(getChildAt(i))
        }
        lastWidthSpec = widthMeasureSpec
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            // isLayoutRequested stays true until layout. Repeated measures at this width can keep the row's
            // assigned height. A new width or a request after layout lets it find its natural height again.
            if (c is FractionalHeight) {
                if (c !in assigned) continue
                if (!newWidth && (measuredSinceLayout || !c.isLayoutRequested)) continue
            } else if (exact(c) == null) continue
            restoreHeight(c)
        }
        measuredSinceLayout = true
        lastPasses = 1
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // In the column's px, as its children's tops are: from under its top padding.
        var total = offset + paddingTop + lostTop
        var prev = if (lostTop == 0f) paddingTop else Math.round(total)
        var changed = false
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as LayoutParams
            total += lp.topMargin + (lostAbove[c] ?: 0f)
            prev = Math.round(total)
            val h = exactOf(c)
            if (h == null) {
                total += c.measuredHeight + lp.bottomMargin
                prev = Math.round(total)
                continue
            }
            total += h
            val end = Math.round(total)
            val px = (end - prev).coerceAtLeast(0)
            total += lp.bottomMargin
            prev = Math.round(total)
            if (px != c.measuredHeight) {
                if (c is FractionalHeight && c !in assigned) natural[c] = lp.height
                lp.height = px
                assigned[c] = px
                changed = true
            }
        }
        measuredExactHeight = total - offset + paddingBottom + lostBottom
        exactWidth = measuredWidth
        if (changed) {
            lastPasses = 2
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
        if (moves && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY)
            setMeasuredDimension(measuredWidth, resolveSize(Math.round(total + paddingBottom + lostBottom), heightMeasureSpec))
    }

    /**
     * A block in a CSS column keeps its own height in a column shorter than what's in it, and runs on past its end. A
     * [LinearLayout] would give the one at the edge only the room that's left, and none to those after it (#3904).
     */
    override fun measureChildWithMargins(child: View, parentWidthMeasureSpec: Int, widthUsed: Int, parentHeightMeasureSpec: Int, heightUsed: Int) {
        val lp = child.layoutParams as LayoutParams
        val own = lp.height == ViewGroup.LayoutParams.WRAP_CONTENT
        // Before layout Android would measure every flagged sibling twice. At a fixed width the second
        // pass only changes the height spec of a row whose rounded height differs from its first measure.
        if (lastPasses == 2 && child is FractionalHeight && lp.weight == 0f &&
            MeasureSpec.getMode(parentWidthMeasureSpec) == MeasureSpec.EXACTLY && (own || lp.height == child.measuredHeight)) return
        val height = if (own) MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED) else parentHeightMeasureSpec
        super.measureChildWithMargins(child, parentWidthMeasureSpec, widthUsed, height, heightUsed)
    }

    /** [c]'s exact height, when it is one the child's own measure agrees with (within a px). */
    private fun exactOf(c: View): Float? {
        val h = exact(c)?.invoke() ?: return null
        // A FractionalHeight is its own judge; a given height counts while it describes the child as measured.
        return if (this is DialogColumn || c is FractionalHeight || abs(h - c.measuredHeight) < 1f) h else null
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        measuredSinceLayout = false
        super.onLayout(changed, l, t, r, b)
        if (this is DialogColumn) return // The dialog settles its origin once it knows the panel's position.
        val settled = originOffset()
        if (abs(settled - offset) > 0.01f) {
            offset = settled
            requestLayout()
        }
        positionChildren()
    }

    protected fun positionChildren(place: ((View, Float, Float) -> Unit)? = null) {
        // What the children place by their own fractional offsets settles now they have their tops.
        var total = offset + paddingTop + lostTop
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as LayoutParams
            total += lp.topMargin + (lostAbove[c] ?: 0f)
            val h = exactOf(c)
            if (place != null) {
                val height = h ?: c.measuredHeight.toFloat()
                c.layout(c.left, Math.round(total), c.right, Math.round(total + height))
                place(c, total, height)
            } else if (moves) c.offsetTopAndBottom(Math.round(total) - c.top)
            if (h == null) {
                total += c.height + lp.bottomMargin
                continue
            }
            (c as? FractionalHeight)?.placeAt(total, c.top)
            total += h + lp.bottomMargin
        }
    }

    /**
     * Every way a child leaves (removeView, removeAllViews, removeViewAt, removeViewInLayout) ends here: the logbook
     * empties its list with removeAllViews on every render, every minute and on every event.
     */
    override fun onViewRemoved(child: View?) {
        super.onViewRemoved(child)
        if (child == null) return
        val own = natural.remove(child)
        val px = assigned.remove(child)
        val lp = child.layoutParams
        if (own != null && lp != null && lp.height == px) lp.height = own
        given.remove(child)
        lostAbove.remove(child)
    }

    /** How many children the column keeps something for (tests): never more than it holds. */
    internal val tracked: Int get() = (given.keys + natural.keys + assigned.keys + lostAbove.keys).size

    internal companion object {
        /** [v] and everything in it measure again, whatever their measure caches hold. */
        fun forceMeasure(v: View) {
            v.forceLayout()
            if (v is ViewGroup) for (i in 0 until v.childCount) forceMeasure(v.getChildAt(i))
        }
    }
}

/** A centered dialog knows its exact origin only after it has measured its contents. Carry the
 * fraction down the rows in that same layout, including when adding a row moves the whole panel. */
internal class DialogColumn(context: Context) : FractionalColumn(context) {
    private var fraction = 0f
    init { originOffset = { fraction } }

    fun placeFrom(top: Float, place: (View, Float, Float) -> Unit = { _, _, _ -> }) {
        fraction = top
        settleOrigin()
        positionChildren(place)
    }
}
