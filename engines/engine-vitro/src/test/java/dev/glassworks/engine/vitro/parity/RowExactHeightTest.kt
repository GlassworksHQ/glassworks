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
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.LaysOutFromOriginY
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
        // With no cards there's no row to be as tall as a column: exact at any width, so what's under it stays exact.
        for (square in listOf(false, true)) {
            val grid = grid(2, square)
            FrameLayout(activity).apply { addView(grid) }.pass()
            assertEquals("square $square", 0f, grid.exactHeightPx, 0f)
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

    @Test fun aTileFollowsItsNeighborWithinTheSamePixel() {
        val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp"))) }
        val tile = TileCardView(testContext(activity, store), LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"light.a"}""")))
        val beside = card(100.55)
        val grid = grid(2, false, beside, tile)
        // At 1.5x, the 33.6 and 21.6 px lines put their centers 10.8 above and 16.8 below the midpoint.
        // Roboto baselines are 7 and 6 px below those centers. Both cross a half pixel in the same 101 px row.
        for (h in listOf(100.55f, 101.45f, 100.55f)) {
            beside.exact = h
            beside.requestLayout()
            grid.pass()
            assertEquals(101, tile.height)
            val baselines = listOf(tile.titleView, tile.stateView).map { text ->
                generateSequence(text as View) { it.parent as? View }.takeWhile { it !== tile }.sumOf { it.top } +
                    text.drawnBaseline + text.translationY.toInt()
            }
            assertEquals("at $h", listOf(Math.round(h / 2 - 3.8f), Math.round(h / 2 + 22.8f)), baselines)
        }
    }

    /** A tile centers its lines in the exact height of its cell, even when the rounded bounds stay put. */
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
            grid.measure(View.MeasureSpec.makeMeasureSpec(486, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            grid.layout(0, 0, 486, grid.measuredHeight)
            assertEquals(100, tile.height)
            assertEquals(h, tile.seen, 0f)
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
}
