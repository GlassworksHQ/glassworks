/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.MasonryLayoutCard
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.SidebarNow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * layout-card 2.4.7's defaults and media queries for its columns (`base-column-layout.ts`, `masonry.ts`) and a grid's
 * two-value `grid-gap` (#3369). The numbers are its CSS worked out at each width, one px to a CSS px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class LayoutCardColumnsTest {
    private var sidebarOpen = false

    private val ctx by lazy {
        val page = VitroCardContext(
            context = RuntimeEnvironment.getApplication(), haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        VitroCardContext(page.session, page.scope.copy(sidebar = SidebarNow(open = { sidebarOpen })))
    }

    private class Block(context: android.content.Context, val title: String?) : View(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), 40)
    }

    /** A layout-card of entities cards named by [titles], one entity each, on a screen [screen] px wide and as wide itself. */
    private fun columns(layout: String, titles: String, screen: Int, type: String = "masonry"): LayoutCardView {
        val cards = titles.map { """{"type": "entities", "title": "$it", "entities": ["light.a"]}""" }
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "custom:layout-card", "layout_type": "custom:$type-layout", "layout": $layout, "cards": $cards}"""))
        val build: (CardConfig) -> View = { Block(ctx.context, it.title) }
        return LayoutCardView(ctx, config, build, widthDp = screen).also { layOut(it, screen) }
    }

    private fun layOut(view: View, width: Int) {
        view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun LayoutCardView.cards() = tracks.flatMap { t -> (0 until t.childCount).map { t.getChildAt(it) } }

    private fun names(view: LayoutCardView) = view.tracks.map { t -> (0 until t.childCount).joinToString("") { (t.getChildAt(it) as Block).title.orEmpty() } }

    /** Each card's left and right edge in the layout-card. */
    private fun LayoutCardView.edges() = cards().map { v ->
        var left = 0
        var p: View = v
        while (p !== this) { left += p.left; p = p.parent as View }
        left to left + v.width
    }

    @Test
    fun anOpenSidebarTakesTheDefaultFromFourColumnsToThree() {
        val view = columns("{}", "ABCD", 1280, "horizontal")
        assertEquals(listOf("A", "B", "C", "D"), names(view))
        // It opens: the view gets narrower, and still has room for four.
        sidebarOpen = true
        layOut(view, 1216)
        assertEquals(listOf("AD", "B", "C"), names(view))
        assertEquals("its own max_cols holds", listOf("A", "B", "C", "D"), names(columns("""{"max_cols": 4}""", "ABCD", 1280, "horizontal")))
        assertEquals(listOf("AD", "B", "C"), names(columns("""{"max_cols": 0}""", "ABCD", 1280, "horizontal")))
    }

    @Test
    fun zerosAreTheDefaults() {
        assertEquals(listOf("A", "B", "C", "D"), names(columns("""{"max_cols": 0}""", "ABCD", 1280, "horizontal")))
        // Three units a card: the second goes under the first while its column is under five.
        for (layout in listOf("""{"width": 200}""", """{"width": 200, "min_height": 0}""")) assertEquals(layout, listOf("AB", "C"), names(columns(layout, "ABC", 480)))
        assertEquals(listOf("A", "B"), names(columns("""{"width": 200, "min_height": 1}""", "AB", 480)))
    }

    @Test
    fun asManyColumnsAsMaxColsSays() {
        assertEquals(20, columns("""{"width": 50, "max_cols": 20}""", "ABCDEFGHIJKLMNOPQRSTUVWX", 1280, "horizontal").tracks.size)
    }

    @Test
    fun aScreenNoWiderThanAColumnHasNoMarginsAtItsSides() {
        // `margin: 0 4px` round the columns, and a card's own 4 px at each side only on a screen over 500 px.
        assertEquals(listOf(4 to 476), columns("{}", "A", 480).edges())
        assertEquals(listOf(4 to 496), columns("{}", "A", 500).edges())
        assertEquals(listOf(8 to 493), columns("{}", "A", 501).edges())
        // Two columns: the first keeps its right margin, the last its left one.
        val two = """{"width": 200, "max_width": 500}"""
        assertEquals(listOf(4 to 236, 244 to 476), columns(two, "AB", 480, "horizontal").edges())
        // `max_width` defaults to one and a half widths: 300 here, under the screen's 480.
        assertEquals(listOf(8 to 236, 244 to 472), columns("""{"width": 200}""", "AB", 480, "horizontal").edges())
    }

    /** A layout-card without a `layout_type`, [width] px wide on a screen [screen] px wide. */
    private fun masonry(titles: String, screen: Int, width: Int = screen, extra: String = ""): MasonryLayoutCard {
        val cards = titles.map { """{"type": "entities", "title": "$it", "entities": ["light.a"]}""" }
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "custom:layout-card", $extra "cards": $cards}"""))
        return MasonryLayoutCard(ctx, config, { Block(ctx.context, it.title) }, screenDp = screen).also { layOut(it, width) }
    }

    /** Each card's name, left, right and top in [view]. */
    private fun placed(view: View, x: Int = 0, y: Int = 0): List<String> = when (view) {
        is Block -> listOf("${view.title} $x-${x + view.width} $y")
        is ViewGroup -> (0 until view.childCount).flatMap { i -> view.getChildAt(i).let { placed(it, x + it.left, y + it.top) } }
        else -> emptyList()
    }

    @Test
    @Config(qualifiers = "w960dp-h1280dp-mdpi")
    fun omittedAndNullLayoutTypesKeepOctobersColumnsInsideTheCard() {
        val cards = "ABC".map { """{"type":"entities","title":"$it","entities":["light.a"]}""" }
        for (version in listOf("2026.10.0", "2026.11.0", "2026.12.0")) {
            val page = VitroView(ctx.context, ctx.store, 0)
            val session = page.useTestSession(haConfig = { JSONObject().put("version", version) })
            val parent = testContext(ctx.context, ctx.store, session = session)
            for (field in listOf("", """"layout_type":null,""")) {
                val config = LovelaceParser.parseCard(JSONObject("""{"type":"custom:layout-card",$field"cards":$cards}"""))
                val host = page.buildCard(config, parent, fillViewport = false) as ViewGroup
                layOut(host, 460)
                val card = host.getChildAt(0) as MasonryLayoutCard
                val row = card.getChildAt(0) as ViewGroup
                val columns = (0 until row.childCount).map { i ->
                    val column = row.getChildAt(i) as ViewGroup
                    column.left to column.childCount
                }
                assertEquals("$version $field", listOf(4 to 2, 230 to 1), columns)
            }
        }
    }

    @Test
    fun withoutALayoutTypeTheCardsAreInHasMasonryColumns() {
        // Three columns' worth of screen, whatever the card's own width. A card weighs three units: the second goes under
        // the first, whose column is under five, and the third column stays empty and goes.
        assertEquals(listOf("A 8-226 8", "B 8-226 56", "C 234-452 8"), placed(masonry("ABC", 960, 460)))
        assertEquals("the layout is nobody's to read", listOf("A 8-226 8", "B 8-226 56", "C 234-452 8"),
            placed(masonry("ABC", 960, 460, """"layout": {"max_cols": 1, "width": 1000}, "column_width": "10%",""")))
        // A column is 500 px wide at most, centered; 600 on a screen under 600.
        assertEquals(listOf("A 394-886 8"), placed(masonry("A", 1280)))
        assertEquals(listOf("A 8-552 8"), placed(masonry("A", 560)))
        // The sides keep their margins on a narrow screen: `.column > *:not([hidden])` beats the media query's `.column > *`.
        assertEquals(listOf("A 8-472 8", "B 8-472 56"), placed(masonry("AB", 480)))
        assertEquals(emptyList<String>(), placed(masonry("", 480)))
    }

    @Test
    fun anOpenSidebarTakesAColumnFromHasMasonry() {
        val view = masonry("ABCDE", 900)
        assertEquals(listOf("A", "B", "C", "D", "E"), placed(view).map { it.substringBefore(' ') })
        fun columns() = placed(view).map { it.split(' ')[1] }.distinct().size
        assertEquals(3, columns())
        sidebarOpen = true
        layOut(view, 836)
        assertEquals(2, columns())
    }

    @Test
    fun aGridGapOfTwoValuesIsTheRowsThenTheColumns() {
        fun grid(gap: String): List<List<Int>> {
            val tile = """{"type": "tile", "entity": "light.a"}"""
            val config = LovelaceParser.parseCard(JSONObject("""{"type": "custom:layout-card", "layout_type": "custom:grid-layout",
                "layout": {"grid-template-columns": "1fr 1fr", "grid-gap": "$gap"}, "cards": [$tile, $tile, $tile]}"""))
            val view = LayoutCardView(ctx, config, { Block(ctx.context, null) }, widthDp = 512).also { layOut(it, 512) }
            // Each card's left, right and top.
            return listOf(0 to 0, 0 to 1, 1 to 0).map { (row, i) ->
                val r = view.tracks[row]
                val c = r.getChildAt(i)
                listOf(r.left + c.left, r.left + c.right, r.top + c.top)
            }
        }
        // 504 px less the gap in two tracks, each card in 4 4 8 inside its own; the second row under 40 + 8 + the gap + 4.
        assertEquals(listOf(listOf(8, 242, 8), listOf(270, 504, 8), listOf(8, 242, 70)), grid("10px 20px"))
        assertEquals(listOf(listOf(8, 247, 8), listOf(265, 504, 8), listOf(8, 247, 70)), grid("10px"))
        assertEquals(listOf(listOf(8, 242, 8), listOf(270, 504, 8), listOf(8, 242, 60)), grid("0 20px"))
        assertEquals(listOf(listOf(8, 252, 8), listOf(260, 504, 8), listOf(8, 252, 70)), grid("10px 0"))
    }

    /** The masonry asks each card its size: auto-entities answers with the rows it has now. */
    @Test
    fun autoEntitiesWeighsWhatItShows() {
        for (i in 1..8) ctx.store.putLocal(EntityState("light.l$i", "on", emptyMap()))
        val auto = """{"type": "custom:auto-entities", "card": {"type": "entities"}, "filter": {"include": [{"domain": "light"}]}}"""
        val plain = listOf("B", "C", "D").map { """{"type": "entities", "title": "$it", "entities": ["light.a"]}""" }
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "custom:layout-card", "layout_type": "custom:masonry-layout", "layout": {"width": 200}, "cards": [$auto, ${plain.joinToString()}]}"""))
        val view = LayoutCardView(ctx, config, { Block(ctx.context, if (it.type == "custom:auto-entities") "A" else it.title) }, widthDp = 480).also { layOut(it, 480) }
        assertEquals("eight rows fill the first column", listOf("A", "BCD"), names(view))
    }
}
