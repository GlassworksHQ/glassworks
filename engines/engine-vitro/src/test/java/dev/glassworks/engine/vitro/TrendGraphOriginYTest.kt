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
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.drawnBaseline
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
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.testing.RepoFiles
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
import kotlin.math.floor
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

    private fun baselines(tile: TileCardView) = listOf(tile.titleView, tile.stateView).map { text ->
        generateSequence(text as View) { it.parent as? View }.takeWhile { it !== tile }.sumOf { it.top } +
            text.drawnBaseline + text.translationY.toInt()
    }

    @Test
    fun theNameFollowsTheTilesExactTopAndTheStateStays() {
        // The graph and gap leave 66 CSS px for the info. At 1.5x the baselines are 45.7 and 72.3 px.
        // The device run's w498 tile at 5799.7: GeckoView's name a px higher than at a whole 5800, its state where it was.
        assertEquals(listOf(46, 72), baselines(laid(5800f).tile))
        assertEquals(listOf(45, 72), baselines(laid(5799.7f).tile))
    }

    @Test
    fun horizontalFixedRowsCenterOnlyTheLinesThatTakeSpace() {
        // At 1.5x the state baseline is 6 device px below its center. The graph leaves 66 CSS px
        // for the labels instead of 56. A name above the state moves its center down by 11.2 CSS px.
        for (graph in listOf(false, true)) {
            val card = JSONObject(GRAPH)
            if (!graph) card.remove("features")
            for (name in listOf("", org.json.JSONArray(), "Lounge")) {
                card.put("name", name)
                val tile = laid(120.25f, card.toString(), if (graph) 2 else 1, cardLayout = "grid").tile
                val named = name == "Lounge"
                assertEquals(if (named) View.VISIBLE else View.GONE, tile.titleView.visibility)
                assertEquals(View.VISIBLE, tile.stateView.visibility)
                val center = (if (graph) 33.0 else 28.0) + if (named) 11.2 else 0.0
                assertEquals(card.toString(), floor(0.25 + center * 1.5 + 6.0 + 0.5).toInt(), baselines(tile).last())
            }
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-213dpi")
    fun fixedRowsCenterBothTileLinesBeforeRounding() = fixedRows(60.0 / 45, 6.5, 5.5)

    @Test
    @Config(qualifiers = "w2160dp-h1440dp-land-ldpi")
    fun aFractionalBorderCannotShrinkTheInfoRowBelowItsMinimum() {
        // #4339. The 1 device px border less the 0.75 px negative margin leaves 41.5 px, but
        // ha-tile-container's .content is at least 56 CSS px (42 device px), starting 0.25 px in.
        // The two centers at 15.85 and 29.65 plus Roboto's 3.5 and 3 put the baselines at 19 and 33.
        val card = """{"type":"tile","entity":"sensor.lounge"}"""
        for (f in listOf(0f, -0.375f, 0.35f)) {
            val tile = laid(120f + f, card, 1, cardLayout = "grid").tile
            val expected = listOf(19.35, 32.65).map { floor(f + it + 0.5).toInt() }
            assertEquals("0.75 at $f", expected, baselines(tile))
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-213dpi")
    fun aTallStateFontStillFollowsTheFixedRow() {
        val card = """{"type":"tile","entity":"sensor.lounge","vertical":true}"""
        val laid = laid(120f, card, 2, cardLayout = "grid")
        val state = laid.tile.stateView as GeckoCutText
        val font = Typeface.createFromFile(RepoFiles.root.resolve("engines/engine-vitro/src/test/parity/fixtures/fonts/pacifico.ttf"))
        CssLineBoxSpan.registerWebFace(1000, 1303, -453, 1303, -453, 0, true, font)
        state.typeface = font
        pass(laid.grid)
        assertTrue(state.lineBoxShiftPx != 0)
        // Pacifico at 16 device px has ascent 21 and descent 7. The line center is 96 CSS px down.
        assertEquals(135, baselines(laid.tile).last())
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-420dpi")
    fun fixedRowsUseGeckosScaleForTheLineCenters() = fixedRows(60.0 / 23, 12.5, 11.0)

    private fun fixedRows(scale: Double, nameOffset: Double, stateOffset: Double) {
        // #4565. ha-tile-info centers 22.4 + 14.4 CSS px in 56. In 120, ha-tile-container
        // centers 36 + 2 + 32 + 2 + 14.4, with the name centered in its 32 px reservation.
        // GeckoView uses 45 or 23 app units to a device px. Roboto's baseline offsets are already in device px.
        for (vertical in listOf(false, true)) {
            val card = """{"type":"tile","entity":"sensor.lounge","vertical":$vertical}"""
            val centers = if (vertical) listOf(70.8, 96.0) else listOf(20.8, 39.2)
            for (f in listOf(0f, -0.375f, 0.35f)) {
                val tile = laid(120f + f, card, if (vertical) 2 else 1, cardLayout = "grid").tile
                val expected = centers.zip(listOf(nameOffset, stateOffset)) { center, offset ->
                    floor(f + center * scale + offset + 0.5).toInt()
                }
                assertEquals("vertical=$vertical at $f", expected, baselines(tile))
            }
        }
    }

    @Test
    fun aVerticalTilesNameAndStateFollowItsExactTop() {
        // #3439: a vertical tile snaps its name and state baselines from the card's exact top.
        // Measured on main's b726a/tile-vertical-in-stack (1.5x): GeckoView puts the primary line box at 83.5 px
        // (text top 87.3, baseline 107.3) and secondary at 117.1 px (text top 116.9, baseline 133.9).
        val card = """{"type": "tile", "entity": "sensor.lounge", "vertical": true}"""
        fun texts(top: Float, rows: Int = 0, layout: String? = null) = all(laid(top, card, rows, cardLayout = layout).tile)
            .filterIsInstance<android.widget.TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
        // At its own height, in a stack or `rows: auto`: both baselines where GeckoView draws them, at a whole top too, where
        // main had them a px low (#3502).
        fun drawn(top: Float): List<Int> {
            val tile = laid(top, card, 0).tile
            return all(tile).filterIsInstance<android.widget.TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }.map { t ->
                generateSequence(t as View) { it.parent as? View }.takeWhile { it !== tile }.sumOf { it.top } + t.baseline + t.translationY.toInt()
            }
        }
        for (f in listOf(0.0, 0.3, 0.4, -0.3, -0.45)) {
            // From the tile's drawn top, 5800: at +0.3 the name is at 107.6, 108; at -0.45 the state is at 133.45, 133.
            assertEquals("at $f", listOf(107.3, 133.9).map { floor(f + it + 0.5).toInt() }, drawn(5800f + f.toFloat()))
        }
        // In fixed rows a whole top stays byte-identical.
        texts(5800f, rows = 2, layout = "grid").forEach { assertEquals("${it.text} at whole top (2-row slot)", 0f, it.translationY, 0.001f) }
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
    fun at175AContentSizedTileSnapsItsGraph() {
        // #3444: `rows: auto` has content height 56 + 42 + 12 = 110 CSS px (192.5 at 1.75x, laid at 190/192).
        // Graph top from CSS lengths: (110 - 1 - 54) * 1.75 = 55 * 1.75 = 96.25.
        // At f = -0.3 -> 95.95 rounds to 96 (0); at f = +0.4 -> 96.65 rounds to 97 (+1).
        assertEquals(1.75f, dp, 0.001f)
        assertEquals(listOf(0f, 0f, 1f), shifts(rows = 0))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-360dpi")
    fun at225AContentSizedTileSnapsItsGraph() {
        // #3444: 55 * 2.25 = 123.75. At f = -0.3 -> 123.45 rounds to 123 (-1); at f = +0.4 -> 124.15 rounds to 124 (0).
        assertEquals(2.25f, dp, 0.001f)
        assertEquals(listOf(0f, -1f, 0f), shifts(rows = 0))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-420dpi")
    fun at2625AContentSizedTileSnapsItsGraph() {
        // #3444: 55 * 2.625 = 144.375. At f = -0.3 -> 144.075 rounds to 144 (0); at f = +0.4 -> 144.775 rounds to 145 (+1).
        assertEquals(2.625f, dp, 0.001f)
        assertEquals(listOf(0f, 0f, 1f), shifts(rows = 0))
    }

    @Test
    fun at15ATileInAStackAfterAHeadingSnapsItsGraph() {
        // #3444: at 1.5x, heading is 25.6 * 1.5 = 38.4 dev px (adds +0.4 fraction), and the horizontal graph tile's
        // border-aware CSS height (110 * 1.5 - 1 = 164.0) matches its measured 164 within ExactHeight's 1 px slack.
        // Graph offset: b_top (1) + 55 * 1.5 = 83.5.
        //   above 5800.0 -> 5838.4 (f = +0.4) -> 83.9 -> 84 (0)
        //   above 5799.5 -> 5837.9 (f = -0.1) -> 83.4 -> 83 (-1)
        //   above 5800.4 -> 5838.8 (f = -0.2) -> 83.3 -> 83 (-1)
        assertEquals(listOf(0f, -1f, -1f), stackAfterHeadingShifts(listOf(5800f, 5799.5f, 5800.4f)))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-360dpi")
    fun at225ATileInAStackAfterAHeadingSnapsItsGraph() {
        // #3444: at 2.25x, heading is 25.6 * 2.25 = 57.6 dev px (adds -0.4 fraction), and the horizontal graph tile's
        // border-aware CSS height (110 * 2.25 - 0.5 = 247.0) matches its measured 247 within ExactHeight's 1 px slack.
        // Graph offset: b_top (2) + 55 * 2.25 = 125.75.
        //   above 5800.0 -> 5857.6 (f = -0.4) -> 125.35 -> 125 (-1)
        //   above 5799.7 -> 5857.3 (f = +0.3) -> 126.05 -> 126 (0)
        //   above 5800.4 -> 5858.0 (f =  0.0) -> 125.75 -> 126 (0)
        assertEquals(listOf(-1f, 0f, 0f), stackAfterHeadingShifts(listOf(5800f, 5799.7f, 5800.4f)))
    }

    private fun stackAfterHeadingShifts(tops: List<Float>): List<Float> = tops.map { top ->
        val heading = dev.glassworks.engine.vitro.cards.HeadingCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "heading", "heading": "Climate"}""")))
        val tile = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject(GRAPH)))
        val above = Above(activity, top)
        val stack = ExactStackColumn(activity).apply {
            addView(above, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(heading, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(tile, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        pass(stack)
        drawn(Laid(HaGridLayout(activity, 1, 0, 0, false), above, tile)).distinct().single() + 0f
    }

    @Test
    fun aTileWithFeaturesReportsItsExactHeightToCardsBelowItInAStack() {
        // #3444: at 1.5x, a vertical tile with a trend graph has CSS height (102.8 + 54) * 1.5 + (2 - 3) = 234.2 dev px
        // (measured 235, diff 0.8 < 1 px slack; adds +0.2 fraction).
        // Second graph tile below it (horizontal, b_top (1) + 55 * 1.5 = 83.5):
        //   above 5800.0 -> 6034.2 (f = +0.2) -> 83.7 -> 84 (0)
        //   above 5799.5 -> 6033.7 (f = -0.3) -> 83.2 -> 83 (-1)
        //   above 5800.4 -> 6034.6 (f = -0.4) -> 83.1 -> 83 (-1)
        val verticalGraph = """{"type": "tile", "entity": "sensor.lounge", "vertical": true, "features": [{"type": "trend-graph"}]}"""
        val at = listOf(5800f, 5799.5f, 5800.4f).map { top ->
            val first = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject(verticalGraph)))
            val second = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject(GRAPH)))
            val above = Above(activity, top)
            val stack = ExactStackColumn(activity).apply {
                addView(above, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(first, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(second, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            pass(stack)
            assertEquals("first tile exact CSS height at 1.5x", 234.2f, first.exactHeightPx, 0.01f)
            drawn(Laid(HaGridLayout(activity, 1, 0, 0, false), above, second)).distinct().single() + 0f
        }
        assertEquals(listOf(0f, -1f, -1f), at)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-280dpi")
    fun at175ATileInAStackInASectionsSlotSnapsFromContentHeight() {
        // #3444: inside a stack in a sections slot, the tile is content-sized (110 CSS px = 192.5 at 1.75x):
        // graph offset 55 * 1.75 = 96.25 -> [0, 0, +1] at [0, -0.3, +0.4].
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
        assertEquals(listOf(0f, 0f, 1f), at)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-360dpi")
    fun masonryCardColumnCarriesYFractionsToTrendGraphTiles() {
        // #3444: CardColumn (masonry & sidebar columns) must carry CarrierY fractions so a graph tile under a heading
        // (25.6 * 2.25 = 57.6 dev px -> -0.4 fraction) receives its true fractional top.
        val at = listOf(5800f, 5799.7f, 5800.4f).map { top ->
            val heading = dev.glassworks.engine.vitro.cards.HeadingCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "heading", "heading": "Climate"}""")))
            val tile = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject(GRAPH)))
            val above = Above(activity, top)
            val col = dev.glassworks.engine.vitro.ui.CardColumn(activity, 0, 0).apply {
                addView(above, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(heading, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(tile, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            pass(col)
            drawn(Laid(HaGridLayout(activity, 1, 0, 0, false), above, tile)).distinct().single() + 0f
        }
        assertEquals(listOf(-1f, 0f, 0f), at)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-360dpi")
    fun aPanelViewTileUnderAHeadingSnapsFromContentHeight() {
        // #3444: a real `type: "panel"` view holding a vertical-stack of a heading (25.6 * 2.25 = 57.6 -> f = -0.4)
        // above a content-sized graph tile (55 * 2.25 = 123.75; at f = -0.4 -> 123.35 -> 123, shift = -1). On main,
        // non-grid tiles return NaN from exactTopIn, so originShiftForTests stays 0.
        val view = dev.glassworks.engine.vitro.ui.VitroView(activity, ctx().store, 0xFF000000.toInt())
        view.useTestSession(accessToken = { FakeHaServer.TOKEN })
        view.holdFirstBuildForStatesMs = 0
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "panel", "cards": [
            {"type": "vertical-stack", "cards": [
                {"type": "heading", "heading": "Climate"},
                {"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}]}
            ]}
        ]}]}""")), null)
        ShadowLooper.idleMainLooper()
        pass(view)
        val tile = all(view).filterIsInstance<TileCardView>().single()
        val graph = all(tile).filterIsInstance<TrendGraphFeatureView>().single()
        assertEquals("heading leaves panel stack tile at -0.4 fraction", -0.4f, dev.glassworks.engine.vitro.ui.ExactOrigin.ofY(tile), 0.01f)
        assertEquals(-1, graph.originShiftForTests)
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
    fun positionAbsoluteSkipsSnapWhileRelativeAndStickyStillSnap() {
        // #3444: only `fixed`/`absolute` skip the snap; `position: relative` and `sticky` offsets are ignored by it.
        val absCard = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}], "card_mod": {"style": "ha-card { position: absolute; }"}}"""
        assertEquals(listOf(0f, 0f, 0f), shifts(absCard))
        for (style in listOf("ha-card { position: relative; top: 10px; }", "ha-card { position: sticky; top: 10px; }")) {
            val card = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}], "card_mod": {"style": "$style"}}"""
            assertEquals(style, listOf(0f, -1f, 0f), shifts(card))
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-280dpi")
    fun inFlowCardModHeightIsAppliedAndSnapsItsGraph() {
        // #3444: in-flow literal `height: 150px` on `ha-card` or `:host` sizes the tile to 150 CSS px (263 dev px at
        // 1.75x) and snaps the graph at (150 - 1 - 54) * 1.75 = 95 * 1.75 = 166.25 -> [0, 0, +1].
        for (style in listOf("ha-card { height: 150px; }", ":host { height: 150px; }")) {
            val card = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}], "card_mod": {"style": "$style"}}"""
            assertEquals(style, 263, laid(5800f, card, rows = 2).tile.height)
            assertEquals(style, listOf(0f, 0f, 1f), shifts(card, rows = 2))
        }
        // `height: auto` uses content height (110 CSS px -> 55 * 1.75 = 96.25 -> [0, 0, +1]), not the 120 px slot.
        val autoCard = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}], "card_mod": {"style": "ha-card { height: auto; }"}}"""
        assertEquals(listOf(0f, 0f, 1f), shifts(autoCard, rows = 2))
        // Non-literal height expressions still skip the snap safely.
        val calcCard = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}], "card_mod": {"style": "ha-card { height: calc(100% - 10px); }"}}"""
        assertEquals(listOf(0f, 0f, 0f), shifts(calcCard, rows = 2))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-360dpi")
    fun aHeadingAboveASectionsAutoTilePropagatesItsFractionalHeightToTheGraph() {
        // #3444: a heading's 25.6 CSS px title is 57.6 dev px at 2.25x (f = -0.4 on the `rows: auto` tile below it).
        // Content-sized graph offset is 55 * 2.25 = 123.75 -> at f = -0.4 snaps to 123 (-1). On main, `rows: auto`
        // returns NaN from exactTopIn, leaving originShiftForTests at 0.
        val view = dev.glassworks.engine.vitro.ui.VitroView(activity, ctx().store, 0xFF000000.toInt())
        view.useTestSession(accessToken = { FakeHaServer.TOKEN })
        view.holdFirstBuildForStatesMs = 0
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "sections", "max_columns": 1, "sections": [{"type": "grid", "cards": [
            {"type": "heading", "heading": "Climate"},
            {"type": "tile", "entity": "sensor.lounge", "grid_options": {"rows": "auto"}, "features": [{"type": "trend-graph"}]}
        ]}]}]}""")), null)
        ShadowLooper.idleMainLooper()
        pass(view)
        val tile = all(view).filterIsInstance<TileCardView>().single()
        val graph = all(tile).filterIsInstance<TrendGraphFeatureView>().single()
        assertEquals("heading leaves auto tile at -0.4 fraction", -0.4f, dev.glassworks.engine.vitro.ui.ExactOrigin.ofY(tile), 0.01f)
        assertEquals(-1, graph.originShiftForTests)
    }

    @Test
    fun stretchedAutoTileInRealSectionsGridDoesNotFlipBetweenExactAndNanOnSiblingRelayout() {
        // Review finding 1: HaGridLayout(stretch = true) stretches a `rows: auto` tile (bare or inside a MATCH_PARENT
        // visibility/margin wrapper) to its taller sibling; when a sibling requests a second layout pass, the cached
        // natural exact height must stay stable instead of flipping to NaN from the stretched child's measure.
        for (wrapped in listOf(false, true)) {
            val vertical = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "sensor.lounge", "vertical": true}""")))
            val child: View = if (wrapped) {
                android.widget.FrameLayout(activity).apply {
                    addView(vertical, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }
            } else {
                vertical
            }
            val sibling = Above(activity, 170.4f)
            val below = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "sensor.lounge"}""")))
            val grid = HaGridLayout(activity, 2, 0, 0, stretch = true).apply {
                addView(child, HaGridLayout.LayoutParams(1))
                addView(sibling, HaGridLayout.LayoutParams(1))
                addView(below, HaGridLayout.LayoutParams(2))
            }
            pass(grid)
            val firstBelowTop = below.top
            val firstBelowFrac = dev.glassworks.engine.vitro.ui.ExactOrigin.ofY(below)
            assertEquals("wrapped=$wrapped: row 0 exact height 170.4 puts row 1 at +0.4", 0.4f, firstBelowFrac, 0.01f)
            // Sibling requests a second pass while `child` is untouched and still measured at its stretched 170 px height.
            sibling.requestLayout()
            pass(grid)
            assertEquals("wrapped=$wrapped: row 1 top stays stable", firstBelowTop, below.top)
            assertEquals("wrapped=$wrapped: row 1 fraction does not flip to 0 (NaN)", firstBelowFrac, dev.glassworks.engine.vitro.ui.ExactOrigin.ofY(below), 0.01f)
        }
    }

    @Test
    fun percentageHeightAndNonExceedingMinHeightPreserveExactHeight() {
        // Review finding 2: `height: 100%` under an auto-height parent acts as `auto`, and `min-height` below content
        // height is a no-op — four vertical tiles with `height: 100%` in a stack must match plain vertical tiles.
        fun fourthTop(style: String?): Int {
            val extra = style?.let { """, "card_mod": {"style": "$it"}""" }.orEmpty()
            val stack = ExactStackColumn(activity)
            val tiles = (0 until 4).map {
                TileCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "sensor.lounge", "vertical": true$extra}"""))).also { t ->
                    t.applyCardMod(t.config)
                    stack.addView(t, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
            }
            pass(stack)
            return tiles[3].top
        }
        val plain = fourthTop(null)
        assertEquals("height: 100% under auto-height stack matches plain", plain, fourthTop("ha-card { height: 100%; }"))
        assertEquals("min-height: 40px below content matches plain", plain, fourthTop("ha-card { min-height: 40px; }"))
        // And a graph tile with `height: 100%` (content-sized or 2-row slot) or `min-height: 40px` still snaps.
        val pctGraph = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}], "card_mod": {"style": "ha-card { height: 100%; }"}}"""
        assertEquals(listOf(0f, -1f, 0f), shifts(pctGraph, rows = 0))
        assertEquals(listOf(0f, -1f, 0f), shifts(pctGraph, rows = 2))
        val smallMinGraph = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}], "card_mod": {"style": "ha-card { min-height: 40px; }"}}"""
        assertEquals(listOf(0f, -1f, 0f), shifts(smallMinGraph, rows = 2))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-280dpi")
    fun maxHeightLeavesHeightSpecUnchangedAndSkipsGraphSnap() {
        // Review finding 5: `height: 200px; max-height: 120px` must not override the measure spec to 200 px (350 dev px
        // at 1.75x) and overlap the next card; leave the slot spec unchanged and skip the snap.
        val card = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}], "card_mod": {"style": "ha-card { height: 200px; max-height: 120px; }"}}"""
        assertEquals("keeps 2-row 120 CSS px slot (210 dev px), not 200 px (350)", Math.round(120f * dp), laid(5800f, card, rows = 2).tile.height)
        assertEquals(listOf(0f, 0f, 0f), shifts(card, rows = 2))
        // Non-constraining `max-height` above a literal `height` keeps the height and snaps the graph (#3466 review).
        val uncapped = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}], "card_mod": {"style": "ha-card { height: 150px; max-height: 300px; }"}}"""
        assertEquals(263, laid(5800f, uncapped, rows = 2).tile.height)
        assertEquals(listOf(0f, 0f, 1f), shifts(uncapped, rows = 2))
    }

    @Test
    fun nonConstrainingMaxHeightKeepsGraphShiftWhileCappingOrNonLiteralSkips() {
        // #3466 review: a 120 px 2-row graph tile with `max-height: 300px` at 1.5x keeps its -1 px shift at f = -0.3;
        // a capping or non-literal `max-height` still skips.
        val highMax = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}], "card_mod": {"style": "ha-card { max-height: 300px; }"}}"""
        assertEquals(listOf(0f, -1f, 0f), shifts(highMax, rows = 2))
        val capMax = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}], "card_mod": {"style": "ha-card { max-height: 80px; }"}}"""
        assertEquals(listOf(0f, 0f, 0f), shifts(capMax, rows = 2))
        val pctMax = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}], "card_mod": {"style": "ha-card { max-height: 50%; }"}}"""
        assertEquals(listOf(0f, 0f, 0f), shifts(pctMax, rows = 2))
    }

    private companion object {
        const val GRAPH = """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}]}"""
    }
}
