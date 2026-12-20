/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.RelativeSizeSpan
import android.view.View.MeasureSpec
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.MdSizeSpan
import dev.glassworks.engine.vitro.cards.ownFontLineHeight
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.VitroFontContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.testing.RepoFiles
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaddedArabicTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun label(name: String, scale: Float = 0.8f) = padded(SpannableString("$name °C").apply {
        setSpan(RelativeSizeSpan(scale), length - 2, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    })

    private fun padded(value: CharSequence) = TextView(activity).apply {
        textSize = 24f
        cssTypeface = VitroFonts.typeface(activity, 400, 24f, fontFamily = "Inter")
        includeFontPadding = true
        text = value
        ownFontLineHeight()
        measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun TextView.metrics() = height to baseline

    @Test fun smallerUnitKeepsThePaddedInterLineBox() {
        val latin = label("Kitchen")
        val arabic = label("المطبخ")
        assertEquals(latin.metrics(), arabic.metrics())
    }

    @Test fun thePaddedLabelStillShapesArabicWithTheElegantFace() {
        val name = "المطبخ"
        val view = label(name)
        val elegant = TextPaint(view.paint).apply { isElegantTextHeight = true }
        assertEquals(Layout.getDesiredWidth(view.text, elegant), view.layout.getLineWidth(0), 0.5f)
        // The two faces can have identical advances. Check where the Arabic descender actually lands.
        fun bottom(draw: (Canvas) -> Unit): Int {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            draw(Canvas(bitmap))
            return (0 until view.height).last { y ->
                (0 until view.width).any { x -> bitmap.getPixel(x, y) ushr 24 > 32 }
            }
        }
        val expected = bottom { it.drawText(name, 0f, view.baseline.toFloat(), elegant) }
        assertEquals(expected.toFloat(), bottom(view::draw).toFloat(), 1f)
    }

    @Test fun aLargerUnitStillSizesTheLine() {
        val tall = label("المطبخ", 1.8f)
        assertTrue(tall.height > label("المطبخ").height)
        assertEquals(label("Kitchen", 1.8f).metrics(), tall.metrics())
    }

    private fun markdownLines(width: Int, content: String? = null): List<TextView> {
        val file = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/corpus/markdown-inter-arabic-unit.json")
        val json = JSONObject(file.readText()).getJSONObject("card")
        if (content != null) json.put("content", content)
        val config = LovelaceParser.parseCard(json)
        val card = MarkdownCardView(testContext(VitroFontContext(activity, "Inter")), config)
        card.applyCardMod(config)
        card.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        return ParityViews.textViews(card).filter { it.text.endsWith("°C") }.toList()
    }

    @Test fun markdownUsesThePageDirectionEvenWhenTheFirstStrongLetterIsArabic() {
        for (width in listOf(150, 324, 498, 672)) {
            val lines = markdownLines(width * 3 / 2)
            assertEquals(2, lines.size)
            val layout = lines.last().layout
            assertEquals("w$width", Layout.DIR_LEFT_TO_RIGHT, layout.getParagraphDirection(0))
            assertEquals(lines.first().layout.getLineLeft(0), layout.getLineLeft(0), 0.5f)
            val unit = layout.text.toString().indexOf("°C")
            assertTrue(layout.getPrimaryHorizontal(unit) < layout.getPrimaryHorizontal(unit + 1))
            assertTrue(layout.getPrimaryHorizontal(unit) > layout.getLineLeft(0) + layout.getLineWidth(0) / 2)
        }
    }

    @Test fun markdownBreaksKeepThePageDirectionAndTheUnitSpan() {
        val content = "Kitchen<br>المطبخ <small>°C</small>"
        val original = HaLocale.current
        try {
            for (language in listOf("en", "he")) {
                HaLocale.set(FrontendLocale(language = language), notify = false)
                val layout = markdownLines(600, content).single().layout
                assertEquals(2, layout.lineCount)
                val direction = if (language == "he") Layout.DIR_RIGHT_TO_LEFT else Layout.DIR_LEFT_TO_RIGHT
                for (i in 0..1) {
                    assertEquals(direction, layout.getParagraphDirection(i))
                    if (language == "he") assertEquals(layout.width.toFloat(), layout.getLineRight(i), 1f)
                    else assertEquals(0f, layout.getLineLeft(i), 1f)
                }
                val text = layout.text as Spanned
                val span = text.getSpans(0, text.length, MdSizeSpan::class.java).single { text.getSpanEnd(it) == text.length }
                assertEquals("°C", text.subSequence(text.getSpanStart(span), text.getSpanEnd(span)).toString())
            }
        } finally {
            HaLocale.set(original, notify = false)
        }
    }

    @Test fun markdownUnitRespectsItsCssHeightAndFitsThePaddedFontWithoutIt() {
        val lines = markdownLines(600)
        assertEquals(2, lines.size)
        for (line in lines) {
            assertEquals(54, line.height) // 24 CSS px at 1.5 line height and hdpi.
            val run = SpannableString(line.text)
            val unit = run.getSpans(run.length - 2, run.length, MdSizeSpan::class.java).single()
            assertEquals(0.8f * line.textSize, unit.px, 0.01f)
            // Markdown owns the CSS height. Reuse its real inline spans in a padded label without that override.
            run.getSpans(0, run.length, CssLineBoxSpan::class.java).forEach { run.removeSpan(it) }
            assertEquals(label("Kitchen").metrics(), padded(run).metrics())
        }
    }
}
