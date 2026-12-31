/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View.MeasureSpec
import android.view.ViewGroup.LayoutParams
import android.widget.TextView
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LetterSpacingStartTest {
    private fun densities(check: (android.content.Context, Float) -> Unit) {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use {
                val page = dashboardContext(it.get(), null)
                check(page, page.resources.displayMetrics.density)
            }
        }
    }

    private fun TextView.render(value: String, space: Int, box: Int, align: Int): Bitmap {
        layoutParams = LayoutParams(box, LayoutParams.WRAP_CONTENT)
        gravity = align or Gravity.TOP
        includeFontPadding = false
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20f)
        cssTypeface = VitroFonts.typeface(context, 400, 20f, fontFamily = "sans-serif")
        setCssLetterSpacing(space / 20f)
        text = value
        measure(MeasureSpec.makeMeasureSpec(box, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        layout(0, 0, box, measuredHeight)
        return Bitmap.createBitmap(box, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }
    }

    private fun Bitmap.edge(rtl: Boolean = false, rows: IntRange = 0 until height): Int {
        val cols = if (rtl) width - 1 downTo 0 else 0 until width
        return cols.first { x -> rows.any { y -> Color.alpha(getPixel(x, y)) > 96 } }
    }

    /** GeckoView centers the full advance, including one trailing space per glyph. */
    @Test fun firstInkFollowsTheSpacedAdvanceOnEitherSide() = densities { page, dp ->
        val box = (216 * dp).roundToInt()
        for (rtl in listOf(false, true)) {
            val before = HaLocale.current
            try {
                HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
                val line = GeckoCutText(page)
                val word = if (rtl) "אאאא" else "HHHH"
                for (align in listOf(Gravity.LEFT, Gravity.CENTER_HORIZONTAL, Gravity.RIGHT)) {
                    val plain = line.render(word, 0, box, align)
                    val fraction = when (align) {
                        Gravity.LEFT -> 0f
                        Gravity.RIGHT -> 1f
                        else -> 0.5f
                    }
                    for (space in listOf(12, -4)) {
                        val ink = line.render(word, space, box, align).edge(rtl)
                        val expected = plain.edge(rtl) + ((if (rtl) 1f else 0f) - fraction) * word.length * space * dp
                        assertTrue("dp=$dp $word align=$align space=$space expected $expected, got $ink", abs(expected - ink) < 2f)
                    }
                    if (align == Gravity.CENTER_HORIZONTAL) {
                        line.centreExactly = true
                        val exact = line.render(word, 12, box, align).edge(rtl)
                        val expected = plain.edge(rtl) + (if (rtl) 24 else -24) * dp
                        assertTrue("exact center $dp $word expected $expected, got $exact", abs(expected - exact) < 2f)
                        line.centreExactly = false
                    }
                    assertTrue("spacing reset", plain.sameAs(line.render(word, 0, box, align)))
                }
            } finally {
                HaLocale.set(before, notify = false)
            }
        }
    }

    @Test fun rtlCutKeepsTheFirstLetterAtTheRightAndTheMarkerAfterTheFullAdvance() {
        val before = HaLocale.current
        try {
            HaLocale.set(FrontendLocale(language = "he"), notify = false)
            densities { page, dp ->
                val line = GeckoCutText(page).apply {
                    pageParagraph = true
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val box = (130 * dp).roundToInt()
                val plain = line.render("אאאא…", 0, box, Gravity.RIGHT)
                val cut = line.render("אאאאאאאא", 12, box, Gravity.RIGHT)
                assertEquals("אאאא…", line.layout.text.toString().removePrefix("\u200f"))
                assertEquals("first letter at $dp", plain.edge(true).toDouble(), cut.edge(true).toDouble(), 1.0)
                assertTrue("RTL dots at $dp: ${cut.edge()} vs ${plain.edge()}", abs(cut.edge() - (plain.edge() - 4 * 12 * dp)) < 2f)
            }
        } finally {
            HaLocale.set(before, notify = false)
        }
    }

    @Test fun aScriptMinikinLeavesUnspacedDoesNotMove() {
        val before = HaLocale.current
        try {
            HaLocale.set(FrontendLocale(language = "ar"), notify = false)
            densities { page, dp ->
                val line = GeckoCutText(page)
                val box = (216 * dp).roundToInt()
                val plain = line.render("باب", 0, box, Gravity.RIGHT)
                assertTrue("Arabic at $dp", plain.sameAs(line.render("باب", 12, box, Gravity.RIGHT)))
            }
        } finally {
            HaLocale.set(before, notify = false)
        }
    }

    @Test fun eachWrappedLineAndThePrefixBeforeAnUnspacedMarkerStartAtTheBox() = densities { page, dp ->
        val box = (130 * dp).roundToInt()
        val line = GeckoCutText(page).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val start = line.render("H", 0, box, Gravity.LEFT).edge()
        val dots = line.render("HHHH…", 0, box, Gravity.LEFT).edge(rtl = true)
        val cut = line.render("HHHHHHHH", 12, box, Gravity.LEFT)
        assertEquals("HHHH…", line.layout.text.toString())
        assertEquals("cut at $dp", start.toDouble(), cut.edge().toDouble(), 1.0)
        val expected = dots + 4 * 12 * dp
        val actual = cut.edge(rtl = true)
        assertTrue("dots at $dp expected $expected, got $actual", abs(actual - expected) < 2f)
        val wrap = GeckoWrapText(page)
        val lines = wrap.render("HHHH HHHH", 12, box, Gravity.LEFT)
        assertEquals(2, wrap.lineCount)
        for (i in 0..1) {
            val rows = wrap.layout.getLineTop(i) until wrap.layout.getLineBottom(i)
            assertEquals("line $i at $dp", start.toDouble(), lines.edge(rows = rows).toDouble(), 1.0)
        }
    }
}
