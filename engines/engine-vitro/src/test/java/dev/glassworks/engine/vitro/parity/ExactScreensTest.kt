/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.device.WholeTops
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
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
import kotlin.math.floor

/**
 * Whole screens of the device run, many rows of cards deep, on the host (#3496): every card where HA draws it. A card
 * that reports no exact height ends the exact run, and every row under it then drifts from HA's by the fractions lost.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExactScreensTest {
    private val root = ParityFiles.committed
    private val screens = JSONObject(javaClass.getResource("card-screens.json")!!.readText())

    @Test fun aRowOfPicturesAndPlayersKeepsItsFractions() = check("b207")
    @Test fun anErrorCardInAStackKeepsTheRowsUnderItExact() = check("b726")
    @Test fun anErrorCardAndAnEmptyLayoutCardAmongGaugesKeepTheRowsUnderThemExact() = check("b616")
    @Test fun aMarkdownCardOfTwoParagraphsKeepsTheRowsUnderItExact() = check("b194")
    @Test fun aButtonCardWithTextKeepsTheRowsUnderItExact() = check("b732b")

    // The device run's own alignment (WholeTops): the screens of #3501, #3495 and #3497 where HA's card was moved to a
    // whole px and Vitro's wasn't.
    @Test fun picturesHaHasAtAWholePxAreAsTallAsThere() = aligned("b210", heights = true)
    @Test fun graphsHaHasAtAWholePxAreDrawnFromIt() = aligned("b063a")
    @Test fun stacksHaHasAtAWholePxAreDrawnFromIt() = aligned("b734")

    /**
     * Each card HA's page has at a whole px, drawn as at the top of a screen of its own: every view in it. It and the
     * rest stay where they were. With [heights], each is as tall as HA's too.
     */
    private fun aligned(screen: String, heights: Boolean = false) = draw(screen) { cells, drawn, alone ->
        val views = drawn.slotViews
        fun tops() = views.indices.map { top(drawn, it) }
        val before = tops()
        val whole = cells.map { it.getBoolean(4) }
        val moved = views.indices.filter { whole[it] && ExactOrigin.ofY(views[it]) != 0f }
        val left = views.indices.filter { !whole[it] }.associateWith { drawnAs(views[it]) }
        val run = WholeTops(drawn.root, WholeTops.Web(whole))
        run.onGlobalLayout()
        assertTrue("cards at a fraction", moved.isNotEmpty())
        assertEquals("the cards' tops", before, tops())
        assertEquals("the cards left at theirs", left, left.keys.associateWith { drawnAs(views[it]) })
        for (i in moved) assertEquals("${cells[i].getString(0)} w${cells[i].getInt(1)}", drawnAs(alone(i)), drawnAs(views[i]))
        if (heights) assertEquals(cells.map { ExactOrigin.roundHalfUp(it.getDouble(3)) }, views.map { it.height })
        // A pass with nothing new changes nothing.
        val again = views.map(::drawnAs)
        run.onGlobalLayout()
        assertEquals(again, views.map(::drawnAs))
    }

    // The alignment never moves a card or takes its height, on any of these screens, nor in the layout passes after it.
    @Test fun theAlignmentKeepsPlayersAndPictures() = keeps("b207", "b210")
    @Test fun theAlignmentKeepsStacksAndErrors() = keeps("b726", "b616")
    @Test fun theAlignmentKeepsTextAndGraphs() = keeps("b194", "b063a")
    @Test fun theAlignmentKeepsNestedCards() = keeps("b734")

    private fun keeps(vararg names: String) = names.forEach { screen ->
        draw(screen) { cells, drawn, _ ->
            val views = drawn.slotViews
            fun rows() = views.indices.map { i -> "${cells[i].getString(0)} w${cells[i].getInt(1)}: ${top(drawn, i)}${if (views[i].height > 0) "" else ", 0 px tall"}" }
            val own = rows()
            // Every card but a tile, as the probe has them.
            val run = WholeTops(drawn.root, WholeTops.Web(views.map { it !is TileCardView }))
            run.onGlobalLayout()
            assertEquals("$screen aligned", own, rows())
            for (asks in listOf(listOf(views.first()), views, listOf(views.last()))) {
                asks.forEach { it.requestLayout() }
                val v = drawn.root
                v.measure(View.MeasureSpec.makeMeasureSpec(v.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(v.height, View.MeasureSpec.EXACTLY))
                v.layout(0, 0, v.measuredWidth, v.measuredHeight)
                run.onGlobalLayout()
                assertEquals("$screen after ${asks.size} card(s) asked for a layout", own, rows())
            }
        }
    }

    /** Where every view in [card] is, and each text's baseline. */
    private fun drawnAs(card: View): String = ParityViews.all(card).joinToString("\n") { v ->
        val at = if (v === card) "${v.width}x${v.height}" else "${v.left},${v.top} ${v.width}x${v.height} ${v.translationY}"
        "${v.javaClass.simpleName} $at ${(v as? TextView)?.baseline ?: ""}"
    }

    private fun check(screen: String) = draw(screen) { cells, drawn, _ ->
        val tops = cells.indices.map { i -> top(drawn, i) - top(drawn, 0) }
        val off = cells.indices.filter { i -> tops[i] != floor(cells[i].getDouble(2) + 0.5).toInt() }
        // Which cards over the first one that's off report no exact height: where the run ends.
        val silent = cells.indices.take(off.firstOrNull() ?: 0).filter { i -> ExactHeight.of(drawn.slotViews[i], drawn.slotViews[i].measuredHeight).isNaN() }
        assertEquals(
            "no exact height from ${silent.map { i -> cells[i].getString(0) }.distinct()}", emptyList<String>(),
            off.map { i -> "${cells[i].getString(0)} w${cells[i].getInt(1)}: ${cells[i].getDouble(2)} in HA, ${tops[i]} in Vitro" },
        )
    }

    /** Draws [screen] and hands [then] its cells and cards, and a way to draw one of them alone at the top of a screen. */
    private fun draw(screen: String, then: (List<JSONArray>, VitroRender, (Int) -> View) -> Unit) {
        val cells = screens.getJSONArray(screen).let { a -> (0 until a.length()).map(a::getJSONArray) }
        val own = screens.getJSONObject("_cards")
        val cards = cells.map { it.getString(0) }.distinct().associateWith { own.optJSONObject(it) ?: JSONObject(root.resolve("corpus/$it.json").readText()).getJSONObject("card") }
        RuntimeEnvironment.setQualifiers(FRAME.qualifiers)
        // button-card's templates are the dashboard's, as the device run gives it every case's (lib/batches.mjs).
        val templates = JSONObject()
        for (id in cards.keys) if (!own.has(id)) JSONObject(root.resolve("corpus/$id.json").readText()).optJSONObject("button_card_templates")?.let { t -> t.keys().forEach { templates.put(it, t.get(it)) } }
        fun render(activity: Activity, of: List<JSONArray>, padToSix: Boolean = false): VitroRender {
            val sections = JSONArray(of.map { section(cards.getValue(it.getString(0)), it.getInt(1)) })
            // A lone 3-column section centers on a half pixel (436.5 in 1620), where a 497.8 CSS px
            // card snaps to 746 px instead of the 6-column screen's 747 px. Fill the remaining columns
            // so the solo reference shares the 6-column horizontal origin while testing vertical WholeTops.
            if (padToSix) {
                val span = (of.single().getInt(1) + 24) / 174
                repeat((6 - span).coerceAtLeast(0)) {
                    sections.put(JSONObject().put("type", "grid").put("column_span", 1)
                        .put("cards", JSONArray().put(JSONObject().put("type", "heading").put("heading", " "))))
                }
            }
            val view = JSONObject().put("type", "sections").put("max_columns", 6).put("theme", GRID)
                .put("sections", sections)
            val case = ParityCase.parse(screen, JSONObject().put("view_config", view).put("button_card_templates", templates))
            return ParityRenderer(activity, FRAME, root, shared()).render(case, reference(cards.keys), drawBitmap = false, probeDisabledTaps = false)
        }
        Robolectric.buildActivity(Activity::class.java).setup().use {
            then(cells, render(it.get(), cells)) { i -> render(it.get(), listOf(cells[i]), padToSix = true).slotViews.first() }
        }
    }

    private fun top(drawn: VitroRender, i: Int): Int = IntArray(2).also { drawn.slotViews[i].getLocationInWindow(it) }[1]

    /** A section [width] CSS px wide with [card] filling it: lib/batches.mjs's `sizedCard`. */
    private fun section(card: JSONObject, width: Int): JSONObject {
        val span = (width + 24) / 174
        val own = card.optJSONObject("grid_options") ?: JSONObject()
        val columns = (own.opt("columns") as? Int)?.takeIf { it < 12 }?.let { it * span } ?: "full"
        val options = JSONObject(own.toString()).put("columns", columns)
        for (k in listOf("min_columns", "max_columns")) (own.opt(k) as? Int)?.let { options.put(k, minOf(it * span, 12 * span)) }
        return JSONObject().put("type", "grid").put("column_span", span).put("cards", JSONArray().put(JSONObject(card.toString()).put("grid_options", options)))
    }

    /** The cases' own references as one: the states, templates and calls HA's page had for each. */
    private fun reference(ids: Set<String>): ParityReference {
        val refs = ids.map { root.resolve("refs/s1/$it.json") }.filter { it.isFile }.map { JSONObject(it.readText()) }
        val all = JSONObject(refs.first().toString())
        val ws = JSONArray()
        for (r in refs) {
            for (key in listOf("states", "templates")) r.optJSONObject(key)?.let { from ->
                val to = all.optJSONObject(key) ?: JSONObject().also { all.put(key, it) }
                from.keys().forEach { to.put(it, from.get(it)) }
            }
            val calls = r.optJSONArray("ws") ?: continue
            for (i in 0 until calls.length()) ws.put(calls.get(i))
        }
        return ParityReference(root.resolve("refs/s1/none.png"), all.put("ws", ws))
    }

    /** HA's themes with the device run's grid theme: six columns of 150 CSS px. */
    private fun shared(): ParityShared {
        val shared = ParityShared.load(root)!!
        val vars = JSONObject("""{"ha-view-sections-column-min-width":"150px","ha-view-sections-column-max-width":"150px","ha-view-sections-column-gap":"24px"}""")
        shared.json.getJSONObject("themes").getJSONObject("themes").put(GRID, vars)
        return shared
    }

    private companion object {
        const val GRID = "Device parity grid"
        val FRAME = ParityFrame("s1", "Device run", 1080, 5400, 1.5f, "w1080dp-h5400dp-port-hdpi")
    }
}
