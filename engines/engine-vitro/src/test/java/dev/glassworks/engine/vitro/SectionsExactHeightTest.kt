/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.ContainedCard
import dev.glassworks.engine.vitro.ui.VitroView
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

/**
 * A sections view's sections where GeckoView puts them when a card in them is a fraction of a px tall (#3005): a
 * heading's title line is 25.6 CSS px, 38.4 device px at 1.5x, which Vitro's view can only be as 38. GeckoView keeps
 * the 38.4 and draws each later edge at its exact position rounded, so the sections under three headings, 24 CSS px
 * apart, start at 74.4, 148.8 and 223.2 px: 74, 149 and 223. Adding whole-px heights put them at 74, 148 and 222, a
 * device px high from the third on and more down a long column (2 CSS px on #2998's device run, batch b404).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h1600dp-port-hdpi")
class SectionsExactHeightTest {
    private fun tops(sections: String): List<Int> = headingTops("""{"type":"sections","max_columns":1,"sections":[$sections]}""")

    /** The view's headings' tops, device px from the first one's, for one [view] config. */
    private fun headingTops(view: String, store: EntityStore = EntityStore()): List<Int> = cardTops(view, store) { it is HeadingCardView }

    /** The height of [view]'s card that reports no exact height ([UNREPORTED]), device px, as laid out. */
    private fun unreportedHeight(view: String): Int = laidOut(view, lights) { vitro ->
        val card = ParityViews.all(vitro).first { it is dev.glassworks.engine.vitro.cards.EntitiesCardView }
        assertTrue("it reports none", (card as dev.glassworks.engine.vitro.ui.ExactHeight).exactHeightPx.isNaN())
        card.height
    }

    /** The tops of the view's cards [pick] chooses, device px from the first one's. */
    private fun cardTops(view: String, store: EntityStore, w: Int = 720, pick: (android.view.View) -> Boolean): List<Int> = laidOut(view, store, w) { vitro ->
        val at = IntArray(2)
        ParityViews.all(vitro).filter(pick).map { it.getLocationInWindow(at); at[1] }.toList().let { ys -> ys.map { it - ys.first() } }
    }

    /** What [read] finds in one [view] config, measured and laid out three times [w] px wide. */
    private fun <T> laidOut(view: String, store: EntityStore, w: Int = 720, read: (VitroView) -> T): T {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val vitro = VitroView(controller.get(), store, 0xFF000000.toInt()).apply {
                useTestSession()
                holdFirstBuildForStatesMs = 0
            }
            controller.get().setContentView(vitro)
            vitro.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$view]}""")), null)
            val h = 2400
            repeat(3) {
                ShadowLooper.idleMainLooper()
                vitro.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                vitro.layout(0, 0, w, h)
            }
            return read(vitro)
        }
    }

    private fun heading(text: String) = """{"type":"grid","cards":[{"type":"heading","heading":"$text"}]}"""

    @Test fun sectionsUnderTitleHeadingsStartWhereGeckoViewRoundsTheirExactTops() {
        // Each section is the heading's 38.4 px and the view's 24 CSS px row gap (36 px): 74.4 px a section.
        assertEquals(listOf(0, 74, 149, 223), tops(listOf("A", "B", "C", "D").joinToString(",") { heading(it) }))
    }

    @Test fun aSectionAtAFractionalTopRoundsItsOwnRowsFromIt() {
        // The second section starts at 74.4 px, drawn at 74. Its headings are 50.4 px apart (38.4 and its grid's 8 CSS px
        // gap): 124.8 and 175.2 from the top, drawn at 125 and 175. Rounding them from the section's drawn top gave 124.
        val nested = """{"type":"grid","cards":[{"type":"heading","heading":"B"},{"type":"heading","heading":"C"},{"type":"heading","heading":"D"}]}"""
        assertEquals(listOf(0, 74, 125, 175), tops(heading("A") + "," + nested))
    }

    @Test fun aMediaPlayerAboveAHeadingIsItsExactHeightTall() {
        // home-media-players-floors' players (#3007 after table): HA's paused Radio is 160.067 CSS px tall, 240.1 device
        // px, its off TV 57.5, 86.25. Vitro used to round those views up to 241 and 87 (#2203). The
        // heading in the next section, 24 CSS px (36 px) down, starts at 276.1 and 122.25 from the player's top: 276
        // and 122 (241 and 87 gave 277 and 123).
        val store = EntityStore().apply {
            putLocal(dev.glassworks.engine.vitro.data.EntityState("media_player.radio", "paused", mapOf(
                "friendly_name" to "Radio", "device_class" to "speaker", "supported_features" to 16389,
                "media_title" to "Evening Tide", "media_artist" to "The Trio", "media_content_type" to "music", "volume_level" to 0.4)))
            putLocal(dev.glassworks.engine.vitro.data.EntityState("media_player.tv", "off", mapOf(
                "friendly_name" to "TV", "device_class" to "speaker", "supported_features" to 0)))
        }
        fun under(player: String): Int {
            val view = """{"type":"sections","max_columns":1,"sections":[{"type":"grid","cards":[{"type":"media-control","entity":"$player"}]},${heading("B")}]}"""
            return cardTops(view, store) { it is HeadingCardView || it is dev.glassworks.engine.vitro.cards.MediaControlCardView }.last()
        }
        assertEquals(276, under("media_player.radio"))
        assertEquals(122, under("media_player.tv"))
    }

    @Test fun aSectionThatReportsNoExactHeightEndsTheExactSections() {
        // Three heading sections (0, 74.4, 148.8: 0, 74, 149), then the section of a card that reports no exact height
        // (an entities card with a footer, #3305): from it down the sections are main's whole px (222, then 222 + its
        // height + 36 for the heading under it), not 223.2 and the rest (#3007).
        val entities = """{"type":"grid","cards":[$UNREPORTED]}"""
        val view = """{"type":"sections","max_columns":1,"sections":[${heading("A")},${heading("B")},${heading("C")},$entities,${heading("D")}]}"""
        assertEquals(listOf(0, 74, 149, 222 + unreportedHeight(view) + 36), headingTops(view, lights))
    }

    @Test fun aSectionOfFixedRowTilesKeepsTheSectionsExact() {
        // A tile in a sections grid is its fixed row, 56 CSS px (84 px): whole and known, so its section is too (#2475).
        // It starts at 223.2 (223), and the heading under it at 223.2 + 84 + 36 = 343.2: 343, where main had 342.
        val tile = """{"type":"grid","cards":[{"type":"tile","entity":"light.hall"}]}"""
        val view = """{"type":"sections","max_columns":1,"sections":[${heading("A")},${heading("B")},${heading("C")},$tile,${heading("D")}]}"""
        assertEquals(listOf(0, 74, 149, 343), headingTops(view, lights))
    }

    @Test fun aFractionOfARowsFixedSlotKeepsTheSectionsExact() {
        // #3324: a Bubble Card with `grid_options: {rows: 1.3}` is a fixed slot of 75.2 CSS px, 112.8 device px. Its
        // section starts at 74.4, and the heading under it at 74.4 + 112.8 + 36 = 223.2: 223, where the slot's px,
        // truncated to 112, put it at 222.
        val bubble = """{"type":"grid","cards":[{"type":"custom:bubble-card","card_type":"button","entity":"light.hall","grid_options":{"rows":1.3}}]}"""
        assertEquals(listOf(0, 223), headingTops(sections(heading("A"), bubble, heading("B")), lights))
    }

    @Test fun anIslandsFractionOfARowAnswerKeepsItsExactHeight() {
        // #3408 review: an island's card answers getGridOptions, and Bubble Card's answers are fractions of a row (a
        // separator's 0.8, a horizontal buttons stack's 1.3): 43.2 and 75.2 CSS px, 64.8 and 112.8 device px. The slot
        // keeps that exact height, not only its truncated px, and the same answer again keeps the slot as it is.
        val view = sections("""{"type":"grid","cards":[{"type":"custom:acme-card"}]}""", heading("B"))
        laidOut(view, lights) { vitro ->
            val island = ParityViews.all(vitro).filterIsInstance<dev.glassworks.engine.vitro.cards.WebIslandCardView>().single()
            fun slot(): dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams {
                var v: android.view.View = island
                while (v.parent !is dev.glassworks.engine.vitro.ui.HaGridLayout) v = v.parent as android.view.View
                return v.layoutParams as dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams
            }
            island.onGridOptions!!(JSONObject().put("rows", 0.8))
            assertEquals(64, slot().fixedHeight)
            assertEquals(64.8f, slot().fixedExact, 1e-3f)
            island.onGridOptions!!(JSONObject().put("rows", 1.3))
            assertEquals(112, slot().fixedHeight)
            assertEquals(112.8f, slot().fixedExact, 1e-3f)
            val same = slot()
            island.onGridOptions!!(JSONObject().put("rows", 1.3))
            assertTrue("the same answer keeps the slot", same === slot())
        }
    }

    @Test fun aSectionWithOneRowThatReportsNothingReportsNothing() {
        // A tile's fixed row over the row of a card that reports no exact height: the section reports none either, so
        // from it down the sections are main's whole px. It starts at 222, its rows 84 + 12 + that card, and the heading
        // under it 36 px lower, not at 223.2 and the rest.
        val mixed = """{"type":"grid","cards":[{"type":"tile","entity":"light.hall"},$UNREPORTED]}"""
        val view = sections(heading("A"), heading("B"), heading("C"), mixed, heading("D"))
        assertEquals(listOf(0, 74, 149, 222 + 84 + 12 + unreportedHeight(view) + 36), headingTops(view, lights))
    }

    private val lights get() = EntityStore().apply {
        for (id in listOf("light.hall", "light.desk")) {
            putLocal(dev.glassworks.engine.vitro.data.EntityState(id, "on", mapOf("friendly_name" to id.substringAfter('.'))))
        }
    }

    private fun stack(vararg cards: String, title: String? = null) =
        """{"type":"grid","cards":[{"type":"vertical-stack",${title?.let { "\"title\":\"$it\"," } ?: ""}"cards":[${cards.joinToString(",")}]}]}"""

    private fun headingCard(text: String) = """{"type":"heading","heading":"$text"}"""

    private fun sections(vararg sections: String) = """{"type":"sections","max_columns":1,"sections":[${sections.joinToString(",")}]}"""

    @Test fun aVerticalStackOfHeadingsIsItsExactHeightTall() {
        // vertical-stack (#2475): two headings (38.4 px) 8 CSS px (12 px) apart, 88.8 px. The section under it starts
        // 36 px lower, at 124.8: 125, where whole px put it at 124.
        assertEquals(listOf(0, 50, 125), headingTops(sections(stack(headingCard("A"), headingCard("B")), heading("C"))))
    }

    @Test fun aStackTitleIsItsExactLineBox() {
        // vertical-stack-title (#2475): the title's 28.8 CSS px line and its 24 and 16 px paddings are 103.2 px, so the
        // heading under it starts at 103.2 (103), and the next section at 103.2 + 38.4 + 36 = 177.6 (178): 75 apart.
        // Whole px put them 74 apart.
        assertEquals(listOf(0, 75), headingTops(sections(stack(headingCard("A"), title = "Kitchen"), heading("B"))))
    }

    @Test fun tilesInAStackAreTheirWholeHeight() {
        // A tile at its own height in a stack is 56 CSS px, whole, so a stack of a heading and a tile is still exact
        // (#2475): 38.4 + 12 + the tile, then 36 px to the next section. Two of them put the heading under them at
        // 172.8 + 2 tiles: one px lower than whole px did.
        val tile = """{"type":"tile","entity":"light.hall"}"""
        val tops = headingTops(sections(stack(headingCard("A"), tile), stack(headingCard("B"), tile), heading("C")), lights)
        assertEquals(listOf(0, 86 + TILE_PX, 173 + 2 * TILE_PX), tops)
    }

    @Test fun aVerticalTileInAStackIsItsExactHeight() {
        // tile-vertical-in-stack (#2475 device run): HA's vertical tile is 153.2 px tall in a stack (its 22.4 and 14.4
        // CSS px lines), where Vitro's view rounds each line up and is 154. The section under it starts 36 px lower,
        // at 189.2: 189, not 190.
        val vertical = """{"type":"tile","entity":"light.hall","vertical":true}"""
        val tops = cardTops(sections(stack(vertical), heading("B")), lights) { it is HeadingCardView || it is dev.glassworks.engine.vitro.cards.TileCardView }
        assertEquals(listOf(0, 189), tops)
    }

    @Test fun aVerticalStackInCardIsItsExactHeight() {
        // vertical-stack-in-card (#2475): its title is a 28.8 CSS px line under 20 and over 24 px of padding, 109.2 px,
        // inside the card's whole-px border. The heading in it starts at the border + 109.2, the next section 38.4 + the
        // bottom border + 36 px later: 0.4 + 38.4 past whole px, so a px lower than whole px put it.
        val card = """{"type":"grid","cards":[{"type":"custom:vertical-stack-in-card","title":"Lights","cards":[${headingCard("A")}]}]}"""
        assertEquals(listOf(0, 38 + BORDER_PX + 36 + 1), headingTops(sections(card, heading("B"))))
    }

    @Test fun aStackAtAFractionalTopRoundsItsCardsFromIt() {
        // Under a heading's section, a stack starts at 74.4 (drawn at 74). Its second heading is 50.4 px into it, at
        // 124.8: 125. Rounding from the stack's drawn top gave 124.
        assertEquals(listOf(0, 74, 125), headingTops(sections(heading("A"), stack(headingCard("B"), headingCard("C")))))
    }

    @Test fun aStackInAStackRoundsFromItsOwnExactTop() {
        // Under a heading's section, a stack at 74.4 holds a heading, then a titled stack 50.4 px down: at 124.8, a
        // fraction of -0.2. Its title's 103.2 px put its tile at 228 exactly. Rounded from the outer stack's 0.4, the
        // tile was a px low, at 229.
        val inner = """{"type":"vertical-stack","title":"Kitchen","cards":[{"type":"tile","entity":"light.hall"}]}"""
        val tops = cardTops(sections(heading("A"), stack(headingCard("B"), inner)), lights) {
            it is HeadingCardView || it is dev.glassworks.engine.vitro.cards.TileCardView
        }
        assertEquals(listOf(0, 74, 228), tops)
    }

    @Test fun aTitledStackAtAFractionalTopIsAsTallAsGeckoViewDrawsIt() {
        // Under a heading's section, a stack starts at 74.4: its title's 103.2 px and a tile end at 177.6 + the tile, a
        // px lower than whole px drawn from 74. The stack grows by that px, so it's as tall as its row and keeps its exact
        // height: the next section starts 36 px under it, at 213.6 + the tile, where whole px put it at 213.
        val view = sections(heading("A"), stack("""{"type":"tile","entity":"light.hall"}""", title = "Kitchen"), heading("C"))
        assertEquals(listOf(0, 214 + TILE_PX), headingTops(view, lights))
        assertEquals(104 + TILE_PX, stackHeight(view, lights) { it is dev.glassworks.engine.vitro.cards.TileCardView })
    }

    /** The height of the stack around the first card [inStack] picks: in the stack's own [ContainedCard], past the card's. */
    private fun stackHeight(view: String, store: EntityStore, inStack: (android.view.View) -> Boolean): Int = laidOut(view, store) { vitro ->
        var v = (ParityViews.all(vitro).first(inStack).parent as android.view.View)
        while (v !is ContainedCard || v.getChildAt(0) is HeadingCardView) v = v.parent as android.view.View
        v.getChildAt(0).height
    }

    @Test fun aStackInAStackAtAFractionalTopHoldsItsLastCard() {
        // A titled stack in a stack, under a heading's section: it starts at 74.4, and its title's 103.2 px put its cards
        // at 177.6, drawn a px under its title's whole 103. It grows by that px from its own top's fraction, so its cards
        // end inside it, not a px past its bottom.
        val inner = """{"type":"vertical-stack","title":"Kitchen","cards":[{"type":"tile","entity":"light.hall"}]}"""
        val (cardsBottom, height) = laidOut(sections(heading("A"), stack(inner)), lights) { vitro ->
            val cards = ParityViews.all(vitro).first { it is dev.glassworks.engine.vitro.cards.TileCardView }.parent as android.view.View
            cards.bottom to (cards.parent as android.view.View).height
        }
        assertEquals(104 + TILE_PX, cardsBottom)
        assertEquals(cardsBottom, height)
    }

    @Test fun aTitledStackStretchedToItsRowKeepsItsExactHeight() {
        // A section of two stacks side by side: a titled stack over a tile (103.2 + the tile) and four headings (189.6). The
        // row is 189.6, so the titled stack is stretched to it, and keeps its exact height. The section under them starts
        // 36 px lower, at 225.6: 226, where main's whole px put it at 224.
        val titled = """{"type":"vertical-stack","title":"Kitchen","grid_options":{"columns":6},"cards":[{"type":"tile","entity":"light.hall"}]}"""
        val headings = """{"type":"vertical-stack","grid_options":{"columns":6},"cards":[${listOf("A", "B", "C", "D").joinToString(",") { headingCard(it) }}]}"""
        val view = sections("""{"type":"grid","cards":[$titled,$headings]}""", heading("E"))
        assertEquals(listOf(0, 50, 101, 151, 226), headingTops(view, lights))
    }

    @Test fun aStackWithACardThatReportsNothingReportsNothing() {
        // Two stacks of a heading over a card that reports no exact height: neither stack reports one, so the sections
        // are main's whole px. Each is 38 + 12 + that card, then 36 px to the next section.
        val view = sections(stack(headingCard("A"), UNREPORTED), stack(headingCard("B"), UNREPORTED), heading("C"))
        val each = 38 + 12 + unreportedHeight(view) + 36
        val tops = headingTops(view, lights)
        assertEquals(listOf(0, each, 2 * each), tops)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE) // the icon's line needs the font's own metrics
    @Test fun whatIsUnderHasErrorCardInAStackKeepsItsFraction() {
        // #3496: the heading's section is 38.4 px and 36 of gap, then the error card, its icon a 24.17 CSS px line between
        // two 16 px paddings: 84.25 px. The heading under both is at 194.65 px, 195. HA draws a warning as the same card.
        val tops = listOf("""{"type":"tile"}""", """{"type":"gauge","entity":"sensor.gone"}""", """{"type":"plant-status","entity":"plant.gone"}""", """{"type":"light","entity":"light.gone"}""")
            .associateWith { card -> headingTops(sections(heading("A"), stack(card), heading("B")), EntityStore().apply { markSnapshot(emptySet()) }) }
        assertEquals(tops.mapValues { listOf(0, 195) }, tops)
    }

    @Test fun whatIsUnderAnEmptyLayoutCardKeepsItsFraction() {
        // 12 px of its own paddings under a heading's 74.4: the headings under it are at 122.4, 196.8, 271.2 and 345.6 px.
        val empty = """{"type":"grid","cards":[{"type":"custom:layout-card","layout_type":"custom:grid-layout"}]}"""
        assertEquals(listOf(0, 122, 197, 271, 346), tops((listOf(heading("A"), empty) + listOf("B", "C", "D", "E").map { heading(it) }).joinToString(",")))
    }

    @Test fun aMasonryVerticalStackOfHeadingsIsItsExactHeight() {
        // In a masonry column: the stack's 88.8 px and the 8 CSS px (12 px) between cards put the heading under it at
        // 100.8: 101, where whole px put it at 100.
        val view = """{"type":"masonry","cards":[{"type":"vertical-stack","cards":[${headingCard("A")},${headingCard("B")}]},${headingCard("C")}]}"""
        assertEquals(listOf(0, 50, 101), headingTops(view))
        // 88.8 px drawn from 0: the stack grows from 88 to 89, so the heading in it isn't past its bottom.
        assertEquals(89, stackHeight(view, EntityStore()) { it is HeadingCardView })
    }

    private companion object {
        /** A tile at its own height in a stack, device px: main's whole px. */
        const val TILE_PX = 83

        /** A card that reports no exact height: an entities card with a footer, whose height isn't modelled (#3305). */
        const val UNREPORTED = """{"type":"entities","entities":["light.hall"],"footer":{"type":"buttons","entities":["light.hall"]}}"""

        /** A card's border at the bottom, device px. */
        const val BORDER_PX = 1
    }

    @Test fun oneHeadingAboveASectionRoundsToWhereItWas() {
        // 74.4 rounds to 74: the one heading above a card moves nothing, so this is the whole-px control.
        assertEquals(listOf(0, 74), tops(listOf("A", "B").joinToString(",") { heading(it) }))
    }

    @Test
    @Config(qualifiers = "w480dp-h1600dp-port-420dpi")
    fun atTwoAndFiveEighthsTheFractionIsAFifthOfAPx() {
        // 2.625x: the heading 67.2 px, the gap 63, 130.2 a section: 130.2, 260.4 and 390.6 round to 130, 260 and 391.
        assertEquals(listOf(0, 130, 260, 391), tops(listOf("A", "B", "C", "D").joinToString(",") { heading(it) }))
    }

    @Test fun aMasonryColumnOfHeadingsStacksTheirExactHeights() {
        // The masonry view's cards are 4 px above and 8 below (`--masonry-view-card-margin`), margins that collapse to 8
        // between cards: 25.6 + 8 = 33.6 CSS px a heading, 50.4 device px, so 50.4, 100.8 and 151.2 round to 50, 101
        // and 151 (whole px gave 100 and 150).
        val cards = listOf("A", "B", "C", "D").joinToString(",") { """{"type":"heading","heading":"$it"}""" }
        assertEquals(listOf(0, 50, 101, 151), headingTops("""{"type":"masonry","cards":[$cards]}"""))
    }

    @Test
    @Config(qualifiers = "w960dp-h1600dp-land-hdpi")
    fun aSidebarSectionAtAFractionalTopRoundsItsOwnRowsFromIt() {
        // The sidebar column (#3009) as the sections grid above: its second section starts at 74.4 px, drawn at 74, and
        // its headings 50.4 px apart round from that 74.4 to 125 and 175. Given no fraction, they rounded from 74: 124.
        val nested = """{"type":"grid","cards":[{"type":"heading","heading":"B"},{"type":"heading","heading":"C"},{"type":"heading","heading":"D"}]}"""
        val view = """{"type":"sections","max_columns":2,"sections":[${heading("M")}],"sidebar":{"sections":[${heading("A")},$nested]}}"""
        val at = IntArray(2)
        val w = 1440
        val tops = cardTops(view, EntityStore(), w) { v -> v is HeadingCardView && v.getLocationInWindow(at).let { at[0] > w / 2 } }
        assertEquals(listOf(0, 74, 125, 175), tops)
    }

    @Test fun sectionsUnderSubtitleHeadingsStayWhole() {
        // A subtitle heading is the card's 24 CSS px minimum, 36 px: whole, so nothing to round.
        val subtitle = { t: String -> """{"type":"grid","cards":[{"type":"heading","heading":"$t","heading_style":"subtitle"}]}""" }
        assertEquals(listOf(0, 72, 144, 216), tops(listOf("A", "B", "C", "D").joinToString(",") { subtitle(it) }))
    }
}
