/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.drawnBaseline
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.testContext
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.LaysOutFromOriginY
import dev.glassworks.engine.vitro.ui.MeasuresFromOriginY
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** What a horizontal stack and a `grid` card report as their exact height (#3503), and what they give their cards. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
class RowExactHeightTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    /** A card [px] tall that reports [exact], or nothing. */
    private open inner class Block(var px: Int, var exact: Float) : View(activity), ExactHeight {
        override val exactHeightPx get() = exact
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) MeasureSpec.getSize(h) else px)
    }

    private fun card(exact: Double) = Block(Math.round(exact).toInt(), exact.toFloat())
    private fun silent(px: Int) = Block(px, Float.NaN)

    private fun row(vararg cards: View) = HorizontalStackRow(activity, 12).apply { for (c in cards) addView(c, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)) }
    private fun grid(columns: Int, square: Boolean, vararg cards: View) = GridCardLayout(activity, columns, 12, square).apply { for (c in cards) addView(c) }

    /** [v] in a section's cell 486 px wide, [above] px down the page, laid out as often as it asks. */
    private fun <T : View> T.inCell(above: Double = 0.0): T = also {
        (it.parent as? ViewGroup)?.removeView(it)
        val section = HaGridLayout(activity, 1, 0, 0, false).apply { addView(card(above), HaGridLayout.LayoutParams(1)); addView(it, HaGridLayout.LayoutParams(1)) }
        activity.setContentView(FrameLayout(activity).apply { addView(section, FrameLayout.LayoutParams(486, FrameLayout.LayoutParams.WRAP_CONTENT)) })
        repeat(2) { section.pass() }
    }

    private fun View.pass() {
        ShadowLooper.idleMainLooper()
        measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun exact(v: View) = ExactHeight.of(v, v.measuredHeight)

    @Test fun aRowIsAsTallAsItsTallestCardUnlessOneThatReportsNoneCouldBeIt() {
        val cases = listOf(
            row(card(74.4), card(60.0)) to 74.4, row(card(74.4), silent(73)) to 74.4, row(silent(50), card(74.4), silent(20)) to 74.4,
            row(card(74.4), silent(74)) to Double.NaN, row(card(74.4), silent(90)) to Double.NaN, row(silent(74)) to Double.NaN,
            row(card(74.4), silent(90).apply { visibility = View.GONE }) to 74.4,
            row(row(card(74.4), card(60.0)), card(70.2)) to 74.4, row(row(card(74.4), silent(80)), card(90.2)) to 90.2,
            row(row(card(74.4), silent(80)), card(80.4)) to Double.NaN,
        )
        for ((i, c) in cases.withIndex()) assertEquals("case $i", c.second, exact(c.first.inCell()), 1e-4)
    }

    @Test fun aGridAddsUpItsRowsUnlessOneCantBeTold() {
        // Three columns of (486 - 24) / 3 = 154 px, two of 237.
        val cases = listOf(
            // hui-stack-card renders #root even for cards: []. A square grid's ::before sizes its first cell.
            grid(3, false) to 0.0,
            grid(3, true) to 154.0,
            grid(2, true) to 237.0,
            grid(2, true, card(300.0).apply { visibility = View.GONE }) to 237.0,
            grid(3, false, card(74.4), card(60.0), card(30.2), card(40.4)) to 74.4 + 12 + 40.4,
            grid(3, false, card(74.4), silent(70), card(30.2), card(40.4), silent(39)) to 74.4 + 12 + 40.4,
            grid(3, false, card(74.4), card(60.0), card(30.2), card(40.4), silent(40)) to Double.NaN,
            grid(3, true, card(74.4), silent(60), card(30.2), card(40.4)) to 154.0 * 2 + 12,
            grid(2, true, card(240.4), card(60.0), card(30.2)) to 240.4 * 2 + 12,
            grid(2, true, card(240.4), silent(240), card(30.2)) to Double.NaN,
        )
        for ((i, c) in cases.withIndex()) assertEquals("case $i", c.second, exact(c.first.inCell()), 1e-3)
        // A square grid whose width nobody knows: exact only while a card is the taller one.
        for ((card, want) in listOf(card(74.4) to Double.NaN, card(240.4) to 240.4)) {
            val grid = grid(2, true, card, card(20.0))
            FrameLayout(activity).apply { addView(grid) }.pass()
            assertEquals(want, exact(grid), 1e-4)
        }
        // Without an exact column width only the empty non-square grid knows its height.
        for ((square, want) in listOf(false to 0f, true to Float.NaN)) {
            val grid = grid(2, square)
            FrameLayout(activity).apply { addView(grid) }.pass()
            assertEquals("square $square", want, grid.exactHeightPx, 0f)
        }
    }

    @Test fun aCardHeldToALowerHeightHasItsOwnBackWithoutAskingForALayout() {
        // A panel gives a grid its height, a section lets it be its own: a text clamps to the first.
        val text = object : View(activity), ExactHeight {
            override val exactHeightPx get() = if (measuredHeight == 74) 74.4f else measuredHeight.toFloat()
            override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), resolveSize(74, h))
        }
        for (make in listOf<(View) -> View>({ row(it) }, { grid(1, false, it) })) {
            (text.parent as? ViewGroup)?.removeView(text)
            val around = make(text)
            fun height(spec: Int): Double {
                around.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), spec)
                around.layout(0, 0, around.measuredWidth, around.measuredHeight)
                return exact(around)
            }
            val low = MeasureSpec.makeMeasureSpec(50, MeasureSpec.AT_MOST)
            for (pass in 0..1) {
                assertEquals("${around.javaClass.simpleName}, held, pass $pass", 50.0, height(low), 1e-3)
                assertEquals("${around.javaClass.simpleName}, its own, pass $pass", 74.4, height(MeasureSpec.UNSPECIFIED), 1e-3)
            }
        }
    }

    @Test fun itKeepsItsHeightWhenOnlyTheNeighborAsksAgain() {
        val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp"))) }
        fun tile() = TileCardView(testContext(activity, store), LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"light.a","vertical":true}""")))
        // A vertical tile is 153.2 px, stretched beside a taller card and read again from View's measure cache.
        for (make in listOf<(View, View) -> View>({ a, b -> row(a, b) }, { a, b -> grid(2, false, a, b) })) {
            val beside = card(160.4)
            val both = make(tile(), beside).inCell()
            assertEquals(160.4, exact(both), 1e-3)
            beside.px = 100
            beside.exact = Float.NaN
            repeat(3) {
                beside.requestLayout()
                (both.parent as View).pass()
                assertEquals("pass $it", 153.2, exact(both), 1e-3)
            }
        }
    }

    @Test fun aGridsCardsStartWhereTheirRowDoesAtEveryTenth() {
        val cards = listOf(74.4, 60.0, 30.2, 40.4, 20.0, 33.3).map(::card)
        for (square in listOf(false, true)) {
            val grid = grid(2, square)
            for (c in cards) { (c.parent as? ViewGroup)?.removeView(c); grid.addView(c) }
            val tops = if (square) listOf(0.0, 249.0, 498.0) else listOf(0.0, 86.4, 138.8)
            val end = if (square) 735.0 else 138.8 + 33.3
            for (tenth in 0..9) {
                val from = 100 + tenth / 10.0
                grid.inCell(from)
                for ((i, c) in cards.withIndex()) {
                    val top = from + tops[i / 2]
                    val height = if (square) 237f else listOf(74.4f, 40.4f, 33.3f)[i / 2]
                    assertEquals(height, (c.layoutParams as ExactOrigin.CarrierY).exactHeightPx, 1e-3f)
                    assertEquals("square $square, card $i at .$tenth", ExactOrigin.roundHalfUp(top), grid.top + c.top)
                    assertEquals("square $square, card $i's fraction at .$tenth", ExactOrigin.fraction(top), ExactOrigin.ofY(c), 1e-3f)
                }
                assertEquals("square $square, its end at .$tenth", ExactOrigin.roundHalfUp(from + end), grid.bottom)
            }
        }
    }

    @Test fun aStretchedGridSharesWhatIsFree() {
        // `align-content: normal`: 200.4 px beside it, 126.8 of its own, 36.8 more for each row.
        val (one, two) = card(74.4) to card(40.4)
        val grid = grid(1, false, one, two)
        val both = row(grid, card(200.4)).inCell(100.0)
        assertEquals(200.4, exact(both), 1e-3)
        assertEquals(200, grid.height)
        assertEquals(0 to ExactOrigin.roundHalfUp(74.4 + 36.6 + 12), one.top to two.top)
        assertEquals(200, two.bottom)
        assertEquals(111f, (one.layoutParams as ExactOrigin.CarrierY).exactHeightPx, 1e-3f)
        assertEquals(77f, (two.layoutParams as ExactOrigin.CarrierY).exactHeightPx, 1e-3f)
    }

    @Test fun aTileFollowsItsNeighborWithinTheSamePixel() {
        val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp"))) }
        val tile = TileCardView(testContext(activity, store), LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"light.a"}""")))
        val beside = card(100.55)
        val grid = grid(2, false, beside, tile)
        for (h in listOf(100.55f, 101.45f, 100.55f)) {
            beside.exact = h
            beside.requestLayout()
            grid.pass()
            assertEquals(101, tile.height)
            assertEquals(h, (tile.layoutParams as ExactOrigin.CarrierY).exactHeightPx, 0f)
            val baselines = listOf(tile.titleView, tile.stateView).map { text ->
                generateSequence(text as View) { it.parent as? View }.takeWhile { it !== tile }.sumOf { it.top } +
                    text.drawnBaseline + text.translationY.toInt()
            }
            assertEquals("at $h", listOf(Math.round(h / 2 - 3.8f), Math.round(h / 2 + 22.8f)), baselines)
        }
    }

    @Test fun horizontalTilesFollowTheExactCellHeight() = stackedTiles(horizontal = true, reader = false)
    @Test fun horizontalTilesBesideAMeasureReaderFollowTheExactCellHeight() = stackedTiles(horizontal = true, reader = true)
    @Test fun verticalTilesStayAtTheirOwnHeight() = stackedTiles(horizontal = false, reader = false)
    @Test fun twoVerticalTilesKeepTheirOwnBaselinesInATallerCell() = stackedTiles(horizontal = false, reader = false, two = true)

    private fun stackedTiles(horizontal: Boolean, reader: Boolean, two: Boolean = horizontal) {
        val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp"))) }
        fun tile() = TileCardView(testContext(activity, store), LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"light.a"}""")))
        val first = tile()
        val second = tile()
        val stack = when {
            !horizontal -> ExactStackColumn(activity).apply {
                addView(first, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                if (two) addView(second, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            reader -> row(first, second, object : Block(10, 10f), MeasuresFromOriginY {})
            else -> row(first, second)
        }
        val extra = if (two && !horizontal) 100 else 0
        val beside = card(100.55 + extra)
        val grid = grid(2, false, beside, stack)
        val seen = mutableListOf<List<Int>>()
        for (h in listOf(100.55f + extra, 101.45f + extra, 100.55f + extra)) {
            beside.exact = h
            beside.requestLayout()
            grid.measure(MeasureSpec.makeMeasureSpec(1440, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            assertEquals(101 + extra, stack.height)
            assertEquals(h, (stack.layoutParams as ExactOrigin.CarrierY).exactHeightPx, 0f)
            val tiles = if (two) listOf(first, second) else listOf(first)
            seen += tiles.flatMap { tile ->
                assertEquals(if (horizontal) 101 else 83, tile.height)
                listOf(tile.titleView, tile.stateView).map { text ->
                    generateSequence(text as View) { it.parent as? View }.takeWhile { it !== grid }.sumOf { it.top } +
                        text.drawnBaseline + text.translationY.toInt()
                }
            }
        }
        val low = if (horizontal) listOf(46, 73, 46, 73) else if (two) listOf(38, 64, 121, 147) else listOf(38, 64)
        val high = if (horizontal) listOf(47, 74, 47, 74) else low
        assertEquals(listOf(low, high, low), seen)
    }

    @Test fun aNewCellHeightLeavesTheVerticalStacksOwnRowsAlone() {
        val tall = card(100.55)
        val leaf = object : Block(60, 60f), LaysOutFromOriginY {
            var calls = 0
            override fun layOutFromOriginY() { calls++ }
        }
        val column = ExactStackColumn(activity).apply {
            addView(leaf, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val grid = grid(2, false, tall, column)
        for (h in listOf(100.55f, 101.45f)) {
            tall.exact = h
            tall.requestLayout()
            grid.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            grid.layout(0, 0, 486, grid.measuredHeight)
            assertEquals(101, column.height)
            assertEquals(60, leaf.height)
            assertEquals(0, leaf.calls)
        }
    }

    @Test fun singleTileInExactStackColumnDoesNotInheritSameIntegerGridCellHeight() {
        // A vertical stack with one 83 px tile beside an 83.45 px neighbor has stack.height == tile.height == 83,
        // but ExactStackColumn never stretches its child vertically: the tile must not read the cell's 83.45 px.
        val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp"))) }
        val tile = TileCardView(testContext(activity, store), LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"light.a"}""")))
        val column = ExactStackColumn(activity).apply {
            addView(tile, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val beside = card(83.0)
        val grid = grid(2, false, beside, column)
        fun baselines() = listOf(tile.titleView, tile.stateView).map { text ->
            generateSequence(text as View) { it.parent as? View }.takeWhile { it !== tile }.sumOf { it.top } +
                text.drawnBaseline + text.translationY.toInt()
        }
        grid.pass()
        val atWhole = baselines()
        assertEquals(83, tile.height)
        assertEquals(83, column.height)
        beside.exact = 83.45f
        beside.requestLayout()
        grid.pass()
        assertEquals(83, tile.height)
        assertEquals(83, column.height)
        assertEquals(83.45f, (column.layoutParams as ExactOrigin.CarrierY).exactHeightPx, 0f)
        assertTrue(ExactOrigin.exactCellHeightPx(tile).isNaN())
        assertEquals("tile inside vertical stack must ignore cell's +0.45 px", atWhole, baselines())
    }

    @Test fun onlyTheHeightFractionChanges() {
        val tall = card(100.2)
        val tile = object : Block(60, 60f), LaysOutFromOriginY {
            var seen = Float.NaN
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = layOutFromOriginY()
            override fun layOutFromOriginY() { seen = (layoutParams as ExactOrigin.CarrierY).exactHeightPx }
        }
        val grid = grid(2, false, tall, tile)
        for (h in listOf(100.2f, 100.4f, Float.NaN)) {
            tall.exact = h
            tall.requestLayout()
            grid.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            grid.layout(0, 0, 486, grid.measuredHeight)
            assertEquals(100, tile.height)
            assertEquals(h, tile.seen, 0f)
        }
    }

    @Test fun originFractionChangeReachesReadersInsideCardSurface() {
        // A CardSurface (stack-in-card or history-graph holding a ChartLegendView) wraps a LaysOutFromOriginY child.
        // Changing row 0's fraction without changing its whole height must still notify the reader inside CardSurface.
        val store = EntityStore()
        val surface = object : CardSurface(testContext(activity, store)) {}
        val reader = object : Block(40, 40f), LaysOutFromOriginY {
            var seenFraction = Float.NaN
            var calls = 0
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { seenFraction = ExactOrigin.ofY(this) }
            override fun layOutFromOriginY() {
                calls++
                seenFraction = ExactOrigin.ofY(this)
            }
        }
        surface.addView(reader, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 40))
        val above = card(80.0)
        val beside = card(100.2)
        val grid = grid(2, false, above, card(80.0), beside, surface)
        grid.pass()
        assertEquals(0f, reader.seenFraction, 1e-4f)
        val callsBefore = reader.calls

        // Row 0 grows 80.0 -> 80.4 (same integer top 80, new fraction +0.4): reader inside CardSurface must update.
        above.exact = 80.4f
        above.requestLayout()
        grid.pass()
        assertEquals(0.4f, reader.seenFraction, 1e-3f)
        assertTrue("origin change must reach reader inside CardSurface", reader.calls > callsBefore)

        // Height-only change on row 1 (100.2 -> 100.4, same origin fraction +0.4): reader inside CardSurface is untouched.
        val callsAfterOrigin = reader.calls
        beside.exact = 100.4f
        beside.requestLayout()
        grid.pass()
        assertEquals("height-only change must not re-run reader inside enclosing CardSurface", callsAfterOrigin, reader.calls)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-213dpi")
    fun haGridFixedRowAndStretchedRowCarryExactHeight() {
        val dp = activity.resources.displayMetrics.density
        val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp"))) }
        val fixedTile = TileCardView(testContext(activity, store), LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"light.a"}""")))
        val section = HaGridLayout(activity, 1, 0, 0, stretch = true).apply {
            addView(fixedTile, HaGridLayout.LayoutParams.slot(1, 56f, dp, 1))
        }
        section.pass()
        assertEquals(75, fixedTile.height)
        assertEquals(56f * dp, (fixedTile.layoutParams as ExactOrigin.CarrierY).exactHeightPx, 1e-3f)
        assertEquals(56f * dp, ExactOrigin.exactCellHeightPx(fixedTile), 1e-3f)

        // card_mod height override diverging from slot height must not inherit the slot's exactHeightPx.
        val modCfg = LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"light.a","card_mod":{"style":"ha-card { height: 100px }"}}"""))
        val modTile = TileCardView(testContext(activity, store), modCfg).apply { applyCardMod(modCfg) }
        val modSection = HaGridLayout(activity, 1, 0, 0, stretch = true).apply {
            addView(modTile, HaGridLayout.LayoutParams.slot(1, 56f, dp, 1))
        }
        modSection.pass()
        assertTrue(ExactOrigin.exactCellHeightPx(modTile).isNaN())

        // Stretched rows: auto tile beside a sibling whose height changes within the same integer pixel (100.55 -> 101.45).
        val tall = card(100.55)
        val reader = object : Block(60, 60f), LaysOutFromOriginY {
            var seen = Float.NaN
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = layOutFromOriginY()
            override fun layOutFromOriginY() { seen = (layoutParams as ExactOrigin.CarrierY).exactHeightPx }
        }
        val stretchedSection = HaGridLayout(activity, 2, 0, 0, stretch = true).apply {
            addView(tall, HaGridLayout.LayoutParams(1))
            addView(reader, HaGridLayout.LayoutParams(1))
        }
        for (h in listOf(100.55f, 101.45f, 100.55f)) {
            tall.exact = h
            tall.requestLayout()
            stretchedSection.pass()
            assertEquals(101, reader.height)
            assertEquals(h, reader.seen, 1e-3f)
        }
    }
}
