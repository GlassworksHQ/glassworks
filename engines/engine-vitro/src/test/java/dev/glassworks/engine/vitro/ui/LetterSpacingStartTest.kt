/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View.MeasureSpec
import android.view.ViewGroup.LayoutParams
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.LetterSpacingSpan
import dev.glassworks.engine.vitro.cards.MdWrapText
import dev.glassworks.engine.vitro.cards.WholeWordText
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.theme.CssTextShadow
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

    private fun TextView.render(value: CharSequence, space: Int, box: Int, align: Int): Bitmap {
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

    @Test fun blurredShadowStillExtendsPastTheTextBox() = densities { page, dp ->
        val line = CastingText(page)
        line.render("H", 12, (48 * dp).roundToInt(), Gravity.LEFT)
        TextCast.set(line, CssTextShadow(-8f, 0f, 4f, Color.RED), dp)
        val room = (16 * dp).roundToInt()
        val image = Bitmap.createBitmap(line.width + room, line.height, Bitmap.Config.ARGB_8888)
        line.draw(Canvas(image).apply { translate(room.toFloat(), 0f) })
        assertTrue("shadow at $dp", image.edge() < room - 2 * dp)
    }

    private fun Bitmap.redColumns() = (0 until width).filter { x ->
        (0 until height).any { y -> getPixel(x, y).let { Color.alpha(it) > 96 && Color.green(it) == 0 } }
    }

    @Test fun anInlineImageKeepsItsBoxBeforeSpacedLetters() = densities { page, dp ->
        val line = MdWrapText(page)
        val box = (144 * dp).roundToInt()
        val size = (15 * dp).roundToInt()
        val image = ColorDrawable(Color.RED).apply { setBounds(0, 0, size, size) }
        val words = SpannableString("\ufffcH").apply {
            setSpan(ImageSpan(image), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val plain = line.render(words, 0, box, Gravity.LEFT)
        val spaced = line.render(words, 12, box, Gravity.LEFT)
        assertEquals("image at $dp", plain.redColumns(), spaced.redColumns())
        assertEquals("letter at $dp", plain.edge(true), spaced.edge(true))
    }

    @Test fun onlyTheInlineSpanCarriesSpacing() = densities { page, dp ->
        val line = MdWrapText(page)
        val box = (144 * dp).roundToInt()
        val words = SpannableString("HHH").apply {
            setSpan(ForegroundColorSpan(Color.RED), 1, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val plain = line.render(words, 0, box, Gravity.LEFT)
        words.setSpan(LetterSpacingSpan(0.6f, null), 1, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val spaced = line.render(words, 0, box, Gravity.LEFT)
        assertEquals("inline at $dp", plain.redColumns(), spaced.redColumns())
        assertEquals(plain.edge(), spaced.edge())
        assertEquals(plain.edge(true) + 12.0 * dp, spaced.edge(true).toDouble(), 1.0)
    }

    @Test fun anOverwideWordDrawnByAReplacementStillCarriesSpacing() = densities { page, dp ->
        val line = WholeWordText(page)
        val box = (48 * dp).roundToInt()
        val plain = line.render("H", 0, box, Gravity.LEFT)
        val word = "HHHHHH"
        line.showText(word)
        val spaced = line.render(word, 12, box, Gravity.LEFT)
        assertEquals("word at $dp", plain.edge(), spaced.edge())
    }

    @Test fun changingDirectionDoesNotClipInkAcrossALineBreak() = densities { page, dp ->
        val line = CastingText(page)
        val box = (144 * dp).roundToInt()
        line.setLineSpacing(-10 * dp, 1f)
        val words = SpannableString("g\nא").apply {
            setSpan(ForegroundColorSpan(Color.RED), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        fun Bitmap.lowestRed() = (0 until height).last { y ->
            (0 until width).any { x -> getPixel(x, y).let { Color.alpha(it) > 96 && Color.green(it) == 0 } }
        }
        val plain = line.render(words, 0, box, Gravity.START)
        val spaced = line.render(words, 12, box, Gravity.START)
        assertEquals("descender at $dp", plain.lowestRed(), spaced.lowestRed())
    }

    @Test fun theFullAdvanceDecidesWhetherARightAlignedLineFits() = densities { page, dp ->
        val line = GeckoCutText(page).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val word = "HHHH"
        val bearing = line.render("H", 0, (140 * dp).roundToInt(), Gravity.LEFT).edge()
        for (width in listOf(101, 140, 101)) {
            val box = (width * dp).roundToInt()
            val image = line.render(word, 12, box, Gravity.RIGHT)
            val keep = GeckoTextCut.keep(word, line.paint, box.toFloat(), dp)
            val expected = if (width == 140) word else word.take(keep) + "…"
            assertEquals("fit at $dp/$width", expected, line.layout.text.toString())
            val au = GeckoTextCut.appUnitsPerDevPx(dp)
            val advance = GeckoTextCut.advances(word.take(keep), line.paint, au).sum() +
                if (keep == GeckoTextCut.WHOLE) 0 else GeckoTextCut.markerWidth(line.paint, au)
            val start = box - advance.toFloat() / au + bearing
            assertTrue("right-aligned at $dp/$width expected $start, got ${image.edge()}", abs(image.edge() - start) < 2f)
        }
    }

    @Test fun aSmallClipDrawsOnlyNearbyLinesOfLongSpacedMarkdown() {
        Robolectric.buildActivity(Activity::class.java).setup().use {
            val page = dashboardContext(it.get(), null)
            val line = MdWrapText(page)
            val drawn = mutableListOf<Int>()
            val words = SpannableString(List(200) { "HHH" }.joinToString("\n"))
            repeat(200) { i ->
                val count = object : SpacedWord() {
                    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?) = 10
                    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
                        drawn += i
                    }
                }
                words.setSpan(count, i * 4, i * 4 + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            for (mixed in listOf(false, true)) {
                if (mixed) words.setSpan(LetterSpacingSpan(0.25f, null), 1, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                line.render(words, 12, 200, Gravity.LEFT)
                assertEquals(200, line.lineCount)
                val layout = line.layout
                val top = layout.getLineBaseline(100) - 3
                val clip = Canvas(Bitmap.createBitmap(200, 4, Bitmap.Config.ARGB_8888))
                clip.translate(0f, -top.toFloat())
                drawn.clear()
                line.draw(clip)
                assertTrue("mixed=$mixed drew ${drawn.size} lines", 100 in drawn && drawn.size <= 8)
                if (!mixed) assertEquals("uniform text uses the source layout's visible range", listOf(100), drawn)
            }
        }
    }

    @Test fun clampWithoutAPrefixDrawsTheMarkerAtItsPlainOrigin() = densities { page, dp ->
        val box = (25 * dp).roundToInt()
        val line = GeckoWrapText(page).apply { clampLines = 1 }
        val plain = line.render("…", 0, box, Gravity.LEFT)
        val clamp = line.render("W W", 12, box, Gravity.LEFT)
        assertEquals("…", line.layout.text.toString())
        assertEquals("marker at $dp", plain.edge(), clamp.edge())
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
