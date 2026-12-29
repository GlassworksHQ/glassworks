/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Typeface
import android.text.Layout
import android.text.TextPaint
import android.view.View
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.EntityRowSupport
import dev.glassworks.engine.vitro.cards.RowTextWidth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.ceil

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 34], application = Application::class)
class EntityRowWidthTest {
    @Test fun aShortValueLeavesItsWordsUnmeasured() {
        assertEquals(55, EntityRowSupport.shrinkEndWidth(320, 1f, 55) { error("the full state fits") })
    }

    @Test fun measuringARealRowDefersTheWordWidthUntilTheStateNeedsToShrink() {
        val ctx = testContext(RuntimeEnvironment.getApplication())
        val row = EntityRowView(ctx, TextPaint().apply { textSize = 16f * ctx.dp }, switch = null)
        row.setName("Desk")
        row.setState("21.4 °C")
        // Both paths draw the same text. Read the lazy cache without calling the method that fills it.
        val state = row.javaClass.getDeclaredField("state").apply { isAccessible = true }.get(row)!!
        val minimum = state.javaClass.getDeclaredField("minContent").apply { isAccessible = true }
        fun layout(dp: Float) {
            row.measure(View.MeasureSpec.makeMeasureSpec(ctx.px(dp), View.MeasureSpec.EXACTLY), 0)
            row.layout(0, 0, row.measuredWidth, row.measuredHeight)
        }
        layout(400f)
        assertEquals("21.4 °C", row.drawnTexts().last().text.toString())
        assertEquals("a fitting state needs only its full width", -1, minimum.getInt(state))
        layout(120f)
        assertTrue("the same state needs its widest word in a narrow row", minimum.getInt(state) > 0)
    }

    /** Original flex calculation, with the minimum width already measured. */
    private fun eager(content: Int, dp: Float, full: Int, widest: Int): Int {
        val width = minOf(full, content)
        if (widest >= full) return width
        val basis = 0.3f * content
        val over = 40f * dp + 24f * dp + basis + full - content
        if (over <= 0f) return width
        return ceil(maxOf(full - over * full / (basis + full), widest.toFloat())).toInt().coerceIn(0, width)
    }

    @Test fun endWidthsMatchTheEagerCalculationEitherSideOfTheWrapPoint() {
        val values = listOf("On", "21.4 °C", "42%", "12 kWh", "٢٣ درجة", "נורה כבויה", "居間", "A very long label with units and breaks / test-case")
        val paint = TextPaint()
        var measured = 0
        var skipped = 0
        for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) for (scale in listOf(0.8f, 1f, 1.5f)) {
            paint.textSize = 14f * scale * dp
            for (face in listOf(Typeface.DEFAULT, Typeface.SERIF, Typeface.MONOSPACE)) for (text in values) {
                paint.typeface = face
                val full = ceil(Layout.getDesiredWidth(text, paint)).toInt()
                val widest = ceil(RowTextWidth.widestRun(text) { a, b -> Layout.getDesiredWidth(text, a, b, paint) }).toInt()
                val threshold = ((64 * dp + full) / 0.7f).toInt()
                for (room in listOf(0, (150 * dp).toInt(), threshold - 1, threshold, threshold + 1, threshold + 2, (400 * dp).toInt())) {
                    val expected = eager(room, dp, full, widest)
                    var read = false
                    val actual = EntityRowSupport.shrinkEndWidth(room, dp, full) { read = true; widest }
                    assertEquals("$text at $dp x $scale in $room", expected, actual)
                    if (read) measured++ else skipped++
                }
            }
        }
        assertTrue(measured > 0 && skipped > 0)
    }
}
