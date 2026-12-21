/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TrendGraphFeatureView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.HaGridLayout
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
 * A tile's trend graph and its name under a fractional card top (#3298's device runs). GeckoView snaps the graph's svg
 * origin and each line's baseline to the device grid from the tile's exact top: the w498 tile at 5799.7 device px, whose
 * border sits at 5800, has its line and its name a whole px above a tile at a whole 5800 (GeckoView's line -1.002 px
 * over 167 columns, its name -1.000, its state +0.001), where a sub-px translate moved Vitro's line 0.285.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TrendGraphOriginYTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp get() = activity.resources.displayMetrics.density

    private fun ctx(cardLayout: String? = null) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, haConfig = { JSONObject() },
        store = EntityStore().apply {
            putLocal(EntityState("sensor.lounge", "22.2", mapOf("friendly_name" to "Lounge", "unit_of_measurement" to "°C")))
        },
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    ).apply { this.cardLayout = cardLayout }

    /** A block [exact] device px tall above the tile: its exact height puts the tile's top where it says. */
    private class Above(context: android.content.Context, var exact: Float) : View(context), ExactHeight {
        override val exactHeightPx get() = exact
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Math.round(exact))
    }

    /** Where each path is drawn, device px down from the view's top: the canvas's vertical translation as it draws it. */
    private class Recording(bitmap: Bitmap) : Canvas(bitmap) {
        val ys = ArrayList<Float>()
        private var ty = 0f
        private val saved = ArrayList<Float>()

        override fun save(): Int {
            saved += ty
            return super.save()
        }

        override fun restore() {
            ty = saved.removeAt(saved.lastIndex)
            super.restore()
        }

        override fun translate(dx: Float, dy: Float) {
            ty += dy
            super.translate(dx, dy)
        }

        override fun drawPath(path: Path, paint: Paint) {
            ys += ty
        }
    }

    private class Laid(val grid: HaGridLayout, val above: Above, val tile: TileCardView)

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun pass(root: ViewGroup) {
        root.measure(View.MeasureSpec.makeMeasureSpec(747, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        val deadline = System.nanoTime() + 10_000_000_000L
        do {
            ShadowLooper.idleMainLooper()
            if (GraphWork.pending.get() == 0) break
            Thread.sleep(5)
        } while (System.nanoTime() < deadline)
        ShadowLooper.idleMainLooper()
    }

    /**
     * A sections column: the block above, then the tile ([card], its graph by default) in [rows] [rowHeight] px rows over
     * 8 px gaps (two of 56: 120 CSS px), in the slot the section builds for it ([HaGridLayout.LayoutParams.slot]); with
     * no [rows], at its content's height (`rows: auto`).
     */
    private fun laid(aboveExact: Float, card: String = GRAPH, rows: Int = 2, rowHeight: Float = 56f, cardLayout: String? = null): Laid {
        // Its card_mod applied, as the section applies it to the card it builds.
        val config = LovelaceParser.parseCard(JSONObject(card))
        val tile = TileCardView(ctx(cardLayout), config).apply { applyCardMod(config) }
        val above = Above(activity, aboveExact)
        val grid = HaGridLayout(activity, 1, 0, 0, false).apply {
            addView(above, HaGridLayout.LayoutParams(1))
            addView(tile, if (rows == 0) HaGridLayout.LayoutParams(1) else HaGridLayout.LayoutParams.slot(1, rows * rowHeight + (rows - 1) * 8f, dp, rowSpan = rows))
        }
        pass(grid)
        return Laid(grid, above, tile)
    }

    /** Each graph's paths (fill and line), top graph first, each where it's drawn in its view. */
    private fun drawnAll(l: Laid): List<List<Float>> = all(l.tile).filterIsInstance<TrendGraphFeatureView>().map { graph ->
        val canvas = Recording(Bitmap.createBitmap(graph.width, graph.height, Bitmap.Config.ARGB_8888))
        graph.draw(canvas)
        assertTrue("the graph draws its line", canvas.ys.isNotEmpty())
        canvas.ys
    }

    /** The graph's paths (fill and line), each where it's drawn in the view. */
    private fun drawn(l: Laid): List<Float> = drawnAll(l).single()

    /** Where the graph is drawn off its view in a tile at a whole top, and .3 above and .4 below one. */
    private fun shifts(card: String = GRAPH, rows: Int = 2, rowHeight: Float = 56f): List<Float> = listOf(5800f, 5799.7f, 5800.4f).map { top ->
        // + 0f: a -0.0 translation is no shift.
        drawn(laid(top, card, rows, rowHeight)).distinct().single() + 0f
    }

    @Test
    fun theGraphFollowsTheTilesExactTop() {
        val whole = laid(5800f)
        val fractional = laid(5799.7f)
        val above = laid(5800.4f)
        // The border is at round_half_up of the exact top for all three: the graph view sits at the same whole px.
        assertEquals(whole.tile.top, fractional.tile.top)
        assertEquals(whole.tile.top, above.tile.top)
        // The graph's exact offset in a 2-row tile at 1.5x: 120 - 1 - 12 - 42 = 65 CSS px, 97.5 device px. At a whole top
        // it's drawn where the view is; at 5799.7, round_half_up(97.2) is 97, a px up; at 5800.4, round_half_up(97.9) is 98.
        drawn(whole).forEach { assertEquals(0f, it, 0.001f) }
        drawn(fractional).forEach { assertEquals(-1f, it, 0.001f) }
        drawn(above).forEach { assertEquals(0f, it, 0.001f) }
    }

    @Test
    fun aTopThatOnlyGetsANewFractionMovesTheGraph() {
        // The block above shrinks by 0.3 px: the tile's whole top stays, only its fraction changes, and the grid lays out
        // again only what reads it as it lays out ([dev.glassworks.engine.vitro.ui.LaysOutFromOriginY]): the tile.
        val l = laid(5800f)
        val top = l.tile.top
        l.above.exact = 5799.7f
        l.above.requestLayout()
        pass(l.grid)
        assertEquals(top, l.tile.top)
        drawn(l).forEach { assertEquals(-1f, it, 0.001f) }
        l.above.exact = 5800f
        l.above.requestLayout()
        pass(l.grid)
        drawn(l).forEach { assertEquals(0f, it, 0.001f) }
    }

    @Test
    fun theNameFollowsTheTilesExactTopAndTheStateStays() {
        // The device run's w498 tile at 5799.7: GeckoView's name a px higher than at a whole 5800, its state where it was.
        fun texts(l: Laid) = all(l.tile).filterIsInstance<android.widget.TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
        val whole = texts(laid(5800f))
        val fractional = texts(laid(5799.7f))
        assertEquals(2, fractional.size)
        whole.forEach { assertEquals("${it.text} at a whole top", 0f, it.translationY, 0.001f) }
        assertEquals("the name, a px up", -1f, fractional[0].translationY, 0.001f)
        assertEquals("the state, where it was", 0f, fractional[1].translationY, 0.001f)
    }

    @Test
    fun aVerticalTilesNameAndStateFollowItsExactTop() {
        // #3439: a vertical tile in a fractional cell snaps its name and state baselines from the card's exact top
        // (`round_half_up(f + base) - round_half_up(base)`), leaving a whole top byte-identical.
        // Measured on main's b726a/tile-vertical-in-stack (1.5x): GeckoView puts the primary line box at 83.5 px
        // (text top 87.3, baseline 107.3) and secondary at 117.1 px (text top 116.9, baseline 133.9).
        val card = """{"type": "tile", "entity": "sensor.lounge", "vertical": true}"""
        fun texts(top: Float, rows: Int = 0, layout: String? = null) = all(laid(top, card, rows, cardLayout = layout).tile)
            .filterIsInstance<android.widget.TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
        // Whole top stays byte-identical (0 shift) in both content-sized and fixed-row vertical tiles.
        texts(5800f, rows = 0).forEach { assertEquals("${it.text} at whole top (stack/auto)", 0f, it.translationY, 0.001f) }
        texts(5800f, rows = 2, layout = "grid").forEach { assertEquals("${it.text} at whole top (2-row slot)", 0f, it.translationY, 0.001f) }
        // Content-sized vertical tile (rows: auto / stack):
        //   name baseline 107.3: at +0.3 -> 107.6 rounds to 108 (+1 px); at -0.3 -> 107.0 stays 107 (0 px).
        //   state baseline 133.9: at -0.45 -> 133.45 rounds to 133 (-1 px); at +0.3 -> 134.2 stays 134 (0 px).
        // Without line ascent (using lineTop 83.5 / 117.1), +0.3 would leave name at 0 and -0.3 would shift name -1,
        // and -0.45 would leave state at 0 while +0.4 would shift state +1.
        val plus30 = texts(5800.3f, rows = 0)
        assertEquals("vertical name at +0.3", 1f, plus30[0].translationY, 0.001f)
        assertEquals("vertical state at +0.3", 0f, plus30[1].translationY, 0.001f)
        val minus30 = texts(5799.7f, rows = 0)
        assertEquals("vertical name at -0.3", 0f, minus30[0].translationY, 0.001f)
        assertEquals("vertical state at -0.3", 0f, minus30[1].translationY, 0.001f)
        val minus45 = texts(5799.55f, rows = 0)
        assertEquals("vertical name at -0.45", 0f, minus45[0].translationY, 0.001f)
        assertEquals("vertical state at -0.45", -1f, minus45[1].translationY, 0.001f)
        val plus40 = texts(5800.4f, rows = 0)
        assertEquals("vertical state at +0.4", 0f, plus40[1].translationY, 0.001f)
        // Fixed 2-row sections vertical tile (`cardLayout = "grid"` -> fixedInfo = true):
        // primary top 89.4 (baseline 113.2 -> +1 at +0.35), secondary top 133.2 (baseline 150.0 -> 0 at +0.35).
        val fixedPlus = texts(5800.35f, rows = 2, layout = "grid")
        assertEquals("2-row vertical name at +0.35", 1f, fixedPlus[0].translationY, 0.001f)
        assertEquals("2-row vertical state at +0.35", 0f, fixedPlus[1].translationY, 0.001f)
    }

    // Grok's #3298 review: the offset from CSS lengths, not the laid px. Every case below has the tile at a whole 5800, .3
    // above it (5799.7) and .4 below it (5800.4), and GeckoView's svg origin at round_half_up(fraction + exact offset).

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-420dpi")
    fun at2625TheOffsetIsTheCssOnesNotTheLaidPx() {
        // 65 CSS px at 2.625: 170.625. round_half_up(170.325) is 170, a px up; the laid px ((42 x 2.625) truncated to 110,
        // 12 px to 31) gave 170.875, whose 170.575 rounds to 171, where it's drawn at a whole top.
        assertEquals(2.625f, dp, 0.001f)
        assertEquals(listOf(0f, -1f, 0f), shifts())
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-xhdpi")
    fun at2xTheOffsetIsWhole() {
        // 65 CSS px at 2x: 130, whole, so no fraction under half a px moves the graph.
        assertEquals(listOf(0f, 0f, 0f), shifts())
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-xxhdpi")
    fun at3xTheOffsetIsWhole() {
        // 195 at 3x.
        assertEquals(listOf(0f, 0f, 0f), shifts())
    }

    @Test
    fun aCardModPaddingIsInTheOffset() {
        // `ha-card { padding: 5px }` at 1.5x: 120 - 1 - 5 - 12 - 42 = 60 CSS px, 90, whole: the graph stays at all three.
        val card = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}],
            "card_mod": {"style": "ha-card { padding: 5px; }"}}"""
        assertEquals("the card's padding", 7, laid(5800f, card).tile.paddingBottom)
        assertEquals(listOf(0f, 0f, 0f), shifts(card))
    }

    @Test
    fun noBorderIsNotInTheOffset() {
        // `ha-card { border: none }` at 1.5x: 120 - 12 - 42 = 66 CSS px, 99, whole.
        val card = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}],
            "card_mod": {"style": "ha-card { border: none; }"}}"""
        assertEquals("no border drawn", 0, laid(5800f, card).tile.drawnBorderSides[3])
        assertEquals(listOf(0f, 0f, 0f), shifts(card))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-420dpi")
    fun aFeatureUnderTheGraphIsInTheOffset() {
        // Two graphs in three rows (184 CSS px) at 2.625: the top one at 184 - 1 - 2 x 54 = 75 CSS px, 196.875, the
        // bottom one at 129, 338.625. At 5799.7 the top one rounds 196.575 to 197, where it is; the bottom one 338.325 to
        // 338, a px up. At 5800.4 the top one is 197.275, 197; the bottom one 339.025, 339.
        val card = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}, {"type": "trend-graph"}]}"""
        val at = listOf(5800f, 5799.7f, 5800.4f).map { top -> drawnAll(laid(top, card, 3)).map { it.distinct().single() + 0f } }
        assertEquals("the top graph", listOf(0f, 0f, 0f), at.map { it[0] })
        assertEquals("the bottom graph", listOf(0f, -1f, 0f), at.map { it[1] })
    }

    @Test
    fun anInlineGraphIsDrawnWhereItIsLaidOut() {
        // `features_position: inline` in one 56 px row: the graph sits beside the info, centred in the row, not over the
        // card's bottom padding. Its offset there isn't the features' (that would be 56 - 1 - 12 - 42 = 1 CSS px).
        val card = """{"type": "tile", "entity": "sensor.lounge", "features_position": "inline", "features": [{"type": "trend-graph"}]}"""
        assertEquals(listOf(0f, 0f, 0f), shifts(card, rows = 1))
    }

    @Test
    fun hideStateMovesNeitherTheGraphNorTheState() {
        // hide_state drops the state line from the info; the features under it don't move, so the graph shifts as it does
        // with the state shown, and the state, gone, isn't moved.
        val card = """{"type": "tile", "entity": "sensor.lounge", "hide_state": true, "features": [{"type": "trend-graph"}]}"""
        assertEquals(listOf(0f, -1f, 0f), shifts(card))
        val shown = all(laid(5799.7f, card).tile).filterIsInstance<android.widget.TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
        assertEquals("only the name is shown", 1, shown.size)
    }

    @Test
    fun aVerticalTilesGraphSitsOverTheSameBottom() {
        // A vertical tile in three rows at 1.5x: its features sit at the card's bottom as a horizontal tile's do, the graph
        // at 184 - 1 - 12 - 42 = 129 CSS px, 193.5: a px up at 5799.7, where it is at 5800.4 (193.9 rounds to 194).
        val card = """{"type": "tile", "entity": "sensor.lounge", "vertical": true, "features": [{"type": "trend-graph"}]}"""
        assertEquals(listOf(0f, -1f, 0f), shifts(card, rows = 3))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-280dpi")
    fun at175TheSlotsOffsetSnaps() {
        // 65 CSS px at 1.75x: 113.75. At 5799.7, 113.45 rounds to 113, a px up; at 5800.4, 114.15 to 114, where it is.
        assertEquals(1.75f, dp, 0.001f)
        assertEquals(listOf(0f, -1f, 0f), shifts())
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-360dpi")
    fun at225TheSlotsOffsetSnaps() {
        // 146.25 at 2.25x: at 5799.7, 145.95 rounds to 146, where it is; at 5800.4, 146.65 to 147, a px down.
        assertEquals(2.25f, dp, 0.001f)
        assertEquals(listOf(0f, 0f, 1f), shifts())
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-440dpi")
    fun at275TheSlotsOffsetSnaps() {
        // 178.75 at 2.75x: 178.45 rounds to 178, a px up; 179.15 to 179.
        assertEquals(2.75f, dp, 0.001f)
        assertEquals(listOf(0f, -1f, 0f), shifts())
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-420dpi")
    fun theThemesRowHeightIsTheSlotsCssHeightNotItsLaidPx() {
        // Grok's #3298 review: `--ha-section-grid-row-height: 50px`, two rows over the 8 px gap: 108 CSS px, 283.5 at
        // 2.625x, laid out at 284. The graph is at 283.5 - 55 x 2.625 = 139.125, not the laid px' 139.625: at 5799.7,
        // 138.825 rounds to 139, where it is; at 5800.4, 139.525 to 140.
        assertEquals(284, laid(5800f, rows = 2, rowHeight = 50f).tile.height)
        assertEquals(listOf(0f, 0f, 1f), shifts(rows = 2, rowHeight = 50f))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-280dpi")
    fun aTileAtItsContentsHeightIsDrawnWhereItIsLaidOut() {
        // `rows: auto`: HA sums the tile's height from its content (56 + 42 + 12 = 110 CSS px, 192.5 at 1.75x), which the
        // view (98 + 73 + 21 = 192) doesn't know exactly: no shift, as before #3298, where the laid px gave a wrong one.
        assertEquals(listOf(0f, 0f, 0f), shifts(rows = 0))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-360dpi")
    fun aTileInAStackIsDrawnWhereItIsLaidOut() {
        // A vertical tile, then the graph's tile, in a stack (ExactStackColumn): the graph's tile isn't in a sections slot,
        // so it has no slot CSS height (fixedExact) to take its offset from. No shift at 2.25x.
        val at = listOf(5800f, 5799.7f, 5800.4f).map { top ->
            val vertical = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "sensor.lounge", "vertical": true}""")))
            val tile = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject(GRAPH)))
            val above = Above(activity, top)
            val stack = ExactStackColumn(activity).apply {
                addView(above, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(vertical, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(tile, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            pass(stack)
            drawn(Laid(HaGridLayout(activity, 1, 0, 0, false), above, tile)).distinct().single() + 0f
        }
        assertEquals(listOf(0f, 0f, 0f), at)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-280dpi")
    fun aTileInAStackInASectionsSlotIsDrawnWhereItIsLaidOut() {
        // Grok's #3298 review: the slot's params sit on the stack, not on the tile, so the tile has no slot CSS height of
        // its own: no shift at 1.75x, where a slot tile's graph would move a px at 5799.7 (113.45 rounds to 113).
        val at = listOf(5800f, 5799.7f, 5800.4f).map { top ->
            val tile = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject(GRAPH)))
            val above = Above(activity, top)
            val stack = ExactStackColumn(activity).apply {
                addView(tile, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            val grid = HaGridLayout(activity, 1, 0, 0, false).apply {
                addView(above, HaGridLayout.LayoutParams(1))
                addView(stack, HaGridLayout.LayoutParams.slot(1, 120f, dp, rowSpan = 2))
            }
            pass(grid)
            drawn(Laid(grid, above, tile)).distinct().single() + 0f
        }
        assertEquals(listOf(0f, 0f, 0f), at)
    }

    @Test
    fun aCardModMinHeightLeavesTheGraphWhereItIsLaidOut() {
        // Grok's #3298 review: `min-height: 200px` grows HA's card past its 120 px slot, which the view doesn't follow:
        // no shift, as on main, on `ha-card` or `:host`.
        for (style in listOf("ha-card { min-height: 200px; }", ":host { min-height: 200px; }")) {
            val card = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}], "card_mod": {"style": "$style"}}"""
            assertEquals(style, listOf(0f, 0f, 0f), shifts(card))
        }
        // A zero minimum grows nothing: the slot's offset, a px up at 5799.7.
        val zero = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}], "card_mod": {"style": "ha-card { min-height: 0; }"}}"""
        assertEquals(listOf(0f, -1f, 0f), shifts(zero))
    }

    @Test
    fun aCardModHeightOrPositionLeavesTheGraphWhereItIsLaidOut() {
        // `:host { height }` sizes the card as `ha-card`'s does; `position: absolute` takes it out of its slot; `height:
        // auto` is its content's height (110 CSS px), not the slot's 120: none has the slot's offset.
        for (style in listOf(":host { height: 200px; }", "ha-card { position: absolute; }", "ha-card { height: auto; }")) {
            val card = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}], "card_mod": {"style": "$style"}}"""
            assertEquals(style, listOf(0f, 0f, 0f), shifts(card))
        }
    }

    @Test
    fun aCardModHeightLeavesTheGraphWhereItIsLaidOut() {
        // An in-flow card_mod `height` sizes HA's card past its slot, which the view doesn't follow: no shift.
        val card = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}],
            "card_mod": {"style": "ha-card { height: 200px; }"}}"""
        assertEquals(listOf(0f, 0f, 0f), shifts(card))
    }

    private companion object {
        const val GRAPH = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}]}"""
    }
}
