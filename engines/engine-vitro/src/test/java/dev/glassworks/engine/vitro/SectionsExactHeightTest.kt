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
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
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

    /** The tops of the view's cards [pick] chooses, device px from the first one's. */
    private fun cardTops(view: String, store: EntityStore, w: Int = 720, pick: (android.view.View) -> Boolean): List<Int> {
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
            val at = IntArray(2)
            return ParityViews.all(vitro).filter(pick).map { it.getLocationInWindow(at); at[1] }.toList().let { ys -> ys.map { it - ys.first() } }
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
        // px, its off TV 57.5, 86.25. Vitro's views are 241 and 87 (the name row whole, the title block whole). The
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
        // Three heading sections (0, 74.4, 148.8: 0, 74, 149), then a tile's section, which reports no exact height: from
        // it down the sections are main's whole px (222, then 342 for the heading under it), not 223.2 and 343.2 (#3007).
        val store = EntityStore().apply {
            putLocal(dev.glassworks.engine.vitro.data.EntityState("light.hall", "on", mapOf("friendly_name" to "Hall")))
        }
        val tile = """{"type":"grid","cards":[{"type":"tile","entity":"light.hall"}]}"""
        val view = """{"type":"sections","max_columns":1,"sections":[${heading("A")},${heading("B")},${heading("C")},$tile,${heading("D")}]}"""
        assertEquals(listOf(0, 74, 149, 342), headingTops(view, store))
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
