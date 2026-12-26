/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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

    /**
     * A card_mod stripe beside HA's border (`border-left: 4px solid …` at 1.5x: 6 px, the others 1 px), each side its
     * own opaque color so each pixel says whose it is.
     */
    private fun drawSides(widths: IntArray, colors: IntArray, radiusPx: Float = 18f): Bitmap {
        val bmp = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(PAGE)
        HaCardDrawable().apply {
            cornerRadius = radiusPx
            setColor(FILL)
            setBorderSides(widths, colors)
            setBounds(0, 0, 120, 60)
        }.draw(canvas)
        return bmp
    }

    @Test
    fun aHiddenBorderLeavesTheFillToTheEdgeAndComesBack() {
        fun edge(d: HaCardDrawable): Int {
            val bmp = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, 120, 60)
            d.draw(Canvas(bmp))
            return bmp.getPixel(0, 30)
        }
        val even = HaCardDrawable().apply { setColor(FILL); setStroke(1, LEFT) }
        val sides = HaCardDrawable().apply { setColor(FILL); setBorderSides(intArrayOf(6, 1, 1, 1), intArrayOf(LEFT, TOP, RIGHT, BOTTOM)) }
        for (d in listOf(even, sides)) {
            assertEquals(LEFT, edge(d))
            d.borderHidden = true
            assertEquals(FILL, edge(d))
            d.borderHidden = false
            assertEquals(LEFT, edge(d))
        }
    }

    @Test
    fun eachSideDrawsItsOwnWidthAndColor() {
        val b = drawSides(intArrayOf(6, 1, 1, 1), intArrayOf(LEFT, TOP, RIGHT, BOTTOM))
        // The stripe: 6 px of the left's color, then the fill, along the straight edge.
        for (x in 0..5) assertEquals("left x=$x", LEFT, b.getPixel(x, 30))
        assertEquals(FILL, b.getPixel(6, 30))
        // The other sides: 1 px each.
        assertEquals(TOP, b.getPixel(60, 0))
        assertEquals(FILL, b.getPixel(60, 1))
        assertEquals(RIGHT, b.getPixel(119, 30))
        assertEquals(FILL, b.getPixel(118, 30))
        assertEquals(BOTTOM, b.getPixel(60, 59))
        assertEquals(FILL, b.getPixel(60, 58))
        // Outside the rounded corner, the page.
        assertEquals(PAGE, b.getPixel(0, 0))
    }

    @Test
    fun theInnerCornerIsTheOuterRadiusLessEachSidesWidth() {
        // A square card: the stripe's inner edge is straight (radius 0 less the width stays 0).
        val square = drawSides(intArrayOf(6, 1, 1, 1), intArrayOf(LEFT, TOP, RIGHT, BOTTOM), radiusPx = 0f)
        assertEquals(FILL, square.getPixel(6, 1))
        assertEquals(LEFT, square.getPixel(5, 30))
        // Rounded (18 px): inside, the top-left corner is 12 px across (18 - 6) and 17 down (18 - 1), centered on
        // (18, 18). (8, 6) lies outside that ellipse, so it's the ring, below the corner's diagonal from (0, 0) to
        // (6, 1): the stripe's color (the ellipse's edge crosses the pixel's corner: within a few levels). A 1 px
        // border all round (17 by 17 inside) would have filled it.
        val round = drawSides(intArrayOf(6, 1, 1, 1), intArrayOf(LEFT, TOP, RIGHT, BOTTOM))
        val c = round.getPixel(8, 6)
        assertTrue("(8, 6) is the stripe's: #${Integer.toHexString(c)}", listOf(Color::red, Color::green, Color::blue).all { Math.abs(it(c) - it(LEFT)) <= 12 })
        assertEquals(LEFT, round.getPixel(7, 6))
        assertEquals(FILL, round.getPixel(18, 18))
        val uniform = drawSides(intArrayOf(1, 1, 1, 1), intArrayOf(LEFT, TOP, RIGHT, BOTTOM))
        assertEquals(FILL, uniform.getPixel(8, 6))
    }

    @Test
    fun sidesOfOneColorAreOneRingAndAStrokeTakesTheirPlace() {
        val d = HaCardDrawable().apply {
            cornerRadius = 18f
            setColor(FILL)
            setBorderSides(intArrayOf(6, 1, 1, 1), intArrayOf(LEFT, LEFT, LEFT, LEFT))
            setBounds(0, 0, 120, 60)
        }
        assertTrue(d.borderSides!!.contentEquals(intArrayOf(6, 1, 1, 1)))
        val bmp = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888)
        d.draw(Canvas(bmp))
        assertEquals(LEFT, bmp.getPixel(3, 30))
        assertEquals(LEFT, bmp.getPixel(60, 0))
        // One border all round (a seamless square, an error card's none) replaces the sides.
        d.setStroke(0, Color.TRANSPARENT)
        assertEquals(null, d.borderSides)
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

    /** A canvas that counts the paths drawn on it. */
    private class PathCounter(bitmap: Bitmap) : Canvas(bitmap) {
        var paths = 0
        override fun drawPath(path: Path, paint: Paint) {
            paths++
            super.drawPath(path, paint)
        }
    }

    /** The paths [card] takes to draw, and what it looks like. */
    private fun pathsFor(card: HaCardDrawable.() -> Unit): Pair<Int, Bitmap> {
        val bmp = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888)
        val canvas = PathCounter(bmp).apply { drawColor(PAGE) }
        HaCardDrawable().apply {
            cornerRadius = 18f
            setColor(FILL)
            setStroke(1, SEE_THROUGH)
            card()
            setBounds(0, 0, 120, 60)
        }.draw(canvas)
        return canvas.paths to bmp
    }

    @Test
    @Config(sdk = [26, 27])
    fun belowAndroid10APlainCardTakesNoPath() {
        val (paths, bmp) = pathsFor {}
        assertEquals("a see-through border on an opaque card", 0, paths)
        // 40 under 12 % of 225, as the border drawn over the fill.
        assertLuma("the border", 62, bmp.getPixel(60, 0))
        assertEquals("the fill beside it", FILL, bmp.getPixel(60, 1))
        assertEquals("outside the corner", PAGE, bmp.getPixel(0, 0))
        assertEquals("a thick border", 0, pathsFor { setStroke(6, LEFT) }.also { (_, b) ->
            assertEquals(LEFT, b.getPixel(60, 5))
            assertEquals(FILL, b.getPixel(60, 6))
        }.first)
        // Their border is a stroke, as it would show through ([CardRingWithoutPathTest] compares the picture).
        assertEquals("a see-through card", 0, pathsFor { setColor(Color.argb(128, 40, 40, 40)) }.first)
        assertEquals("a card that fades", 0, pathsFor { alpha = 128 }.first)
        assertEquals("a hidden border", 0, pathsFor { borderHidden = true }.also { (_, b) -> assertEquals(FILL, b.getPixel(60, 0)) }.first)
    }

    @Test
    @Config(sdk = [26, 27])
    fun belowAndroid10TheOtherCardsKeepTheirPaths() {
        val differing = floatArrayOf(18f, 18f, 4f, 4f, 0f, 0f, 9f, 9f)
        assertTrue("corners that differ", pathsFor { cornerRadii = differing }.first > 0)
        assertTrue("a border that fills the card", pathsFor { setStroke(40, LEFT) }.first > 0)
    }

    @Test
    fun fromAndroid10OnThePathsStay() {
        assertEquals("the fill's path; the ring is drawn between two round rects", 1, pathsFor {}.first)
    }

    private companion object {
        val PAGE = Color.rgb(17, 17, 17)
        val FILL = Color.rgb(40, 40, 40)
        val SEE_THROUGH = Color.argb(30, 225, 225, 225)
        val LEFT = Color.rgb(255, 152, 0)
        val TOP = Color.rgb(0, 200, 0)
        val RIGHT = Color.rgb(0, 0, 255)
        val BOTTOM = Color.rgb(200, 0, 200)
    }
}
