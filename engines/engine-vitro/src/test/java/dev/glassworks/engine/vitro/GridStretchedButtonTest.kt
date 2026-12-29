/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CarrierParams
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A grid card stretches each card to its row, and a stretched grid item's height is definite in CSS whichever card made the
 * row that tall: a button's icon takes `max-height: 80%` of it and is centered in the rest (#3465). `grid-eight-columns` in
 * a 150 px card, where a button is narrower than its icon's line is tall. HA in Firefox 1495 at 1.5x, device px: the card
 * is 17.63 by 32.2, `ha-state-icon` 23.02 tall from 4.58, and its glyph, 6.25 square, 18.02 from the card's top.
 * GeckoView draws that svg in its box's own whole px, 10 to 33, so the 6 px glyph is at 18.5: ink on rows 19 to 23 in run
 * 50910513381.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class GridStretchedButtonTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply { for (i in 1..9) putLocal(EntityState("light.lamp_$i", "on", mapOf("friendly_name" to "Lamp $i"))) }

    private fun View.all(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).all() } } ?: emptyList())

    @Test
    fun anEmptySquareGridKeepsTheFractionOfItsFirstTrack() {
        val grid = GridCardLayout(activity, columns = 2, gap = 12, square = true)
        grid.layoutParams = CarrierParams(493, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            exactWidthPx = 493f
            widthKnown = true
        }
        grid.measure(MeasureSpec.makeMeasureSpec(493, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        assertEquals(240.5f, grid.exactHeightPx, 0.001f)
        assertEquals(241, grid.measuredHeight)
    }

    @Test
    fun onlyASquareGridKeepsItsFirstCellWhenTheLastCardHides() {
        for (square in listOf(false, true)) {
            val grid = GridCardLayout(activity, columns = 2, gap = 12, square = square)
            fun height(): Int {
                grid.measure(MeasureSpec.makeMeasureSpec(492, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
                return grid.measuredHeight
            }
            val empty = if (square) 240 else 0
            assertEquals(empty, height())
            val card = View(activity).apply { minimumHeight = 300 }
            grid.addView(card)
            assertEquals(300, height())
            card.visibility = View.GONE
            assertEquals(empty, height())
            card.visibility = View.VISIBLE
            assertEquals(300, height())
        }
    }

    @Test
    fun theIconSitsWhereHasDoesInTheCardThatMadeItsRowTall() {
        val dp = activity.resources.displayMetrics.density
        val ctx = testContext(activity, store)
        val grid = GridCardLayout(activity, columns = 8, gap = (8 * dp).toInt(), square = true)
        for (i in 1..9) grid.addView(ButtonCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "button", "entity": "light.lamp_$i", "show_name": false}"""))))
        grid.measure(MeasureSpec.makeMeasureSpec((150 * dp).toInt(), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        assertEquals("two rows of the buttons' own height", listOf(32, 32), grid.rowHeights)
        for (i in 0 until 9) {
            val card = grid.getChildAt(i)
            val icon = card.all().filterIsInstance<MdiIconView>().single()
            val top = generateSequence(icon as View) { it.parent as View }.takeWhile { it !== card }.sumOf { it.top } + icon.translationY
            assertEquals("button ${i + 1}", 18.5f to 6, top to icon.height)
        }
    }

    /** A grid child in a wrapper that counts its measures, as VitroView's visibility and containment frames sit around a card. */
    private class Counted(context: android.content.Context, card: View) : FrameLayout(context) {
        var measures = 0

        init { addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            measures++
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    @Test
    fun onlyACardThatLaysOutDifferentlyInAGivenHeightIsMeasuredAgainAtItsOwn() {
        val ctx = testContext(activity, store)
        fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))
        fun button() = ButtonCardView(ctx, card("""{"type": "button", "entity": "light.lamp_1", "show_name": false}"""))
        fun tile() = TileCardView(ctx, card("""{"type": "tile", "entity": "light.lamp_1"}"""))
        fun grid(vararg cards: View) = GridCardLayout(activity, columns = 1, gap = 0, square = false).apply { cards.forEach { addView(it) } }
        fun measures(child: View): Int {
            val counted = Counted(activity, child)
            grid(counted).measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            return counted.measures
        }
        assertEquals("a tile, at its row's height already", 1, measures(tile()))
        assertEquals("a grid of tiles", 1, measures(grid(tile(), tile())))
        assertEquals("a button", 2, measures(button()))
        assertEquals("a grid with a button in it", 2, measures(grid(tile(), button())))
        assertEquals("a stack with a button in it", 2, measures(LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; addView(tile()); addView(button()) }))
        assertEquals("a button that's hidden", 1, measures(grid(tile(), button().apply { visibility = View.GONE })))
        // A taller card in the row still stretches the shorter one.
        val short = Counted(activity, tile())
        val row = GridCardLayout(activity, columns = 2, gap = 0, square = false).apply { addView(short); addView(View(activity).apply { minimumHeight = 500 }) }
        row.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        assertEquals("a tile shorter than its row", 2, short.measures)
    }
}
