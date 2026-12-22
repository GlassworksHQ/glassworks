/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.device.VitroDump
import dev.glassworks.engine.vitro.device.WholeTops
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The device run's alignment ([WholeTops]) after every layout pass from a screen's first one, through its data arriving
 * and its entities changing: it never feeds back into what the view does. A card 83.6 px down ends as it does at the top
 * of a screen with no alignment at all, and a whole dashboard keeps every card where the view put it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WholeTopsTest {
    private val root = ParityFiles.committed
    private val frame = ParityFrame.load().first { it.id == "s1" }

    // Each failed in #3501's device run: a card with nothing yet to be exact about, or in a slot, was marked for layout and
    // never measured, so its next request was lost.
    @Test fun aGraphDrawnOnceItsHistoryArrives() = same("ignored-keys-history-graph", "history-graph-legend-more", "s-statistics-graph-base", "mini-graph-card")
    @Test fun aPlayerThatBecomesUnavailable() = same("t-media-control-available-to-unavailable", "t-media-control-unavailable-to-available", "t-media-control-added-to-removed", "t-media-control-removed-to-added")
    @Test fun aListsLinesFollow() = same("rtl-he-markdown-list", "markdown-basic", "markdown-list-cell", "s-markdown-title-living-room")
    @Test fun aCardInNoRowsKeepsItsBorders() = same("s-mushroom-template-primary-empty", "s-mushroom-template-primary-null", "s-mushroom-template-primary-unset")
    @Test fun othersThatChange() = same("t-stack-in-added-to-removed", "t-vertical-stack-added-to-removed", "t-logbook-added-to-removed", "t-todo-list-added-to-removed", "t-light-available-to-unavailable", "t-thermostat-available-to-unavailable")

    private fun same(vararg ids: String) {
        val off = ArrayList<String>()
        for (id in ids.filter { root.resolve("corpus/$it.json").isFile }) {
            val alone = render(id, spacer = false, aligned = false)
            val moved = render(id, spacer = true, aligned = true)
            if (alone != moved) off += "$id\n--- at a whole top\n${alone.take(1500)}\n--- aligned\n${moved.take(1500)}"
        }
        assertEquals("${off.size} differ:\n${off.joinToString("\n\n")}", 0, off.size)
    }

    /** [id]'s card as drawn: under a Markdown card 83.6 px tall with [spacer], aligned as HA's page has it with [aligned]. */
    private fun render(id: String, spacer: Boolean, aligned: Boolean): String {
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val json = JSONObject(root.resolve("corpus/$id.json").readText())
        val cards = listOfNotNull(JSONObject("""{"type":"markdown","content":"One line"}""").takeIf { spacer }, json.getJSONObject("card"))
        json.remove("card")
        json.put("view_config", JSONObject().put("type", "sections").put("max_columns", 1)
            .put("sections", JSONArray(cards.map { JSONObject().put("type", "grid").put("cards", JSONArray().put(it)) })))
        val case = ParityCase.parse(id, json)
        val ref = ParityReference.find(root, frame, case)
        return Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val web = WholeTops.Web(cards.indices.map { it == cards.lastIndex })
            val renderer = ParityRenderer(activity.get(), frame, root, ParityShared.load(root))
            if (aligned) renderer.afterLayout = { view -> WholeTops(view, web).onGlobalLayout() }
            val drawn = renderer.render(case, ref, drawBitmap = false, probeDisabledTaps = false)
            val card = drawn.slotViews.lastOrNull() ?: return@use "no card"
            assertTrue("$id is drawn", card.height > 0)
            drawnAs(card)
        }
    }

    @Test fun aCachedScreensAnswerReplacesTheLastDrawnOnes() {
        fun read(w: WholeTops.Web) = w.count to (0..3).map(w::whole)
        val drawn = JSONObject("""{"slots":[{"wholeTop":true},{},{"wholeTop":true}]}""")
        assertEquals(3 to listOf(true, false, true, false), read(WholeTops.Web.of(drawn)))
        // The next screen is a hit with other slots, then one with none: nothing of the drawn one is left.
        assertEquals(2 to listOf(false, true, false, false), read(WholeTops.Web.cached(JSONObject("""{"skipWeb":true,"webWholeTops":[false,true]}"""))))
        assertEquals(0 to listOf(false, false, false, false), read(WholeTops.Web.cached(JSONObject("""{"skipWeb":true}"""))))
    }

    @Test fun aHomesCardsStayWhereTheViewPutsThem() {
        // `view/d-sections-home`: its second row of sections starts right on 806.5 px, under a player 300.1 px tall.
        val case = ParityCase.parse("d-sections-home", JSONObject(root.resolve("corpus/d-sections-home.json").readText()))
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        fun tops(aligned: Boolean): List<Pair<Int, Boolean>> = Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val renderer = ParityRenderer(activity.get(), frame, root, ParityShared.load(root))
            if (aligned) renderer.afterLayout = { view ->
                val slots = VitroDump.vitroView(view)?.let(VitroDump::slots).orEmpty()
                WholeTops(view, WholeTops.Web(slots.map { (v, _) -> v !is TileCardView })).onGlobalLayout()
            }
            renderer.render(case, ParityReference.find(root, frame, case), drawBitmap = false, probeDisabledTaps = false)
                .slotViews.map { v -> IntArray(2).also(v::getLocationInWindow)[1] to (v.height > 0) }
        }
        val own = tops(aligned = false)
        assertTrue("cards at a fraction", own.size > 10)
        assertEquals(own, tops(aligned = true))
    }

    private fun drawnAs(card: View): String = ParityViews.all(card).joinToString("\n") { v ->
        val at = if (v === card) "${v.width}x${v.height}" else "${v.left},${v.top} ${v.width}x${v.height} ${v.translationY}"
        "${v.javaClass.simpleName} $at ${(v as? TextView)?.baseline ?: ""}${if (v.isShown) "" else " hidden"}"
    }
}
