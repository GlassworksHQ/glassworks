/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.BubbleSubLayout
import dev.glassworks.engine.vitro.model.BubbleSubButtons
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Where Bubble Card puts a card's sub-buttons (#3544), against its own boxes in Chromium (`bubble-sub-buttons.json`). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BubbleSubLayoutTest {
    private val cases = JSONObject(javaClass.getResource("/dev/glassworks/engine/vitro/bubble-sub-buttons.json")!!.readText()).getJSONArray("cases")
        .let { a -> (0 until a.length()).map(a::getJSONObject) }

    @Test fun aBottomRowUsesPixelsForAnAlignedMenuButPercentForTheSlider() {
        fun widths(justify: String, width: Int): List<Float> {
            val subs = BubbleSubButtons.of(JSONObject("""{"sub_button":{"bottom_layout":"rows","bottom":[
              {"justify_content":"$justify","group":[
                {"entity":"input_select.mode","content_layout":"icon-top","width":$width,"fill_width":false},
                {"entity":"input_number.value","sub_button_type":"slider","always_visible":true,"width":50,"fill_width":false}
              ]}]}}"""))!!
            val layout = BubbleSubLayout(subs) { 36f }
            layout.place(316f, 100f, null, 0f)
            return layout.boxes.values.map { it.w }
        }
        assertEquals(listOf(60f, 150f), widths("center", 60))
        assertEquals(listOf(116f, 150f), widths("space-between", 40))
    }

    private fun JSONArray.floats() = (0 until length()).map { getDouble(it).toFloat() }

    @Test fun everyBoxStandsWhereBubblePutsIt() {
        for (c in cases) {
            val config = c.getJSONObject("config")
            val (width, height) = c.getJSONArray("card").floats()
            val subs = BubbleSubButtons.of(config)!!
            val index = subs.all.withIndex().associate { (i, b) -> b to i }
            // The width of its content, as its text and icon were measured.
            fun natural(b: BubbleSubButtons.Button): Float? {
                if (c.getJSONArray("boxes").isNull(index.getValue(b))) return null
                fun w(key: String) = c.getJSONArray(key).optJSONArray(index.getValue(b))?.getDouble(2)?.toFloat() ?: 0f
                val (icon, text) = w("icons") to w("texts")
                val stacked = b.raw.optString("content_layout") in setOf("icon-top", "icon-bottom")
                return 16f + if (stacked) maxOf(icon, text) else icon + text + if (icon > 0f && text > 0f) 4f else 0f
            }
            val separator = config.getString("card_type") == "separator"
            val pinned = subs.bottom.isNotEmpty()
            val least = if (separator) 0f else if (!config.optBoolean("show_icon", true)) 24f else if (config.optString("card_layout").startsWith("large")) 68f else 62f
            val grid = BubbleSubButtons.Grid.entries.firstOrNull { it.layout == config.optString("card_layout") }
            val layout = BubbleSubLayout(subs, grid, config.optDouble("rows", if (separator) 0.8 else 1.0).toFloat(), natural = ::natural)
            layout.place(width, height, if (!pinned) null else if (separator) 0f else 10f, least)
            // What it leaves the card's own parts: the name ends 16 px before them, a separator's line 22.
            val free = width - layout.mainWidth
            c.optJSONArray("name")?.floats()?.let { (x, _, w) -> if (w > 0f) assertEquals("${c.getString("case")}: the name's end", x + w, free - 16f, 0.12f) }
            c.optJSONArray("line")?.floats()?.let { (x, _, w) -> assertEquals("${c.getString("case")}: the line's end", x + w, free - if (layout.mainWidth <= 0f) 14f else if (grid == BubbleSubButtons.Grid.TWO_ROWS) 28f else 22f, 0.12f) }
            val boxes = c.getJSONArray("boxes")
            assertEquals(c.getString("case"), (0 until boxes.length()).count { !boxes.isNull(it) }, layout.boxes.size)
            for ((b, box) in layout.boxes) {
                val want = boxes.getJSONArray(index.getValue(b)).floats()
                val got = listOf(box.x, box.y, box.w, box.h)
                for (i in 0..3) assertEquals("${c.getString("case")} at $width, ${index[b]}: $got, Bubble $want", want[i], got[i], 0.12f)
            }
        }
    }

    /** `row-gap: calc(((var(--row-height,56px) - 36px) * var(--row-size,1) + var(--row-gap,8px) * (var(--row-size,1) - 1)) / (var(--row-size,1) + 1))`. */
    @Test fun aGridsGapsFollowTheRowsOfItsView() {
        val subs = BubbleSubButtons.of(JSONObject("""{"sub_button": [{"icon": "a"}, {"icon": "b"}, {"icon": "c"}, {"icon": "d"}]}"""))!!
        for ((row, gap, first) in listOf(Triple(56f, 8f, 20.8f), Triple(48f, 8f, 14.4f), Triple(40f, 8f, 8f), Triple(56f, 16f, 25.6f))) {
            val layout = BubbleSubLayout(subs, BubbleSubButtons.Grid.SUB_BUTTONS, 4f, row, gap) { 36f }
            layout.place(300f, row * 4 + gap * 3, null, 0f)
            layout.boxes.values.forEachIndexed { i, b -> assertEquals("$row, $gap: $i", first + i * (36f + first), b.y, 0.01f) }
        }
    }

    @Test fun aHiddenButtonTakesNoRoomAndNeitherDoesAGroupOfThem() {
        val subs = BubbleSubButtons.of(JSONObject("""{"sub_button": {"main": [{"icon": "a"}, {"group": [{"icon": "b"}]}, {"icon": "c"}], "bottom": [{"icon": "d"}, {"icon": "e"}]}}"""))!!
        val hidden = setOf("a", "b", "d")
        val layout = BubbleSubLayout(subs) { b -> 36f.takeIf { b.raw.getString("icon") !in hidden } }
        layout.place(300f, 120f, 10f, 0f)
        assertEquals(mapOf("c" to listOf(256f, 36f), "e" to listOf(8f, 284f)), layout.boxes.entries.associate { (b, x) -> b.raw.getString("icon") to listOf(x.x, x.w) })
        assertEquals(36f, layout.mainWidth)
    }

    @Test fun aCardWithoutAnyHasNoLayer() {
        for (none in listOf("{}", """{"sub_button": []}""", """{"sub_button": {"main": [], "bottom": []}}""", """{"sub_button": {"main": [{"group": []}]}}""", """{"sub_button": null}""")) {
            assertNull(none, BubbleSubButtons.of(JSONObject(none))?.all?.takeIf { it.isNotEmpty() })
        }
    }
}
