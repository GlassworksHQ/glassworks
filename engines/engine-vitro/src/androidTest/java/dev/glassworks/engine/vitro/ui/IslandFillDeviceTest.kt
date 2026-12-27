/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import dev.glassworks.engine.vitro.cards.IslandFill
import org.junit.Assert.assertEquals
import org.junit.Test

/** Real Skia pixels on Android 6 too. Only the synthetic drawable is rendered. */
class IslandFillDeviceTest {
    @Test fun roundedCornersAndTheWholeBorderStayVisible() {
        val pixels = Bitmap.createBitmap(337, 160, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(pixels)
        for (density in listOf(1f, 1.33f, 1.5f, 2f, 2.625f, 3f)) {
            for (border in listOf(0f, 1f, 4f)) {
                val width = CardSurface.borderPx(border, density)
                val frame = HaCardDrawable().apply {
                    setCornerRadius(16f * density)
                    setStroke(width, Color.RED)
                }
                canvas.drawColor(Color.BLUE)
                IslandFill(Color.GREEN).draw(canvas, pixels.width, pixels.height, 16f * density)
                frame.setBounds(0, 0, pixels.width, pixels.height)
                frame.draw(canvas)
                for (x in listOf(0, pixels.width - 1)) {
                    for (y in listOf(0, pixels.height - 1)) assertEquals(Color.BLUE, pixels.getPixel(x, y))
                }
                for (d in 0..width) {
                    val expected = if (d == width) Color.GREEN else Color.RED
                    val detail = "density $density, border $border, pixel $d"
                    assertEquals(detail, expected, pixels.getPixel(d, 80))
                    assertEquals(detail, expected, pixels.getPixel(pixels.width - d - 1, 80))
                    assertEquals(detail, expected, pixels.getPixel(168, d))
                    assertEquals(detail, expected, pixels.getPixel(168, pixels.height - d - 1))
                }
            }
        }
        pixels.recycle()
    }
}
