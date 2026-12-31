/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.view.ViewGroup
import kotlin.math.abs

/**
 * A view whose CSS height can be a fraction of a device px (#3005): a heading's 25.6 CSS px title line is 38.4 px at
 * 1.5x, where a View is 38. GeckoView keeps the fraction and draws each later edge at its exact position rounded, so the
 * parent that stacks it ([HaGridLayout]) reads the exact height here and rounds the edges after it the same way.
 */
interface ExactHeight {
    /** The view's exact height in device px after its measure, or NaN when it reports none. Layout only. */
    val exactHeightPx: Float

    /**
     * The view's height as main lays it out, whole px, when its measured one differs (a grid whose exact rows round from
     * its fraction); -1 when it's the measured one. What the layout under a card that reports no exact height is laid
     * out from, so that from there down it's main's (#3007).
     */
    val mainHeightPx: Int get() = -1

    /**
     * The whole-px height the view measured itself at as it worked [exactHeightPx] out, when the two can be a px or more
     * apart; -1 otherwise, and while something stretches it. A stack rounds each card's edges, and is never shorter than its
     * last card reaches: a title and a row of 103.2 and 184.55 px are 104 and 185, 289 px for 287.75, 0.4 px down (#3503).
     */
    val exactAtPx: Int get() = -1

    /** False while the view knows before its measure that it will report no exact height: a graph without its lines yet. */
    val willBeExact: Boolean get() = true

    companion object {
        /** Whether [of] can give [view] an exact height once it's measured, as far as that's known before: through the same wrappers. */
        fun expected(view: View): Boolean {
            var v: View = view
            while (true) {
                if (v is CardSurface) {
                    if (v.failure != null) return false
                    if (v.entityNotFoundView != null) return true
                }
                if (v is ExactHeight) return v.willBeExact
                val g = v as? ViewGroup ?: return false
                if (g.childCount == 0) return true
                if (g.childCount != 1 || g.getChildAt(0).visibility == View.GONE) return false
                v = g.getChildAt(0)
            }
        }

        /**
         * [view]'s exact height, device px, for a [natural] measured height: an [ExactHeight]'s own, inside whole-px
         * wrappers that add only their paddings and margins (a card's visibility wrapper, its containment), when it's
         * within a px of [natural], or [natural] is what it was worked out at ([exactAtPx]). NaN when the view reports none (or one a px or more off): the layout keeps main's
         * whole px from it down (#3007: exactness only through a fully exact prefix), and for a card that failed: its own
         * code never runs again. A card HA's warning stands in for has the warning's height, and an empty box (a layout
         * card with no cards) its paddings' (#3496). Read once per measure of [view] ([HaGridLayout] keeps it), as a card may work it out here.
         */
        fun of(view: View, natural: Int): Double {
            var v: View = view
            var insets = 0
            while (true) {
                if (v is CardSurface) {
                    if (v.failure != null) return Double.NaN
                    v.entityNotFoundView?.let { return of(it, natural - insets) + insets }
                }
                if (v is ExactHeight) {
                    // Less a float's own error: ten gauges of 296.05 px (296.04999f) came out a hair under HA's half px,
                    // and everything under them a px high (#3496).
                    val exact = ExactOrigin.whole(v.exactHeightPx.toDouble()) + insets
                    return if (abs(exact - natural) < 1.0 || v.exactAtPx >= 0 && natural == v.exactAtPx + insets) exact else Double.NaN
                }
                val g = v as? ViewGroup ?: return Double.NaN
                if (g.childCount == 0 && natural == insets + g.paddingTop + g.paddingBottom) return natural.toDouble()
                if (g.childCount != 1) return Double.NaN
                val c = g.getChildAt(0)
                if (c.visibility == View.GONE) return Double.NaN
                val m = c.layoutParams as? ViewGroup.MarginLayoutParams
                insets += g.paddingTop + g.paddingBottom + (m?.topMargin ?: 0) + (m?.bottomMargin ?: 0)
                v = c
            }
        }

        /** [view]'s height as main lays it out ([mainHeightPx]), through the same wrappers as [of]; else [natural]. */
        fun mainOf(view: View, natural: Int): Int {
            var v: View = view
            var insets = 0
            while (true) {
                if (v is ExactHeight) return v.mainHeightPx.let { if (it >= 0) it + insets else natural }
                val g = v as? ViewGroup ?: return natural
                if (g.childCount != 1) return natural
                val c = g.getChildAt(0)
                if (c.visibility == View.GONE) return natural
                val m = c.layoutParams as? ViewGroup.MarginLayoutParams
                insets += g.paddingTop + g.paddingBottom + (m?.topMargin ?: 0) + (m?.bottomMargin ?: 0)
                v = c
            }
        }

        /**
         * A vertical stack's children (a masonry column's cards, a sections sidebar's sections), laid out top to bottom
         * at whole-px heights, moved to where GeckoView draws them: each at its laid-out top plus the fractions of the
         * [ExactHeight]s above it, rounded half up, while every child above it reports one. From the first that doesn't,
         * the children are where main puts them: their laid-out tops less what the children above measured past main's
         * heights ([mainOf]). [fy] is the stack's own exact-top fraction ([ExactOrigin.ofY]): a stack card in a section
         * at 74.4 px rounds from 0.4 (#2475). Right after the stack's own layout: moves only, no layout, no allocation.
         */
        fun stack(group: ViewGroup, fy: Float = 0f, gap: Float = 0f) = stackEach(group, fy, gap, View::getTop) { c, by -> if (by != 0) c.offsetTopAndBottom(by) }

        /** A column already read the heights while passing fractions down the stack. */
        private fun columnParams(group: ViewGroup, child: View) =
            if (group is CardColumn) child.layoutParams as? CardColumn.CardParams else null

        private fun measured(group: ViewGroup, child: View): Double =
            columnParams(group, child)?.exactHeight(child) ?: of(child, child.measuredHeight)

        private fun mainMeasured(group: ViewGroup, child: View): Int =
            columnParams(group, child)?.mainHeight(child) ?: mainOf(child, child.measuredHeight)

        /** [stack], for a parent that lays its children out itself: each one's whole-px top ([topOf]), and how far from it [place] puts it. */
        internal inline fun stackEach(group: ViewGroup, fy: Float, gap: Float = 0f, topOf: (View) -> Int, place: (View, Int) -> Unit) {
            var extra = 0.0
            var pastMain = 0
            var gaps = 0
            var exactRun = true
            for (i in 0 until group.childCount) {
                val c = group.getChildAt(i)
                val params = columnParams(group, c)
                if (c.visibility == View.GONE) {
                    params?.forgetHeights()
                    continue
                }
                if (gaps > 0) extra += gap
                val top = topOf(c)
                val exact = if (exactRun) params?.exactHeight(c) ?: of(c, c.measuredHeight) else Double.NaN
                if (exact.isNaN()) exactRun = false
                val by = if (exactRun) ExactOrigin.snap(fy, top + extra) - top
                    else ExactOrigin.roundHalfUp((top - pastMain) + gaps * gap.toDouble()) - top
                place(c, by)
                if (exactRun) extra += exact - c.measuredHeight
                pastMain += c.measuredHeight - (params?.mainHeight(c) ?: mainOf(c, c.measuredHeight))
                gaps++
                // LocalRelayout can change both heights without another column measure.
                params?.forgetHeights()
            }
        }

        /**
         * [giveFractionsY], and [measure] again after each change that affects a child reading its fraction in measure
         * ([readsFractionInMeasure]), until none changes: a child that reads its fraction as it measures (a Markdown
         * card) can come back another height, which moves every child under it, so their fractions are given again, as
         * [HaGridLayout] does its cells' (#3235 review). A change only moves what's under it, so it settles within a
         * pass a child.
         */
        internal inline fun settleFractionsY(
            group: ViewGroup,
            fy: Float = 0f,
            gap: Float = 0f,
            onLayOutAgain: (View) -> Unit = {},
            onRemeasure: (View) -> Unit = {},
            measure: () -> Unit,
        ) {
            var passes = 0
            while (giveFractionsY(group, fy, gap, onLayOutAgain, onRemeasure)) {
                measure()
                if (++passes > group.childCount) break
            }
        }

        /**
         * Gives a vertical stack's children ([stack]) their exact-top fractions ([ExactOrigin.CarrierY]), which a grid in
         * one rounds its own rows from, as [HaGridLayout] gives its cells theirs (#3009): the fraction of its exact top
         * as [stack] places it, its whole-px top plus the fractions of the [ExactHeight]s above it, while every child up
         * to it reports one; 0 from the first that doesn't (main's whole px). [fy] is the stack's own fraction, added to
         * each: a stack card's cards at 74.4 px round from 0.4 (#2475), and past the exact run they keep it, as they'd
         * read it from the cell over them. Returns whether any child whose fraction changed reads it as it measures
         * ([readsFractionInMeasure]), marking each such child with [onRemeasure]; a child that reads it only in layout
         * ([LaysOutFromOriginY]) and was already laid out is passed to [onLayOutAgain] so no extra measure runs.
         * Right after the stack's own measure, no allocation.
         */
        internal inline fun giveFractionsY(
            group: ViewGroup,
            fy: Float = 0f,
            gap: Float = 0f,
            onLayOutAgain: (View) -> Unit = {},
            onRemeasure: (View) -> Unit = {},
        ): Boolean {
            var extra = 0.0
            var gaps = 0
            var exactRun = true
            var remeasure = false
            for (i in 0 until group.childCount) {
                val c = group.getChildAt(i)
                if (c.visibility == View.GONE) continue
                if (gaps > 0) extra += gap
                val exact = if (exactRun) measured(group, c) else Double.NaN
                if (exact.isNaN()) exactRun = false
                val f = ExactOrigin.fraction(fy + if (exactRun) extra else 0.0)
                val p = c.layoutParams as? ExactOrigin.CarrierY
                if (p != null && p.originFractionY != f) {
                    p.originFractionY = f
                    val reads = ExactOrigin.relayoutY(c)
                    if (readsFractionInMeasure(c)) {
                        onRemeasure(c)
                        remeasure = true
                    } else if (reads && c.isLaidOut) {
                        onLayOutAgain(c)
                    }
                }
                if (exactRun) extra += exact - c.measuredHeight
                gaps++
            }
            return remeasure
        }

        /**
         * How many px a vertical stack of [ExactHeight] children ([stack]) grows by, after its own measure: its exact
         * bottom rounded half up, never above where [stack] moves its last child, so no child is past its bottom
         * (#3007 review). Under a child that reports no exact height, main's height: less what its children measured past
         * main's ([mainOf]), as [stack] moves them. [fy] as for [stack]. Measure only, no allocation.
         */
        fun grownBy(group: ViewGroup, fy: Float = 0f, gap: Float = 0f): Int {
            var extra = 0.0
            var lastShift = 0
            var pastMain = 0
            var gaps = 0
            var broken = false
            for (i in 0 until group.childCount) {
                val c = group.getChildAt(i)
                if (c.visibility == View.GONE) continue
                pastMain += c.measuredHeight - mainMeasured(group, c)
                val had = gaps++
                if (broken) continue
                if (had > 0) extra += gap
                val exact = measured(group, c)
                if (exact.isNaN()) {
                    broken = true
                    continue
                }
                lastShift = ExactOrigin.snap(fy, extra)
                extra += exact - c.measuredHeight
            }
            return if (broken) ExactOrigin.roundHalfUp((gaps - 1).coerceAtLeast(0) * gap.toDouble()) - pastMain
                else maxOf(ExactOrigin.snap(fy, extra), lastShift)
        }

        /**
         * What a vertical stack's shown children add to its whole-px height, device px, from their exact heights ([of]):
         * NaN when one of them reports none. Right after the stack's own measure, before it grows ([grownBy]).
         */
        fun fractions(group: ViewGroup, gap: Float = 0f): Double {
            var extra = 0.0
            var gaps = 0
            for (i in 0 until group.childCount) {
                val c = group.getChildAt(i)
                if (c.visibility == View.GONE) continue
                if (gaps > 0) extra += gap
                val exact = of(c, c.measuredHeight)
                if (exact.isNaN()) return Double.NaN
                extra += exact - c.measuredHeight
                gaps++
            }
            return extra
        }

        /** What a vertical stack's shown children measured past main's heights ([mainOf]), device px. */
        fun pastMain(group: ViewGroup): Int {
            var past = 0
            for (i in 0 until group.childCount) {
                val c = group.getChildAt(i)
                if (c.visibility != View.GONE) past += c.measuredHeight - mainOf(c, c.measuredHeight)
            }
            return past
        }
    }
}

/**
 * A card's height as its row measured it before stretching it: [px], main's ([ExactHeight.mainOf]) and the exact one
 * ([ExactHeight.of], NaN when it reports none). Kept for each width and height spec until the card asks for a layout, as
 * View keeps its measures: it answers one it had before from its cache, and what's in the card is then still as the
 * stretch left it.
 */
internal class OwnHeight {
    private class Reading(val width: Int, val heightSpec: Int, val px: Int, val main: Int, val exact: Double)

    private val readings = ArrayList<Reading>(1)
    private var now: Reading? = null
    val px: Int get() = now?.px ?: 0
    val main: Int get() = now?.main ?: 0
    val exact: Double get() = now?.exact ?: Double.NaN

    /** Whether nothing is kept for [card] at its own height, [w] px wide under [heightSpec]: [read] it after that measure only. */
    fun stale(card: View, w: Int, heightSpec: Int): Boolean {
        if (card.isLayoutRequested) readings.clear()
        now = readings.firstOrNull { it.width == w && it.heightSpec == heightSpec }
        return now == null
    }

    fun read(card: View, w: Int, heightSpec: Int) {
        val px = card.measuredHeight
        now = Reading(w, heightSpec, px, ExactHeight.mainOf(card, px), ExactHeight.of(card, px)).also { readings += it }
    }

    companion object {
        /**
         * The exact height of a row of [cards]: its tallest one's, and at least [least]. NaN when one that reports none, or
         * a [least] that's only known to be about [leastPx], could be the tallest: none of the others is a px more.
         */
        fun tallest(cards: List<OwnHeight>, least: Double = 0.0, leastPx: Double = 0.0): Double {
            var tallest = if (least.isNaN()) 0.0 else least
            for (c in cards) if (!c.exact.isNaN() && c.exact > tallest) tallest = c.exact
            if (least.isNaN() && tallest < leastPx + 1) return Double.NaN
            return if (cards.any { it.exact.isNaN() && tallest < it.px + 1 }) Double.NaN else tallest
        }
    }
}

/**
 * A view that reads its exact-top fraction ([ExactOrigin.ofY]) as it measures, not only as it lays out: a Markdown card,
 * whose lines snap from it (#3235), and a grid or a stack ([HandsOnOriginY]). A parent that gives a cell a new fraction
 * after measuring it measures it again when one is in it ([readsFractionInMeasure]); others it leaves to their layout,
 * as before.
 */
interface MeasuresFromOriginY

/**
 * A grid or a stack: it hands its fraction on to the cards in it as it measures, laying out again only those whose own
 * fraction changes. A new fraction forces it alone ([ExactOrigin.relayoutY]), so its other cards keep their measure.
 */
interface HandsOnOriginY : MeasuresFromOriginY {
    /**
     * Set when it's measured again in the same pass only for a new fraction ([ExactOrigin.relayoutY]): what's in it was
     * measured already in this pass, so it measures again only what reads the fraction. Its next measure clears it.
     */
    var fractionOnly: Boolean
}

/**
 * A view that reads its exact-top fraction ([ExactOrigin.ofY]) as it lays out, not as it measures: a glance card's row,
 * which snaps its names and icons from it (#2933), a tile, which snaps its icon's glyph (#3277) and draws its trend
 * graph's path from it. A new fraction lays it out again ([ExactOrigin.relayoutY]). A parent that gives a fraction to a card it didn't measure in that pass (its
 * measure cached, or skipped for a fraction-only change) lays the readers in it out again ([layOutFromOriginY], through
 * [ExactOrigin.layOutReaders]): View.layout skips onLayout at the same bounds for a view not measured since forceLayout,
 * and measuring it again only for that would measure it twice (the sections build's guardrail).
 */
interface LaysOutFromOriginY {
    /** Lays this out again at the bounds it has, for its new fraction: its own onLayout, nothing measured. */
    fun layOutFromOriginY()
}

/**
 * Whether [view] or anything in it reads its fraction as it measures: a Markdown card beside another in a horizontal
 * stack, in a grid card, or in a titled host (#3235 review). A grid or a stack in it answers for what's in it. Layout only.
 */
internal fun readsFractionInMeasure(view: View): Boolean {
    if (view is MeasuresFromOriginY) return true
    val g = view as? ViewGroup ?: return false
    for (i in 0 until g.childCount) if (readsFractionInMeasure(g.getChildAt(i))) return true
    return false
}
