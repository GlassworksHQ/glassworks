/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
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
}
