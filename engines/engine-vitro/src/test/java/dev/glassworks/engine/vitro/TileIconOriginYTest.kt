/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import kotlin.math.floor
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * A tile's icon glyph under a fractional card top, as GeckoView draws it (#3277). #3285's device run (50690721422) read
 * the svg 24.125 device px under the tile's top at 1.5x on nine screens; `sections-sidebar-tabs`' Back door tile sits
 * at 86.4, so GeckoView draws its glyph at round_half_up(110.525) = 111 and Vitro's whole-px card drew it at 110. The
 * shape, the border and the text stay where they were. Tiles in sections rows take a fixed number of rows (`.fit-rows`).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // the font's real metrics: the svg's inset comes from them
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TileIconOriginYTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp get() = activity.resources.displayMetrics.density

    private fun ctx(
        haConfig: JSONObject = JSONObject(),
        fontScale: Float = 1f,
        theme: ThemeCatalog? = null,
        themeName: String = "Large",
        pageTheme: (() -> dev.glassworks.engine.vitro.theme.ResolvedTheme)? = null,
    ) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, haConfig = { haConfig },
        store = EntityStore().apply { putLocal(EntityState("lock.back_door", "locked", mapOf("friendly_name" to "Back door"))) },
        theme = (if (theme == null) ThemeResolver.resolve(ThemeCatalog(), true) else ThemeResolver.resolve(theme, true, themeName)).copy(fontScale = fontScale),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    ).let { c -> if (pageTheme == null) c else VitroCardContext(c.session, c.scope.copy(build = c.scope.build.copy(pageTheme = pageTheme))) }

    /** A block [exact] device px tall above the tile: a heading whose exact height puts the tile's top where it says. */
    private class Above(context: android.content.Context, var exact: Float) : View(context), ExactHeight {
        override val exactHeightPx get() = exact
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Math.round(exact))
    }

    private fun field(t: TileCardView, name: String): View =
        TileCardView::class.java.getDeclaredField(name).apply { isAccessible = true }.get(t) as View

    private fun topIn(v: View, ancestor: View): Int = if (v === ancestor) 0 else v.top + topIn(v.parent as View, ancestor)

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun rhu(x: Double) = floor(x + 0.5).toInt()

    /** The tile's bounds in its grid: the card's border box, which a fraction must not move or resize. */
    private fun bounds(l: Laid) = listOf(l.tile.left, l.tile.top, l.tile.right, l.tile.bottom)

    private class Laid(val root: ViewGroup, val above: Above, val tile: TileCardView)

    private fun tile(vertical: Boolean = false) = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject(
        """{"type": "tile", "entity": "lock.back_door"${if (vertical) ", \"vertical\": true" else ""}}""")))

    /** A sections grid's column: the block above, then the tile in [rows] fixed 56 px rows (8 px gaps between them). */
    private fun laid(aboveExact: Float, rows: Int = 1, vertical: Boolean = false): Laid {
        val t = tile(vertical)
        val above = Above(activity, aboveExact)
        val grid = HaGridLayout(activity, 1, 0, 0, false).apply {
            addView(above, HaGridLayout.LayoutParams(1))
            addView(t, HaGridLayout.LayoutParams(1, fixedHeight = Math.round((56 * rows + 8 * (rows - 1)) * dp), rowSpan = rows))
        }
        pass(grid)
        return Laid(grid, above, t)
    }

    private fun pass(root: ViewGroup) {
        ShadowLooper.idleMainLooper()
        root.measure(View.MeasureSpec.makeMeasureSpec(486, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    /** Where the glyph's box (its svg's), its shape and the tile's name are in the grid. */
    private fun where(l: Laid) = Triple(
        topIn(field(l.tile, "iconBadge"), l.root),
        topIn(field(l.tile, "iconFrame"), l.root),
        all(l.tile).filterIsInstance<TextView>().first { it.text.toString() == "Back door" }.let { topIn(it, l.root) },
    )

    @Test
    fun theSvgsInsetIsGeckosIntegerAppUnits() {
        // HA's CSS, not a measured constant: the 14 px Roboto strut (regular, `--ha-font-size-m`) on its 1.6 line reaches
        // 10 app units above the middle-aligned 24 px svg at 1.5x, so ha-icon's line is 1450 app units; the 36 px shape
        // (2160) centres it, (2160 - 1450) / 2 = 355, and the svg sits 10 into it: 365 app units, 9.125 device px.
        assertEquals(365, ExactOrigin.tileSvgInsetAu(ctx()))
        // HA's `html { font-size: 14px }` is ha-icon's size whatever the theme's `--ha-font-size-m`: a theme at 21 px
        // leaves the strut, and the inset, as they are.
        assertEquals(365, ExactOrigin.tileSvgInsetAu(ctx(fontScale = 1.5f)))
    }

    @Test
    fun aTileAtAFractionalTopDrawsItsGlyphWhereGeckoViewSnapsIt() {
        val whole = laid(86f)
        val fractional = laid(86.4f)
        assertEquals("both tiles' borders at round_half_up", 86, whole.tile.top)
        assertEquals(86, fractional.tile.top)
        val (glyph, shape, name) = where(whole)
        val (glyph4, shape4, name4) = where(fractional)
        // The shape at 10 CSS px, 15 device px; its svg 9.125 under it: at a whole top 86 + 24, at 86.4 a px lower.
        assertEquals("the shape at the card's whole 15 px", 86 + 15, shape)
        assertEquals(86 + 24, glyph)
        assertEquals(rhu(86.4 + 24.125), glyph4)
        assertEquals("the shape stays", shape, shape4)
        assertEquals("the name stays", name, name4)
        assertEquals("the card's bounds stay", bounds(whole), bounds(fractional))
        // Laid out again, nothing accumulates.
        fractional.tile.requestLayout()
        pass(fractional.root)
        assertEquals(glyph4, where(fractional).first)
        assertEquals(bounds(whole), bounds(fractional))
    }

    @Test
    fun aTopThatOnlyGetsANewFractionMovesTheGlyph() {
        // The heading above grows by 0.4 px: the tile's whole top stays at 86, its fraction changes, and only a card that
        // lays out from its fraction ([dev.glassworks.engine.vitro.ui.LaysOutFromOriginY]) is laid out again for it.
        val l = laid(86f)
        val before = where(l).first
        val box = bounds(l)
        l.above.exact = 86.4f
        l.above.requestLayout()
        pass(l.root)
        assertEquals(86, l.tile.top)
        assertEquals(before + 1, where(l).first)
        assertEquals("the card's bounds stay", box, bounds(l))
        l.above.exact = 86f
        l.above.requestLayout()
        pass(l.root)
        assertEquals(before, where(l).first)
    }

    @Test
    fun aFractionThatDoesNotCrossAHalfLeavesTheGlyphWhereItWas() {
        // 0.3 + 24.125 = 24.425: still 24; -0.5 (85.5 drawn at 86) + 24.125 = 23.625: 24 too.
        assertEquals(where(laid(86f)).first, where(laid(86.3f)).first)
        assertEquals(where(laid(86f)).first, where(laid(85.5f)).first)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-xhdpi")
    fun atTwoXTheInsetIsSevenAppUnitsPastSixPx() {
        // 2x: the strut reaches 15 app units over the svg, the line is 1455, (2160 - 1455) / 2 = 352 (Gecko's integer
        // halving), and 15 more: 367 app units, 12.233 device px, not 12.25. The shape is at a whole 20 px (10 CSS px at
        // any density: the snapped border's fraction and `.container`'s -1 px margin cancel). At 86.25 GeckoView draws
        // the glyph at round_half_up(86.25 + 32.233) = 118, where half app units would put it at 119. No GeckoView reading
        // at 2x yet.
        assertEquals(367, ExactOrigin.tileSvgInsetAu(ctx()))
        val (glyph, shape, name) = where(laid(86f))
        assertEquals("the shape at the card's whole 20 px", 86 + 20, shape)
        assertEquals(86 + 32, glyph)
        val (glyph25, shape25, name25) = where(laid(86.25f))
        assertEquals("86.25 + 32.233 rounds down", 118, glyph25)
        assertEquals(shape, shape25)
        assertEquals(name, name25)
        assertEquals("the card's bounds stay", bounds(laid(86f)), bounds(laid(86.25f)))
        assertEquals("86.4 + 32.233 rounds up", rhu(86.4 + 20 + 367 / 30.0), where(laid(86.4f)).first)
    }

    @Test
    fun aVerticalTileSnapsItsGlyphFromTheShapesExactTop() {
        // `.vertical` changes only the padding: the same shape, ha-state-icon and middle-aligned svg. In two 56 px rows
        // (120 CSS px, 180 device px) the content (36 px shape, 10 px gap, 22.4 and 14.4 px lines: 82.8 CSS px) centres in
        // the card, whatever the border snaps to: the shape at (180 - 124.2) / 2 = 27.9, its svg 9.125 under it.
        val svg = (180 - (36 + 10 + 22.4 + 14.4) * 1.5) / 2 + 9.125
        for (top in listOf(86f, 86.4f, 86.5f, 85.5f)) {
            val l = laid(top, rows = 2, vertical = true)
            assertEquals("at $top", rhu(top.toDouble()), l.tile.top)
            assertEquals("the glyph at $top", rhu(top + svg), where(l).first)
        }
    }

    /**
     * HA 2026.8+'s default vertical tile in a sections grid (`.vertical.fixed-info-height`), in [rows] 56 px rows: [extra]
     * JSON fields on its config (card_mod, features), in a theme whose `--ha-font-size-m` is [fontScale] times 14 px.
     */
    private fun fixedInfo(top: Float, hideState: Boolean = false, extra: String = "", fontScale: Float = 1f, rows: Int = 2): Laid {
        val c = ctx(JSONObject().put("version", "2026.12.0"), fontScale).apply { cardLayout = "grid" }
        val cfg = LovelaceParser.parseCard(JSONObject(
            """{"type": "tile", "entity": "lock.back_door", "vertical": true, "hide_state": $hideState, "grid_options": {"rows": $rows}$extra}"""))
        val t = TileCardView(c, cfg).apply { applyCardMod(cfg) }
        val above = Above(activity, top)
        val grid = HaGridLayout(activity, 1, 0, 0, false).apply {
            addView(above, HaGridLayout.LayoutParams(1))
            addView(t, HaGridLayout.LayoutParams(1, fixedHeight = Math.round((56 * rows + 8 * (rows - 1)) * dp), rowSpan = rows))
        }
        pass(grid)
        return Laid(grid, above, t)
    }

    @Test
    fun aFixedInfoVerticalTileSnapsItsGlyphFromItsInfoBlock() {
        // `.vertical.fixed-info-height`: a 2 px gap under the shape, and ha-tile-info's column: the 32 px primary, 2 px,
        // the 14.4 px secondary, at least 48 px: 48.4. In 120 CSS px (180 device px) the shape sits at
        // (180 - (36 + 2 + 48.4) * 1.5) / 2 = 25.2, 16.8 CSS px, and its svg 9.125 under that: 34.325. A whole 48 px
        // block would put it at 34.625, and the tile at 86 would draw its glyph at 121, not 120.
        val svg = (180 - (36 + 2 + 48.4) * 1.5) / 2 + 9.125
        for (top in listOf(86f, 86.2f, 86.4f, 85.5f)) {
            val l = fixedInfo(top)
            assertEquals("at $top", rhu(top.toDouble()), l.tile.top)
            assertEquals("the glyph at $top", rhu(top + svg), where(l).first)
        }
        assertEquals(120, where(fixedInfo(86f)).first)
        // hide_state's empty secondary is 0 px under its 2 px gap: the block is its 48 px minimum, the shape 25.5 down.
        assertEquals(rhu(86 + (180 - (36 + 2 + 48) * 1.5) / 2 + 9.125), where(fixedInfo(86f, hideState = true)).first)
        assertEquals(121, where(fixedInfo(86f, hideState = true)).first)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-xhdpi")
    fun aFixedInfoVerticalTileAtTwoX() {
        // 2x: the shape at (240 - 86.4 * 2) / 2 = 33.6, its svg 367 app units (12.233 px) under it: 45.833.
        val svg = (240 - (36 + 2 + 48.4) * 2) / 2 + 367 / 30.0
        for (top in listOf(86f, 86.25f, 85.6f, 86.4f)) {
            val l = fixedInfo(top)
            assertEquals("at $top", rhu(top.toDouble()), l.tile.top)
            assertEquals("the glyph at $top", rhu(top + svg), where(l).first)
        }
        assertEquals(131, where(fixedInfo(85.6f)).first)
        assertEquals(132, where(fixedInfo(86f)).first)
    }

    /** The glyph's top inside its 36 px shape, which it must stay in. */
    private fun inShape(l: Laid): Boolean {
        val glyph = field(l.tile, "iconBadge")
        val frame = field(l.tile, "iconFrame")
        return topIn(glyph, frame) in 0..(frame.height - glyph.height)
    }

    private val mod20 = """, "card_mod": {"style": "ha-card { font-size: 20px }"}"""

    @Test
    fun aCardModFontSizeReachesOnlyTheIconsStrut() {
        // card-mod's `ha-card { font-size: 20px }`: ha-tile-info sets its own sizes (`--ha-font-size-m`, `-s`), so the
        // name, the state and their 48.4 px block stay, and the shape with them at 16.8 CSS px, 25.2 device px. ha-card,
        // ha-state-icon and ha-icon set none, so ha-icon inherits the 20 px: its strut's 48 px line holds the svg about
        // 8 px down (30 px Roboto rounds out to 28 over 8, a 6 px half-leading, the svg's middle 7.92 over the
        // baseline), and the shape centres a 1920 au line, not 1450: the svg about 11.1 px under the shape's top.
        val inset = ExactOrigin.tileSvgInsetAu(ctx(), 20f)
        assertEquals("the strut's inset, app units: $inset", true, inset in 435..450)
        val svg = (180 - (36 + 2 + 48.4) * 1.5) / 2 + inset / 40.0
        for (top in listOf(86f, 86.4f, 85.6f)) {
            val l = fixedInfo(top, extra = mod20)
            assertEquals("the glyph at $top", rhu(top + svg), where(l).first)
            assertEquals("in its shape at $top", true, inShape(l))
        }
        val l = fixedInfo(86f, extra = mod20)
        assertEquals(122, where(l).first)
        // The shape and the name where a tile without card-mod has them, the text at its own 14 and 12 px.
        val plain = fixedInfo(86f)
        assertEquals(where(plain).second, where(l).second)
        assertEquals(where(plain).third, where(l).third)
        val title = field(l.tile, "titleView") as TextView
        val state = field(l.tile, "stateView") as TextView
        assertEquals(14f * dp, title.textSize, 1e-3f)
        assertEquals(12f * dp, state.textSize, 1e-3f)
        assertEquals(field(plain.tile, "titleView").height, title.height)
        assertEquals(field(plain.tile, "stateView").height, state.height)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-xhdpi")
    fun aCardModFontSizeReachesOnlyTheIconsStrutAtTwoX() {
        val svg = (240 - (36 + 2 + 48.4) * 2) / 2 + ExactOrigin.tileSvgInsetAu(ctx(), 20f) / 30.0
        for (top in listOf(86f, 86.25f, 85.6f)) {
            val l = fixedInfo(top, extra = mod20)
            assertEquals("the glyph at $top", rhu(top + svg), where(l).first)
            assertEquals("in its shape at $top", true, inShape(l))
        }
    }

    @Test
    fun aCardModFontSizeKeepsHideStatesEmptySecondary() {
        // hide_state's empty secondary is 0 px in a fixed info height; card-mod's font-size doesn't give it a line. The
        // block is its 48 px minimum, the shape at 25.5 device px.
        val svg = (180 - (36 + 2 + 48) * 1.5) / 2 + ExactOrigin.tileSvgInsetAu(ctx(), 20f) / 40.0
        val l = fixedInfo(86f, hideState = true, extra = mod20)
        assertEquals(0, field(l.tile, "stateView").height)
        assertEquals(rhu(86 + svg), where(l).first)
        assertEquals(true, inShape(l))
    }

    @Test
    fun aThemeScaleAndACardModFontSizeTogether() {
        // `--ha-font-size-m: 21px` sizes the lines (a 57.2 px block); card-mod's 20 px is a length of its own, so the
        // strut is 20 px, not 20 scaled to 30.
        val inset = ExactOrigin.tileSvgInsetAu(ctx(fontScale = 1.5f), 20f)
        assertEquals(ExactOrigin.tileSvgInsetAu(ctx(), 20f), inset)
        val svg = (180 - (36 + 2 + 57.2) * 1.5) / 2 + inset / 40.0
        for (top in listOf(86f, 86.4f)) {
            val l = fixedInfo(top, extra = mod20, fontScale = 1.5f)
            assertEquals("the glyph at $top", rhu(top + svg), where(l).first)
            assertEquals("in its shape at $top", true, inShape(l))
        }
    }

    @Test
    fun aPlainVerticalTileWithAThemeSizeAndACardModFontSize() {
        // CodeRabbit's #3298 merge-risk note: a vertical tile without a fixed info height (no grid rows from HA 2026.8),
        // `--ha-font-size-m: 21px` and card-mod's 20 px. The lines are the theme's, 21 * 1.6 = 33.6 and 18 * 1.2 = 21.6 px;
        // the strut is card-mod's 20 px. In two 56 px rows the content (36 px shape, 10 px gap, 55.2 px of lines: 101.2
        // CSS px) centres in the card: the shape at (180 - 151.8) / 2 = 14.1 device px, its svg the 20 px strut's inset under it.
        val c = ctx(fontScale = 1.5f)
        val inset = ExactOrigin.tileSvgInsetAu(c, 20f)
        val svg = (180 - (36 + 10 + 33.6 + 21.6) * 1.5) / 2 + inset / 40.0
        for (top in listOf(86f, 86.4f, 85.6f)) {
            val cfg = LovelaceParser.parseCard(JSONObject(
                """{"type": "tile", "entity": "lock.back_door", "vertical": true$mod20}"""))
            val t = TileCardView(ctx(fontScale = 1.5f), cfg).apply { applyCardMod(cfg) }
            val above = Above(activity, top)
            val grid = HaGridLayout(activity, 1, 0, 0, false).apply {
                addView(above, HaGridLayout.LayoutParams(1))
                addView(t, HaGridLayout.LayoutParams(1, fixedHeight = Math.round(120 * dp), rowSpan = 2))
            }
            pass(grid)
            val l = Laid(grid, above, t)
            assertEquals("the glyph at $top", rhu(top + svg), where(l).first)
            assertEquals("in its shape at $top", true, inShape(l))
            // The name and state at the theme's sizes, not card-mod's.
            assertEquals(21f * dp, (field(t, "titleView") as TextView).textSize, 1e-3f)
            assertEquals(18f * dp, (field(t, "stateView") as TextView).textSize, 1e-3f)
        }
    }

    /** The glyph of a fixed-info tile at 86.0, 86.1 ... 86.9 with card-mod's [css] font-size. */
    private fun glyphs(css: String, fontScale: Float = 1f) =
        (0..9).map { where(fixedInfo(86f + it / 10f, extra = """, "card_mod": {"style": "ha-card { font-size: $css }"}""", fontScale = fontScale)).first }

    /** Where GeckoView draws those glyphs with a [px] strut and a [blockCss] info block. */
    private fun expected(px: Float, blockCss: Double) =
        (0..9).map { rhu(86 + it / 10.0 + (180 - (38 + blockCss) * 1.5) / 2 + ExactOrigin.tileSvgInsetAu(ctx(), px) / 40.0) }

    @Test
    fun aCardModFontSizeInRemEmOrPercentIsOfHasRoot14Px() {
        // HA's root size is `html { font-size: 14px }` (frontend 20261125.6) and nothing from it down to ha-card sets
        // another, so rem, em and % on ha-card are of 14 px, never 16, and never the theme's `--ha-font-size-m`.
        assertEquals(14f, ExactOrigin.strutPx("1rem"))
        assertEquals(21f, ExactOrigin.strutPx("1.5em"))
        assertEquals(21f, ExactOrigin.strutPx("150%"))
        assertEquals(20f, ExactOrigin.strutPx("20px"))
        assertEquals(null, ExactOrigin.strutPx("larger"))
        // 1rem is the root's 14 px: the glyph where a tile without card-mod draws it (16 px put it elsewhere).
        assertEquals(expected(14f, 48.4), glyphs("1rem"))
        assertEquals(glyphs("14px"), glyphs("1rem"))
        // 150%: 21 px, where a percentage was dropped and left the strut at 14.
        assertEquals(expected(21f, 48.4), glyphs("150%"))
        // 1.5em in a theme at 21 px: still 1.5 times the inherited 14, 21 px, not 24, and not 31.5.
        assertEquals(expected(21f, 57.2), glyphs("1.5em", fontScale = 1.5f))
    }

    @Test
    fun aTemplateThatDropsTheFontSizeGivesTheStrutBack() {
        // A templated card-mod that renders without its font-size: the strut is the theme's again, the glyph where a
        // tile without card-mod draws it (86 + 34.325: 120), not at 122.
        val l = fixedInfo(86f, extra = mod20)
        assertEquals(122, where(l).first)
        l.tile.applyStyleCss("ha-card { color: red }")
        pass(l.root)
        assertEquals(120, where(l).first)
        l.tile.applyStyleCss("ha-card { font-size: 20px }")
        pass(l.root)
        assertEquals(122, where(l).first)
    }

    @Test
    fun aFixedInfoBlockGrowsWithTheThemesFontSize() {
        // `--ha-font-size-m: 21px` (1.5 times 14): lines of 21 * 1.6 = 33.6 and 18 * 1.2 = 21.6 px, a 33.6 + 2 + 21.6 =
        // 57.2 px block, the shape at 10 + (100 - 38 - 57.2) / 2 = 12.4 CSS px. The strut stays HA's root 14 px.
        val inset = ExactOrigin.tileSvgInsetAu(ctx(fontScale = 1.5f)) / 40.0
        val svg = (180 - (36 + 2 + 57.2) * 1.5) / 2 + inset
        for (top in listOf(86f, 86.4f, 85.6f)) {
            val l = fixedInfo(top, fontScale = 1.5f)
            assertEquals("the glyph at $top", rhu(top + svg), where(l).first)
            assertEquals("in its shape at $top", true, inShape(l))
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-xhdpi")
    fun aFixedInfoBlockGrowsWithTheThemesFontSizeAtTwoX() {
        val inset = ExactOrigin.tileSvgInsetAu(ctx(fontScale = 1.5f)) / 30.0
        val svg = (240 - (36 + 2 + 57.2) * 2) / 2 + inset
        for (top in listOf(86f, 86.25f, 85.6f)) {
            val l = fixedInfo(top, fontScale = 1.5f)
            assertEquals("the glyph at $top", rhu(top + svg), where(l).first)
            assertEquals("in its shape at $top", true, inShape(l))
        }
    }

    @Test
    fun aFixedInfoTileInThreeRowsWithAFeature() {
        // Three rows (184 CSS px) with a 42 px feature under 12 px of padding: the content is the 130 px left, and the
        // shape sits at 10 + (110 - 86.4) / 2 = 21.8 CSS px, 32.7 device px; its svg at 41.825.
        val feature = """, "features": [{"type": "lock-commands"}]"""
        for (top in listOf(86f, 86.4f, 85.6f)) {
            val l = fixedInfo(top, extra = feature, rows = 3)
            assertEquals("the glyph at $top", rhu(top + 41.825), where(l).first)
            assertEquals("in its shape at $top", true, inShape(l))
        }
    }

    @Test
    fun aTileInAStackInAGridLaysItsGlyphOutAgainForAFractionOnlyChange() {
        // A grid gives the stack in its cell a new fraction only: the stack measures again for it (fractionOnly) and
        // skips the tile, which reads it only as it lays out; the stack lays it out again once placed.
        val t = tile()
        val above = Above(activity, 86f)
        val stack = ExactStackColumn(activity).apply {
            addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val grid = HaGridLayout(activity, 1, 0, 0, false).apply {
            addView(above, HaGridLayout.LayoutParams(1))
            addView(stack, HaGridLayout.LayoutParams(1))
        }
        pass(grid)
        val l = Laid(grid, above, t)
        assertEquals(rhu(86 + 23.625), where(l).first)
        above.exact = 85.6f
        above.requestLayout()
        pass(grid)
        assertEquals(86, topIn(t, grid))
        assertEquals(rhu(85.6 + 23.625), where(l).first)
    }

    @Test
    fun aStackedTileLaysItsGlyphOutAgainForAFractionOnlyChange() {
        // A vertical stack (ExactStackColumn) gives its cards their exact-top fraction too. A tile at its own height there
        // is its exact 83 px tall in GeckoView (55.33 CSS px), so its shape sits at 14.5 and its svg at 23.625: at 85.6,
        // drawn at 86, the glyph is at round_half_up(85.6 + 23.625) = 109, a px above a whole top's. The stack skipped
        // the tile on that fraction-only pass, and View.layout skips a view not measured since forceLayout.
        val t = tile()
        val above = Above(activity, 86f)
        val stack = ExactStackColumn(activity).apply {
            addView(above, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        pass(stack)
        val l = Laid(stack, above, t)
        assertEquals(rhu(86 + 23.625), where(l).first)
        above.exact = 85.6f
        above.requestLayout()
        pass(stack)
        assertEquals(86, t.top)
        assertEquals(rhu(85.6 + 23.625), where(l).first)
    }

    /**
     * A vertical tile at its own height at a whole top (86 px), in a stack and in a `rows: auto` grid cell: its glyph and
     * both lines' baselines at their exact place from the card's top, rounded. The shape sits at the border as GeckoView
     * draws it, less ha-tile-container's CSS border, plus 10 CSS px; the lines 46 under that. At 1.5x that's HA's own
     * capture (#3502, b734), where main had both lines a px low; there's no GeckoView reading at the other densities.
     */
    private fun contentSizedVerticalAtAWholeTop() {
        val stackTile = tile(vertical = true)
        val above = Above(activity, 86f)
        val stack = ExactStackColumn(activity).apply {
            addView(above, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(stackTile, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        pass(stack)
        val gridTile = tile(vertical = true)
        val gridAbove = Above(activity, 86f)
        val grid = HaGridLayout(activity, 1, 0, 0, false).apply {
            addView(gridAbove, HaGridLayout.LayoutParams(1))
            addView(gridTile, HaGridLayout.LayoutParams(1))
        }
        pass(grid)
        val dp = activity.resources.displayMetrics.density
        val shape = floor(dp) - dp + 10.0 * dp
        val lines = shape + 46.0 * dp
        for ((t, laid) in listOf(stackTile to Laid(stack, above, stackTile), gridTile to Laid(grid, gridAbove, gridTile))) {
            assertEquals("dp=$dp glyph", rhu(shape + ExactOrigin.tileSvgInsetAu(ctx()).toDouble() / dev.glassworks.engine.vitro.ui.GeckoTextCut.appUnitsPerDevPx(dp)), where(laid).first - t.top)
            for ((name, top, line) in listOf(Triple("titleView", lines, 22.4f), Triple("stateView", lines + 22.4 * dp, 14.4f))) {
                val v = field(t, name) as android.widget.TextView
                val fm = v.paint.fontMetrics
                val base = top + dev.glassworks.engine.vitro.cards.CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, v.textSize, line * dp, v.typeface)
                assertEquals("dp=$dp $name", rhu(base), topIn(v, t) + v.baseline + v.translationY.toInt())
            }
        }
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi") fun contentSizedVerticalWholeTopAt1x() = contentSizedVerticalAtAWholeTop()
    @Test fun contentSizedVerticalWholeTopAt15x() = contentSizedVerticalAtAWholeTop()
    @Test @Config(qualifiers = "w960dp-h480dp-land-280dpi") fun contentSizedVerticalWholeTopAt175x() = contentSizedVerticalAtAWholeTop()
    @Test @Config(qualifiers = "w960dp-h480dp-land-xhdpi") fun contentSizedVerticalWholeTopAt2x() = contentSizedVerticalAtAWholeTop()
    @Test @Config(qualifiers = "w960dp-h480dp-land-360dpi") fun contentSizedVerticalWholeTopAt225x() = contentSizedVerticalAtAWholeTop()
    @Test @Config(qualifiers = "w960dp-h480dp-land-420dpi") fun contentSizedVerticalWholeTopAt2625x() = contentSizedVerticalAtAWholeTop()
    @Test @Config(qualifiers = "w960dp-h480dp-land-440dpi") fun contentSizedVerticalWholeTopAt275x() = contentSizedVerticalAtAWholeTop()
    @Test @Config(qualifiers = "w960dp-h480dp-land-xxhdpi") fun contentSizedVerticalWholeTopAt3x() = contentSizedVerticalAtAWholeTop()

    @Test
    fun contentSizedVerticalTileSnapsGlyphAtFractionalTopAt15x() {
        // At 1.5x, unstretched vertical shape sits at -0.5 + 15 = 14.5 px, svg inset 9.125 -> 23.625 px.
        // Whole top 86.0 -> 110; 85.6 (f = -0.4, drawn at 86) -> round_half_up(85.6 + 23.625) = 109 (-1 px).
        val t = tile(vertical = true)
        val above = Above(activity, 86f)
        val stack = ExactStackColumn(activity).apply {
            addView(above, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        pass(stack)
        val l = Laid(stack, above, t)
        assertEquals(86 + 24, where(l).first)
        above.exact = 85.6f
        above.requestLayout()
        pass(stack)
        assertEquals(86, t.top)
        assertEquals(rhu(85.6 + 23.625), where(l).first)
        above.exact = 86.4f
        above.requestLayout()
        pass(stack)
        assertEquals(86, t.top)
        assertEquals(rhu(86.4 + 23.625), where(l).first)
    }

    private fun largeVars(border: Int = 1, extra: Map<String, String> = emptyMap()) = mapOf(
        "ha-font-size-m" to "18px", "ha-font-size-s" to "15px",
        "ha-font-weight-medium" to "700", "ha-font-weight-normal" to "600",
        "ha-line-height-normal" to "1.8", "ha-line-height-condensed" to "1.6",
        "ha-card-border-width" to "${border}px",
    ) + extra

    private fun largeCatalog(vars: Map<String, String> = largeVars()) =
        ThemeCatalog(themes = mapOf("Large" to ThemeCatalog.ThemeDefinition(vars)))

    private fun buildDashboard(
        catalog: ThemeCatalog,
        userTheme: String?,
        dark: Boolean,
        dashJson: String,
        store: EntityStore = EntityStore().apply {
            putLocal(EntityState("sensor.attic", "21.5", mapOf("friendly_name" to "Attic", "device_class" to "temperature")))
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "supported_color_modes" to listOf("brightness"), "brightness" to 128)))
        },
    ): VitroView {
        val vv = VitroView(activity, store, 0)
        vv.useTestSession(fetchHistory = { _, _, done -> done(emptyMap()) })
        vv.setThemes(catalog)
        vv.setUserTheme(userTheme, dark)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashJson)), null)
        activity.setContentView(vv)
        vv.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1440, 720)
        ShadowLooper.idleMainLooper()
        return vv
    }

    @Test fun unthemedSensorKeepsTheSameSvgTopInBothOrientations() {
        val c = ctx()
        c.store.putLocal(EntityState("sensor.attic", "21.5", mapOf("friendly_name" to "Attic", "device_class" to "temperature")))
        for (vertical in listOf(false, true)) {
            val tile = TileCardView(c, LovelaceParser.parseCard(JSONObject(
                """{"type":"tile", "entity":"sensor.attic", "vertical":$vertical}""")))
            pass(tile)
            assertEquals(null, field(tile, "iconWrap").background)
            // GeckoView at 1.5x, default border: -0.5 + 15 + 9.125 rounds to 24.
            assertEquals(24, topIn(field(tile, "iconBadge"), tile))
        }
    }

    @Test fun measuredLargePageThemeInsetAndSvgTopAt15x() {
        // GeckoView measured at 1.5x (theme-page-text-tiles): inset = 455 au (11.375 px),
        // shape top = -0.5 + (56.4 - 36) * 1.5 / 2 = 14.8, SVG top = 26.175 px into the card.
        assertEquals(365, ExactOrigin.tileSvgInsetAu(ctx()))
        val c = ctx(theme = largeCatalog())
        c.store.putLocal(EntityState("sensor.attic", "21.5", mapOf("friendly_name" to "Attic", "device_class" to "temperature")))
        assertEquals(455, ExactOrigin.tileSvgInsetAu(c))
        val tile = TileCardView(c, LovelaceParser.parseCard(JSONObject("""{"type":"tile", "entity":"sensor.attic"}""")))
        val above = Above(activity, 86f)
        val stack = ExactStackColumn(activity).apply {
            addView(above, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(tile, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        for (top in listOf(86f, 86.2f, 86.4f, 85.6f, 85.8f)) {
            above.exact = top
            above.requestLayout()
            pass(stack)
            assertEquals("top=$top", rhu(top + 26.175), topIn(field(tile, "iconBadge"), stack))
        }
    }

    @Test fun themeSettingOnlyHaFontSizeScaleScalesIconStrut() {
        val scaled = ctx(theme = ThemeCatalog(themes = mapOf("Large" to ThemeCatalog.ThemeDefinition(mapOf("ha-font-size-scale" to "1.5")))))
        assertEquals(ExactOrigin.tileSvgInsetAu(ctx(), 21f), ExactOrigin.tileSvgInsetAu(scaled))
    }

    @Test fun sectionsHeaderAndFooterCardsInheritPageThemeNotViewTheme() {
        val store = EntityStore().apply {
            putLocal(EntityState("sensor.header", "10", mapOf("friendly_name" to "Header")))
            putLocal(EntityState("sensor.section", "20", mapOf("friendly_name" to "Section")))
            putLocal(EntityState("sensor.footer", "30", mapOf("friendly_name" to "Footer")))
        }
        val vv = buildDashboard(largeCatalog(), null, true, """
            {"views": [{
                "type": "sections",
                "theme": "Large",
                "header": {"card": {"type": "tile", "entity": "sensor.header"}},
                "footer": {"card": {"type": "tile", "entity": "sensor.footer"}},
                "sections": [{"type": "grid", "cards": [{"type": "tile", "entity": "sensor.section"}]}]
            }]}
        """.trimIndent(), store)
        val tiles = all(vv).filterIsInstance<TileCardView>().associateBy { it.config.entity }
        assertEquals("header.card inherits page theme (365)", 365, ExactOrigin.tileSvgInsetAu(tiles.getValue("sensor.header").cardContext))
        assertEquals("footer.card inherits page theme (365)", 365, ExactOrigin.tileSvgInsetAu(tiles.getValue("sensor.footer").cardContext))
        assertEquals("section card inherits hui-grid-section view theme (455)", 455, ExactOrigin.tileSvgInsetAu(tiles.getValue("sensor.section").cardContext))
    }

    @Test fun viewThemeWithoutFontSizeResetsDerivedSizeWhileInheritingWeightAndLineHeight() {
        // HA apply_themes_on_element.ts:198-201 + typography.globals.ts:41: applying any view theme writes
        // HA's derived --ha-font-size-m: calc(14px * var(--ha-font-size-scale)) again, resetting an explicit
        // page --ha-font-size-m back to 14 px, while weight and line-height inherit from the page.
        val cat = ThemeCatalog(themes = mapOf(
            "Page18" to ThemeCatalog.ThemeDefinition(
                base = mapOf(
                    "ha-font-size-m" to "18px",
                    "ha-font-weight-normal" to "700",
                    "ha-line-height-normal" to "1.6",
                ),
                dark = mapOf("ha-font-size-m" to "18px"),
            ),
            "SecColorOnly" to ThemeCatalog.ThemeDefinition(mapOf("primary-color" to "#ff0000")),
            "SecEm" to ThemeCatalog.ThemeDefinition(mapOf("ha-font-size-m" to "1.5em")),
            "SecPct" to ThemeCatalog.ThemeDefinition(mapOf("ha-font-size-m" to "150%")),
            "SecCalc" to ThemeCatalog.ThemeDefinition(mapOf("ha-font-size-m" to "calc(1em + 2px)")),
            "SecRem" to ThemeCatalog.ThemeDefinition(mapOf("ha-font-size-m" to "1rem")),
        ))
        fun sectionTile(viewTheme: String?, page: String = "Page18"): TileCardView {
            val tField = if (viewTheme == null) "" else """"theme": "$viewTheme","""
            val vv = buildDashboard(cat, page, true, """
                {"views": [{
                    "type": "sections",
                    $tField
                    "sections": [{"type": "grid", "cards": [{"type": "tile", "entity": "sensor.attic"}]}]
                }]}
            """.trimIndent())
            return all(vv).filterIsInstance<TileCardView>().single()
        }
        val expected14Bold = ExactOrigin.tileSvgInsetAu(
            ctx(theme = ThemeCatalog(themes = mapOf("Large" to ThemeCatalog.ThemeDefinition(mapOf("ha-font-weight-normal" to "700"))))),
        )
        // Color-only view theme resets --ha-font-size-m to 14 px (icon at 24, not 26) and keeps page weight 700.
        val colorOnly = sectionTile("SecColorOnly")
        assertEquals(expected14Bold, ExactOrigin.tileSvgInsetAu(colorOnly.cardContext))
        assertEquals(24, topIn(field(colorOnly, "iconBadge"), colorOnly))
        // `theme: default` in dark mode also applies HA's dark defaults and resets --ha-font-size-m to 14 px.
        val defaultDark = sectionTile("default")
        assertEquals(expected14Bold, ExactOrigin.tileSvgInsetAu(defaultDark.cardContext))
        // No view theme inherits the page's 18 px.
        val plain = sectionTile(null)
        assertEquals(ExactOrigin.tileSvgInsetAu(ctx(theme = cat, themeName = "Page18")), ExactOrigin.tileSvgInsetAu(plain.cardContext))
        // Relative section sizes resolve against hui-root's computed 18 px.
        val page18Ctx = ctx(theme = cat, themeName = "Page18")
        assertEquals(ExactOrigin.tileSvgInsetAu(page18Ctx, 27f), ExactOrigin.tileSvgInsetAu(sectionTile("SecEm").cardContext))
        assertEquals(ExactOrigin.tileSvgInsetAu(page18Ctx, 27f), ExactOrigin.tileSvgInsetAu(sectionTile("SecPct").cardContext))
        assertEquals(ExactOrigin.tileSvgInsetAu(page18Ctx, 20f), ExactOrigin.tileSvgInsetAu(sectionTile("SecCalc").cardContext))
        assertEquals(expected14Bold, ExactOrigin.tileSvgInsetAu(sectionTile("SecRem").cardContext))
    }

    @Test fun plainSectionsViewStillReappliesRelativePageFontSize() {
        // When DashboardThemes.view() returns profile itself (no view theme), hui-grid-section still applies
        // haStyle so a relative page --ha-font-size-m: 1.5em compounds 14 -> 21 -> 31.5 px inside a section.
        val cat = ThemeCatalog(themes = mapOf(
            "PageEm" to ThemeCatalog.ThemeDefinition(mapOf("ha-font-size-m" to "1.5em", "ha-line-height-normal" to "1.6")),
        ))
        val vv = buildDashboard(cat, "PageEm", true, """
            {"views": [{
                "type": "sections",
                "header": {"card": {"type": "tile", "entity": "sensor.attic"}},
                "sections": [{"type": "grid", "cards": [{"type": "tile", "entity": "light.desk"}]}]
            }]}
        """.trimIndent())
        val tiles = all(vv).filterIsInstance<TileCardView>().associateBy { it.config.entity }
        assertEquals("header outside hui-grid-section stays 21 px", ExactOrigin.tileSvgInsetAu(ctx(), 21f), ExactOrigin.tileSvgInsetAu(tiles.getValue("sensor.attic").cardContext))
        assertEquals("section card compounds to 31.5 px", ExactOrigin.tileSvgInsetAu(ctx(), 31.5f), ExactOrigin.tileSvgInsetAu(tiles.getValue("light.desk").cardContext))
    }

    @Test fun invalidViewLineHeightAndWeightKeepPageValuesNotHaDefaults() {
        // CSS IACVT: an invalid var(--ha-line-height-normal) or var(--ha-font-weight-normal) on hui-grid-section
        // falls back to `unset` -> inherits hui-root's computed page values, not HA's 1.6 / 400 defaults.
        val cat = ThemeCatalog(themes = mapOf(
            "PageCustom" to ThemeCatalog.ThemeDefinition(mapOf(
                "ha-font-size-m" to "18px",
                "ha-font-weight-normal" to "700",
                "ha-line-height-normal" to "2",
            )),
            "ViewInvalid" to ThemeCatalog.ThemeDefinition(mapOf(
                "ha-font-size-m" to "18px",
                "ha-font-weight-normal" to "bogus",
                "ha-line-height-normal" to "banana",
            )),
        ))
        val vv = buildDashboard(cat, "PageCustom", true, """
            {"views": [{
                "type": "sections",
                "theme": "ViewInvalid",
                "sections": [{"type": "grid", "cards": [{"type": "tile", "entity": "sensor.attic"}]}]
            }]}
        """.trimIndent())
        val tile = all(vv).filterIsInstance<TileCardView>().single()
        val expected = ExactOrigin.tileSvgInsetAu(ctx(theme = cat, themeName = "PageCustom"))
        assertEquals(expected, ExactOrigin.tileSvgInsetAu(tile.cardContext))
        // Non-CSS keywords like medium/thin/semibold/light/regular are invalid CSS font-weight values and must inherit.
        for (bad in listOf("medium", "thin", "semibold", "semi-bold", "light", "regular")) {
            assertEquals("invalid CSS font-weight: $bad", null, dev.glassworks.engine.vitro.cards.parseCssFontWeight(bad))
        }
        assertEquals(400, dev.glassworks.engine.vitro.cards.parseCssFontWeight("normal"))
        assertEquals(700, dev.glassworks.engine.vitro.cards.parseCssFontWeight("bold"))
        assertEquals(500, dev.glassworks.engine.vitro.cards.parseCssFontWeight("500"))
    }

    @Test fun calcLineHeightNumberAndInvalidCalcDimensions() {
        val calcLine = ctx(theme = largeCatalog(largeVars(extra = mapOf("ha-line-height-normal" to "calc(1.8)"))))
        assertEquals(455, ExactOrigin.tileSvgInsetAu(calcLine))
        val calcTight = ctx(theme = largeCatalog(largeVars(extra = mapOf("ha-line-height-normal" to "calc(1 + 0.1)"))))
        val percentTight = ctx(theme = largeCatalog(largeVars(extra = mapOf("ha-line-height-normal" to "110%"))))
        assertTrue(ExactOrigin.tileSvgInsetAu(percentTight, 24f) < ExactOrigin.tileSvgInsetAu(calcTight, 24f))

        assertEquals(null, ExactOrigin.strutPx("calc(14px * 2px)"))
        assertEquals(null, ExactOrigin.strutPx("calc(14px + 2)"))
        assertEquals(null, ExactOrigin.strutPx("calc(14px / 2px)"))
        assertEquals(21f, ExactOrigin.strutPx("calc(14px * 1.5)"))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-213dpi")
    fun stretchedGridCardCellAt213DpiKeepsExactBorderFractionForIcon() {
        // Opus finding 4: a stretched cell (100.55 px at 213 dpi, border 1 px -> over = -0.33125)
        // keeps exact content height 100.55 - 2*(-0.33125) = 101.2125, placing shape at 100.55/2 - 36*dp/2.
        val c = ctx()
        c.store.putLocal(EntityState("sensor.attic", "21.5", mapOf("friendly_name" to "Attic", "device_class" to "temperature")))
        val tile = TileCardView(c, LovelaceParser.parseCard(JSONObject("""{"type":"tile", "entity":"sensor.attic"}""")))
        val tall = Above(activity, 100.55f)
        val grid = GridCardLayout(activity, 2, 0, square = false).apply {
            addView(tile)
            addView(tall)
        }
        pass(grid)
        assertEquals(101, tile.height)
        val per = Math.round(60f / dp)
        val shapeTop = (100.55 - 36.0 * dp) / 2.0
        val expected = rhu(shapeTop + ExactOrigin.tileSvgInsetAu(c).toDouble() / per)
        assertEquals(expected, topIn(field(tile, "iconBadge"), tile))
    }

    @Test fun mushroomTemplateIconUsesInheritedStrutAt15x() {
        val c = ctx(theme = largeCatalog())
        for (vertical in listOf(false, true)) {
            val card = TileCardView(c, LovelaceParser.parseCard(JSONObject(
                """{"type":"custom:mushroom-template-card","primary":"Desk","secondary":"On","icon":"mdi:thermometer","vertical":$vertical}""")))
            pass(card)
            val m = requireNotNull(card.mushroom)
            val shapeTop = -0.5 + if (vertical) 15.0 else (56.4 - 36.0) * 1.5 / 2.0
            val expected = rhu(shapeTop + 455.0 / 40.0)
            assertEquals("vertical=$vertical", expected, topIn(m.icon, card))
        }
    }

    private fun themeIcons() {
        for (border in listOf(0, 1, 4)) {
            val c = ctx(theme = largeCatalog(largeVars(border = border)))
            c.store.putLocal(EntityState("light.sofa", "on", mapOf("friendly_name" to "Sofa", "supported_color_modes" to listOf("onoff"))))
            c.store.putLocal(EntityState("sensor.attic", "21.5", mapOf("friendly_name" to "Attic", "device_class" to "temperature")))
            val per = Math.round(60f / dp)
            fun metric(units: Int) = kotlin.math.ceil(18.0 * dp * units / 2048 - 1.0 / 64).toInt()
            val x = rhu(18.0 * dp * per * 1082 / 2048)
            val inset = (rhu(36.0 * dp * per) + (metric(1900) - metric(500)) * per) / 2 - (x + rhu(24.0 * dp * per)) / 2
            assertEquals("inset at $dp", inset, ExactOrigin.tileSvgInsetAu(c))
            for (vertical in listOf(false, true)) for (id in listOf("sensor.attic", "light.sofa")) {
                val tile = TileCardView(c, LovelaceParser.parseCard(JSONObject(
                    """{"type":"tile", "entity":"$id", "vertical":$vertical}""")))
                val above = Above(activity, 86f)
                val stack = ExactStackColumn(activity).apply {
                    addView(above, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    addView(tile, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
                val start = floor(border * dp) - border * dp
                val shape = start + (if (vertical) 10.0 else (18 * 1.8 + 15 * 1.6 - 36) / 2) * dp
                for (top in listOf(86f, 86.2f, 86.4f, 85.6f, 85.8f)) {
                    above.exact = top
                    above.requestLayout()
                    pass(stack)
                    assertEquals(id == "light.sofa", field(tile, "iconWrap").background != null)
                    val expected = rhu(top + shape + inset.toDouble() / per)
                    val actual = topIn(field(tile, "iconBadge"), stack)
                    assertEquals("$id vertical=$vertical border=$border density=$dp top=$top", expected, actual)
                }
            }
        }
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi") fun themeIconsAt1x() = themeIcons()
    @Test @Config(qualifiers = "w960dp-h480dp-land-213dpi") fun themeIconsAt133x() = themeIcons()
    @Test fun themeIconsAt15x() = themeIcons()
    @Test @Config(qualifiers = "w960dp-h480dp-land-xhdpi") fun themeIconsAt2x() = themeIcons()
    @Test @Config(qualifiers = "w960dp-h480dp-land-420dpi") fun themeIconsAt2625x() = themeIcons()

    @Test fun iconStrutInheritsPageThemeNotCardTheme() {
        val defaultCatalog = ThemeCatalog()
        val largeCat = largeCatalog()
        val cardOnlyLarge = ctx(theme = largeCat, pageTheme = { ThemeResolver.resolve(defaultCatalog, true) })
        cardOnlyLarge.store.putLocal(EntityState("sensor.attic", "21.5", mapOf("friendly_name" to "Attic", "device_class" to "temperature")))
        assertEquals(365, ExactOrigin.tileSvgInsetAu(cardOnlyLarge))
        val tileA = TileCardView(cardOnlyLarge, LovelaceParser.parseCard(JSONObject("""{"type":"tile", "entity":"sensor.attic"}""")))
        val aboveA = Above(activity, 86.4f)
        val stackA = ExactStackColumn(activity).apply {
            addView(aboveA, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(tileA, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        pass(stackA)
        assertEquals(rhu(86.4 + 14.8 + 9.125), topIn(field(tileA, "iconBadge"), stackA))

        val pageOnlyLarge = ctx(pageTheme = { ThemeResolver.resolve(largeCat, true, "Large") })
        pageOnlyLarge.store.putLocal(EntityState("sensor.attic", "21.5", mapOf("friendly_name" to "Attic", "device_class" to "temperature")))
        assertEquals(455, ExactOrigin.tileSvgInsetAu(pageOnlyLarge))
        val tileB = TileCardView(pageOnlyLarge, LovelaceParser.parseCard(JSONObject("""{"type":"tile", "entity":"sensor.attic"}""")))
        pass(tileB)
        assertEquals(rhu(14.5 + 11.375), topIn(field(tileB, "iconBadge"), tileB))
    }

    @Test fun headerThemeCachesResolvedThemeUntilInputsChange() {
        val vv = VitroView(activity, EntityStore(), 0)
        val first = vv.headerTheme()
        assertSame(first, vv.headerTheme())
        vv.setUserTheme(null, !vv.darkMode)
        val second = vv.headerTheme()
        assertNotSame(first, second)
        assertSame(second, vv.headerTheme())
        vv.setThemes(largeCatalog())
        vv.setUserTheme("Large", true)
        val third = vv.headerTheme()
        assertNotSame(second, third)
        assertSame(third, vv.headerTheme())
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-213dpi")
    fun horizontalCenteringIsContinuousAcross56PxAt213Dpi() {
        fun svgTopFor(lineNormal: String, top: Float): Int {
            val c = ctx(theme = largeCatalog(largeVars(border = 0, extra = mapOf("ha-line-height-normal" to lineNormal))))
            c.store.putLocal(EntityState("sensor.attic", "21.5", mapOf("friendly_name" to "Attic", "device_class" to "temperature")))
            val tile = TileCardView(c, LovelaceParser.parseCard(JSONObject("""{"type":"tile", "entity":"sensor.attic"}""")))
            val above = Above(activity, top)
            val stack = ExactStackColumn(activity).apply {
                addView(above, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(tile, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            pass(stack)
            return topIn(field(tile, "iconBadge"), stack) - tile.top
        }
        val below = svgTopFor("1.75", 86f)
        val above = svgTopFor("1.8", 86f)
        assertTrue("55.5 CSS px ($below) must not place icon lower than 56.4 CSS px ($above)", below <= above)
        assertEquals(23, below)
        assertEquals(24, above)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-213dpi")
    fun unthemedOneRowFixedTileAt213DpiStaysAt22Px() {
        val c = ctx()
        c.store.putLocal(EntityState("sensor.attic", "21.5", mapOf("friendly_name" to "Attic", "device_class" to "temperature")))
        val tile = TileCardView(c, LovelaceParser.parseCard(JSONObject("""{"type":"tile", "entity":"sensor.attic"}""")))
        val grid = HaGridLayout(activity, 1, 0, 0, false).apply {
            addView(tile, HaGridLayout.LayoutParams.slot(1, 56f, dp, 1))
        }
        pass(grid)
        assertEquals(22, topIn(field(tile, "iconBadge"), tile))
    }

    @Test fun fixedRowLargeTextTileWithThickBorderCentersIconInOverflowingRow() {
        val c = ctx(theme = largeCatalog(largeVars(border = 4)))
        c.store.putLocal(EntityState("sensor.attic", "21.5", mapOf("friendly_name" to "Attic", "device_class" to "temperature")))
        val tile = TileCardView(c, LovelaceParser.parseCard(JSONObject("""{"type":"tile", "entity":"sensor.attic"}""")))
        val grid = HaGridLayout(activity, 1, 0, 0, false).apply {
            addView(tile, HaGridLayout.LayoutParams.slot(1, 56f, dp, 1))
        }
        pass(grid)
        assertEquals(84, tile.height)
        assertEquals(rhu(26.675), topIn(field(tile, "iconBadge"), tile))
    }

    private fun measuredSectionsDashboardJson() = """
        {"views": [{
            "type": "sections",
            "max_columns": 1,
            "theme": "Large",
            "sections": [{
                "type": "grid",
                "cards": [
                    {"type": "tile", "entity": "sensor.attic", "grid_options": {"columns": 6, "rows": 1}},
                    {"type": "tile", "entity": "light.desk", "vertical": true, "grid_options": {"columns": 6, "rows": 2}},
                    {"type": "tile", "entity": "light.desk", "features": [{"type": "light-brightness"}], "grid_options": {"columns": 12, "rows": 2}},
                    {"type": "vertical-stack", "grid_options": {"columns": 12, "rows": "auto"}, "cards": [
                        {"type": "custom:gap-card", "height": 25},
                        {"type": "tile", "entity": "light.desk", "vertical": true}
                    ]},
                    {"type": "custom:mushroom-template-card", "primary": "MushH", "secondary": "On", "icon": "mdi:thermometer", "grid_options": {"columns": 6, "rows": 1}},
                    {"type": "custom:mushroom-template-card", "primary": "MushV", "secondary": "On", "icon": "mdi:thermometer", "vertical": true, "grid_options": {"columns": 6, "rows": 2}}
                ]
            }]
        }]}
    """.trimIndent()

    @Test fun measuredThemedSectionsViewIconsAt15x() {
        // GeckoView measured at 1.5x (rtl-3 b007): s0=26.37, s1=29.07, s2=33.87, s3=75.38 (gap 25px + 8px = 49.5 + 25.875),
        // s4 MushH=26.37, s5 MushV=29.37.
        val vv = buildDashboard(largeCatalog(largeVars()), null, true, measuredSectionsDashboardJson())
        val tiles = all(vv).filterIsInstance<TileCardView>()
        assertEquals(6, tiles.size)
        assertEquals("s0 horiz HA tile", 26, topIn(field(tiles[0], "iconBadge"), tiles[0]))
        assertEquals("s1 vert HA tile (grid)", 29, topIn(field(tiles[1], "iconBadge"), tiles[1]))
        assertEquals("s2 HA tile + feature", 34, topIn(field(tiles[2], "iconBadge"), tiles[2]))
        // s3 vertical HA tile sits below 25px gap-card + 8px stack gap (exact top 49.5 inside stack -> 75.375 -> 75).
        val stack = tiles[3].parent as View
        assertEquals("s3 vert HA tile fractional top", 75, topIn(field(tiles[3], "iconBadge"), stack))
        assertEquals("s4 horiz Mushroom template", 26, topIn(requireNotNull(tiles[4].mushroom).icon, tiles[4]))
        assertEquals("s5 vert Mushroom template (grid)", 29, topIn(requireNotNull(tiles[5].mushroom).icon, tiles[5]))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-213dpi")
    fun measuredThemedSectionsViewIconsAt213Dpi() {
        // GeckoView measured at 4/3x (rtl-3 b006): s0=23.49, s1=25.89, s2=30.16, s3=67.16, s4 MushH=23.49, s5 MushV=26.16.
        val vv = buildDashboard(largeCatalog(largeVars()), null, true, measuredSectionsDashboardJson())
        val tiles = all(vv).filterIsInstance<TileCardView>()
        assertEquals(6, tiles.size)
        assertEquals("s0 horiz HA tile", 23, topIn(field(tiles[0], "iconBadge"), tiles[0]))
        assertEquals("s1 vert HA tile (grid)", 26, topIn(field(tiles[1], "iconBadge"), tiles[1]))
        assertEquals("s2 HA tile + feature", 30, topIn(field(tiles[2], "iconBadge"), tiles[2]))
        val stack = tiles[3].parent as View
        assertEquals("s3 vert HA tile fractional top", 67, topIn(field(tiles[3], "iconBadge"), stack))
        assertEquals("s4 horiz Mushroom template", 23, topIn(requireNotNull(tiles[4].mushroom).icon, tiles[4]))
        assertEquals("s5 vert Mushroom template (grid)", 26, topIn(requireNotNull(tiles[5].mushroom).icon, tiles[5]))
    }

    @Test fun measuredFontSizeScaleSectionsViewIconsAt15x() {
        // GeckoView measured at 1.5x (rtl-3 b008, ha-font-size-scale: 1.25): s0=26.07, s1=33.57, s2=33.57, s3=75.07,
        // s4 MushH=26.07, s5 MushV=33.57.
        val scaleCat = ThemeCatalog(themes = mapOf("Large" to ThemeCatalog.ThemeDefinition(mapOf("ha-font-size-scale" to "1.25"))))
        val vv = buildDashboard(scaleCat, null, true, measuredSectionsDashboardJson())
        val tiles = all(vv).filterIsInstance<TileCardView>()
        assertEquals(6, tiles.size)
        assertEquals("s0 horiz HA tile", 26, topIn(field(tiles[0], "iconBadge"), tiles[0]))
        assertEquals("s1 vert HA tile (grid)", 34, topIn(field(tiles[1], "iconBadge"), tiles[1]))
        assertEquals("s2 HA tile + feature", 34, topIn(field(tiles[2], "iconBadge"), tiles[2]))
        val stack = tiles[3].parent as View
        assertEquals("s3 vert HA tile fractional top", 75, topIn(field(tiles[3], "iconBadge"), stack))
        assertEquals("s4 horiz Mushroom template", 26, topIn(requireNotNull(tiles[4].mushroom).icon, tiles[4]))
        // s5 sits at exact top 648.50 (laid out 649, ofY = -0.5f): 33 inside card = 682 on screen (GV 648 + 33.57 = 681.57 -> 682).
        assertEquals("s5 vert Mushroom template (grid)", rhu(33.575 + ExactOrigin.ofY(tiles[5])), topIn(requireNotNull(tiles[5].mushroom).icon, tiles[5]))
    }

    @Test fun strutCacheHoldsWithLoadedWebFontSheetAndInvalidatesOnFontChange() {
        val realFetcher = dev.glassworks.engine.vitro.fonts.WebFonts.fetcher
        val realExecutor = dev.glassworks.engine.vitro.fonts.WebFonts.executor
        val realPost = dev.glassworks.engine.vitro.fonts.WebFonts.postToMain
        try {
            dev.glassworks.engine.vitro.fonts.WebFonts.reset()
            dev.glassworks.engine.vitro.fonts.WebFonts.fetcher = dev.glassworks.engine.vitro.fonts.WebFonts.Fetcher { _, _, _ -> null }
            dev.glassworks.engine.vitro.fonts.WebFonts.executor = java.util.concurrent.Executor { it.run() }
            dev.glassworks.engine.vitro.fonts.WebFonts.postToMain = { it.run() }
            dev.glassworks.engine.vitro.fonts.WebFonts.configure(
                FakeHaServer.BASE,
                listOf(dev.glassworks.engine.vitro.model.LovelaceResource("/local/fonts.css", "css")),
                null,
            )
            assertTrue(dev.glassworks.engine.vitro.fonts.WebFonts.hasSheets)
            val c = ctx()
            val genBefore = dev.glassworks.engine.vitro.fonts.WebFonts.changeGen
            val first = ExactOrigin.tileSvgInsetAu(c)
            assertEquals(365, first)
            // Fast cache holds with stylesheets loaded so repeated layouts skip font lookup and line-height parsing.
            val fastGenField = ExactOrigin::class.java.getDeclaredField("insetFastFontGen").apply { isAccessible = true }
            val fastValidField = ExactOrigin::class.java.getDeclaredField("insetFastValid").apply { isAccessible = true }
            assertTrue(fastValidField.getBoolean(ExactOrigin))
            assertEquals(genBefore, fastGenField.getInt(ExactOrigin))
            assertEquals(first, ExactOrigin.tileSvgInsetAu(c))
            // Resetting or loading a web font bumps WebFonts.changeGen, invalidating the fast cache.
            dev.glassworks.engine.vitro.fonts.WebFonts.reset()
            assertTrue(dev.glassworks.engine.vitro.fonts.WebFonts.changeGen > genBefore)
            assertEquals(365, ExactOrigin.tileSvgInsetAu(c))
            assertEquals(dev.glassworks.engine.vitro.fonts.WebFonts.changeGen, fastGenField.getInt(ExactOrigin))
            assertEquals(0, dev.glassworks.engine.vitro.fonts.WebFonts.pending.get())
        } finally {
            dev.glassworks.engine.vitro.fonts.WebFonts.reset()
            dev.glassworks.engine.vitro.fonts.WebFonts.fetcher = realFetcher
            dev.glassworks.engine.vitro.fonts.WebFonts.executor = realExecutor
            dev.glassworks.engine.vitro.fonts.WebFonts.postToMain = realPost
        }
    }
}
