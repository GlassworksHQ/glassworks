/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.content.res.Configuration
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.layoutCardConfig
import dev.glassworks.engine.vitro.cards.MasonryLayoutCard
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.SidebarNow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Which cards layout-card 2.4.7 shows: `_shouldShow` in base-layout.ts, grid.ts and base-column-layout.ts, never a
 * card's own `visibility` (#3727), and `layout || layout_options` (#3728). On a screen 960 px wide.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h600dp-mdpi")
class LayoutCardShownTest {
    private var dock = "docked"
    private val ctx by lazy {
        val page = testContext(RuntimeEnvironment.getApplication())
        VitroCardContext(page.session, page.scope.copy(sidebar = SidebarNow(dock = { dock })))
    }

    private class Block(context: android.content.Context) : View(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), 40)
    }

    private val built = ArrayList<CardConfig>()

    private fun config(options: String, cards: List<String>) =
        layoutCardConfig(LovelaceParser.parseCard(JSONObject("""{"type": "custom:layout-card"$options, "cards": [${cards.joinToString()}]}""")))

    /** The titles of the cards a layout-card of [type] draws. */
    private fun shown(type: String, vararg cards: String) = shown(type, cards.toList())

    private fun shown(type: String, cards: List<String>): String {
        built.clear()
        val view = LayoutCardView(ctx, config(""", "layout_type": "$type"""", cards), { c -> built += c; Block(ctx.context) }, widthDp = 960)
        view.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        assertEquals("every card built is placed", built.size, view.tracks.sumOf { t -> (0 until t.childCount).count { t.getChildAt(it) is Block } })
        return built.joinToString("") { it.title.orEmpty() }
    }

    private fun card(title: String, show: String) = """{"type": "entities", "title": "$title", "entities": [], "view_layout": {"show": $show}}"""

    @Test fun eachCardsShowIsRead() {
        for (type in listOf("grid", "masonry", "horizontal", "vertical")) {
            assertEquals(type, "ACD", shown(type, card("A", "\"always\""), card("B", "\"never\""), card("C", "null"), card("D", "{}")))
            val beside = listOf(card("S", """{"sidebar": "shown"}"""), card("H", """{"sidebar": "hidden"}"""))
            for ((state, cards) in listOf("docked" to "S", "auto" to "H", "always_hidden" to "SH")) {
                dock = state
                assertEquals("$type, $state", cards, shown(type, beside))
            }
            dock = "docked"
            assertEquals(type, "BC", shown(type,
                card("A", """{"mediaquery": "(max-width: 600px)"}"""), card("B", """{"mediaquery": "(min-width: 600px) and (max-width: 1200px)"}"""),
                card("C", """{"mediaquery": "screen and (min-width: 960px)"}"""), card("D", """{"sidebar": "hidden", "mediaquery": "(min-width: 1px)"}""")))
        }
    }

    /** A turned tablet or a split screen (`_placeCards`, `_makeLayout`): the cards follow, and one that stays is still the view it was. */
    @Test fun theCardsFollowTheWindowAndTheColumnsTheSidebar() {
        for (type in listOf("grid", "masonry")) {
            dock = "docked"
            val made = LinkedHashMap<String, View>()
            val cards = listOf(card("A", "\"always\""), card("W", """{"mediaquery": "(min-width: 800px)"}"""), card("N", """{"mediaquery": "(max-width: 799px)"}"""),
                card("S", """{"sidebar": "shown"}"""))
            val view = LayoutCardView(ctx, config(""", "layout_type": "$type"""", cards), { c -> Block(ctx.context).also { val old = made.put(c.title!!, it); if (c.title == "A") assertNull("$type: it never left", old) } }, widthDp = 960)
            fun now(width: Int = 960): String {
                view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                shadowOf(Looper.getMainLooper()).idle()
                view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                val placed = view.tracks.flatMap { t -> List(t.childCount) { t.getChildAt(it) } }
                return made.filterValues { it in placed }.keys.joinToString("")
            }
            fun turn(width: Int) {
                val c = Configuration(ctx.context.resources.configuration).apply { screenWidthDp = width }
                ctx.context.resources.updateConfiguration(c, ctx.context.resources.displayMetrics)
                view.dispatchConfigurationChanged(c)
            }
            assertEquals(type, "AWS", now())
            turn(600)
            assertEquals("$type, turned", "ASN", now())
            turn(960)
            assertEquals("$type, turned back", "AWS", now())
            dock = "auto"
            assertEquals("$type, the sidebar's rail", if (type == "grid") "AWS" else "AW", now(width = 900))
        }
    }

    @Test fun aCardsVisibilityIsNotRead() {
        val hidden = """{"type": "entities", "title": "V", "entities": [], "visibility": [{"condition": "screen", "media_query": "(max-width: 1px)"}]}"""
        for (type in listOf("grid", "masonry")) {
            assertEquals(type, "V", shown(type, hidden))
            assertTrue("$type: nothing hides it later", built.single().visibility.isEmpty())
        }
        built.clear()
        MasonryLayoutCard(ctx, config("", listOf(hidden)), { c -> built += c; Block(ctx.context) })
        assertTrue("without a layout_type", built.single().visibility.isEmpty())
        // A conditional card's conditions are its own.
        val conditional = """{"type": "conditional", "conditions": [{"condition": "state", "entity": "light.a", "state": "on"}], "card": {"type": "tile", "entity": "light.a"}}"""
        shown("grid", conditional)
        assertEquals(1, built.single().conditionalConditions().size)
    }

    @Test fun layoutOptionsAreTheLayoutWithoutOne() {
        val cards = List(2) { """{"type": "entities", "entities": []}""" }
        fun columns(options: String): Int {
            val view = LayoutCardView(ctx, config(""", "layout_type": "grid"$options""", cards), { Block(ctx.context) }, widthDp = 960)
            return (0 until view.tracks.first().childCount).count { view.tracks.first().getChildAt(it) is Block }
        }
        val two = """{"grid-template-columns": "1fr 1fr"}"""
        assertEquals(1, columns(""))
        assertEquals(2, columns(""", "layout_options": $two"""))
        assertEquals("a blank layout", 2, columns(""", "layout": null, "layout_options": $two"""))
        assertEquals("an empty layout is one", 1, columns(""", "layout": {}, "layout_options": $two"""))
        assertEquals("the layout first", 2, columns(""", "layout": $two, "layout_options": {"grid-template-columns": "1fr"}"""))
    }
}
