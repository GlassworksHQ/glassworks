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
        assertEquals("the tile is as wide as its text asks", natural[0], tiles[0].width)
        assertEquals("and the other as wide as its own", natural[1], tiles[1].width)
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
}
