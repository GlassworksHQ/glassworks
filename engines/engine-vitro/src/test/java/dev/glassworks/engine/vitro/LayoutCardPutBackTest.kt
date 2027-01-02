/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.cards.layoutCardConfig
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.SidebarNow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.junit.Rule

/** Whole cards in layout-card's columns: put back as they were, and one right under the other. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [23, 34], application = Application::class, qualifiers = "w960dp-h600dp-mdpi")
class LayoutCardPutBackTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply {
        putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Attic", "supported_color_modes" to listOf("onoff"))))
        putLocal(EntityState("climate.hall", "heat", mapOf("friendly_name" to "Hall", "temperature" to 20, "current_temperature" to 19, "min_temp" to 7, "max_temp" to 30, "hvac_modes" to listOf("heat", "off"))))
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** A title's long word runs past a narrow card, and a chip's second line past the chip: so they do once another card came or went (#4093). Text has its real width from Android 7 on here. */
    @Config(sdk = [34])
    @Test fun whatRunsPastACardStillDoesOnceTheCardIsPutBack() {
        var dock = "docked"
        val page = testContext(activity, store)
        val ctx = VitroCardContext(page.session, page.scope.copy(sidebar = SidebarNow(dock = { dock })))
        val cards = listOf(
            """{"type": "history-graph", "title": "Temperaturesensoren", "entities": ["sensor.hall"]}""",
            """{"type": "custom:mushroom-chips-card", "chips": [{"type": "template", "content": "The windows in the attic are open and it is about to rain, so somebody should go up and close them before the carpet gets wet"}]}""",
            """{"type": "entities", "title": "Beside", "entities": [], "view_layout": {"show": {"sidebar": "shown"}}}""",
        )
        val config = layoutCardConfig(LovelaceParser.parseCard(JSONObject("""{"type": "custom:layout-card", "layout_type": "vertical", "layout": {"width": 140, "max_cols": 1}, "cards": $cards}""")))
        val view = LayoutCardView(ctx, config, { c: CardConfig ->
            when (c.type) {
                "history-graph" -> HistoryGraphCardView(ctx, c)
                "entities" -> EntitiesCardView(ctx, c)
                else -> MushroomChipsCardView(ctx, c)
            }
        }, widthDp = 960)
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(150, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        ShadowLooper.idleMainLooper()
        val stays = all(view).filter { it is HistoryGraphCardView || it is MushroomChipsCardView }
        assertEquals(2, stays.size)
        fun clips() = stays.flatMap(::all).filterIsInstance<ViewGroup>().map { Triple(it.clipChildren, it.clipToPadding, (it as? CardSurface)?.contentSpills) }
        val before = clips()
        val parents = stays.map { it.parent }
        assertTrue("the title's word runs past its card", (stays[0] as CardSurface).contentSpills)
        val chip = (stays[1] as ViewGroup).getChildAt(0) as ViewGroup
        assertTrue("the chip's lines run past the chip", all(chip).filterIsInstance<TextView>().single().height > chip.height && !chip.clipChildren)
        for ((to, count) in listOf("auto" to 2, "docked" to 3)) {
            dock = to
            view.requestLayout()
            ShadowLooper.idleMainLooper()
            assertEquals("$to: the third card", count, view.tracks.sumOf { it.childCount })
            assertNotEquals("$to: in a new column", parents, stays.map { it.parent })
            assertEquals("$to: what they clip", before, clips())
        }
    }

    /**
     * In layout-card's columns a stack, a grid card or a thermostat is as tall as its content. Home Assistant gives each the
     * height of the whole column, and leaves that much room under it (#4173, docs/vitro-differences.md).
     */
    @Test fun cardsInAColumnStandRightUnderEachOther() {
        val tiles = """"cards": [{"type": "tile", "entity": "light.a"}, {"type": "tile", "entity": "light.a"}]"""
        val entities = """{"type": "entities", "entities": ["light.a"]}"""
        val tall = listOf("""{"type": "horizontal-stack", $tiles}""", """{"type": "vertical-stack", $tiles}""", """{"type": "grid", "columns": 2, "square": false, $tiles}""", """{"type": "thermostat", "entity": "climate.hall"}""")
        for (type in listOf("vertical", "masonry", "horizontal")) for (view in listOf("panel", "masonry")) for (card in tall) {
            val vv = VitroView(activity, store, Color.BLACK).apply { holdFirstBuildForStatesMs = 0; useTestSession() }
            activity.setContentView(vv)
            fun column(cards: String): List<View> {
                vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "$view", "cards": [{"type": "custom:layout-card", "layout_type": "$type", "layout": {"max_cols": 1}, "cards": [$cards]}]}]}""")), null)
                ShadowLooper.idleMainLooper()
                val track = all(vv).filterIsInstance<LayoutCardView>().last { it.isShown }.tracks.single()
                return List(track.childCount) { track.getChildAt(it) }
            }
            val alone = column(card).single().height
            val (above, it, below) = column("$entities, $card, $entities")
            assertEquals("$type, $view, $card: its own height", alone.toFloat(), it.height.toFloat(), 1f)
            assertTrue("$type, $view, $card: right under each other", it.top - above.bottom in 0..12 && below.top - it.bottom in 0..12)
        }
    }
}
