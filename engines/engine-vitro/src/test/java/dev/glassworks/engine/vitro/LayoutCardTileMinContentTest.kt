/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A tile's CSS min-content is its natural width (ha-tile-info's lines are `white-space: nowrap`), so layout-card's
 * `1fr 1fr` gives a column the whole of a tile whose name is longer than the column's half, and the grid overflows, as
 * HA's does (device parity run: `x-layout-card-tile-*` at w150 and w324, where Vitro split the width in halves and
 * cut "Kitchen Pendant" to "Kitchen Pe…").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths
class LayoutCardTileMinContentTest {
    private val store = EntityStore()

    private val ctx by lazy {
        VitroCardContext(
            context = RuntimeEnvironment.getApplication(),
            haBase = "http://homeassistant.local:8123",
            store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { "made-up-token" },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun tilesInGrid(widthDp: Int, columns: String = "1fr 1fr"): List<TileCardView> {
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen Pendant", "brightness" to 166)))
        store.putLocal(EntityState("switch.patio", "on", mapOf("friendly_name" to "Patio Heater")))
        val cfg = LovelaceParser.parseCard(
            JSONObject(
                """{"type": "custom:layout-card", "layout_type": "custom:grid-layout", "layout": {"grid-template-columns": "$columns"},
                    "cards": [{"type": "tile", "entity": "light.kitchen"}, {"type": "tile", "entity": "switch.patio"}]}""",
            ),
        )
        val tiles = ArrayList<TileCardView>()
        val view = LayoutCardView(ctx, cfg, { c -> TileCardView(ctx, c).also { tiles += it } }, widthDp = widthDp)
        val px = (widthDp * ctx.dp).toInt()
        view.measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return tiles
    }

    @Test fun aLongNameKeepsItsWholeWidthInAOneFrColumn() {
        val tiles = tilesInGrid(150)
        val natural = tiles.map { it.minContentWidthPx() }
        // HA at 1.5: 254 and 216 device px for the two tiles (Kitchen Pendant, Patio Heater) at w324, 254 and the rest at w150.
        assertTrue("the longer name needs more than the half of the grid: $natural", natural[0] > 225 / 2)
        // Its text's own width isn't whole px, and both its edges are rounded where they fall.
        for (tile in tiles) assertEquals("the tile is as wide as its text asks", tile.minContentExactPx(), tile.width.toFloat(), 1f)
        assertTrue("no name is cut", tiles.all { it.titleView.layout.getEllipsisCount(0) == 0 })
        assertEquals("Kitchen Pendant's tile, HA 254 device px", 254f, natural[0].toFloat(), 8f)
        assertEquals("Patio Heater's tile, HA 216 device px", 216f, natural[1].toFloat(), 8f)
    }

    @Test fun theSameTilesFillAWideGrid() {
        // 672 css px: both fit in their halves, so the columns stay equal.
        val tiles = tilesInGrid(672)
        assertTrue(tiles.all { it.minContentWidthPx() < it.width })
        assertTrue(kotlin.math.abs(tiles[0].width - tiles[1].width) <= 1)
    }

    @Test fun aTileWithItsNameCutByAMinmaxZeroColumnStaysCut() {
        val tiles = tilesInGrid(150, "minmax(0, 1fr) minmax(0, 1fr)")
        assertTrue(tiles[0].width < tiles[0].minContentWidthPx())
    }

    /**
     * `layout-card-three-columns` in a card 324 CSS px wide: every column is as wide as its widest tile, so where the
     * next one starts is the sum of what the tiles before it ask. The places are GeckoView's, read from the device run.
     */
    private fun threeColumns(second: Float, third: Float) {
        store.putLocal(EntityState("light.strip", "off", mapOf("supported_color_modes" to listOf("brightness"))))
        store.putLocal(EntityState("cover.blind", "open", mapOf("current_position" to 100, "supported_features" to 11)))
        store.putLocal(EntityState("fan.fan", "on", mapOf("percentage" to 20, "supported_features" to 1)))
        val cards = listOf("light.strip" to "Strip", "light.strip" to "Lamp", "cover.blind" to "Blind", "fan.fan" to "Fan", "light.strip" to "Desk", "light.strip" to "Shelf")
            .joinToString(",") { (entity, name) -> """{"type": "tile", "entity": "$entity", "name": "$name"}""" }
        val cfg = LovelaceParser.parseCard(
            JSONObject("""{"type": "custom:layout-card", "layout_type": "custom:grid-layout", "layout": {"grid-template-columns": "1fr 1fr 1fr"}, "cards": [$cards]}"""),
        )
        val tiles = ArrayList<TileCardView>()
        val view = LayoutCardView(ctx, cfg, { c -> TileCardView(ctx, c).also { tiles += it } }, widthDp = 324)
        repeat(2) {
            view.measure(MeasureSpec.makeMeasureSpec(Math.round(324 * ctx.dp), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(it, MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        }
        val at = tiles.map { it.left + (it.parent as android.view.View).left }
        for (row in 0..1) {
            assertEquals("row $row, the first at ${ctx.dp}x", 8 * ctx.dp, at[row * 3].toFloat(), 1f)
            assertEquals("row $row, the second at ${ctx.dp}x", second * ctx.dp, at[row * 3 + 1].toFloat(), 1f)
            assertEquals("row $row, the third at ${ctx.dp}x", third * ctx.dp, at[row * 3 + 2].toFloat(), 1f)
        }
        for (t in tiles) for (line in listOf(t.titleView, t.stateView)) assertEquals("${line.text} is whole at ${ctx.dp}x", 0, line.layout.getEllipsisCount(0))
    }

    @Test @Config(qualifiers = "tvdpi") fun threeColumnsAt133() = threeColumns(111.5f, 220.6f)

    @Test fun threeColumnsAt15() = threeColumns(111.3f, 220.3f)

    @Test @Config(qualifiers = "420dpi") fun threeColumnsAt2625() = threeColumns(111.5f, 220.7f)

    /** `features_position: inline`: the feature takes its half of the tile, and a long name is cut before it. */
    @Test @Config(qualifiers = "tvdpi") fun aLongNameStopsBeforeInlineFeatures() {
        store.putLocal(EntityState("switch.long", "on", mapOf("friendly_name" to "The very long name of a switch in the garden house")))
        val tile = """{"type": "tile", "entity": "switch.long", "features": [{"type": "toggle"}], "features_position": "inline"}"""
        val tiles = ArrayList<TileCardView>()
        fun lay(layout: String): TileCardView {
            tiles.clear()
            val cfg = LovelaceParser.parseCard(JSONObject("""{"type": "custom:layout-card", "layout_type": "custom:grid-layout", "layout": {"grid-template-columns": "$layout"}, "cards": [$tile]}"""))
            val view = LayoutCardView(ctx, cfg, { c -> TileCardView(ctx, c).also { tiles += it } }, widthDp = 324)
            repeat(2) {
                view.measure(MeasureSpec.makeMeasureSpec(Math.round(324 * ctx.dp), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(it, MeasureSpec.UNSPECIFIED))
                view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            }
            return tiles.single()
        }
        for (layout in listOf("1fr", "minmax(0, 1fr)")) {
            val t = lay(layout)
            val name = t.titleView as dev.glassworks.engine.vitro.ui.GeckoCutText
            assertTrue("$layout: the feature is beside the name", t.inlineFeatures!!.width > 0)
            assertTrue("$layout: the name has its own view's room, ${name.width} px, not ${name.exactBox}", (name.exactBox ?: 0f) <= name.width)
            // Behind its own "…" Android keeps a character of no width for each one it left out, and counts their letter spacing into the
            // line: 136.5 px for a line drawn in 134. What's seen is the kept letters and the dots.
            val line = name.layout
            val shown = if (line.getEllipsisCount(0) == 0) line.getLineWidth(0) else name.paint.measureText(line.text.toString().take(line.getEllipsisStart(0)) + "\u2026")
            assertTrue("$layout: the name ends in its view, $shown px in ${name.width}", shown <= name.width + 1)
            assertTrue("$layout: the name is cut", '\u2026' in line.text.toString())
        }
    }
}
