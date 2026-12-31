/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * layout-card's grid stretches each card to its row (CSS grid's `align-self: stretch`, #1042), and an incomplete row
 * (one card and the filler for the free track) keeps its card's own height. Android 10's LinearLayout, measured
 * without an exact height, sizes a row of `MATCH_PARENT` cards and a fixed-height filler by the filler alone, so the
 * row stretches its cards itself ([LayoutCardView.GridRow]). Run at API 29, the S1's Android.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class LayoutCardGridRowTest {
    private val ctx by lazy {
        VitroCardContext(
            context = RuntimeEnvironment.getApplication(),
            haBase = "http://homeassistant.local:8123",
            store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { "made-up-token" },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        )
    }

    /** A card [heightPx] tall that takes any taller height it's given, as a card's surface does. */
    private class Block(context: android.content.Context, private val heightPx: Int) : View(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else heightPx
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h)
        }
    }

    private fun grid(vararg heights: Int, layout: String = """"grid-template-columns": "1fr 1fr""""): Pair<LayoutCardView, List<View>> {
        val cards = heights.joinToString(",") { """{"type": "tile", "entity": "light.h$it"}""" }
        val cfg = LovelaceParser.parseCard(
            JSONObject("""{"type": "custom:layout-card", "layout_type": "custom:grid-layout", "layout": {$layout}, "cards": [$cards]}"""),
        )
        val built = ArrayList<View>()
        val build: (CardConfig) -> View = { c -> Block(ctx.context, c.entity!!.removePrefix("light.h").toInt()).also { built += it } }
        val view = LayoutCardView(ctx, cfg, build, widthDp = 960)
        view.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view to built
    }

    @Test fun aCardBesideATallerOneGrowsToTheRow() {
        val (_, cards) = grid(165, 84)
        assertEquals(165, cards[0].height)
        assertEquals(165, cards[1].height)
    }

    @Test fun aRowWithOneCardKeepsTheCardsHeight() {
        // The free track is a filler: the card stays 165 px, not the filler's 1 px.
        val (_, cards) = grid(165)
        assertEquals(165, cards[0].height)
        // The third card starts a row of its own beside a filler, at its own height.
        val (_, three) = grid(120, 90, 150)
        assertEquals(listOf(120, 120, 150), three.map { it.height })
    }

    /** `margin: 4px 4px 8px` round every card: the space is the same between any two of them. */
    @Test fun everyCardKeepsBothItsSideMargins() {
        fun between(cards: List<View>) = cards.zipWithNext { a, b -> b.left - a.right }
        val (_, three) = grid(50, 50, 50, layout = """"grid-template-columns": "300px 300px 300px"""")
        assertEquals(listOf(8, 8), between(three))
        val (_, four) = grid(50, 50, 50, 50, layout = """"grid-template-columns": "repeat(4, 200px)", "grid-gap": "10px"""")
        assertEquals(listOf(18, 18, 18), between(four))
    }

    /** The rows as they're laid out: each shown card's letter in its column, "." for a free one. */
    private fun rows(view: LayoutCardView, cards: List<View>, cols: Int): List<String> {
        view.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val at = cards.withIndex().filter { it.value.visibility != View.GONE }.map { (i, v) ->
            val row = v.parent as View
            Triple(row.top + v.top, (row.left + v.left - 4) * cols / 952, ('A' + i).toString().repeat(Math.round(v.width * cols / 952f + 0.05f)))
        }
        return at.groupBy { it.first }.toSortedMap().values.map { row ->
            StringBuilder(".".repeat(cols)).apply { for ((_, c, name) in row) replace(c, c + name.length, name) }.toString()
        }
    }

    private fun gridOf(columns: String, vararg places: String?): Pair<LayoutCardView, List<View>> {
        val cards = places.joinToString(",") { p -> """{"type": "tile", "entity": "light.h40"${p?.let { """, "view_layout": {"grid-column": "$it"}""" } ?: ""}}""" }
        val cfg = LovelaceParser.parseCard(JSONObject("""{"type": "custom:layout-card", "layout_type": "custom:grid-layout", "layout": {"grid-template-columns": "$columns"}, "cards": [$cards]}"""))
        val built = ArrayList<View>()
        return LayoutCardView(ctx, cfg, { Block(ctx.context, 40).also { built += it } }, widthDp = 960) to built
    }

    /** By CSS a hidden card (`display: none`) takes no cell: what's after it moves up, from the next row too. */
    @Test fun aHiddenCardLeavesNoHole() {
        val (view, cards) = gridOf("1fr 1fr 1fr", null, null, null, null, null)
        assertEquals(listOf("ABC", "DE."), rows(view, cards, 3))
        val moved = ArrayList<Char>()
        cards.forEachIndexed { i, v ->
            v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) { moved += 'A' + i }
            })
        }
        org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get().setContentView(view)
        fun with(hidden: String): List<String> {
            cards.forEachIndexed { i, v -> v.visibility = if ('A' + i in hidden) View.GONE else View.VISIBLE }
            return rows(view, cards, 3)
        }
        assertEquals(listOf("ACD", "E.."), with("B"))
        assertEquals("only what changes its row is moved", listOf('D'), moved)
        assertEquals(listOf("ABC", "DE."), with(""))
        assertEquals(listOf("BCD", "E.."), with("A"))
        assertEquals(listOf("AE."), with("BCD"))
        assertEquals(emptyList<String>(), with("ABCDE"))
        assertEquals("the rows' own room goes too", 8, view.height)
        assertEquals(listOf("ABC", "DE."), with(""))
        // Nothing hidden or shown: nothing is moved, however often it's measured.
        moved.clear()
        repeat(3) { view.requestLayout(); rows(view, cards, 3) }
        assertEquals(emptyList<Char>(), moved)
    }

    /** A card in a column of its own stays there, and one that spans two takes them where it fits. */
    @Test fun aHiddenCardMovesNoneOutOfItsOwnColumn() {
        val (view, cards) = gridOf("1fr 1fr 1fr", null, "2", "3", null, "span 2", null)
        assertEquals(listOf("ABC", "DEE", "F.."), rows(view, cards, 3))
        for (i in listOf(0, 3)) cards[i].visibility = View.GONE
        assertEquals(listOf(".BC", "EEF"), rows(view, cards, 3))
        for (i in listOf(0, 3)) cards[i].visibility = View.VISIBLE
        assertEquals(listOf("ABC", "DEE", "F.."), rows(view, cards, 3))
    }

    @Test fun columnEndsAndSpansLargerThanAnIntStillCoverTheAvailableColumns() {
        val (view, cards) = gridOf("1fr 1fr 1fr", "1 / 2147483648", "span 99999999999999999999")
        assertEquals(listOf("AAA", "BBB"), rows(view, cards, 3))
    }

    /** A hidden card's own width doesn't count for its column either. */
    @Test fun aHiddenCardAsksForNoWidth() {
        val wide = object : android.widget.FrameLayout(ctx.context), dev.glassworks.engine.vitro.cards.CssMinContent {
            override fun minContentWidthPx() = 600
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), 40)
        }
        val cfg = LovelaceParser.parseCard(JSONObject("""{"type": "custom:layout-card", "layout_type": "custom:grid-layout", "layout": {"grid-template-columns": "1fr 1fr"}, "cards": [{"type": "tile", "entity": "light.h40"}, {"type": "tile", "entity": "light.wide"}, {"type": "tile", "entity": "light.h40"}]}"""))
        val built = ArrayList<View>()
        val view = LayoutCardView(ctx, cfg, { c -> (if (c.entity == "light.wide") wide else Block(ctx.context, 40)).also { built += it } }, widthDp = 960)
        rows(view, built, 2)
        assertEquals(listOf(336, 600), built.take(2).map { it.width })
        wide.visibility = View.GONE
        rows(view, built, 2)
        assertEquals(listOf(468, 468), listOf(built[0].width, built[2].width))
    }
}
