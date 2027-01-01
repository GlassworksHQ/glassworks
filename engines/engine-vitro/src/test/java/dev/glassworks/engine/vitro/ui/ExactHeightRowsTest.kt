/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.LinearLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Rows and stacks of views a fraction of a px tall ([ExactHeight], #3005), as GeckoView draws them: each edge at its
 * exact position rounded half up (a tie goes down the page), the exact heights summed, never their rounded ones.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExactHeightRowsTest {
    /**
     * A view [whole] px tall (or the exact height a parent gives it) whose exact height is [exactHeightPx], and main's
     * [mainHeightPx] (-1: the measured one).
     */
    private class Block(context: Context, private val whole: Int, override var exactHeightPx: Float, override val mainHeightPx: Int = -1) :
        View(context), ExactHeight {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec),
            if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else whole)
    }

    /** A view [whole] px tall that reports no exact height: a card that isn't [ExactHeight] yet. */
    private class Plain(context: Context, private val whole: Int) : View(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), whole)
    }

    private fun grid(gap: Int, vararg blocks: Pair<Int, Float>, test: (HaGridLayout) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val g = HaGridLayout(activity.get(), 1, 0, gap, stretch = false)
            // An exact height of -1 stands for a view that reports none ([Plain]).
            for ((whole, exact) in blocks) g.addView(if (exact < 0f) Plain(activity.get(), whole) else Block(activity.get(), whole, exact))
            g.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            g.layout(0, 0, 100, g.measuredHeight)
            test(g)
        }
    }

    private fun tops(g: ViewGroup) = (0 until g.childCount).map { g.getChildAt(it).top }

    @Test fun aCellAPxTallerOnlyForItsOwnFractionIsLaidOutAtItNotMeasuredAgain() {
        // #3305: in a stretching grid, a 10.6 px card under a 10.4 px one: its row runs from 10.4 to 21, drawn from 10
        // to 21, 11 px where the card measures 10. That px is its own exact height rounded, as GeckoView snaps its edges,
        // so it's laid out 11 px tall and measured once (the sections view's measure guardrail); a cell really
        // stretched (a taller card beside it) is measured at its area, as before.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            var measures = 0
            val counted = object : View(activity.get()), ExactHeight {
                override val exactHeightPx = 10.6f
                override fun onMeasure(w: Int, h: Int) {
                    measures++
                    setMeasuredDimension(MeasureSpec.getSize(w), if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) MeasureSpec.getSize(h) else 10)
                }
            }
            val g = HaGridLayout(activity.get(), 1, 0, 0, stretch = true).apply {
                addView(Block(activity.get(), 10, 10.4f))
                addView(counted)
            }
            g.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            g.layout(0, 0, 100, g.measuredHeight)
            assertEquals(10, counted.top)
            assertEquals(11, counted.height)
            assertEquals(10, counted.measuredHeight)
            assertEquals(1, measures)
        }
    }

    @Test fun aCellStretchedAPxByATallerCardBesideItIsMeasuredAtIt() {
        // #3319 review: a 38.4 px card beside a 39 px one. The row is the 39 px card's, so the shorter card is really
        // stretched, 38 to 39, and measured at it (what's inside it fills the 39), though its own 38.4 would round to 39
        // too. Only a card whose own exact height sets its row is laid out at the area unmeasured.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            var measures = 0
            val short = object : View(activity.get()), ExactHeight {
                override val exactHeightPx = 38.4f
                override fun onMeasure(w: Int, h: Int) {
                    measures++
                    setMeasuredDimension(MeasureSpec.getSize(w), if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) MeasureSpec.getSize(h) else 38)
                }
            }
            val g = HaGridLayout(activity.get(), 2, 0, 0, stretch = true).apply {
                addView(short, HaGridLayout.LayoutParams(1))
                addView(Block(activity.get(), 39, 39f), HaGridLayout.LayoutParams(1))
            }
            g.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            g.layout(0, 0, 100, g.measuredHeight)
            assertEquals(39, short.measuredHeight)
            assertEquals(39, short.height)
            assertEquals(2, measures)
        }
    }

    @Test fun aWrappedCardOwningItsRowIsMeasuredAtItsAreaSoItFillsIt() {
        // #3319 review: the same 10.6 px card owning its row, inside a card-mod margin's frame. The frame lays its card
        // out at the card's measured height, so laying the frame out 11 px tall left the card 10: its bottom a px above
        // the area's. The frame is measured at the area instead, and the card reaches the area's bottom.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val card = object : View(activity.get()), ExactHeight {
                override val exactHeightPx = 10.6f
                override fun onMeasure(w: Int, h: Int) =
                    setMeasuredDimension(MeasureSpec.getSize(w), if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) MeasureSpec.getSize(h) else 10)
            }
            val frame = MarginCardFrame(activity.get(), card).apply {
                addView(card, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT))
            }
            val g = HaGridLayout(activity.get(), 1, 0, 0, stretch = true).apply {
                addView(Block(activity.get(), 10, 10.4f))
                addView(frame)
            }
            g.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            g.layout(0, 0, 100, g.measuredHeight)
            assertEquals(10, frame.top)
            assertEquals(11, frame.height)
            assertEquals("the card reaches the area's bottom", frame.height, card.bottom)
        }
    }

    @Test fun aCardThatReadsItsFractionAsItMeasuresGetsItBeforeItsFirstMeasure() {
        // #3319 (with #3309's history graphs): a card that reads its exact-top fraction as it measures, under a 10.4 px
        // block. The rows above it are measured and exact when its turn comes, so it gets its 0.4 first and is measured
        // once; it was measured at 0, then again when the grid gave it 0.4 (the sections view's measure guardrail).
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val seen = ArrayList<Float>()
            val reader = object : View(activity.get()), MeasuresFromOriginY {
                override fun onMeasure(w: Int, h: Int) {
                    seen += ExactOrigin.ofY(this)
                    setMeasuredDimension(MeasureSpec.getSize(w), 20)
                }
            }
            val g = HaGridLayout(activity.get(), 1, 0, 0, stretch = true).apply {
                addView(Block(activity.get(), 10, 10.4f))
                addView(reader)
            }
            g.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            g.layout(0, 0, 100, g.measuredHeight)
            assertEquals(1, seen.size)
            assertEquals(0.4f, seen[0], 1e-3f)
            assertEquals(0.4f, ExactOrigin.ofY(reader), 1e-3f)
        }
    }

    /** A card that reads its exact-top fraction as it measures, recording each fraction it measured at in [seen]. */
    private fun reader(activity: Activity, seen: MutableList<Float>) = object : View(activity), MeasuresFromOriginY {
        override fun onMeasure(w: Int, h: Int) {
            seen += ExactOrigin.ofY(this)
            setMeasuredDimension(MeasureSpec.getSize(w), 20)
        }
    }

    /** [cells] in a one-column grid with [gap] between rows and the grid's own exact-top fraction [fy], laid out. */
    private fun readerGrid(activity: Activity, gap: Int = 0, fy: Float = 0f, cells: List<View>) =
        HaGridLayout(activity, 1, 0, gap, stretch = true).apply {
            layoutParams = HaGridLayout.LayoutParams(1).apply { originFractionY = fy }
            cells.forEach { addView(it) }
            measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            layout(0, 0, 100, measuredHeight)
        }

    @Test fun aReaderUnderACardThatReportsNoneKeepsTheTwoPassPath() {
        // #3319 review: a 10.4 px card, then one that reports no exact height, which ends the exact rows: the rows from
        // it down are main's whole px and the reader's fraction 0. Nothing is preset: taking the second card's 10 px as
        // exact would put the reader at 20.4 and preset 0.4, then the grid would give it 0 and measure it again.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val seen = ArrayList<Float>()
            val r = reader(activity.get(), seen)
            readerGrid(activity.get(), cells = listOf(Block(activity.get(), 10, 10.4f), Plain(activity.get(), 10), r))
            assertEquals(0f, ExactOrigin.ofY(r), 1e-3f)
            assertEquals(listOf(0f), seen)
        }
    }

    @Test fun aReaderThatReportsNoneUnderTwoFractionalRowsIsMeasuredOnce() {
        // #3319 review: two 38.4 px cards over a reader that reports no exact height (a Markdown card of several
        // blocks, a history graph still loading). The exact rows end at the reader's: its top is the whole rows' 76,
        // where the exact 76.8 rounds to 77, so the grid gives it 0. The preset gives it that too (nothing), and it's
        // measured once; presetting -0.2 measured it at -0.2, then again at 0.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val seen = ArrayList<Float>()
            val r = reader(activity.get(), seen)
            readerGrid(activity.get(), cells = listOf(Block(activity.get(), 38, 38.4f), Block(activity.get(), 38, 38.4f), r))
            assertEquals(0f, ExactOrigin.ofY(r), 1e-3f)
            assertEquals(listOf(0f), seen)
        }
    }

    @Test fun aReaderGetsItsFractionFirstWithARowGapAndTheGridsOwnFraction() {
        // #3319 review: a 10.2 px card, a 3 px row gap, the grid at a 0.1 fraction. The reader's exact top is 13.2,
        // 13.3 with the grid's 0.1, rounding to the whole rows' 13: it gets 0.3 before its one measure.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val seen = ArrayList<Float>()
            val r = reader(activity.get(), seen)
            readerGrid(activity.get(), gap = 3, fy = 0.1f, cells = listOf(Block(activity.get(), 10, 10.2f), r))
            assertEquals(0.3f, ExactOrigin.ofY(r), 1e-3f)
            assertEquals(1, seen.size)
            assertEquals(0.3f, seen[0], 1e-3f)
        }
    }

    @Test fun aReaderInTheFirstRowGetsTheGridsFractionFirst() {
        // #3319 review: a reader in the first row of a grid at 0.4 (a section at 74.4) gets the grid's own fraction
        // before its one measure; it was measured at 0, then at 0.4.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val seen = ArrayList<Float>()
            val r = reader(activity.get(), seen)
            readerGrid(activity.get(), fy = 0.4f, cells = listOf(r))
            assertEquals(0.4f, ExactOrigin.ofY(r), 1e-3f)
            assertEquals(1, seen.size)
            assertEquals(0.4f, seen[0], 1e-3f)
        }
    }

    @Test fun aReaderBesideACardSpanningIntoItsRowKeepsTheTwoPassPath() {
        // #3319 review: a card spanning rows 0 and 1 in the other column, so row 0's exact height isn't known from the
        // rows above alone: nothing is preset. The 40 px card adds what the rows lack (40 - 10.4 - 20 = 9.6) to both,
        // 4.8 each, so row 0 is 15.2: the reader is measured at 0, then at the 0.2 the grid gives it, and stretched to
        // its row at that.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val seen = ArrayList<Float>()
            val r = reader(activity.get(), seen)
            val g = HaGridLayout(activity.get(), 2, 0, 0, stretch = true).apply {
                addView(Block(activity.get(), 10, 10.4f), HaGridLayout.LayoutParams(1))
                addView(Block(activity.get(), 40, 40f), HaGridLayout.LayoutParams(1, rowSpan = 2))
                addView(r, HaGridLayout.LayoutParams(1))
            }
            g.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            g.layout(0, 0, 100, g.measuredHeight)
            assertEquals(0.2f, ExactOrigin.ofY(r), 1e-3f)
            // Measured at 0, then at 0.2, then stretched to its row at 0.2.
            assertEquals(listOf(0f, 0.2f, 0.2f), seen.map { Math.round(it * 10) / 10f })
        }
    }

    @Test fun aFixedSlotAFractionOfARowTallKeepsItsExactHeight() {
        // #3324: `grid_options: {rows: 1.3}` is a fixed slot of 75.2 CSS px, 112.8 device px at 1.5x, which the slot's
        // whole px truncated to 112. The block under it starts at 112.8, drawn at 113 with the -0.2 it rounds from, and
        // the slot is measured and laid out at the 113 px its exact edges snap to. A whole slot is its whole px, as before.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val slot = View(activity.get())
            val under = Block(activity.get(), 10, 10f)
            val g = HaGridLayout(activity.get(), 1, 0, 0, stretch = true).apply {
                addView(slot, HaGridLayout.LayoutParams(1, fixedHeight = 112, fixedExact = 112.8f))
                addView(under, HaGridLayout.LayoutParams(1))
            }
            g.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            g.layout(0, 0, 100, g.measuredHeight)
            assertEquals(113, under.top)
            assertEquals(-0.2f, ExactOrigin.ofY(under), 1e-3f)
            assertEquals(113, slot.height)
            assertEquals("measured at the snapped area, so what's in it fills it", 113, slot.measuredHeight)
            assertEquals(122.8f, g.exactHeightPx, 1e-3f)
        }
    }

    /** A 1-column grid ([columns] columns) of a slot [whole] / [exact] px tall and [others], measured and laid out. */
    private fun fractionalSlot(columns: Int = 1, rowGap: Int = 0, whole: Int = 112, exact: Float = 112.8f, slot: (Activity) -> View = { View(it) },
                               others: (Activity) -> List<View>, test: (View, List<View>, HaGridLayout) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val s = slot(activity.get())
            val rest = others(activity.get())
            val g = HaGridLayout(activity.get(), columns, 0, rowGap, stretch = true).apply {
                addView(s, HaGridLayout.LayoutParams(1, fixedHeight = whole, fixedExact = exact))
                rest.forEach { addView(it, HaGridLayout.LayoutParams(1)) }
            }
            g.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            g.layout(0, 0, 100, g.measuredHeight)
            test(s, rest, g)
        }
    }

    @Test fun aFractionalSlotAtThreeTimesIsTheWholePxItsEdgesSnapTo() {
        // #3408 review: 1.3 rows at 3.0x are 75.2 CSS px, 225.6 device px: the slot is drawn over 226, and the block
        // under it starts at 225.6, drawn at 226.
        fractionalSlot(whole = 225, exact = 225.6f, others = { listOf(Block(it, 10, 10f)) }) { slot, (under), _ ->
            assertEquals(226, slot.height)
            assertEquals(226, under.top)
        }
    }

    @Test fun aFractionalSlotBesideATallerCardKeepsItsOwnEdges() {
        // #3408 review: beside a 114 px card the row is 114 px, but the 112.8 px slot is drawn over the 113 px its own
        // edges snap to, not stretched to the row, nor its px truncated to 112.
        fractionalSlot(columns = 2, others = { listOf(Block(it, 114, 114f)) }) { slot, _, _ ->
            assertEquals(113, slot.measuredHeight)
            assertEquals(113, slot.height)
        }
    }

    @Test fun aCardThatReportsNoExactHeightUnderAFractionalSlotStartsWhereHasDoes() {
        // #3408 review: under the 112.8 px slot and a 12 px gap, HA's next card starts at 124.8, drawn at 125. One that
        // reports no exact height starts the whole rows, which now count the slot as the 113 px it covers, not 112.
        fractionalSlot(rowGap = 12, others = { listOf(Plain(it, 40)) }) { slot, (under), _ ->
            assertEquals(113, slot.height)
            assertEquals(125, under.top)
        }
    }

    @Test fun aFrameInAFractionalSlotLaysItsCardOutOverTheSnappedPx() {
        // A card-mod margin's frame lays its card out at the card's measured height: the frame is measured at the 113 px
        // the slot is drawn over, so the card in it fills them.
        var card: View? = null
        fractionalSlot(slot = { a -> android.widget.FrameLayout(a).apply { addView(View(a).also { card = it }, android.widget.FrameLayout.LayoutParams(-1, -1)) } },
            others = { listOf(Block(it, 10, 10f)) }) { slot, _, _ ->
            assertEquals(113, slot.height)
            assertEquals(113, card!!.height)
        }
    }

    @Test fun aTieRoundsDownThePage() {
        // 10.5 px blocks: their tops at 10.5 (a tie: 11) and 21, the grid 31.5 (a tie: 32).
        grid(0, 10 to 10.5f, 10 to 10.5f, 10 to 10.5f) { g ->
            assertEquals(listOf(0, 11, 21), tops(g))
            assertEquals(32, g.measuredHeight)
            assertEquals(31.5f, g.exactHeightPx, 0f)
        }
    }

    @Test fun theGapsAddToTheExactSum() {
        // 10.5 px blocks 3 px apart: tops at 13.5 (14) and 27.
        grid(3, 10 to 10.5f, 10 to 10.5f, 10 to 10.5f) { g ->
            assertEquals(listOf(0, 14, 27), tops(g))
            assertEquals(37.5f, g.exactHeightPx, 0f)
            assertEquals(38, g.measuredHeight)
        }
    }

    @Test fun aFractionUnderAHalfRoundsUp_andSumsBeforeItDoes() {
        // 38.4 px blocks (a heading at 1.5x): 38.4, 76.8 and 115.2 round to 38, 77 and 115; whole px gave 38, 76, 114.
        grid(0, 38 to 38.4f, 38 to 38.4f, 38 to 38.4f, 38 to 38.4f) { g ->
            assertEquals(listOf(0, 38, 77, 115), tops(g))
            assertEquals(154, g.measuredHeight)
        }
    }

    @Test fun aCellStretchedToItsRowIsTheRowsRoundedHeight() {
        // A grid section's cells stretch to their row: a 10.5 px row's edges are at 0 and 10.5 (a tie: 11), so it's 11.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val g = HaGridLayout(activity.get(), 2, 0, 0, stretch = true)
            g.addView(Block(activity.get(), 10, 10.5f), HaGridLayout.LayoutParams(1))
            // A cell that reports its exact height (0 px of its own), so the row is exact.
            val cell = Block(activity.get(), 0, 0f)
            g.addView(cell, HaGridLayout.LayoutParams(1))
            g.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            g.layout(0, 0, 100, g.measuredHeight)
            assertEquals(11, cell.height)
        }
    }

    @Test fun gridRowsAreExactOnlyDownToTheFirstRowThatIsnt() {
        // Two 38.4 px rows, then a card that reports no exact height: from its row down the rows are main's whole px (76,
        // 114), not 76.8 (77) and 115.2 (115), so making one card exact never unmasks another's rounding (#3007).
        grid(0, 38 to 38.4f, 38 to 38.4f, 38 to -1f, 38 to 38.4f) { g ->
            assertEquals(listOf(0, 38, 76, 114), tops(g))
            assertTrue(g.exactHeightPx.isNaN())
        }
    }

    @Test fun aRowWithACardThatReportsNoneIsntExact() {
        // Two columns: the first row holds an exact block and one that reports none, so no row is exact.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val g = HaGridLayout(activity.get(), 2, 0, 0, stretch = false)
            g.addView(Block(activity.get(), 38, 38.4f), HaGridLayout.LayoutParams(1))
            g.addView(Plain(activity.get(), 38), HaGridLayout.LayoutParams(1))
            g.addView(Block(activity.get(), 38, 38.4f), HaGridLayout.LayoutParams(2))
            g.addView(Block(activity.get(), 38, 38.4f), HaGridLayout.LayoutParams(2))
            g.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            g.layout(0, 0, 100, g.measuredHeight)
            assertEquals(listOf(0, 0, 38, 76), tops(g))
        }
    }

    @Test fun aCardThatReportsNoneAndIsShorterThanItsRowLeavesItExact() {
        // Batch b728a (#3382): a 487 px chart that reports no exact height beside a 543.2 px list, at 1.5x. The list sets
        // the row whatever the chart's fraction is, so the rows go on from their exact tops: 543.2 and 581.6, drawn at 543
        // and 582. A chart within a px of the list could be the taller one: the rows are whole from there, as before.
        for ((chart, want) in listOf(487 to listOf(0, 0, 543, 582), 543 to listOf(0, 0, 543, 581), 560 to listOf(0, 0, 560, 598))) {
            Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
                val g = HaGridLayout(activity.get(), 2, 0, 0, stretch = true)
                g.addView(Plain(activity.get(), chart), HaGridLayout.LayoutParams(1))
                g.addView(Block(activity.get(), 543, 543.2f), HaGridLayout.LayoutParams(1))
                g.addView(Block(activity.get(), 38, 38.4f), HaGridLayout.LayoutParams(2))
                g.addView(Block(activity.get(), 38, 38.4f), HaGridLayout.LayoutParams(2))
                g.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                g.layout(0, 0, 100, g.measuredHeight)
                assertEquals("$chart", want, tops(g))
                assertEquals("$chart", chart != 487, g.exactHeightPx.isNaN())
            }
        }
    }

    @Test fun aReaderUnderSuchARowGetsItsFractionFirst() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val seen = ArrayList<Float>()
            val r = reader(activity.get(), seen)
            val g = HaGridLayout(activity.get(), 2, 0, 0, stretch = false).apply {
                addView(Plain(activity.get(), 8), HaGridLayout.LayoutParams(1))
                addView(Block(activity.get(), 10, 10.4f), HaGridLayout.LayoutParams(1))
                addView(r, HaGridLayout.LayoutParams(2))
            }
            g.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            g.layout(0, 0, 100, g.measuredHeight)
            assertEquals(0.4f, ExactOrigin.ofY(r), 1e-3f)
            assertEquals("measured once, at its fraction", listOf(0.4f), seen.map { Math.round(it * 10) / 10f })
        }
    }

    @Test fun aColumnIsExactOnlyDownToTheFirstCardThatIsnt() {
        // 6 px, then two 38.4 px cards (6, 44.4: 44), then one that reports none: it and the card under it are where main
        // puts them (82, 120), not at 82.8 (83) and 120.8 (121). The column keeps main's height (6 + 152).
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val c = column(activity.get(), listOf(38 to 38.4f, 38 to 38.4f, 38 to -1f, 38 to 38.4f))
            assertEquals(listOf(6, 44, 82, 120), tops(c))
            assertEquals(158, c.measuredHeight)
        }
    }

    @Test fun aColumnReadsEachExactHeightOncePerMeasureAndKeepsEveryEdge() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            for (density in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) for (border in listOf(0, 1, 4)) {
                val column = CardColumn(activity.get(), 0, 0)
                var reads = 0
                var height = (25.6f + 2 * border) * density
                repeat(32) {
                    column.addView(object : View(activity.get()), ExactHeight {
                        override val exactHeightPx: Float get() { reads++; return height }
                        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(100, Math.round(height))
                    }, 100, LinearLayout.LayoutParams.WRAP_CONTENT)
                }
                repeat(2) {
                    reads = 0
                    column.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                    column.layout(0, 0, 100, column.measuredHeight)
                    val label = "density $density border $border height $height"
                    val step = ExactOrigin.whole(height.toDouble())
                    assertEquals(label, List(32) { i -> ExactOrigin.snap(0f, i * step) }, tops(column))
                    // Rounding the bottom must never cut off the last whole-pixel child.
                    val lastBottom = ExactOrigin.snap(0f, 31 * step) + Math.round(height)
                    assertEquals(label, maxOf(ExactOrigin.snap(0f, 32 * step), lastBottom), column.height)
                    assertEquals(label, 32, reads)
                    height += 0.17f
                    for (i in 0 until column.childCount) column.getChildAt(i).requestLayout()
                }
            }
        }
    }

    @Test fun equalHeightCardsSharingParamsKeepTheirOwnFractions() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val column = CardColumn(activity.get(), 0, 0)
            val params = CardColumn.CardParams(LinearLayout.LayoutParams(100, 40))
            column.addView(Block(activity.get(), 40, 40.1f), params)
            column.addView(Block(activity.get(), 40, 40.6f), params)
            column.addView(Block(activity.get(), 10, 10f), 100, 10)
            column.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            column.layout(0, 0, 100, column.measuredHeight)
            assertEquals(listOf(0, 40, 81), tops(column))
            assertEquals(91, column.height)
        }
    }

    @Test fun underTheExactPrefixAColumnIsWhereMainPutsIt() {
        // A grid that rounds its exact 38.4 px from its fraction to 39 where main has it 38 (mainHeightPx), then two cards
        // that report none: they're where main puts them, 44 and 82, not under the 39 px (45 and 83).
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val c = CardColumn(activity.get(), 6, 0)
            c.addView(Block(activity.get(), 39, 38.4f, mainHeightPx = 38), LinearLayout.LayoutParams(100, LinearLayout.LayoutParams.WRAP_CONTENT))
            repeat(2) { c.addView(Plain(activity.get(), 38), LinearLayout.LayoutParams(100, LinearLayout.LayoutParams.WRAP_CONTENT)) }
            c.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            c.layout(0, 0, 100, c.measuredHeight)
            assertEquals(listOf(6, 44, 82), tops(c))
            // And the column is main's height, 6 + 38 + 38 + 38, not 121 with an empty px at its bottom.
            assertEquals(120, c.measuredHeight)
        }
    }

    @Test fun noExactHeightKeepsTheWholeRows() {
        // NaN: the measured height is exact, and the grid says so too.
        grid(0, 10 to Float.NaN, 10 to Float.NaN, 10 to Float.NaN) { g ->
            assertEquals(listOf(0, 10, 20), tops(g))
            assertTrue(g.exactHeightPx.isNaN())
        }
    }

    @Test fun anExactHeightAPxOrMoreFromTheMeasuredOneIsntTrusted() {
        // A view laid out taller than its CSS height (stretched, or its own content): its measured height stands.
        grid(0, 10 to 11.5f, 10 to 11.5f, 10 to 11.5f) { g ->
            assertEquals(listOf(0, 10, 20), tops(g))
            assertTrue(g.exactHeightPx.isNaN())
        }
    }

    private fun column(context: Context, blocks: List<Pair<Int, Float>>): CardColumn = CardColumn(context, 6, 0).apply {
        for ((whole, exact) in blocks) {
            addView(if (exact < 0f) Plain(context, whole) else Block(context, whole, exact), LinearLayout.LayoutParams(100, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        layout(0, 0, 100, measuredHeight)
    }

    @Test fun aSidebarSectionRoundsItsRowsFromItsExactTop_inOnePass() {
        // A sidebar (#3009): a 38.4 px section, 36 px of gap, then a section of three 38.4 px rows 12 px apart, at 74.4 px.
        // Its rows round from that 0.4: 50.4 and 100.8 past its top are drawn at 51 and 101 (50 from 0), and its bottom,
        // 139.2 past it, at 140 (139 from 0). One measure and layout: the column measures the section again at its new
        // fraction, so its height is right in the same pass.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val c = SidebarColumn(activity.get(), 36f)
            c.addView(Block(activity.get(), 38, 38.4f), LinearLayout.LayoutParams(100, LinearLayout.LayoutParams.WRAP_CONTENT))
            val g = HaGridLayout(activity.get(), 1, 0, 12, stretch = false)
            repeat(3) { g.addView(Block(activity.get(), 38, 38.4f)) }
            c.addView(g, LinearLayout.LayoutParams(100, LinearLayout.LayoutParams.WRAP_CONTENT))
            c.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            c.layout(0, 0, 100, c.measuredHeight)
            assertEquals(0.4f, (g.layoutParams as SidebarColumn.SectionParams).originFractionY, 1e-4f)
            assertEquals(listOf(0, 51, 101), tops(g))
            assertEquals(140, g.measuredHeight)
        }
    }

    @Test fun aStackGivesItsCardsTheirExactTops_inOnePass() {
        // A vertical stack card (#2475): a 38.4 px card, then a grid of three 38.4 px rows 12 px apart, at 38.4 px. The
        // grid's rows round from that 0.4, so its bottom, 139.2 past its top, is drawn at 140 (139 from 0). One measure
        // and layout: the stack measures the grid again at its new fraction, so its height is right in the same pass.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val s = ExactStackColumn(activity.get())
            s.addView(Block(activity.get(), 38, 38.4f), LinearLayout.LayoutParams(100, LinearLayout.LayoutParams.WRAP_CONTENT))
            val g = HaGridLayout(activity.get(), 1, 0, 12, stretch = false)
            repeat(3) { g.addView(Block(activity.get(), 38, 38.4f)) }
            s.addView(g, LinearLayout.LayoutParams(100, LinearLayout.LayoutParams.WRAP_CONTENT))
            s.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            s.layout(0, 0, 100, s.measuredHeight)
            assertEquals(0.4f, (g.layoutParams as ExactStackColumn.CardParams).originFractionY, 1e-4f)
            assertEquals(listOf(0, 51, 101), tops(g))
            assertEquals(140, g.measuredHeight)
        }
    }

    @Test fun aStackMeasuredAtItsHeightReadsItsCardsAgain() {
        // A card's exact height changes (38.4 to 38.2), then its parent measures the stack at the height it had (a titled
        // stack, a grid's stretch): it reports its cards' exact heights now, not the ones it last measured.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val s = ExactStackColumn(activity.get())
            val b = Block(activity.get(), 38, 38.4f)
            s.addView(b, LinearLayout.LayoutParams(100, LinearLayout.LayoutParams.WRAP_CONTENT))
            s.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            assertEquals(38.4f, s.exactHeightPx, 1e-4f)
            b.exactHeightPx = 38.2f
            s.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(38, MeasureSpec.EXACTLY))
            assertEquals(38.2f, s.exactHeightPx, 1e-4f)
        }
    }

    @Test fun aStretchedStackKeepsItsExactHeight() {
        // A sections cell stretches a stack to its row (60 px), then reads its exact height against the height it had on
        // its own (38): its cards are the same, so it's still 38.4. Reporting none ended the exact sections there.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val s = ExactStackColumn(activity.get())
            s.addView(Block(activity.get(), 38, 38.4f), LinearLayout.LayoutParams(100, LinearLayout.LayoutParams.WRAP_CONTENT))
            s.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            s.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(60, MeasureSpec.EXACTLY))
            assertEquals(60, s.measuredHeight)
            assertEquals(38.4, ExactHeight.of(s, 38), 1e-4)
            // Back at its own height, it's still 38.4: a stretch doesn't lose it until a measure without a height.
            s.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(38, MeasureSpec.EXACTLY))
            assertEquals(38.4f, s.exactHeightPx, 1e-4f)
        }
    }

    @Test fun underASectionThatReportsNoExactHeightASidebarSectionIsWhole() {
        // A section that reports none ends the exact run, as in a grid (#3007): the one under it takes no fraction.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val c = SidebarColumn(activity.get(), 36f)
            c.addView(Block(activity.get(), 38, 38.4f), LinearLayout.LayoutParams(100, LinearLayout.LayoutParams.WRAP_CONTENT))
            c.addView(Plain(activity.get(), 38), LinearLayout.LayoutParams(100, LinearLayout.LayoutParams.WRAP_CONTENT))
            val g = HaGridLayout(activity.get(), 1, 0, 12, stretch = false)
            repeat(3) { g.addView(Block(activity.get(), 38, 38.4f)) }
            c.addView(g, LinearLayout.LayoutParams(100, LinearLayout.LayoutParams.WRAP_CONTENT))
            c.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            c.layout(0, 0, 100, c.measuredHeight)
            assertEquals(0f, (c.getChildAt(1).layoutParams as SidebarColumn.SectionParams).originFractionY, 0f)
            assertEquals(0f, (g.layoutParams as SidebarColumn.SectionParams).originFractionY, 0f)
            assertEquals(listOf(0, 50, 101), tops(g))
        }
    }

    @Test fun aColumnIsAsTallAsItsExactCardsSoTheLastIsntCut() {
        // Ten headings at 1.5x: 384 px of cards where the views are 380. The last one moves down 4 px (3.6 above it), so
        // the column is 6 + 384 = 390 px tall, not 386, and nothing of it is past the column's bottom.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val c = column(activity.get(), List(10) { 38 to 38.4f })
            assertEquals(390, c.measuredHeight)
            assertTrue("the last card's bottom ${c.getChildAt(9).bottom} within ${c.measuredHeight}", c.getChildAt(9).bottom <= c.measuredHeight - c.paddingBottom)
        }
    }

    @Test fun aColumnNeverEndsAboveItsLastCard() {
        // Cards shorter than their views: 44.6 and 44.7 px in 45 px views. The second doesn't move (-0.4 rounds to 0),
        // and the exact bottom (-0.7) would round a px up into it: the column keeps the last card's bottom, 96.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val c = column(activity.get(), listOf(45 to 44.6f, 45 to 44.7f))
            assertEquals(96, c.getChildAt(1).bottom)
            assertEquals(96, c.measuredHeight)
        }
    }

    @Test fun aMediaPlayerIsItsGeckoRowsTall() {
        // home-media-players-floors' players at 1.5x (#3007 after table): a paused one 241 px in Vitro (a 37 px name row,
        // a 70 px title block) is HA's 240.1 (36.25 and 69.85: GeckoView's 20.16 px marquee is 1210 app units, 20.1667 px),
        // its dump's 160.067 CSS px; an off one, no title block, 87 is 86.25. 240.09 put a section's edge on the other side
        // of a half px (home-media-players-floors, #3007 after table).
        assertEquals(240.1f, dev.glassworks.engine.vitro.cards.mediaControlExactHeightPx(241, 37, 37, 36.25f, true, 70, 1.5f), 0.005f)
        assertEquals(86.25f, dev.glassworks.engine.vitro.cards.mediaControlExactHeightPx(87, 37, 37, 36.25f, false, 70, 1.5f), 0.01f)
        // A name on two lines: its row is taller than the minimum, its lines whole px, so no exact height.
        assertTrue(dev.glassworks.engine.vitro.cards.mediaControlExactHeightPx(120, 67, 37, 36.25f, true, 70, 1.5f).isNaN())
    }

    @Test fun aHistoryGraphIsHalfItsExactWidthTall() {
        // s-history-graph-base at w498 (#3007 after table): HA's card is 497.8 CSS px wide and 285.567 tall, 428.35 device
        // px. Its chart is half of 497.8 - 2/1.5 - 32 = 464.47: 232.23 px, 348.35 where Vitro's whole-px view is 349.
        assertEquals(428.35f, dev.glassworks.engine.vitro.cards.exactHistoryHeightPx(429, 349, 1, 746.7f, 2, 1.5f), 0.01f)
        // Two charts: each one's fraction counts.
        assertEquals(428.35f * 2 - 80f, dev.glassworks.engine.vitro.cards.exactHistoryHeightPx(778, 698, 2, 746.7f, 2, 1.5f), 0.02f)
        // A 150 px card: its chart is the 200 px minimum, 300 device px, and nothing changes.
        assertEquals(428f, dev.glassworks.engine.vitro.cards.exactHistoryHeightPx(428, 300, 1, 225f, 2, 1.5f), 0f)
    }

    @Test fun aStackMovesEachChildByTheFractionsAboveIt() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val column = object : LinearLayout(activity.get()) {
                override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                    super.onLayout(changed, l, t, r, b)
                    ExactHeight.stack(this)
                }
            }.apply { orientation = LinearLayout.VERTICAL }
            repeat(4) { column.addView(Block(activity.get(), 38, 38.4f), LinearLayout.LayoutParams(100, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 6 }) }
            column.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            column.layout(0, 0, 100, column.measuredHeight)
            // 6 + 38.4 a block: 6, 50.4 (50), 94.8 (95), 139.2 (139); whole px gave 6, 50, 94, 138.
            assertEquals(listOf(6, 50, 95, 139), tops(column))
            // Laid out again, it moves them from where its own layout put them, not twice.
            column.requestLayout()
            column.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            column.layout(0, 0, 100, column.measuredHeight)
            assertEquals(listOf(6, 50, 95, 139), tops(column))
        }
    }
}
