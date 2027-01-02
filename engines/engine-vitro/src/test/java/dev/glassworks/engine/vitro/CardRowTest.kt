/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.CardRow
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.cards.MiniGraphCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** A Mushroom template card as an entities row ([CardRow], #4071): HA's `createRowElement` makes the card itself the row. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h600dp-mdpi")
class CardRowTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()

    private fun put(id: String, state: String) = store.putLocal(EntityState(id, state, mapOf("friendly_name" to id)))
    private fun idle() = repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)) }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun config(rows: String, more: String = "") = """{"type": "entities", $more "entities": [$rows]}"""
    private fun template(more: String = "") = """{"type": "custom:mushroom-template-card", "primary": "Tank", "icon": "mdi:barrel"$more}"""

    private fun show(rows: String, more: String = ""): EntitiesCardView {
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "panel", "cards": [${config(rows, more)}]}]}""")), null)
        }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(480, 600)) })
        idle()
        return all(vv).filterIsInstance<EntitiesCardView>().single()
    }

    @Test fun theCardIsTheRowBetweenThePlainOnes() {
        put("light.a", "on")
        val card = show(""""light.a", ${template()}, "light.a", ${template()}""")
        val rows = all(card).filterIsInstance<CardRow>()
        assertEquals(2, rows.size)
        for (row in rows) {
            assertTrue(row.card.toString(), row.card is TileCardView)
            assertEquals("16 px in from each side", listOf(16, row.width - 16), listOf(row.card.left, row.card.right))
            assertEquals("as tall as the card", row.card.height, row.height)
            assertTrue("${row.height}", row.height >= 40)
        }
        val column = rows[0].parent as ViewGroup
        val before = column.getChildAt(column.indexOfChild(rows[0]) - 1)
        assertEquals("the rows' 8 px gap", 8, rows[0].top - before.bottom)
    }

    /** `applyDefaultColor` leaves a custom type alone, and a row has no `hui-card` to read its `visibility`. */
    @Test fun itsConfigIsTheCardsButForItsVisibility() {
        val row = """{"type": "custom:mushroom-template-card", "primary": "Tank", "visibility": [{"condition": "state", "entity": "light.a", "state": "on"}]}"""
        val entities = LovelaceParser.parseCard(JSONObject(config(row, """"color": "red",""")))
        val card = entities.childCards.single()
        assertEquals("custom:mushroom-template-card", card.type)
        assertTrue(card.visibility.isEmpty())
        assertNull(card.raw.opt("color"))
        assertEquals(1, all(show(row)).filterIsInstance<CardRow>().size)
    }

    @Test fun aConditionalRowShowsItWhileItsConditionsHold() {
        put("light.a", "off")
        val card = show("""{"type": "conditional", "conditions": [{"entity": "light.a", "state": "on"}], "row": ${template()}}""")
        fun shown() = all(card).filterIsInstance<CardRow>().single().isShown
        assertEquals(false, shown())
        put("light.a", "on")
        idle()
        assertEquals(true, shown())
    }

    /** Its options are its own: what Vitro doesn't draw makes that card a web card, and the entities card stays native. */
    @Test fun itIsCheckedAsTheCardItIs() {
        fun card(row: String) = LovelaceParser.parseCard(JSONObject(config(row)))
        assertNull(WebFallback.cardReason(card(template())))
        assertEquals(0, IslandBudget.islandsIn(card(template()), IslandScripts.ANY))
        val odd = card(template(""", "card_mod": {"style": "ha-card { animation: spin 1s infinite; }"}"""))
        assertNull(WebFallback.cardReason(odd))
        assertEquals(1, IslandBudget.islandsIn(odd, IslandScripts.ANY))
        assertTrue(WebFallback.cardReason(card("""{"type": "custom:other-card"}"""))!!.contains("custom:other-card"))
    }

    /** `computeShowHeaderToggle` counts every row that names an entity of a toggle domain, whatever its type. */
    @Test fun itsEntityCountsForTheHeaderToggle() {
        put("light.a", "on")
        put("light.b", "on")
        fun toggles(rows: String) = all(show(rows, """"title": "Lights",""")).count { it is HaSwitchView && it.isShown }
        assertEquals("the row's own", 1, toggles(""""light.a", ${template()}"""))
        assertEquals("and the header's", 2, toggles(""""light.a", ${template(""", "entity": "light.b"""")}"""))
    }

    private fun miniGraph(more: String = "") = """{"type": "custom:mini-graph-card", "entities": ["sensor.temp"]$more}"""

    @Test fun aMiniGraphCardIsDrawnAsAnEntitiesRow() {
        put("light.a", "on")
        store.putLocal(EntityState("sensor.temp", "21.5", mapOf("friendly_name" to "Living Room", "unit_of_measurement" to "°C")))
        val card = show(""""light.a", ${miniGraph(""", "group": true""")}, ${miniGraph()}""")
        val rows = all(card).filterIsInstance<CardRow>()
        assertEquals(2, rows.size)
        for (row in rows) {
            assertTrue(row.card.toString(), row.card is MiniGraphCardView)
            assertEquals("16 px in from each side", listOf(16, row.width - 16), listOf(row.card.left, row.card.right))
            assertEquals("as tall as the card", row.card.height, row.height)
            assertTrue("${row.height}", row.height > 40)
        }
        val grouped = rows[0].card as MiniGraphCardView
        val standalone = rows[1].card as MiniGraphCardView
        assertEquals("group: true strips border", 0f, grouped.activeCardMod.borderWidthDp)
        assertNull("group: false keeps default surface", standalone.activeCardMod.borderWidthDp)
    }

    @Test fun aMiniGraphRowRoutesAsACardAndSubscribesItsEntities() {
        val grouped = LovelaceParser.parseCard(JSONObject(config(miniGraph(""", "group": true"""))))
        assertNull(WebFallback.cardReason(grouped))
        assertEquals(0, IslandBudget.islandsIn(grouped, IslandScripts.ANY))
        val view = LovelaceParser.parseView(0, JSONObject("""{"cards": [${config(miniGraph(""", "group": true"""))}]}"""))
        assertTrue("sensor.temp" in view.referencedEntities)
        // Unsupported mini-graph option makes only the graph row an island; the entities card and view stay native.
        val islandRow = LovelaceParser.parseCard(JSONObject(config(miniGraph(""", "group": true, "logarithmic": true"""))))
        assertNull(WebFallback.cardReason(islandRow))
        assertEquals(1, IslandBudget.islandsIn(islandRow, IslandScripts.ANY))
        // Conditional row toggles the graph row cleanly.
        put("light.a", "off")
        store.putLocal(EntityState("sensor.temp", "21.5", mapOf("friendly_name" to "Living Room", "unit_of_measurement" to "°C")))
        val cond = show("""{"type": "conditional", "conditions": [{"entity": "light.a", "state": "on"}], "row": ${miniGraph(""", "group": true""")}}""")
        assertEquals(false, all(cond).filterIsInstance<CardRow>().single().isShown)
        put("light.a", "on")
        idle()
        assertEquals(true, all(cond).filterIsInstance<CardRow>().single().isShown)
    }
}
