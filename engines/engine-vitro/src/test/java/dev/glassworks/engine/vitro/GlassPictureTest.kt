/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import dev.glassworks.engine.vitro.theme.BackdropFilter
import dev.glassworks.engine.vitro.ui.GlassPicture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The blur behind see-through cards (#4227): which values Vitro reads, and the one small picture they're drawn from. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class GlassPictureTest {
    /** Black on the left of [edge] and white from it on. */
    private class Edge(val edge: Float) : Drawable() {
        override fun draw(canvas: Canvas) {
            canvas.drawColor(Color.BLACK)
            canvas.drawRect(edge, bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(), Paint().apply { color = Color.WHITE })
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }

    private fun picture(d: Drawable, filter: String, width: Int = 960, height: Int = 480, under: Int = Color.BLACK): GlassPicture {
        d.setBounds(0, 0, width, height)
        val f = BackdropFilter.parse(filter)!!
        return GlassPicture.blur(GlassPicture.draw(d, under, f.blurPx)!!, f, f.blurPx)!!
    }

    @Test fun theValuesOfRealThemesAreRead() {
        // Those of the 141 theme repositories in HACS's list, with their variables filled in.
        for ((css, blur, colors) in listOf(
            Triple("blur(12px)", 12f, 0), Triple("blur(8px)", 8f, 0), Triple("blur(24px) saturate(170%)", 24f, 1), Triple("blur(12px) saturate(1.3)", 12f, 1),
            Triple("blur(8px) saturate(1.25) contrast(1)", 8f, 2), Triple(" Blur( 20px )  Saturate(100%) ", 20f, 1), Triple("blur(0.5px)", 0.5f, 0), Triple("blur(5000px)", 100f, 0),
        )) {
            val f = BackdropFilter.parse(css)
            assertNotNull(css, f)
            assertEquals(css, blur, f!!.blurPx, 0f)
            assertEquals(css, 0 to colors, f.before.size to f.after.size)
        }
        val first = BackdropFilter.parse("brightness(1.1) grayscale(20%) blur(4px) contrast(90%)")!!
        assertEquals("in their order", 2 to 1, first.before.size to first.after.size)
    }

    @Test fun aValueWithAnythingElseInItIsNotDrawnAtAll() {
        for (css in listOf(
            null, "", "none", "blur()", "blur(0)", "blur(0px)", "blur(-4px)", "blur(1rem)", "blur(12)", "blur(calc(0 * 8px))", "saturate(1.3)", "blur(4px) blur(4px)",
            "blur(12px) drop-shadow(0 0 4px red)", "blur(12px) url(#a)", "blur(12px) opacity(0.5)", "blur(12px) hue-rotate(90deg)", "blur(12px) saturate(-1)", "blur(12px) saturate(lots)",
            "blur(12px), saturate(1.3)", "blur(12px) saturate(1.3) !important", "blur(12px", "var(--blur)", "x blur(12px)", "inherit",
        )) assertNull("$css", BackdropFilter.parse(css))
    }

    @Test fun anEdgeIsAsSoftAsTheBrowserMakesIt() {
        for (deviation in listOf(4f, 12f, 18f, 36f)) {
            val made = picture(Edge(480f), "blur(${deviation}px)")
            fun at(x: Float) = Color.red(made.bitmap.getPixel(((480 + x) / made.step).toInt(), 60 / made.step))
            // The normal distribution at each pixel's middle: 2.3 %, 15.9 %, 84.1 % and 97.7 % of the way to white.
            for ((far, share) in listOf(-2f to 0.0228, -1f to 0.1587, 1f to 0.8413, 2f to 0.9772)) {
                val middle = (((480 + far * deviation) / made.step).toInt() + 0.5f) * made.step - 480
                val want = 255 * (share + (middle - far * deviation) / deviation * Math.exp(-far * far / 2.0) / Math.sqrt(2 * Math.PI))
                assertEquals("$deviation px, $far deviations", want, at(far * deviation).toDouble(), 6.0)
            }
            assertEquals("untouched far away", 0 to 255, Color.red(made.bitmap.getPixel(1, 1)) to Color.red(made.bitmap.getPixel(made.bitmap.width - 2, 1)))
        }
    }

    /** The page is drawn 64 of the small picture's rows at a time: an edge right between two of them, and one inside, look the same. */
    @Test fun thePartsItIsDrawnInDontShow() {
        fun levels(edge: Float): List<Int> {
            val made = picture(object : Drawable() {
                override fun draw(canvas: Canvas) {
                    canvas.drawColor(Color.BLACK)
                    canvas.drawRect(0f, edge, 960f, 480f, Paint().apply { color = Color.WHITE })
                }

                override fun setAlpha(alpha: Int) = Unit
                override fun setColorFilter(colorFilter: ColorFilter?) = Unit
                @Deprecated("Deprecated in Java")
                override fun getOpacity(): Int = PixelFormat.OPAQUE
            }, "blur(12px)")
            return (-12 until 12).map { Color.red(made.bitmap.getPixel(100, (edge / made.step).toInt() + it)) }
        }
        val between = levels(256f)
        assertEquals(levels(160f), between)
        assertEquals("softer from one row to the next", between.sorted(), between)
        assertEquals(0 to 255, between.first() to between.last())
    }

    @Test fun aPictureItCantDrawOrMakeRoomForIsNoBlur() {
        fun failing(with: () -> Throwable) = object : Drawable() {
            override fun draw(canvas: Canvas) = throw with()
            override fun setAlpha(alpha: Int) = Unit
            override fun setColorFilter(colorFilter: ColorFilter?) = Unit
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.OPAQUE
        }.apply { setBounds(0, 0, 960, 480) }
        assertNull(GlassPicture.draw(failing { IllegalArgumentException("Software rendering doesn't support hardware bitmaps") }, Color.BLACK, 12f))
        assertNull(GlassPicture.draw(failing { OutOfMemoryError() }, Color.BLACK, 12f))
    }

    @Test fun aFlatColorStaysAndTheColorsAreTheFilters() {
        val blue = Color.rgb(20, 60, 120)
        val plain = picture(ColorDrawable(blue), "blur(12px)")
        assertEquals(setOf(blue), setOf(plain.bitmap.getPixel(0, 0), plain.bitmap.getPixel(plain.bitmap.width / 2, plain.bitmap.height / 2), plain.bitmap.getPixel(plain.bitmap.width - 1, plain.bitmap.height - 1)))
        // saturate(1.3) by the filter's matrix: 0.213, 0.715 and 0.072 of the grey away from it.
        val more = picture(ColorDrawable(blue), "blur(12px) saturate(1.3)").bitmap.getPixel(5, 5)
        val grey = 0.213 * 20 + 0.715 * 60 + 0.072 * 120
        for ((want, is_) in listOf(20 to Color.red(more), 60 to Color.green(more), 120 to Color.blue(more))) assertEquals(grey + 1.3 * (want - grey), is_.toDouble(), 1.5)
        val through = picture(ColorDrawable(Color.argb(128, 255, 255, 255)), "blur(12px)", under = Color.BLACK).bitmap.getPixel(5, 5)
        assertEquals("over the page's color", 128.0, Color.red(through).toDouble(), 1.0)
        assertEquals(255, Color.alpha(through))
    }

    @Test fun itIsSmall() {
        // A screen of 1440 x 720 px at 1.5x, the narrowest and the widest blur real themes have there (8 and 28 px), and a hair's.
        for ((deviation, bytes) in listOf(12f to 360 * 180 * 4, 42f to 90 * 45 * 4, 1f to 720 * 360 * 4)) {
            val made = picture(ColorDrawable(Color.RED), "blur(${deviation}px)", 1440, 720)
            assertEquals("$deviation px", bytes, made.bitmap.byteCount)
        }
        // 1280 x 800 px at 1x, the narrowest blur there.
        assertEquals(320 * 200 * 4, picture(ColorDrawable(Color.RED), "blur(8px)", 1280, 800).bitmap.byteCount)
        // A width the step doesn't divide: the last pixel stands for the rest.
        val odd = picture(Edge(0f), "blur(12px)", 961, 479)
        assertTrue(odd.bitmap.width * odd.step in 961 until 961 + odd.step && odd.bitmap.height * odd.step in 479 until 479 + odd.step)
        assertNull("no page yet", GlassPicture.draw(ColorDrawable(Color.RED), Color.BLACK, 12f))
    }
}
