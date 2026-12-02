/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import dev.glassworks.engine.vitro.cards.IslandSpill
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CssBackgroundDrawable
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A card's surface composites as GeckoView paints HA's `ha-card` (ha-card.ts: a border-box background, the border over
 * it): HA's translucent default border blends over the card's fill on every one of its pixels, so a dark card's ring is
 * `#1c1c1c` under 12% of `#e1e1e1` (luma 52, as the device run's GeckoView strips show), not half over the page (47).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class HaCardDrawableTest {
    /** [expected] within one level: 28 + 12.2% of 197 is 51.95, and Robolectric's raster Skia rounds a blend a level apart from a GPU. */
    private fun assertLuma(message: String, expected: Int, c: Int) {
        val l = luma(c)
        assertTrue("$message: luma $l, expected $expected ± 1", Math.abs(l - expected) <= 1)
    }

    private fun luma(c: Int) = Math.round(0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)).toInt()

    private fun draw(dark: Boolean, radiusPx: Float = 18f): Bitmap {
        val t = ThemeResolver.resolve(ThemeCatalog(), dark = dark)
        val bmp = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(t.backgroundColor)
        HaCardDrawable().apply {
            cornerRadius = radiusPx
            setColor(t.cardBackgroundColor)
            setStroke(1, t.cardBorderColor)
            setBounds(0, 0, 120, 60)
        }.draw(canvas)
        return bmp
    }

    @Test
    fun darkBorderBlendsOverTheFill() {
        val b = draw(dark = true)
        // The straight edges, left, top, right and bottom: 28 + 12% of (225 - 28).
        for ((x, y) in listOf(0 to 30, 60 to 0, 119 to 30, 60 to 59)) assertLuma("($x, $y)", 52, b.getPixel(x, y))
        assertEquals(28, luma(b.getPixel(1, 30)))
        assertEquals(28, luma(b.getPixel(60, 30)))
    }

    @Test
    fun lightBorderBlendsOverTheFill() {
        val b = draw(dark = false)
        // 255 less 12%: 224, the #e0e0e0 HA's light card shows.
        assertLuma("left", 224, b.getPixel(0, 30))
        assertLuma("top", 224, b.getPixel(60, 0))
        assertEquals(255, luma(b.getPixel(1, 30)))
    }

    @Test
    fun cornersStayOutsideTheRadius() {
        val b = draw(dark = true)
        // The page shows past the rounded corner; the ring follows it.
        assertEquals(17, luma(b.getPixel(0, 0)))
        assertEquals(17, luma(b.getPixel(119, 59)))
        // A radius larger than half the card is scaled down to it, as CSS does: the pill's middle edge is still the ring.
        val pill = draw(dark = true, radiusPx = 999f)
        assertLuma("pill top", 52, pill.getPixel(60, 0))
        assertEquals(17, luma(pill.getPixel(0, 0)))
    }

    @Test
    fun translucentBorderKeepsTheFillsOutline() {
        val t = ThemeResolver.resolve(ThemeCatalog(), dark = true)
        val d = HaCardDrawable().apply {
            cornerRadius = 18f
            setColor(t.cardBackgroundColor)
            setStroke(1, t.cardBorderColor)
            setBounds(0, 0, 120, 60)
        }
        val outline = Outline()
        d.getOutline(outline)
        // An opaque fill casts a theme's ha-card-box-shadow, whatever the border's alpha.
        assertTrue(outline.alpha > 0.99f)
    }

    // ------------------------------------------------------------------------ drawn over an island's page (IslandSpill)

    private val backdrop = 0xFF111111.toInt()
    private val fill = 0xFF336699.toInt()
    private val ink = 0xFFFF0000.toInt()

    private fun view() = View(RuntimeEnvironment.getApplication())

    /** [d] drawn in a 120 x 60 bitmap of [backdrop] while [replayed] is the card being replayed. */
    private fun drawReplaying(replayed: View?, d: Drawable): Bitmap {
        val bmp = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(backdrop)
        d.setBounds(0, 0, 120, 60)
        IslandSpill.replayedCard = replayed
        try {
            d.draw(canvas)
        } finally {
            IslandSpill.replayedCard = null
        }
        return bmp
    }

    private fun solidCard(configure: HaCardDrawable.() -> Unit = {}) = HaCardDrawable().apply {
        cornerRadius = 8f
        setColor(fill)
        setStroke(2, ink)
        configure()
    }

    private fun hasInk(b: Bitmap, rows: IntRange): Boolean =
        rows.any { y -> (0 until b.width).any { x -> Color.red(b.getPixel(x, y)) > 200 && Color.green(b.getPixel(x, y)) < 60 } }

    @Test
    fun theReplayedCardsOwnSurfaceKeepsItsBorderAndLeavesItsFillOut() {
        val card = view()
        val surface = solidCard().also { card.background = it }
        val b = drawReplaying(card, surface)
        assertEquals("the fill's place shows the island's backdrop", backdrop, b.getPixel(60, 30))
        assertTrue("the border is painted", hasInk(b, 0..1))
        // And outside a replay, whole.
        assertEquals(fill, drawReplaying(null, surface).getPixel(60, 30))
    }

    @Test
    fun aNestedCardInTheReplayedCardKeepsItsFill() {
        val card = view()
        card.background = solidCard()
        val nested = view()
        val nestedSurface = solidCard().also { nested.background = it }
        // The nested card may record its display list while the replay runs, which Android then keeps for normal frames.
        val b = drawReplaying(card, nestedSurface)
        assertEquals("its fill is painted", fill, b.getPixel(60, 30))
        assertTrue(hasInk(b, 0..1))
    }

    @Test
    fun aSurfaceNoViewHoldsIsNotTheReplayedCards() {
        assertEquals(fill, drawReplaying(view(), solidCard()).getPixel(60, 30))
    }

    @Test
    fun aDashedBorderKeepsItsBorderWhenTheCardIsReplayed() {
        val card = view()
        val dashed = solidCard { setStroke(4, ink, 8f, 6f) }.also { card.background = it }
        val b = drawReplaying(card, dashed)
        assertEquals("no fill", backdrop, b.getPixel(60, 30))
        assertTrue("the dashes are painted", hasInk(b, 0..3))
        // Not replayed: the fill and the same border.
        val whole = drawReplaying(null, dashed)
        assertEquals(fill, whole.getPixel(60, 30))
        assertTrue(hasInk(whole, 0..3))
    }

    @Test
    fun aGradientCardAndAnOvalKeepTheirBorderWhenTheCardIsReplayed() {
        val card = view()
        val gradient = HaCardDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.GREEN, Color.BLUE)).apply {
            cornerRadius = 8f
            setStroke(2, ink)
        }.also { card.background = it }
        val g = drawReplaying(card, gradient)
        assertEquals("no gradient", backdrop, g.getPixel(60, 30))
        assertTrue("its border is painted", hasInk(g, 0..2))
        assertTrue("the gradient is a fill outside a replay", drawReplaying(null, gradient).getPixel(60, 30) != backdrop)

        val oval = solidCard { shape = GradientDrawable.OVAL }.also { card.background = it }
        val o = drawReplaying(card, oval)
        assertEquals(backdrop, o.getPixel(60, 30))
        assertTrue("an oval's ring is painted", (0 until 120).any { x -> Color.red(o.getPixel(x, 30)) > 200 && Color.green(o.getPixel(x, 30)) < 60 })
    }

    @Test
    fun aBorderlessGradientPaintsNothingWhenTheCardIsReplayed() {
        val card = view()
        val gradient = HaCardDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.GREEN, Color.BLUE)).also { card.background = it }
        val b = drawReplaying(card, gradient)
        assertTrue((0 until 60).all { y -> (0 until 120).all { x -> b.getPixel(x, y) == backdrop } })
    }

    @Test
    fun aCssBackgroundLayerUnderTheReplayedCardLeavesItsFillOutAndTheBorderAboveItStays() {
        val card = view()
        val layers = LayerDrawable(arrayOf(
            CssBackgroundDrawable(CssBackground(emptyList(), Color.GREEN), 1f, 8f),
            HaCardDrawable().apply { cornerRadius = 8f; setColor(Color.TRANSPARENT); setStroke(2, ink) },
        ))
        card.background = layers
        val b = drawReplaying(card, layers)
        assertEquals(backdrop, b.getPixel(60, 30))
        assertTrue("the border over it stays", hasInk(b, 0..1))
        assertEquals("a card that isn't the replayed one paints it", Color.GREEN, drawReplaying(view(), layers).getPixel(60, 30))
    }
}
