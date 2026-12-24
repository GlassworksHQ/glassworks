/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.FakeHaServer
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.testContext
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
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

    @After
    fun close() = HaDisplay.reset()

    @Test
    fun aVerticalTilesStateHasALineOfItsOwnWhileItsNameIsEmpty() {
        val store = EntityStore()
        var reading = 20
        HaDisplay.applyAreas(JSONArray("""[{"area_id": "lounge", "name": "Lounge"}]"""))
        // The name is the area's: empty while the entity is in none.
        fun name(text: String) {
            val area = if (text.isEmpty()) "" else """, "ai": "lounge""""
            HaDisplay.applyRegistry(JSONObject("""{"entities": [{"ei": "sensor.lounge"$area}]}"""))
            store.putLocal(EntityState("sensor.lounge", "${reading++}", mapOf("friendly_name" to "Sensor")))
        }
        name("")
        val tile = TileCardView(testContext(activity, store, cardLayout = null), LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "sensor.lounge", "name": [{"type": "area"}], "vertical": true}""")))
        class Block(override val exactHeightPx: Float) : View(activity), ExactHeight {
            override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), Math.round(exactHeightPx))
        }
        fun top(v: View, grid: View): Int = generateSequence(v) { it.parent as? View }.takeWhile { it !== grid }.sumOf { it.top }
        fun rhu(y: Double) = ExactOrigin.roundHalfUp(y)
        for ((step, text) in listOf("", "Lounge", "").withIndex()) {
            name(text)
            ShadowLooper.idleMainLooper()
            // HA's 153.2 px with both lines (its name's baseline 107.3, its state's 133.9): 33.6 less without the name.
            val gone = if (text.isEmpty()) 33.6 else 0.0
            assertEquals("step $step", text, tile.titleView.text.toString())
            for (tenth in 0..9) {
                (tile.parent as? ViewGroup)?.removeView(tile)
                val under = Block(20f)
                val grid = HaGridLayout(activity, 1, 0, 0, false)
                for (v in listOf(Block(100 + tenth / 10f), tile, under)) grid.addView(v, HaGridLayout.LayoutParams(1))
                activity.setContentView(grid, ViewGroup.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT))
                repeat(2) {
                    grid.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    grid.layout(0, 0, 300, grid.measuredHeight)
                }
                val at = "step $step at .$tenth"
                val from = 100 + tenth / 10.0
                assertEquals(at, 153.2 - gone, tile.exactHeightPx.toDouble(), 1e-3)
                assertEquals("$at, its height", rhu(153.2 - gone), tile.measuredHeight)
                assertEquals("$at, what's under it", rhu(from + 153.2 - gone), under.top)
                val state = tile.stateView
                assertEquals("$at, its state's line", rhu(from + 133.9 - gone), top(state, grid) + state.baseline + state.translationY.toInt())
                if (gone == 0.0) assertEquals("$at, its name's line", rhu(from + 107.3), top(tile.titleView, grid) + tile.titleView.baseline + tile.titleView.translationY.toInt())
            }
        }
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

    @Test
    fun cardModTemplateHeightOnlyChangeRequestsLayoutAndResizesTile() {
        // #3481: when a card_mod template changes only height / min-height / max-height / position after the first
        // layout (with font-size unchanged), the tile must request a new layout so it resizes right away.
        val store = EntityStore().apply {
            putLocal(EntityState("light.lamp", "off", mapOf("friendly_name" to "Lamp")))
        }
        var deliver: ((String) -> Unit)? = null
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, onRendered -> deliver = onRendered; ({}) },
        )
        val cfg = LovelaceParser.parseCard(JSONObject(
            """{"type": "tile", "entity": "light.lamp", "card_mod": {"style": "ha-card { height: {{ states('light.lamp') }}; }"}}""",
        ))
        var layoutRequests = 0
        val host = object : android.widget.LinearLayout(activity) {
            override fun requestLayout() {
                layoutRequests++
                super.requestLayout()
            }
        }
        val tile = TileCardView(ctx, cfg).apply { applyCardMod(cfg) }
        host.addView(tile, android.widget.LinearLayout.LayoutParams(300, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(host)
        val render = requireNotNull(deliver)
        fun send(css: String) {
            render(css)
            ShadowLooper.idleMainLooper()
        }
        send("ha-card { height: 120px; }")
        assertEquals("initial 120px height at 1.5x", 180, tile.height)

        // Height-only change: font-size is unchanged, yet layout must be requested and resize to 150px (225 dev px).
        layoutRequests = 0
        send("ha-card { height: 150px; }")
        assertTrue("height-only card_mod change requests layout", layoutRequests > 0)
        assertEquals("resized to 150px at 1.5x without manual relayout", 225, tile.height)

        // Identical style redelivery must not request another layout.
        layoutRequests = 0
        send("ha-card { height: 150px; }")
        assertEquals("unchanged card_mod height does not request layout", 0, layoutRequests)

        for (css in listOf(
            "ha-card { height: 150px; min-height: 200px; }",
            "ha-card { height: 150px; min-height: 200px; max-height: 180px; }",
            "ha-card { height: 150px; min-height: 200px; max-height: 180px; position: fixed; }",
        )) {
            layoutRequests = 0
            send(css)
            assertTrue("layout requested for $css", layoutRequests > 0)
        }

        // Dropping the height restores natural sizing.
        layoutRequests = 0
        send("")
        assertTrue("dropping card_mod height requests layout", layoutRequests > 0)
        assertTrue("tile shrinks back to natural height (${tile.height})", tile.height < 180)
    }
}
