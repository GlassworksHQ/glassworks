/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.TextDirectionHeuristics
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.CssBlockText
import dev.glassworks.engine.vitro.cards.isBidiControl
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.stackTitle
import dev.glassworks.engine.vitro.device.VitroDump
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #2680: [CssBlockText] gives TalkBack the whole text while it shows GeckoView's lines, and takes that description back
 * when it shows the whole text again. A description its caller set is the caller's: never replaced, never cleared.
 * #2679: its paragraph takes the view's direction, as a card header takes the page's, not its text's first letter's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths: a word wider than its box
class CssBlockTextTest {
    private fun block(text: CharSequence) = CssBlockText(RuntimeEnvironment.getApplication()).apply {
        layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 24f)
        this.text = text
    }

    /** Measures [v] at [px] wide: a word wider than that puts it on GeckoView's lines. */
    private fun measure(v: View, px: Int) =
        v.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))

    private fun lined(v: CssBlockText) = v.text.toString() != "Downstairs lights"

    @Test
    fun withoutACallersDescriptionTheLinesReadAsTheWholeTextUntilItIsWholeAgain() {
        val v = block("Downstairs lights")
        measure(v, 40)
        assertTrue("a word wider than 40 px puts it on GeckoView's lines", lined(v))
        assertEquals("Downstairs lights", v.contentDescription?.toString())
        measure(v, 2000)
        assertEquals("Downstairs lights", v.text.toString())
        assertNull("whole again: its own description goes", v.contentDescription)
        // Lined again, then new text: the description it made for the old text goes with it.
        measure(v, 40)
        v.text = "Hall"
        assertNull(v.contentDescription)
    }

    @Test
    fun aCallersDescriptionSurvivesTheLinesWideningAndNewText() {
        val v = block("Downstairs lights")
        v.contentDescription = "Lights, downstairs"
        measure(v, 40)
        assertTrue(lined(v))
        assertEquals("the lines don't replace it", "Lights, downstairs", v.contentDescription?.toString())
        measure(v, 2000)
        assertEquals("whole again: still the caller's", "Lights, downstairs", v.contentDescription?.toString())
        measure(v, 40)
        v.text = "Upstairs lights"
        assertEquals("new text: still the caller's", "Lights, downstairs", v.contentDescription?.toString())
    }

    @Test
    fun aDescriptionSetWhileLinedIsTheCallersAndClearingItHandsBackToTheLines() {
        val v = block("Downstairs lights")
        measure(v, 40)
        v.contentDescription = "Lights, downstairs"
        measure(v, 2000)
        assertEquals("Lights, downstairs", v.contentDescription?.toString())
        // The caller clears it: the view describes its lines again, and takes that back when it's whole.
        v.contentDescription = null
        measure(v, 40)
        assertEquals("Downstairs lights", v.contentDescription?.toString())
        measure(v, 2000)
        assertNull(v.contentDescription)
        // Cleared while the lines show, which stay as they are: TalkBack reads the whole text from the view at once.
        measure(v, 40)
        v.contentDescription = "Lights, downstairs"
        v.contentDescription = null
        assertEquals("Downstairs lights", v.contentDescription?.toString())
    }

    /**
     * #2679: a title in left-to-right letters is laid out as before: no mark, the same width and lines, a line with no
     * strong letter ("12345678") included. (A wrapped line of it that starts right to left is the next test's.)
     */
    @Test
    fun aLeftToRightTitleInALeftToRightViewIsLaidOutAsBefore() {
        for (title in listOf("Downstairs lights", "12 Downstairs", "Downstairs 12345678")) {
            val v = block(title)
            measure(v, 400)
            assertEquals(title, v.text.toString())
            assertEquals(title, kotlin.math.ceil(Layout.getDesiredWidth(title, v.paint)).toInt(), v.measuredWidth)
            assertNull(v.contentDescription)
            measure(v, 40)
            val lines = v.text.split('\n')
            assertEquals(title.split(' '), lines)
            val widest = lines.maxOf { Layout.getDesiredWidth(it, v.paint) }
            assertEquals(title, kotlin.math.ceil(widest).toInt() + 1, v.measuredWidth)
        }
    }

    private fun startsRightToLeft(line: String) = TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(line, 0, line.length)

    /**
     * #2679 review: a title that starts left to right, wrapped so that a line of it starts right to left. GeckoView's lines
     * are paragraphs of their own here, so that line takes the mark, and starts at the left edge as it does in HA's
     * `h1`, one left-to-right paragraph. The line that starts left to right takes none.
     */
    @Test
    fun aWrappedLineThatStartsRightToLeftStartsAtTheLeftEdgeToo() {
        val title = "Downstairs התאורה"
        val v = block(title)
        measureExactly(v, 40)
        assertEquals(listOf("Downstairs", "\u200Eהתאורה"), v.text.lines())
        assertTrue("every line at its left edge, ${lefts(v)}", lefts(v).all { it < 0.5f })
        assertEquals(title, v.contentDescription?.toString())
    }

    /** #2679: a caller's spans keep their letters behind the mark, each shifted by one. */
    @Test
    fun theMarkShiftsTheCallersSpans() {
        val title = SpannableString("התאורה בקומה").apply {
            setSpan(ForegroundColorSpan(Color.RED), 0, 6, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(StyleSpan(Typeface.BOLD), 7, 12, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val v = block(title)
        measureExactly(v, 400)
        val shown = v.text as Spanned
        assertEquals('\u200E', shown[0])
        val red = shown.getSpans(0, shown.length, ForegroundColorSpan::class.java).single()
        assertEquals(1 to 7, shown.getSpanStart(red) to shown.getSpanEnd(red))
        val bold = shown.getSpans(0, shown.length, StyleSpan::class.java).single()
        assertEquals(8 to 13, shown.getSpanStart(bold) to shown.getSpanEnd(bold))
    }

    /**
     * #2679: accessibility reads the title without the mark. The node's text is the shown text, the zero-width mark in
     * it (a format character, which isn't spoken), and TalkBack speaks the description, the caller's text, instead.
     */
    @Test
    fun accessibilityReadsTheTitleWithoutTheMark() {
        val v = block("התאורה בקומה")
        // A view fills in its node only while attached to a window.
        Robolectric.buildActivity(Activity::class.java).setup().get().setContentView(v)
        measureExactly(v, 400)
        val info = v.createAccessibilityNodeInfo()
        assertEquals("התאורה בקומה", info.contentDescription?.toString())
        assertEquals("\u200Eהתאורה בקומה", info.text?.toString())
    }

    /** Lays [v] out exactly [px] wide, as a header that fills its card is. */
    private fun measureExactly(v: View, px: Int) =
        v.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))

    /** Each line's left edge in [v], px from its content box's left. */
    private fun lefts(v: CssBlockText) = (0 until v.layout.lineCount).map { v.layout.getLineLeft(it) }

    /**
     * #2679: HA's `h1.card-header` takes the page's direction (`direction`, which HA sets from the language), not its text's,
     * so in a left-to-right dashboard a title in Hebrew or Arabic is a left-to-right paragraph: it starts at the card's left
     * edge, and a word too wide for the card runs past its right edge, on the lines GeckoView breaks, as any title's does.
     * The app declares no `supportsRtl`, as ours don't, so Android ignores a view's `textDirection`: a mark does it.
     */
    @Test
    fun aRightToLeftTitleInALeftToRightViewStartsAtItsLeftEdge() {
        // Hebrew, Arabic, and Hebrew behind neutral characters (digits, punctuation, a space) that don't set the direction.
        for (title in listOf("התאורה בקומה התחתונה", "الإضاءة في الطابق السفلي", "1. (התאורה) בקומה")) {
            val v = block(title)
            assertEquals(View.LAYOUT_DIRECTION_LTR, v.layoutDirection)
            measureExactly(v, 400)
            assertEquals("$title: whole in 400 px, behind a left-to-right mark", "\u200E" + title, v.text.toString())
            assertEquals("$title: a left-to-right paragraph", Layout.DIR_LEFT_TO_RIGHT, v.layout.getParagraphDirection(0))
            assertTrue("$title: at its left edge, ${lefts(v)}", lefts(v).all { it < 0.5f })
            assertEquals("$title: TalkBack reads it without the mark", title, v.contentDescription?.toString())
            measureExactly(v, 40)
            assertTrue("$title: a word wider than 40 px puts it on GeckoView's lines", v.text.lines().size > 1)
            assertTrue("$title: each line that starts right to left behind the mark, as each is a paragraph of its own: ${v.text.lines()}",
                v.text.lines().all { startsRightToLeft(it.removePrefix("\u200E")) == it.startsWith('\u200E') })
            assertTrue("$title: as wide as its widest line (${v.measuredWidth} px)", v.measuredWidth > 40)
            assertTrue("$title: every line at its left edge, none moved by the widening, ${lefts(v)}", lefts(v).all { it < 0.5f })
            assertEquals(title, v.contentDescription?.toString())
            // A caller's new text whose first letter is left to right needs no mark.
            v.text = "Downstairs התאורה"
            measureExactly(v, 400)
            assertEquals("Downstairs התאורה", v.text.toString())
            assertNull(v.contentDescription)
        }
    }

    /** As in HA's right-to-left dashboard, a title in English there is a right-to-left paragraph; one in Hebrew needs no mark. */
    @Test
    fun aLeftToRightTitleInARightToLeftViewIsARightToLeftParagraph() {
        val info = RuntimeEnvironment.getApplication().applicationInfo
        val flags = info.flags
        // Right to left only in an app that says it supports it (the test app doesn't by itself).
        info.flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            val v = block("Living room").apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
            measureExactly(v, 400)
            assertEquals(View.LAYOUT_DIRECTION_RTL, v.layoutDirection)
            assertEquals("\u200FLiving room", v.text.toString())
            assertEquals(Layout.DIR_RIGHT_TO_LEFT, v.layout.getParagraphDirection(0))
            val he = block("התאורה בקומה").apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
            measureExactly(he, 400)
            assertEquals("התאורה בקומה", he.text.toString())
            // No strong letter: the view's direction already makes it a right-to-left paragraph, so no mark.
            val time = block("12:30").apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
            measureExactly(time, 400)
            assertEquals("12:30", time.text.toString())
        } finally {
            info.flags = flags
        }
    }

    /**
     * #2828: on a panel, Android lays every view out left to right (no `supportsRtl`), and the page's direction comes
     * from HA's language. In a Hebrew dashboard a title in English is a right-to-left paragraph there too, as HA's.
     */
    @Test
    fun inARightToLeftLanguageALeftToRightTitleIsARightToLeftParagraph() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try {
            val v = block("Living room")
            measureExactly(v, 400)
            assertEquals(View.LAYOUT_DIRECTION_LTR, v.layoutDirection)
            assertEquals("\u200FLiving room", v.text.toString())
            assertEquals(Layout.DIR_RIGHT_TO_LEFT, v.layout.getParagraphDirection(0))
            assertEquals("TalkBack reads it without the mark", "Living room", v.contentDescription?.toString())
            val he = block("התאורה בקומה")
            measureExactly(he, 400)
            assertEquals("התאורה בקומה", he.text.toString())
            // A word too wide for the box stays whole there too, each line behind the page's mark (#3479).
            val wide = block("Downstairs lights")
            measureExactly(wide, 40)
            assertEquals("\u200FDownstairs\n\u200Flights", wide.text.toString())
        } finally {
            HaLocale.set(FrontendLocale(), notify = false)
        }
    }

    /** #3479: the line starts at the box's right in a right-to-left page, and a word too wide for it runs past the left. */
    @Test
    fun inARightToLeftPageAWordTooWideForItsBoxRunsPastTheLeft() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try {
            val v = block("הטמפרטורות בבית")
            val column = LinearLayout(RuntimeEnvironment.getApplication()).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(10, 0, 10, 0)
                addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            fun show(px: Int) {
                measureExactly(column, px)
                column.layout(0, 0, column.measuredWidth, column.measuredHeight)
            }
            repeat(2) {
                show(60)
                assertEquals(listOf("הטמפרטורות", "בבית"), v.text.lines())
                assertEquals("its start stays at the box's right", 50, v.right)
                assertTrue("past the left: ${v.left}", v.left < 10)
                assertTrue("every line starts at the right", (0 until v.lineCount).all { v.layout.getLineRight(it) > v.layout.width - 1.5f })
                // Laid out again at the same place, it doesn't move on.
                val left = v.left
                v.requestLayout()
                show(60)
                assertEquals(left, v.left)
                show(420)
                assertEquals("wide enough, it's in its box", listOf(10, 410), listOf(v.left, v.right))
            }
        } finally {
            HaLocale.set(FrontendLocale(), notify = false)
        }
    }

    /** `--ha-stack-title-text-align` on a panel, whose app has no `supportsRtl`: where the title's one line sits, in both directions. */
    @Test
    fun aStackTitleSitsWhereItsThemeAlignsIt() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = VitroView(activity, EntityStore(), 0xFF000000.toInt())
        fun side(align: String?): String {
            val vars = align?.let { mapOf("ha-stack-title-text-align" to it) } ?: emptyMap()
            val v = view.stackTitle(testContext(activity, cardVars = vars), "Den")
            measureExactly(v, 600)
            val (left, right) = v.layout.getLineLeft(0) to v.layout.width - v.layout.getLineRight(0)
            return if (kotlin.math.abs(left - right) < 2f) "center" else if (left < right) "left" else "right"
        }
        val aligns = listOf(null, "start", "center", "end", "left", "right")
        try {
            assertEquals(listOf("left", "left", "center", "right", "left", "right"), aligns.map(::side))
            HaLocale.set(FrontendLocale(language = "he"), notify = false)
            assertEquals(listOf("right", "right", "center", "left", "left", "right"), aligns.map(::side))
        } finally {
            HaLocale.set(FrontendLocale(), notify = false)
        }
    }

    @Test
    fun inAColumnTooNarrowForItsPaddingEachWordStaysWhole() {
        // Four cards in a 150 px stack leave a title's box 0 px wide or less (HA: "The" / "Upstairs", one line for
        // "Downstairs"), where Android put a letter on each line.
        for (px in listOf(48, 30, 0)) {
            val v = block("The Upstairs").apply { setPadding(24, 36, 24, 24) }
            val one = block("Downstairs").apply { setPadding(24, 36, 24, 24) }
            for (t in listOf(v, one)) t.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            assertEquals("$px px", "The\nUpstairs", v.text.toString())
            assertEquals("$px px", listOf(2, 1), listOf(v.lineCount, one.lineCount))
            for (t in listOf(v, one)) {
                val widest = (0 until t.lineCount).maxOf { t.layout.getLineWidth(it) }
                assertTrue("$px px: the word is inside its view, ${t.measuredWidth} for $widest", t.measuredWidth >= widest + 48)
            }
            assertEquals("The Upstairs", v.contentDescription?.toString())
        }
    }

    @Test
    fun aBidiControlIsNoTextAReaderReads() {
        assertTrue(listOf('\u200E', '\u200F', '\u061C', '\u202A', '\u202E', '\u2066', '\u2069').all { it.isBidiControl() })
        assertTrue(listOf('a', ' ', '\u00A0', '\uFEFF', '\u200D', 'א').none { it.isBidiControl() })
        assertEquals("התאורה בקומה", VitroDump.readable("\u200Eהתאורה \u00A0בקומה\uFEFF"))
    }
}
