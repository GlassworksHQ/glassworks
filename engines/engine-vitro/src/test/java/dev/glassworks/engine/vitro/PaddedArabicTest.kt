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
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.MdListSymbol
import dev.glassworks.engine.vitro.cards.MdSizeSpan
import dev.glassworks.engine.vitro.cards.MdTableView
import dev.glassworks.engine.vitro.cards.ownFontLineHeight
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.HaGridLayout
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

    private fun markdownCard(width: Int, content: String?): MarkdownCardView {
        val file = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/corpus/markdown-inter-arabic-unit.json")
        val json = JSONObject(file.readText()).getJSONObject("card")
        if (content != null) json.put("content", content)
        val config = LovelaceParser.parseCard(json)
        val card = MarkdownCardView(testContext(VitroFontContext(activity, "Inter")), config)
        card.applyCardMod(config)
        card.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        return card
    }

    private fun markdownLines(width: Int, content: String? = null) =
        ParityViews.textViews(markdownCard(width, content)).filter { it.text.endsWith("°C") }

    private fun onBothPages(check: (MarkdownCardView, Boolean, String) -> Unit) {
        val original = HaLocale.current
        try {
            for (rtl in listOf(false, true)) {
                HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
                val word = if (rtl) "Kitchen" else "מטבח"
                val content = listOf("# $word", "- $word", "1. $word", "> $word", "<pre>$word</pre>", "<dl><dt>Term</dt><dd>$word</dd></dl>",
                    "| $word | $word |\n| --- | --- |\n| $word | $word |").joinToString("\n\n")
                check(markdownCard(750, content), rtl, word)
            }
        } finally {
            HaLocale.set(original, notify = false)
        }
    }

    @Test fun headingsListsQuotesPreAndTableCellsStartAtThePageEdge() = onBothPages { card, rtl, word ->
        val blocks = ParityViews.textViews(card).filter { word in it.text }
        assertEquals(10, blocks.size)
        for (view in blocks) {
            val layout = view.layout
            assertEquals(if (rtl) Layout.DIR_RIGHT_TO_LEFT else Layout.DIR_LEFT_TO_RIGHT, layout.getParagraphDirection(0))
            if (rtl) assertEquals(layout.width.toFloat(), layout.getLineRight(0), 1f)
            else assertEquals(0f, layout.getLineLeft(0), 1f)
        }
    }

    @Test fun talkBackReadsTheOriginalWordsWithoutDirectionMarks() = onBothPages { card, _, word ->
        val labels = ParityViews.textViews(card).filter { word in it.text }
        assertEquals(10, labels.size)
        for (label in labels) assertEquals(word, label.contentDescription?.toString())
    }

    @Test fun definitionDescriptionsIndentFromThePageStart() = onBothPages { card, rtl, word ->
        val views = ParityViews.textViews(card)
        val term = views.single { "Term" in it.text }
        val description = views[views.indexOf(term) + 1]
        assertTrue(word in description.text)
        fun start(v: View) = ParityViews.offsetIn(card, v).first + if (rtl) v.width else 0
        assertEquals(if (rtl) -60f else 60f, start(description) - start(term), 1f)
    }

    @Test fun hebrewListDiscsFollowTheExactRightEdgeOfTheGridTrack() {
        val original = HaLocale.current
        try {
            HaLocale.set(FrontendLocale(language = "he"), notify = false)
            val file = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/corpus/rtl-he-markdown-list.json")
            val config = LovelaceParser.parseCard(JSONObject(file.readText()).getJSONObject("card"))
            // Device batch b562, run 50655829636. At 497.8 CSS px the track ends at 746.7 device px.
            for ((width, span) in listOf(225 to 12, 486 to 24, 1008 to 48, 747 to 36)) {
                val card = MarkdownCardView(testContext(activity, cardLayout = "grid"), config)
                val grid = HaGridLayout(activity, span, 12, 12, false)
                grid.addView(card, HaGridLayout.LayoutParams(span, full = true))
                grid.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                grid.layout(0, 0, width, grid.measuredHeight)
                val discs = ParityViews.all(card).filterIsInstance<MdListSymbol>().toList()
                assertEquals(2, discs.size)
                for (disc in discs) {
                    val image = Bitmap.createBitmap(disc.width, disc.height, Bitmap.Config.ARGB_8888)
                    disc.draw(Canvas(image))
                    var mass = 0.0
                    var moment = 0.0
                    for (y in 0 until image.height) for (x in 0 until image.width) {
                        val alpha = image.getPixel(x, y) ushr 24
                        mass += alpha
                        moment += alpha * (x + 0.5)
                    }
                    image.recycle()
                    val center = ParityViews.offsetIn(card, disc).first + moment / mass
                    assertEquals("width=$width", if (width == 747) 675.88 else width - 70.625, center, 0.2)
                }
            }
        } finally {
            HaLocale.set(original, notify = false)
        }
    }

    @Test fun theDiscLeavesASpaceOnTheTextSideOfTheMarker() = onBothPages { card, rtl, _ ->
        val bullet = ParityViews.all(card).filterIsInstance<MdListSymbol>().single()
        val bitmap = Bitmap.createBitmap(bullet.width, bullet.height, Bitmap.Config.ARGB_8888)
        bullet.draw(Canvas(bitmap))
        val ink = (0 until bullet.width).filter { x ->
            (0 until bullet.height).any { y -> bitmap.getPixel(x, y) ushr 24 >= 128 }
        }
        // Gecko's disc is centered 286.5 units into a 984-unit marker, mirrored on a Hebrew page.
        val middle = (ink.first() + ink.last() + 1) / 2f
        assertEquals(bullet.width * (286.5f / 984f), if (rtl) bullet.width - middle else middle, 1f)
    }

    @Test fun listMarkersHangInTheIndentBesideTheirText() = onBothPages { card, rtl, word ->
        val views = ParityViews.textViews(card)
        val bullet = ParityViews.all(card).filterIsInstance<MdListSymbol>().single()
        val number = views.single { "1." in it.text }
        val labels = views.filter { word in it.text }
        fun left(v: View) = ParityViews.offsetIn(card, v).first
        for ((marker, label) in listOf(bullet to labels[1], number to labels[2])) {
            val edge = left(label) + if (rtl) label.width else 0
            val heading = left(labels.first()) + if (rtl) labels.first().width else 0
            assertEquals(if (rtl) 60f else -60f, heading - edge, 1f)
            val gap = if (rtl) left(marker) - edge else edge - left(marker) - marker.width
            assertTrue("marker gap $gap, rtl=$rtl", gap in 0f..12f)
        }
        assertEquals(if (rtl) Layout.DIR_RIGHT_TO_LEFT else Layout.DIR_LEFT_TO_RIGHT, number.layout.getParagraphDirection(0))
        fun baseline(v: TextView) = ParityViews.offsetIn(card, v).second + v.baseline
        assertEquals(baseline(labels[2]), baseline(number), 1f)
        if (rtl) assertEquals(0f, number.layout.getLineLeft(0), 1f)
        else assertEquals(number.width.toFloat(), number.layout.getLineRight(0), 1f)
    }

    @Test fun theFirstTableColumnAndTheTableStartOnThePageSide() = onBothPages { card, rtl, _ ->
        val table = ParityViews.all(card).filterIsInstance<MdTableView>().single()
        assertEquals(rtl, table.getChildAt(0).left > table.getChildAt(1).left)
        assertEquals(rtl, table.getChildAt(2).left > table.getChildAt(3).left)
        val parent = table.parent as View
        assertEquals(0, if (rtl) parent.width - table.right else table.left)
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
