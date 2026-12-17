/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.GlanceGrid
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.math.floor

/**
 * #2843: what's inside a card that starts between device pixels, drawn where GeckoView draws it. Measured on Firefox
 * 159.0.1 (GeckoView's pin) at dpr 1.5 and 1.0, 80 samples each: every border and every tile icon is drawn at
 * round_half_up(its exact position), ties up, from its own absolute position, never from a container's rounded origin.
 * A card at exact x with f = x − round_half_up(x) draws an element `off` px into it at round_half_up(x) + snap(f, off).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class FractionalOriginTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp get() = activity.resources.displayMetrics.density

    private fun store() = EntityStore().apply {
        for (n in listOf("a", "b", "c", "d")) putLocal(EntityState("light.$n", "on", mapOf("friendly_name" to "Lamp ${n.uppercase()}")))
    }

    private fun ctx(store: EntityStore) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {},
        openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun tile(ctx: VitroCardContext, entity: String = "light.a") =
        TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "$entity"}""")))

    private fun glance(ctx: VitroCardContext) = GlanceCardView(ctx,
        LovelaceParser.parseCard(JSONObject("""{"type": "glance", "columns": 2, "entities": ["light.a", "light.b"]}""")))

    /** The tile's icon box (its `ha-tile-icon`). */
    private fun icon(t: TileCardView): View =
        TileCardView::class.java.getDeclaredField("iconFrame").apply { isAccessible = true }.get(t) as View

    /** [v]'s left in [ancestor], laid-out positions only (a translation would be a View transform inside a card). */
    private fun leftIn(v: View, ancestor: View): Int {
        var x = 0
        var cur: View = v
        while (cur !== ancestor) {
            x += cur.left
            cur = cur.parent as View
        }
        return x
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun lay(root: View, width: Int, height: Int = 300) {
        ShadowLooper.idleMainLooper()
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, width, height)
    }

    /** An 8 px-gapped horizontal stack of [cards], as hui-horizontal-stack-card lays them out. */
    private fun row(vararg cards: View) = HorizontalStackRow(activity, Math.round(8 * dp)).apply {
        dividerDrawable = android.graphics.drawable.GradientDrawable().apply { setSize(Math.round(8 * dp), 0) }
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        for (c in cards) addView(c, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun rhu(x: Double) = floor(x + 0.5).toInt()

    /** The tile icon's exact offset in its card at 1.5x: the 1 px border snapped to 1 device px, the container's -1 CSS px margin, 10 px of padding. */
    private val tileIcon get() = 1.0 - 1.0 * dp + 10.0 * dp

    @Test
    fun snappingInsideAFractionalOriginRoundsTheExactPositionOverTheSweepsGrid() {
        // The sweep's fractions, ties among them, at two integer parts and negative ones; the offsets of a tile's icon
        // (14.5), its name (83.5), whole ones and odd fractions.
        for (base in listOf(-11, -3, 3, 10, 1207)) for (tenths in 0..9) for (off in listOf(0.0, 14.5, 15.0, 83.5, 0.5, 7.25, 2.75, -2.5)) {
            val exact = base + tenths / 10.0
            val f = ExactOrigin.fraction(exact)
            assertTrue("f of $exact is $f", f >= -0.5f && f < 0.5f)
            assertEquals("$exact + $off", rhu(exact + off) - rhu(exact), ExactOrigin.snap(f, off))
        }
        // #2843's device case: the w150 second tile at 1207.5, its icon at 1222.0, not 1223.
        assertEquals(1222 - 1208, ExactOrigin.snap(ExactOrigin.fraction(1207.5), 14.5))
    }

    @Test
    fun aHorizontalStacksSecondTileAtAHalfPixelDrawsItsBorderAndIconWhereGeckoViewDoes() {
        val ctx = ctx(store())
        val a = tile(ctx, "light.a")
        val b = tile(ctx, "light.b")
        val r = row(a, b)
        // 225 px (150 CSS) less a 12 px gap: two 106.5 px shares, the second card at exactly 118.5.
        lay(r, 225)
        assertEquals("the border keeps round_half_up(118.5)", 119, b.left)
        assertEquals("the first tile's icon, at a whole origin", rhu(tileIcon), leftIn(icon(a), r))
        assertEquals("the second tile's icon: 118.5 + 14.5 = 133.0", rhu(118.5 + tileIcon), leftIn(icon(b), r))
        // Laid out again: the same columns, nothing accumulated.
        lay(r, 225)
        assertEquals(rhu(118.5 + tileIcon), leftIn(icon(b), r))
        assertEquals(0f, icon(b).translationX + (icon(b).parent as View).translationX)
    }

    @Test
    fun aSectionsCellAtAHalfPixelDrawsItsTilesIconWhereGeckoViewDoes() {
        val ctx = ctx(store())
        val t = tile(ctx)
        val grid = HaGridLayout(activity, 2, 12, 12, false).apply {
            addView(View(activity), HaGridLayout.LayoutParams(1))
            addView(t, HaGridLayout.LayoutParams(1))
        }
        // 225 px less a 12 px gap: 106.5 px columns, the second cell at exactly 118.5.
        lay(grid, 225)
        assertEquals("the border keeps round_half_up(118.5)", 119, t.left)
        assertEquals(rhu(118.5 + tileIcon), leftIn(icon(t), grid))
    }

    @Test
    fun aNestedStackTakesItsFractionFromTheOuterCellNotItsOwnWholeLeft() {
        // A sections cell at 118.5, a vertical stack in it, a horizontal stack in that whose two cards sit at whole
        // offsets (an even share): the first tile's fraction is the cell's, carried down two levels.
        val ctx = ctx(store())
        val a = tile(ctx, "light.a")
        val b = tile(ctx, "light.b")
        val inner = row(a, b)
        val vertical = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(inner, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val grid = HaGridLayout(activity, 2, 12, 12, false).apply {
            addView(View(activity), HaGridLayout.LayoutParams(1))
            addView(vertical, HaGridLayout.LayoutParams(1))
        }
        lay(grid, 225)
        assertEquals(119, vertical.left)
        assertEquals("the first tile's icon from the cell's 118.5", rhu(118.5 + tileIcon), leftIn(icon(a), grid))
        // Its border stays where the cell put it.
        assertEquals(119, leftIn(a, grid))
    }

    @Test
    fun aWholeOffsetWrapperBetweenTheStackAndTheCardKeepsTheCardsFraction() {
        val ctx = ctx(store())
        val b = tile(ctx, "light.b")
        val wrapper = FrameLayout(activity).apply { addView(b, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)) }
        val r = row(View(activity), wrapper)
        lay(r, 225)
        assertEquals(119, leftIn(b, r))
        assertEquals(rhu(118.5 + tileIcon), leftIn(icon(b), r))
    }

    @Test
    fun aGlancesIconsAtAFractionalOriginSitWhereGeckoViewSnapsThemWithNoTransform() {
        // A 2-column glance as a horizontal stack's second card: each icon centred in its `calc(100% / 2)` column of the
        // card's exact row, snapped from the card's exact origin. Find a width where the card's fraction moves an icon.
        val ctx = ctx(store())
        var checked = 0
        for (width in 201..259 step 2) {
            val g = glance(ctx)
            val r = row(View(activity), g)
            lay(r, width)
            val s = (width - Math.round(8 * dp)) / 2.0
            val exactLeft = s + Math.round(8 * dp)
            val grid = all(g).filterIsInstance<GlanceGrid>().single()
            val border = g.contentInsets[0].toDouble()
            // The card's exact width is the stack's share, s (#2919), not its whole px.
            val rowExact = s - g.contentInsets[0] - g.contentInsets[2] - 2 * 16.0 * dp
            for ((k, cell) in grid.cells.withIndex()) {
                val icon = cell.icon ?: continue
                val exact = border + 16 * dp + (k + 0.5) * rowExact / 2 - 12 * dp
                val want = rhu(exactLeft + exact) - rhu(exactLeft)
                if (want == Math.round(exact).toInt()) continue
                checked++
                assertEquals("w$width icon $k", want, leftIn(icon, g))
                assertEquals(0f, icon.translationX)
                lay(r, width)
                assertEquals("w$width icon $k, laid out again", want, leftIn(icon, g))
            }
        }
        assertNotEquals("no width put an icon where the card's fraction moves it", 0, checked)
    }
    @Test
    fun aTieThroughANonDyadicFractionStillRoundsUp() {
        // #2921 review: GeckoView lays out in app units, 1/60 CSS px, which are densityDpi / 9600 device px: thirds, 40ths
        // and 75ths of a px as well as halves. A card at x = A/D and an element B/D past it whose sum is exactly k + 0.5 is
        // a tie, which GeckoView rounds up; a Float fraction (1/3 is 0.33333334) must not turn it into k + 0.49999999.
        for (d in listOf(3L, 6L, 12L, 40L, 75L, 120L)) for (a in -2 * d..(3 * d)) for (b in 0..(20 * d)) {
            if ((2 * (a + b)) % (2 * d) != d % (2 * d) && (2 * (a + b) - d) % (2 * d) != 0L) continue
            val want = Math.floorDiv(2 * (a + b) + d, 2 * d) - Math.floorDiv(2 * a + d, 2 * d)
            assertEquals("$a/$d + $b/$d", want.toInt(), ExactOrigin.snap(ExactOrigin.fraction(a.toDouble() / d), b.toDouble() / d))
        }
    }

    @Test
    fun aSectionsCellStartsWhereGeckoViewsWholeAppUnitTracksPutIt() {
        // #2921 review: a sections grid's tracks are whole app units, each the nearest to the fractional column
        // ([HaGridLayout.LayoutParams.exactWidthCss]), so its cells start at col * (track + gap), not at col * the fractional
        // column: 12 columns at a width whose column isn't a whole number of app units start some cells a px apart.
        var checked = 0
        for (width in 400..700) {
            val grid = HaGridLayout(activity, 12, 12, 12, false).apply { repeat(12) { addView(View(activity), HaGridLayout.LayoutParams(1)) } }
            lay(grid, width, 100)
            val col = (width - 11 * 12) / 12.0
            val track = floor(col / dp * 60.0 + 0.5) / 60.0 * dp
            for (k in 0 until 12) {
                val want = rhu(k * (track + 12))
                if (want == rhu(k * (col + 12))) continue
                checked++
                assertEquals("w$width cell $k", want, grid.getChildAt(k).left)
            }
            if (checked > 20) break
        }
        assertNotEquals("no width put a cell where the app-unit track moves it", 0, checked)
    }

    @Test
    fun aNewFractionWithTheSameBoundsLaysTheCardOutAgain() {
        // #2921 review: a card whose fraction changes but whose whole-px bounds don't would keep its old content: View
        // skips measure and layout at the same specs and bounds. The parent that gives it the new fraction lays it out again.
        val ctx = ctx(store())
        val t = tile(ctx)
        val grid = HaGridLayout(activity, 1, 12, 12, false).apply { addView(t, HaGridLayout.LayoutParams(1)) }
        val r = HorizontalStackRow(activity, 12).apply { addView(grid, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)) }
        r.layoutParams = dev.glassworks.engine.vitro.ui.CarrierParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lay(r, 200)
        assertEquals(rhu(tileIcon), leftIn(icon(t), r))
        // Its parent now places the row half a px further: the same whole px, a new fraction.
        (r.layoutParams as dev.glassworks.engine.vitro.ui.CarrierParams).originFraction = -0.5f
        r.forceLayout()
        lay(r, 200)
        assertEquals(0, grid.left)
        assertEquals(200, grid.width)
        assertEquals("the icon at -0.5 + 14.5", rhu(-0.5 + tileIcon) - rhu(-0.5), leftIn(icon(t), r))
    }
    /** A grid's column as GeckoView lays it out: the nearest whole app units (HaGridLayout's `trackPx`), device px. */
    private fun track(width: Int, columns: Int, gap: Int) = floor((width - (columns - 1) * gap).toDouble() / columns / dp * 60.0 + 0.5) / 60.0 * dp

    @Test
    fun aResizeThatOnlyMovesACellsFractionLaysItOutAsAFreshLayoutWould() {
        // #2921 review (CodeRabbit r4963200892): a 2-column grid with a 12 px gap, 228 then 229 px. The second cell stays
        // 108 px wide, but its fraction goes from 0 to -0.5. The grid's natural-height cache must not skip the nested stack.
        fun build(): Pair<HaGridLayout, List<TileCardView>> {
            val ctx = ctx(store())
            val tiles = listOf(tile(ctx, "light.a"), tile(ctx, "light.b"))
            val inner = row(tiles[0], tiles[1])
            val grid = HaGridLayout(activity, 2, 12, 12, false).apply {
                addView(View(activity), HaGridLayout.LayoutParams(1))
                addView(inner, HaGridLayout.LayoutParams(1))
            }
            return grid to tiles
        }
        val (grid, tiles) = build()
        lay(grid, 228)
        lay(grid, 229)
        val (fresh, freshTiles) = build()
        lay(fresh, 229)
        assertEquals(freshTiles.map { leftIn(icon(it), fresh) }, tiles.map { leftIn(icon(it), grid) })
        assertEquals(freshTiles.map { leftIn(it, fresh) }, tiles.map { leftIn(it, grid) })
    }

    @Test
    fun aCellsRightEdgeRoundsFromTheGridsOwnFractionToo() {
        // #2921 review (CodeRabbit r4963200902): a 12-column grid with a 12 px gap, 589 px, at f = -0.5, a 6-column card at
        // column 6. GeckoView draws its left and right edges at round_half_up(f + each exact edge): the width comes from both.
        val g = 12
        val grid = HaGridLayout(activity, 12, g, g, false).apply {
            addView(View(activity), HaGridLayout.LayoutParams(6))
            addView(View(activity), HaGridLayout.LayoutParams(6))
            layoutParams = dev.glassworks.engine.vitro.ui.CarrierParams(LinearLayout.LayoutParams.MATCH_PARENT, 40).apply { originFraction = -0.5f }
        }
        lay(grid, 589, 40)
        val t = track(589, 12, g)
        val card = grid.getChildAt(1)
        assertEquals(rhu(-0.5 + 6 * (t + g)), card.left)
        assertEquals(rhu(-0.5 + 12 * (t + g) - g), card.right)
        // With no fraction, both edges round where they fall, as before.
        (grid.layoutParams as dev.glassworks.engine.vitro.ui.CarrierParams).originFraction = 0f
        grid.forceLayout()
        lay(grid, 589, 40)
        assertEquals(rhu(6 * (t + g)), card.left)
        assertEquals(rhu(12 * (t + g) - g), card.right)
    }

    @Test
    fun aRightToLeftStackPlacesItsCardsAtTheEdgesItsFractionsAreFor() {
        // #2921 review (CodeRabbit r4963200912): a right-to-left row in a 392.6 CSS px (588.9 px) section card at f = -0.5,
        // two cards, a 12 px gap: each card's left is round_half_up(-0.5 + its exact left), the first on the right. The card
        // is 588 px wide, as the grid lays it out (round_half_up(588.4) - round_half_up(-0.5)): the cards' rounded edges fill
        // it to the px, so no slack is left for LinearLayout's right-to-left gravity to put first.
        val flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            val r = HorizontalStackRow(activity, 12).apply {
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                // The 12 px gap is the row's divider, as a horizontal stack's is (gapBetweenShown).
                dividerDrawable = android.graphics.drawable.GradientDrawable().apply { setSize(12, 0) }
                showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
                repeat(2) { addView(View(activity), LinearLayout.LayoutParams(0, 20, 1f)) }
            }
            val card = FrameLayout(activity).apply {
                layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = 392.6f; originFraction = -0.5f }
                addView(r, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 20))
            }
            lay(card, 588, 20)
            val share = (588.9 - 12) / 2
            assertEquals("the first card, on the right", rhu(-0.5 + 588.9 - share), r.getChildAt(0).left)
            assertEquals("the second card, at the left edge", rhu(-0.5), r.getChildAt(1).left)
            assertEquals(rhu(-0.5 + 588.9), r.getChildAt(0).right)
            assertEquals(r.width, r.getChildAt(0).right)
        } finally {
            activity.applicationInfo.flags = flags
        }
    }

    @Test
    fun aSectionsCardsEdgesAreWhereFirefox159DrawsThem() {
        // #2921 review: Firefox 159.0.1 (GeckoView's pin) at dpr 1.5, a `repeat(12, minmax(0, 1fr))` grid with a 12 px gap,
        // a 6-column card at column 7, the grid at a whole px and at -0.5. The edges it drew, px from the grid's whole left.
        // Each track is the nearest whole app unit: 1523.33 is 1523, 1526.67 is 1527 (590 px: the card ends at 600.1 of 600).
        val drawn = mapOf(
            (589 to 0f) to (300 to 589), (589 to -0.5f) to (300 to 588),
            (590 to 0f) to (301 to 590), (590 to -0.5f) to (301 to 590),
            (601 to 0f) to (306 to 601), (601 to -0.5f) to (306 to 600),
        )
        for ((key, edges) in drawn) {
            val (width, f) = key
            val grid = HaGridLayout(activity, 12, 12, 12, false).apply {
                addView(View(activity), HaGridLayout.LayoutParams(6))
                addView(View(activity), HaGridLayout.LayoutParams(6))
                layoutParams = dev.glassworks.engine.vitro.ui.CarrierParams(LinearLayout.LayoutParams.MATCH_PARENT, 40).apply { originFraction = f }
            }
            lay(grid, width, 40)
            val card = grid.getChildAt(1)
            assertEquals("w$width f$f", edges, card.left to card.right)
        }
    }

    @Test
    fun aCardsExactWidthIsTheNearestWholeAppUnitTracks() {
        // 590 px, 12 columns, a 12 px (8 CSS px) gap: each column is 1526.67 app units, a track of 1527 (25.45 CSS px), so a
        // 6-column card is 6 * 25.45 + 5 * 8 = 192.7 CSS px; flooring the track gave 192.6. Below .5 it rounds down: 589 px.
        fun exact(width: Int): Float {
            val grid = HaGridLayout(activity, 12, 12, 12, false).apply { addView(View(activity), HaGridLayout.LayoutParams(6)) }
            lay(grid, width, 40)
            return (grid.getChildAt(0).layoutParams as HaGridLayout.LayoutParams).exactWidthCss
        }
        assertEquals(192.7f, exact(590), 1e-3f)
        assertEquals(6 * 1523 / 60f + 40f, exact(589), 1e-3f)
    }

    @Test
    fun aCellWhoseExactWidthChangesLaysItsStackOutAgain() {
        // #2921 review (CodeRabbit r4964382219): 12 columns, a 12 px gap, a 4-column cell holding a 2-tile stack, 347 then
        // 348 px. The cell is 108 px wide both times at f = 0, but its exact width goes from 107.7 (717 app-unit tracks) to
        // 108: its stack's second tile goes from -0.15 to 0. Laid out again, it's what a fresh layout at 348 is.
        fun build(): Triple<HaGridLayout, List<TileCardView>, HorizontalStackRow> {
            val ctx = ctx(store())
            val tiles = listOf(tile(ctx, "light.a"), tile(ctx, "light.b"))
            val inner = row(tiles[0], tiles[1])
            val grid = HaGridLayout(activity, 12, 12, 12, false).apply { addView(inner, HaGridLayout.LayoutParams(4)) }
            return Triple(grid, tiles, inner)
        }
        val (grid, tiles, inner) = build()
        lay(grid, 347)
        lay(grid, 348)
        val (fresh, freshTiles, freshInner) = build()
        lay(fresh, 348)
        assertEquals(freshInner.getChildAt(1).left, inner.getChildAt(1).left)
        assertEquals((freshInner.getChildAt(1).layoutParams as dev.glassworks.engine.vitro.ui.CarrierParams).originFraction,
            (inner.getChildAt(1).layoutParams as dev.glassworks.engine.vitro.ui.CarrierParams).originFraction)
        assertEquals(freshTiles.map { leftIn(icon(it), fresh) }, tiles.map { leftIn(icon(it), grid) })
    }

    @Test
    fun aStackInACellAtAFractionSharesTheCellsExactWidth() {
        // #2921 review (CodeRabbit r4964382245): a 589 px, 12-column grid with a 12 px gap at f = -0.5, a full-width cell
        // (exact 588.9, laid out 588: round_half_up(588.4) - round_half_up(-0.5)) holding a 3-tile stack. Its shares come
        // from 588.9: the third tile at -0.5 + 400.6 = 400.1, its icon at 414.6, so 415 (from 588 they were 414).
        val ctx = ctx(store())
        val tiles = listOf(tile(ctx, "light.a"), tile(ctx, "light.b"), tile(ctx, "light.c"))
        val inner = row(tiles[0], tiles[1], tiles[2])
        val grid = HaGridLayout(activity, 12, 12, 12, false).apply {
            addView(inner, HaGridLayout.LayoutParams(12))
            layoutParams = dev.glassworks.engine.vitro.ui.CarrierParams(LinearLayout.LayoutParams.MATCH_PARENT, 300).apply { originFraction = -0.5f }
        }
        lay(grid, 589)
        assertEquals(588, inner.width)
        val share = (588.9 - 24) / 3
        assertEquals(rhu(-0.5 + 2 * (share + 12)), leftIn(tiles[2], grid))
        assertEquals(rhu(-0.5 + 2 * (share + 12) + tileIcon), leftIn(icon(tiles[2]), grid))
    }
    @Test
    fun aRightToLeftStackWithNoExactWidthTilesItsWholeRowWithNoSlack() {
        // #2921 review: a top-level right-to-left stack (no section card, so no exact width: its own whole px, at f = 0),
        // three cards and 12 px gaps in 587 and 589 px, shares that don't divide evenly. Each edge is rounded where it falls,
        // so the cards tile the row to the px: the first card's right is the row's right, the last card's left is 0, and each
        // card ends one gap before the next begins. No slack for LinearLayout's right-to-left gravity to put first.
        val flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            for (width in listOf(587, 589)) {
                val r = HorizontalStackRow(activity, 12).apply {
                    layoutDirection = View.LAYOUT_DIRECTION_RTL
                    dividerDrawable = android.graphics.drawable.GradientDrawable().apply { setSize(12, 0) }
                    showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
                    repeat(3) { addView(View(activity), LinearLayout.LayoutParams(0, 20, 1f)) }
                }
                lay(r, width, 20)
                val cards = (0 until 3).map { r.getChildAt(it) }
                assertEquals("w$width: the first card at the right edge", width, cards[0].right)
                assertEquals("w$width: the last card at the left edge", 0, cards[2].left)
                for (k in 0 until 2) assertEquals("w$width: card $k starts one gap after card ${k + 1} ends", cards[k + 1].right + 12, cards[k].left)
                val share = (width - 24) / 3.0
                for (k in 0 until 3) {
                    // Each card's left where it falls on the page, and the fraction it's given is that left's.
                    val exact = width - k * (share + 12) - share
                    assertEquals("w$width card $k", rhu(exact), cards[k].left)
                    val f = (cards[k].layoutParams as dev.glassworks.engine.vitro.ui.CarrierParams).originFraction
                    assertEquals("w$width card $k's fraction", exact - rhu(exact), f.toDouble(), 1e-4)
                }
            }
        } finally {
            activity.applicationInfo.flags = flags
        }
    }

    @Test
    fun aGlanceInAHorizontalStackSplitsTheStacksExactShareNotItsWholeWidth() {
        // #2919: hui-horizontal-stack-card's cards are exact shares ((150 - 8) / 2 = 71 CSS px, 106.5 at 1.5x), and the
        // glance's `calc(100% / columns)` splits that exact width. The census case's "Now" icons sat a device px right at
        // w150 and w498 where the glance split its whole 107 px instead. The glance here is the stack's first card (a
        // whole origin), in a vertical stack as the census has it.
        val ctx = ctx(store())
        var checked = 0
        for (width in 201..259 step 2) {
            val g = glance(ctx)
            val vertical = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(g, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            val r = row(vertical, View(activity))
            lay(r, width)
            val share = (width - Math.round(8 * dp)) / 2.0
            val grid = all(g).filterIsInstance<GlanceGrid>().single()
            val border = g.contentInsets[0].toDouble()
            val rowExact = share - g.contentInsets[0] - g.contentInsets[2] - 2 * 16.0 * dp
            val rowWhole = g.width - g.contentInsets[0] - g.contentInsets[2] - 2 * 16.0 * dp
            for ((k, cell) in grid.cells.withIndex()) {
                val icon = cell.icon ?: continue
                val want = rhu(border + 16 * dp + (k + 0.5) * rowExact / 2 - 12 * dp)
                if (want == rhu(border + 16 * dp + (k + 0.5) * rowWhole / 2 - 12 * dp)) continue
                checked++
                assertEquals("w$width icon $k from the exact share $share, not ${g.width}", want, leftIn(icon, g))
            }
        }
        assertNotEquals("no width put an icon where the exact share moves it", 0, checked)
    }

    @Test
    fun theExactWidthReachesTheCardThroughWholePxWrappersAndNotPastAPadding() {
        val ctx = ctx(store())
        val g = glance(ctx)
        val vertical = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(g, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val r = row(vertical, View(activity))
        lay(r, 225)
        assertEquals(106.5f, ExactOrigin.exactWidthOf(g)!!, 1e-3f)
        // A wrapper that pads the card 6 px: the card is the share less its whole-px padding.
        vertical.setPadding(3, 0, 3, 0)
        lay(r, 225)
        assertEquals(100.5f, ExactOrigin.exactWidthOf(g)!!, 1e-3f)
        // A card narrower than its wrapper's whole px (a fixed 60 px): not the share's, so none.
        val narrow = glance(ctx)
        val box = FrameLayout(activity).apply { addView(narrow, FrameLayout.LayoutParams(60, FrameLayout.LayoutParams.WRAP_CONTENT)) }
        lay(row(box, View(activity)), 225)
        assertEquals(null, ExactOrigin.exactWidthOf(narrow))
    }
    @Test
    fun aHorizontalStackInsideAStackCardSharesThatCardsExactWidth() {
        // #2921 review (r4963012054): a horizontal stack nested in a horizontal stack's card shares that card's exact
        // width, 106.5 px at 225 px, not its whole 107: its second card starts at (106.5 - 12) / 2 + 12 = 59.25, so 59.
        // Both stacks with their 12 px gap as their divider, as a horizontal stack has it.
        val inner = row(View(activity), View(activity))
        val outer = row(inner, View(activity))
        lay(outer, 225, 40)
        assertEquals(107, inner.width)
        assertEquals("(106.5 - 12) / 2 + 12 = 59.25", 59, inner.getChildAt(1).left)
        assertEquals(47, inner.getChildAt(0).width)
    }

    @Test
    fun aStackInAStackCardAtAFractionSharesThatCardsExactWidth() {
        // #2921 review (CodeRabbit r4964382245, for a stack card): a 225 px row's second card starts at exactly 118.5
        // (f = -0.5) and is laid out 106 px wide (round_half_up(225) - round_half_up(118.5)), its exact width 106.5. A stack
        // in it shares 106.5, read from both its edges: its second card starts at 118.5 + 59.25 = 177.75, a fraction of -0.25.
        // Compared with round_half_up(106.5) = 107 alone, 106.5 was refused, and the card was given -0.5.
        val inner = row(View(activity), View(activity))
        val outer = row(View(activity), inner)
        lay(outer, 225, 40)
        assertEquals(106, inner.width)
        val second = inner.getChildAt(1)
        assertEquals(rhu(177.75) - 119, second.left)
        assertEquals(-0.25f, (second.layoutParams as dev.glassworks.engine.vitro.ui.CarrierParams).originFraction, 1e-4f)
    }
    @Test
    fun aStackMeasuredUnboundedAfterABoundedPassKeepsNoExactWidthFromIt() {
        // #2928 review (Codacy 6396537168): a parent that measures the stack unbounded (UNSPECIFIED) after a bounded
        // pass leaves its cards no width to share: the plain equal weights, and no exact width kept from the pass
        // before, so the glance splits its own whole px again.
        val g = glance(ctx(store()))
        val r = row(g, View(activity))
        lay(r, 225)
        val lp = g.layoutParams as dev.glassworks.engine.vitro.ui.CarrierParams
        assertEquals(106.5f, lp.exactWidthPx, 1e-3f)
        assertEquals(106.5f, ExactOrigin.exactWidthOf(g)!!, 1e-3f)
        r.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
        r.layout(0, 0, r.measuredWidth, 300)
        assertTrue("no exact width kept from the bounded pass", lp.exactWidthPx.isNaN())
        assertEquals(null, ExactOrigin.exactWidthOf(g))
        for (i in 0 until r.childCount) {
            val p = r.getChildAt(i).layoutParams as LinearLayout.LayoutParams
            assertEquals(1f, p.weight)
            assertEquals(0, p.width)
        }
        assertEquals(0f, lp.originFraction)
    }
}
