/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.app.Activity
import android.app.Application
import android.view.View
import dev.glassworks.engine.vitro.FakeHaServer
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Border-aware exact CSS heights of content-sized tiles ([TileCardView.exactHeightPx] / [tileExactHeightPx],
 * #2475, #3444): `b_top + b_bot - 2 * borderCss * dp + contentCss * dp`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TileExactHeightTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun measuredTile(json: String): TileCardView {
        val store = EntityStore().apply {
            putLocal(EntityState("sensor.lounge", "21.5", mapOf("friendly_name" to "Lounge", "unit_of_measurement" to "°C")))
        }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val cfg = LovelaceParser.parseCard(JSONObject(json))
        val tile = TileCardView(ctx, cfg).apply { applyCardMod(cfg) }
        tile.measure(
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        tile.layout(0, 0, tile.measuredWidth, tile.measuredHeight)
        // Drain any background trend-graph build before the test exits so Robolectric's looper reset cannot orphan
        // GraphWork.pending for later render tests in the same JVM.
        val deadline = System.nanoTime() + 10_000_000_000L
        do {
            ShadowLooper.idleMainLooper()
            if (GraphWork.pending.get() == 0) break
            Thread.sleep(5)
        } while (System.nanoTime() < deadline)
        ShadowLooper.idleMainLooper()
        return tile
    }

    @Test
    fun aVerticalTileAt15xIs153Point2() {
        // 102.8 CSS px * 1.5 = 154.2; borderNet = 1 + 1 - 2 * 1.5 = -1.0 -> 153.2.
        val t = measuredTile("""{"type": "tile", "entity": "sensor.lounge", "vertical": true}""")
        assertEquals(153.2f, t.exactHeightPx, 1e-3f)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-280dpi")
    fun aVerticalTileAt175xUsesCssFractionalBorderMargins() {
        // 102.8 * 1.75 = 179.9; borderNet = 1 + 1 - 2 * 1.75 = -1.5 -> 178.4 (not 177.9 from whole margins).
        val t = measuredTile("""{"type": "tile", "entity": "sensor.lounge", "vertical": true}""")
        assertEquals(178.4f, t.exactHeightPx, 1e-3f)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-360dpi")
    fun aVerticalAndGraphTileAt225xUseCssFractionalBorderMargins() {
        // Vertical: 102.8 * 2.25 = 231.3; borderNet = 2 + 2 - 2 * 2.25 = -0.5 -> 230.8 (not 231.3).
        val v = measuredTile("""{"type": "tile", "entity": "sensor.lounge", "vertical": true}""")
        assertEquals(230.8f, v.exactHeightPx, 1e-3f)
        // Horizontal with 1 trend graph: 110 * 2.25 = 247.5; borderNet = -0.5 -> 247.0 (not 247.5).
        val g = measuredTile("""{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}]}""")
        assertEquals(247.0f, g.exactHeightPx, 1e-3f)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-420dpi")
    fun aVerticalTileAt2625xUsesCssFractionalBorderMargins() {
        // 102.8 * 2.625 = 269.85; borderNet = 2 + 2 - 2 * 2.625 = -1.25 -> 268.60 (not 267.85).
        val t = measuredTile("""{"type": "tile", "entity": "sensor.lounge", "vertical": true}""")
        assertEquals(268.6f, t.exactHeightPx, 1e-3f)
    }

    @Test
    fun aRowTallerThanItsPartsReportsNothing() {
        // Stretched past its natural content height, the info row's measured height no longer matches its CSS parts.
        val t = measuredTile("""{"type": "tile", "entity": "sensor.lounge", "vertical": true}""")
        t.measure(
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(t.measuredHeight + 10, View.MeasureSpec.EXACTLY),
        )
        assertTrue(t.exactHeightPx.isNaN())
    }

    @Test
    fun maxHeightSkipsExactHeightOnlyWhenCappingOrNonLiteral() {
        // #3466 review: a vertical tile is 102.8 CSS px (153.2 dev px at 1.5x); max-height above it keeps exact height,
        // while a capping or non-literal max-height returns NaN.
        val high = measuredTile("""{"type": "tile", "entity": "sensor.lounge", "vertical": true, "card_mod": {"style": "ha-card { max-height: 300px; }"}}""")
        assertEquals(153.2f, high.exactHeightPx, 1e-3f)
        val low = measuredTile("""{"type": "tile", "entity": "sensor.lounge", "vertical": true, "card_mod": {"style": "ha-card { max-height: 80px; }"}}""")
        assertTrue(low.exactHeightPx.isNaN())
        val pct = measuredTile("""{"type": "tile", "entity": "sensor.lounge", "vertical": true, "card_mod": {"style": "ha-card { max-height: 50%; }"}}""")
        assertTrue(pct.exactHeightPx.isNaN())
    }
}
