/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.view.Gravity
import android.view.View.MeasureSpec
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.cards.LetterSpacingSpan
import dev.glassworks.engine.vitro.cards.SwipeCardView
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.cards.cutTextView
import dev.glassworks.engine.vitro.cards.ownFontLineHeight
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.fonts.Sfnt
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.SectionConfig
import dev.glassworks.engine.vitro.ui.ElegantRun
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoWrapText
import dev.glassworks.engine.vitro.ui.VitroFontContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildSection
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.primaryMetrics
import dev.glassworks.engine.vitro.ui.setCssText
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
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

/**
 * Every Vitro text takes Android's elegant faces, as GeckoView does (#3133): an Arabic run draws in Noto Naskh Arabic,
 * lower on the baseline than the compact "UI" face, while a Latin line keeps its baseline and height to the px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ElegantFacesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun line(value: String, css: Boolean, family: String = "Roboto"): TextView = TextView(activity).apply {
        textSize = 24f
        val face = VitroFonts.typeface(activity, Inter.REGULAR, 24f, fontFamily = family)
        if (css) cssTypeface = face else typeface = face
        includeFontPadding = false
        text = value
        measure(MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        layout(0, 0, 480, measuredHeight)
    }

    private fun ink(view: TextView): Rect {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val bounds = Rect()
        for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
            if (bitmap.getPixel(x, y) ushr 24 > 32) bounds.union(x, y, x + 1, y + 1)
        }
        return bounds
    }

    @Test fun aSingleLineThaiNameKeepsItsTallVowelAboveThePrimaryBox() {
        val ctx = testContext(activity)
        for (toggle in listOf(null, HaSwitchView(ctx))) {
            val row = EntityRowView(ctx, EntityRowView.paint(ctx), toggle)
            row.setName("ไฟห้องครัว")
            if (toggle == null) row.setState("21")
            row.commit()
            checkThaiInk(row)
        }
    }

    private fun checkThaiInk(row: EntityRowView) {
        for (width in listOf(225, 486, 747, 1008)) {
            row.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            row.layout(0, 0, width, row.measuredHeight)
            val name = row.drawnTexts().first()
            fun firstInk(draw: (Canvas) -> Unit): Int {
                val bitmap = Bitmap.createBitmap(width, row.height, Bitmap.Config.ARGB_8888)
                draw(Canvas(bitmap))
                return (0 until row.height).first { y ->
                    (name.clipLeft until name.clipLeft + name.clipWidth).any { x -> bitmap.getPixel(x, y) ushr 24 > 32 }
                }
            }
            val full = firstInk {
                it.translate(name.left.toFloat(), name.top.toFloat())
                name.layout.draw(it)
            }
            assertEquals("first ink row at $width px", full, firstInk { row.draw(it) })
        }
    }

    @Test fun standaloneRowsUsePrimaryGeometry() {
        for (scale in listOf(1f, 1.3f)) for (font in listOf("Roboto", "Inter")) {
            val ctx = testContext(VitroFontContext(activity, font), theme = testTheme().copy(fontScale = scale))
            fun geometry(name: String): Pair<Int, Int> {
                val row = EntityRowView(ctx, EntityRowView.paint(ctx), null)
                row.setName(name)
                row.setState("21")
                row.commit()
                row.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                row.layout(0, 0, row.measuredWidth, row.measuredHeight)
                val drawn = row.drawnTexts().first()
                return row.height to (drawn.top + drawn.layout.getLineBaseline(0))
            }
            val primary = geometry("Kitchen")
            assertEquals(60, primary.first)
            assertEquals("$scale $font", primary, geometry("درجة الحرارة"))
        }
    }

    @Test fun narrowArabicWrapMeasuresTheDrawnFace() {
        checkArabicClamp("الإلكترونيات المنزلية والإضاءة في المطبخ")
        checkArabicClamp("إضاءة غرفة نوم كبيرة في بيت العائلة")
    }

    private fun checkArabicClamp(source: String) {
        val label = GeckoWrapText(activity).apply {
            layoutParams = android.view.ViewGroup.LayoutParams(240, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            textSize = 24f
            cssTypeface = VitroFonts.typeface(activity, Inter.REGULAR, 24f)
            clampLines = 2
            text = source
        }
        // The old cut left a joined medial glyph at the end. Its final form pushed the marker onto
        // another line at 51 of these widths, even though both faces agreed on the uncut advance.
        for (w in 80..260) {
            label.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            label.layout(0, 0, w, label.measuredHeight)
            val layout = label.layout
            val shown = layout.text as android.text.Spanned
            assertEquals("width $w: $shown", 2, layout.lineCount)
            assertTrue("width $w: $shown", " …" !in shown)
            assertEquals(shown.indexOf('\n') + 1, layout.getLineEnd(0))
            if (shown.toString().replace('\n', ' ') != source) assertTrue("width $w: $shown", shown.endsWith("…"))
            for (i in 0..1) {
                val start = layout.getLineStart(i)
                val draw = TextPaint().apply { set(label.paint) }
                shown.getSpans(start, start + 1, ElegantRun::class.java).single().updateDrawState(draw)
                assertTrue(draw.isElegantTextHeight)
                // Exclude the paragraph break. getLineWidth can count its advance on RTL lines.
                val segment = shown.subSequence(start, layout.getLineEnd(i)).toString().trimEnd()
                val advance = android.text.Layout.getDesiredWidth(segment, draw)
                assertTrue("width $w: $segment takes $advance", advance <= w + 0.5f)
            }
        }
    }

    @Test fun canvasTextTakesTheElegantFaces() {
        val face = VitroFonts.typeface(activity, Inter.REGULAR, 14f)
        assertTrue(Paint().apply { cssTypeface = face }.isElegantTextHeight)
    }

    @Test fun aLatinLineKeepsItsBaselineAndHeight() {
        for (family in listOf("Roboto", "Inter")) {
            val on = line("Kitchen ceiling light", css = true, family = family)
            val off = line("Kitchen ceiling light", css = false, family = family)
            assertEquals("$family baseline", off.baseline, on.baseline)
            assertEquals("$family height", off.height, on.height)
        }
    }

    @Test fun theMeasuredArabicRunDrawsInTheElegantFace() {
        val text = "الإلكترونيات"
        val view = line(text, css = true)
        val compact = line(text, css = false)
        val drawn = ink(view)
        assertTrue("the ink sits lower relative to the baseline", drawn.top - view.baseline > ink(compact).top - compact.baseline)
        val canvasPaint = Paint(view.paint).apply { cssTypeface = view.typeface }
        val bounds = Rect().also { canvasPaint.getTextBounds(text, 0, text.length, it) }
        // Advance includes the two side bearings, even when no ink reaches the edge.
        // measureText rounds up to an integer. The layout keeps the fractional run advance.
        val advance = canvasPaint.getRunAdvance(text, 0, text.length, 0, text.length, true, text.length)
        val bearings = advance - bounds.width()
        assertEquals("ink extent on the laid-out line", view.layout.getLineWidth(0) - bearings, drawn.width().toFloat(), 2f)
        assertEquals("same shaping for the canvas", advance, view.layout.getLineWidth(0), 0.5f)
    }

    private val fonts = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/fixtures/fonts")

    @Test fun arabicKeepsThePrimaryLineMetricsWithAndWithoutPadding() {
        val inter = VitroFonts.typeface(activity, 400, 24f, fontFamily = "Inter")
        val pacifico = Typeface.createFromFile(File(fonts, "pacifico.ttf"))
        for (face in listOf(inter, pacifico)) for (padded in listOf(false, true)) {
            fun metrics(value: String) = TextView(activity).apply {
                textSize = 24f
                cssTypeface = face
                includeFontPadding = padded
                text = value
                ownFontLineHeight()
                measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                layout(0, 0, measuredWidth, measuredHeight)
            }.let { it.height to it.baseline }
            assertEquals("padding=$padded", metrics("Kitchen"), metrics("المطبخ"))
        }
    }

    @Test fun theArabicTileStateKeepsTheBaselineOfIts22PixelBox() {
        val state = cutTextView(testContext(activity), 12f, android.graphics.Color.WHITE, Inter.REGULAR) as GeckoCutText
        state.gravity = Gravity.CENTER_VERTICAL
        state.maxLines = 1
        state.text = "المطبخ"
        state.measure(MeasureSpec.makeMeasureSpec(340, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(22, MeasureSpec.EXACTLY))
        state.layout(0, 0, 340, 22)
        val shift = state.lineBoxShiftPx
        val baseline = if (shift == 0) state.baseline else state.layout.getLineBaseline(0) + state.extendedPaddingTop + shift
        assertEquals(17, baseline)
    }

    @Test fun composingInTheTodoEditorReplacesThePreviousArabicWord() {
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"todo-list","entity":"todo.chores"}"""))
        val card = TodoListCardView(testContext(activity), config)
        val field = TodoListCardView::class.java.getDeclaredField("input").apply { isAccessible = true }.get(card) as EditText
        val keyboard = requireNotNull(field.onCreateInputConnection(EditorInfo()))
        for (word in listOf("م", "مط", "مطبخ")) {
            keyboard.setComposingText(SpannableStringBuilder(word), 1)
            assertEquals(word, field.text.toString())
            assertEquals(0, BaseInputConnection.getComposingSpanStart(field.text))
            assertEquals(word.length, BaseInputConnection.getComposingSpanEnd(field.text))
        }
        val composing = field.text.getSpans(0, field.length(), ElegantRun::class.java)
        assertEquals(1, composing.size)
        val draw = TextPaint().apply { set(field.paint) }
        composing.single().updateDrawState(draw)
        assertTrue(draw.isElegantTextHeight)
        keyboard.finishComposingText()
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(field.text))
        assertEquals(1, field.text.getSpans(0, field.length(), ElegantRun::class.java).size)
        field.text.replace(0, field.length(), "Kitchen")
        assertTrue(field.text.getSpans(0, field.length(), ElegantRun::class.java).isEmpty())
    }

    @Test fun stylingAnExistingEditorPreservesItsBufferSelectionAndComposition() {
        val editor = EditText(activity)
        val keyboard = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
        keyboard.setComposingText("غرفة", 1)
        val original = editor.text
        repeat(2) { editor.setCssText() }
        assertTrue(editor.text === original)
        assertEquals(4, editor.selectionStart)
        assertEquals(0, BaseInputConnection.getComposingSpanStart(original))
        assertEquals(4, BaseInputConnection.getComposingSpanEnd(original))
        assertEquals(1, original.getSpans(0, original.length, ElegantRun::class.java).size)
    }

    @Test fun letterSpacingKeepsTheRunsChoiceOfFallback() {
        for (elegant in listOf(false, true)) {
            val paint = TextPaint().apply { textSize = 20f; isElegantTextHeight = elegant }
            LetterSpacingSpan(0.1f, null).updateMeasureState(paint)
            assertEquals(elegant, paint.isElegantTextHeight)
        }
    }

    @Test fun theSwipeCounterUsesTheInterBaseline() {
        val ctx = testContext(VitroFontContext(activity, "Inter"))
        val config = LovelaceParser.parseCard(JSONObject(
            """{"type":"custom:swipe-card","parameters":{"pagination":{"type":"fraction"}},"cards":[{"type":"button"},{"type":"button"}]}""",
        ))
        val swipe = SwipeCardView(ctx, config) { android.view.View(activity) }
        swipe.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(150, MeasureSpec.EXACTLY))
        swipe.layout(0, 0, 300, 150)
        var counter = ""
        swipe.draw(object : Canvas(Bitmap.createBitmap(300, 150, Bitmap.Config.ARGB_8888)) {
            override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
                counter = text
                val primary = Paint(paint).apply { isElegantTextHeight = false }
                assertEquals(150f - (10f + 11.2f) * ctx.dp - (primary.ascent() + primary.descent()) / 2f, y, 0.01f)
            }
        })
        assertEquals("1 / 2", counter)
    }

    @Test fun aCutArabicMenuStillShapesTheVisibleRun() {
        val menu = cutTextView(testContext(activity), 14f, android.graphics.Color.WHITE, Inter.REGULAR) as GeckoCutText
        menu.layoutParams = android.view.ViewGroup.LayoutParams(120, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        menu.rtlEllipsis = true
        menu.maxLines = 1
        menu.ellipsize = android.text.TextUtils.TruncateAt.END
        menu.text = "الإلكترونيات المنزلية والإضاءة"
        menu.measure(MeasureSpec.makeMeasureSpec(120, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        menu.layout(0, 0, 120, menu.measuredHeight)
        val shown = menu.layout.text as android.text.Spanned
        assertTrue(shown.toString(), "…" in shown)
        val i = shown.indexOfFirst { it in '\u0600'..'\u06ff' }
        assertTrue(shown.toString(), i >= 0)
        val paint = TextPaint().apply { set(menu.paint) }
        shown.getSpans(i, i + 1, android.text.style.MetricAffectingSpan::class.java).forEach { it.updateMeasureState(paint) }
        assertTrue(shown.toString(), paint.isElegantTextHeight)
    }

    @Test fun metricsFollowThePrimaryFace() {
        val faces = mapOf(
            "Inter" to VitroFonts.typeface(activity, 400, 14f, fontFamily = "Inter"),
            "Pacifico" to Typeface.createFromFile(File(fonts, "pacifico.ttf")),
            "serif" to Typeface.SERIF,
            "monospace" to Typeface.MONOSPACE,
        )
        val changes = mutableListOf<String>()
        for ((name, face) in faces) {
            val p = Paint().apply { textSize = 36f; cssTypeface = face }
            val standard = Paint(p).apply { isElegantTextHeight = false }
            fun metrics(fm: Paint.FontMetrics) = fm.let { listOf(it.ascent, it.descent, it.top, it.bottom) }
            val expected = metrics(standard.fontMetrics)
            val actual = metrics(p.primaryMetrics())
            if (actual != expected) changes += "$name: $expected to $actual"
            val view = TextView(activity).apply { cssTypeface = face; paint.textSize = 36f }
            assertEquals(name, expected, metrics(view.paint.fontMetrics))
        }
        assertTrue(changes.toString(), changes.isEmpty())
    }

    @Test fun comicNeueKeepsItsGeckoLineMetrics() {
        val file = File(fonts, "comic-neue-400.ttf")
        val m = requireNotNull(Sfnt.metrics(file.readBytes()))
        CssLineBoxSpan.registerWebFace(m.unitsPerEm, m.hheaAscent, m.hheaDescent, m.typoAscent, m.typoDescent, m.typoLineGap, m.useTypo)
        val paint = Paint().apply { textSize = 21f; cssTypeface = Typeface.createFromFile(file) }
        val fm = paint.primaryMetrics()
        assertEquals(listOf(19, 5), CssLineBoxSpan.geckoAscentDescent(-fm.ascent, fm.descent, paint.textSize).toList())
    }

    @Test fun sectionTitleKeepsItsPaddedHeight() {
        val dashboard = VitroView(activity, EntityStore(), android.graphics.Color.BLACK)
        val session = dashboard.useTestSession(accessToken = { FakeHaServer.TOKEN })
        // A raw title, before normalization can replace it with a heading card.
        val section = SectionConfig("grid", "Kitchen", 1, emptyList(), emptyList())
        val grid = dashboard.buildSection(section, testContext(activity, session = session), 1, cardOffset = 0)
        val title = grid.getChildAt(0) as TextView
        title.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val reference = TextView(activity).apply {
            text = title.text
            textSize = 15f
            typeface = title.typeface
            measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        }
        assertEquals("section height", reference.measuredHeight, title.measuredHeight)
        assertEquals("section baseline", reference.baseline, title.baseline)
    }
}
