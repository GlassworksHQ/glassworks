/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import dev.glassworks.engine.vitro.ui.ExactHeight
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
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

    private fun check(screen: String) {
        val cells = screens.getJSONArray(screen).let { a -> (0 until a.length()).map(a::getJSONArray) }
        val own = screens.getJSONObject("_cards")
        val cards = cells.map { it.getString(0) }.distinct().associateWith { own.optJSONObject(it) ?: JSONObject(root.resolve("corpus/$it.json").readText()).getJSONObject("card") }
        RuntimeEnvironment.setQualifiers(FRAME.qualifiers)
        val view = JSONObject().put("type", "sections").put("max_columns", 6).put("theme", GRID)
            .put("sections", JSONArray(cells.map { section(cards.getValue(it.getString(0)), it.getInt(1)) }))
        val case = ParityCase.parse(screen, JSONObject().put("view_config", view))
        Robolectric.buildActivity(Activity::class.java).setup().use {
            val drawn = ParityRenderer(it.get(), FRAME, root, shared()).render(case, reference(cards.keys), drawBitmap = false, probeDisabledTaps = false)
            val tops = cells.indices.map { i -> top(drawn, i) - top(drawn, 0) }
            val off = cells.indices.filter { i -> tops[i] != floor(cells[i].getDouble(2) + 0.5).toInt() }
            // Which cards over the first one that's off report no exact height: where the run ends.
            val silent = cells.indices.take(off.firstOrNull() ?: 0).filter { i -> ExactHeight.of(drawn.slotViews[i], drawn.slotViews[i].measuredHeight).isNaN() }
            assertEquals(
                "no exact height from ${silent.map { i -> cells[i].getString(0) }.distinct()}", emptyList<String>(),
                off.map { i -> "${cells[i].getString(0)} w${cells[i].getInt(1)}: ${cells[i].getDouble(2)} in HA, ${tops[i]} in Vitro" },
            )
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
