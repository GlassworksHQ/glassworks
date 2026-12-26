/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.TypedValue
import android.view.View
import dev.glassworks.engine.vitro.ui.GeckoUnderline
import dev.glassworks.engine.vitro.ui.GeckoUnderlineText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** [GeckoUnderline]: a link's underline as GeckoView draws it, a whole pixel that skips descenders. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GeckoUnderlineTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    @Test
    fun theLineIsAWholePixelAtTheFontsOffsetRounded() {
        // Gecko: the top at the baseline less floor(offset + 0.5), never less than a pixel thick or 1 px down.
        for (size in listOf(14f, 21f, 32f)) {
            val paint = Paint().apply { textSize = size }
            val line = GeckoUnderline.lineFor(paint)
            assertTrue(line.thickness >= 1)
            assertTrue("$size: ${line.offset}", line.offset >= 1f && line.offset >= size / 16f)
            assertEquals(-Math.floor(-line.offset + 0.5).toInt(), line.top)
        }
    }

    @Test
    fun theUnderlineSkipsADescender() {
        val view = GeckoUnderlineText(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 42f)
            setTextColor(Color.BLACK)
            includeFontPadding = false
            text = "Hep pH"
            underlineAll = true
        }
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(spec, spec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val layout = view.layout
        val y = layout.getLineBaseline(0) + GeckoUnderline.lineFor(view.paint).top
        fun inked(x: Int) = Color.alpha(bmp.getPixel(x, y)) > 128
        // Under "H" (no descender) the line runs; beside the "p"'s stem, where it crosses the line, it stops short.
        assertTrue(inked((layout.getPrimaryHorizontal(0) + 4).toInt()))
        val stem = (layout.getPrimaryHorizontal(2).toInt() until layout.getPrimaryHorizontal(3).toInt())
            .filter { Color.alpha(bmp.getPixel(it, y - 2)) > 128 }
        assertTrue(stem.isNotEmpty())
        assertTrue("a gap before the p's stem", !inked(stem.first() - 1))
        assertTrue("a gap after the p's stem", !inked(stem.last() + 1))
        // The space keeps the line.
        val space = ((layout.getPrimaryHorizontal(3) + layout.getPrimaryHorizontal(4)) / 2f).toInt()
        assertTrue(inked(space))
        // Android's own underline stays off.
        assertEquals(0, view.paintFlags and Paint.UNDERLINE_TEXT_FLAG)
    }

    /** Each line of a longer text from end to end, whichever way the page and the text run. */
    @Test
    fun everyLineIsUnderlinedInBothDirections() {
        for (words in listOf("HHHH HHHH HHHH", "\u05d4\u05d4\u05d4\u05d4 \u05d4\u05d4\u05d4\u05d4 \u05d4\u05d4\u05d4\u05d4")) for (direction in listOf(View.TEXT_DIRECTION_LTR, View.TEXT_DIRECTION_RTL)) {
            val view = GeckoUnderlineText(activity).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 42f)
                setTextColor(Color.BLACK)
                includeFontPadding = false
                textDirection = direction
                text = words
                underlineAll = true
            }
            view.measure(View.MeasureSpec.makeMeasureSpec((view.paint.measureText(words.take(5)) + 8).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            assertEquals(3, view.layout.lineCount)
            for (line in 0 until 3) {
                val y = view.layout.getLineBaseline(line) + GeckoUnderline.lineFor(view.paint).top
                val left = view.layout.getLineLeft(line)
                for (x in listOf(left + 4, left + view.layout.getLineMax(line) / 2, left + view.layout.getLineMax(line) - 5)) {
                    assertTrue("$words, direction $direction, line $line at $x", Color.alpha(bmp.getPixel(x.toInt(), y)) > 128)
                }
            }
        }
    }
}
