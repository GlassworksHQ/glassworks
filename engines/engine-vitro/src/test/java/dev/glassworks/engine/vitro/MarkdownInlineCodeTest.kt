/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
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
class MarkdownInlineCodeTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun render(
        width: Int,
        content: String = "Kitchen light is `on`.",
        dark: Boolean = true,
        vars: Map<String, String> = emptyMap(),
        sheet: String = "",
        cardSheet: String = "",
    ): TextView {
        val theme = testTheme(dark)
        val card = MarkdownCardView(
            testContext(activity, theme = theme.copy(vars = theme.vars + vars)),
            LovelaceParser.parseCard(
                JSONObject().put("type", "markdown").put("content", content)
                    .put("card_mod", JSONObject().put("style", JSONObject().put("ha-markdown$", sheet).put(".", cardSheet))),
            ),
        )
        card.measure(MeasureSpec.makeMeasureSpec(width * 3 / 2, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        fun findText(v: View): TextView? = when (v) {
            is TextView -> v
            is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { findText(v.getChildAt(it)) }
            else -> null
        }
        return requireNotNull(findText(card))
    }

    @Test fun thePaddedWordWrapsWithItsPeriodOnlyAtTheNarrowWidth() {
        for (width in listOf(150, 324, 498, 672)) {
            val layout = render(width).layout
            val line = if (width == 150) 1 else 0
            assertEquals("width $width", line + 1, layout.lineCount)
            assertEquals(line, layout.getLineForOffset(layout.text.indexOf("on")))
            assertEquals(line, layout.getLineForOffset(layout.text.indexOf('.')))
            assertEquals(0, layout.getLineForOffset(layout.text.indexOf("is")))
        }
    }

    @Test fun aCodeWordAtTheStartOfTheSecondLineKeepsItsLeftPaddingAndThemeColor() {
        val view = render(150, vars = mapOf("markdown-code-background-color" to "#127845"))
        val layout = view.layout
        assertEquals(7f, layout.getPrimaryHorizontal(layout.text.indexOf("on")), 1f)
        val box = draw(view).boundsOf(Color.rgb(18, 120, 69))
        assertEquals(0, box.left)
        assertTrue("only the second line has a background: $box", box.top >= layout.getLineBottom(0))
    }

    @Test fun fencedCodeKeepsTheBlockPaddingOnly() {
        val layout = render(324, "```\non\n```").layout
        assertEquals(0f, layout.getPrimaryHorizontal(layout.text.indexOf("on")), 0.1f)
    }

    @Test fun theRightMarginStaysOutsideTheCodeBackground() {
        val view = render(324, sheet = "ha-markdown-element code { margin-right: 12px }")
        val box = draw(view).boundsOf(codeColor)
        val period = view.layout.getPrimaryHorizontal(view.text.indexOf('.'))
        assertEquals("margin between the fill and the period", 18f, period - box.right, 1f)
    }

    @Test fun aCodeBackgroundPaintsAboveItsHighlightedParent() {
        val view = render(324, "<mark>State <code>on</code>.</mark>")
        val bitmap = draw(view)
        assertEquals(Color.YELLOW, colorBelow(bitmap, view, "State"))
        assertEquals(codeColor, colorBelow(bitmap, view, "on"))
    }

    @Test fun disjointHebrewAndLatinCodeRunsLeaveTheInterveningWordUnpainted() {
        val view = render(324, "Status שלום<code>אב ON</code>.")
        val bitmap = draw(view)
        // Both Hebrew words form one RTL run. The unstyled word sits between the code's two parts.
        fun x(word: String) = view.layout.getPrimaryHorizontal(view.text.indexOf(word) + 1)
        assertTrue(x("אב") < x("שלום") && x("שלום") < x("ON"))
        assertEquals("Hebrew inside code", codeColor, colorBelow(bitmap, view, "אב"))
        assertEquals("Hebrew outside code", Color.TRANSPARENT, colorBelow(bitmap, view, "שלום"))
        assertEquals("Latin inside code", codeColor, colorBelow(bitmap, view, "ON"))
    }

    @Test fun aNarrowTableCellCountsTheClosingPadInItsMinimumWidth() {
        val view = render(150, "<table role='presentation'><tr><td><code>on</code> a</td><td>unbreakableword</td></tr></table>")
        val last = view.text.indexOf("on") + 2
        val needed = android.text.Layout.getDesiredWidth(view.text, 0, last + 1, view.paint)
        assertTrue("cell ${view.width} px, padded code $needed px", view.width >= needed - 0.5f)
        assertEquals(0, view.layout.getLineForOffset(last))
    }

    @Test fun wrappedCodeRoundsOnlyTheOuterEnds() {
        val view = render(150, "`alpha beta gamma delta`")
        val layout = view.layout
        assertEquals(2, layout.lineCount)
        val bitmap = draw(view)
        val first = bitmap.boundsOf(codeColor, 0, layout.getLineBottom(0))
        val last = bitmap.boundsOf(codeColor, layout.getLineTop(1), bitmap.height)
        assertTrue(bitmap.getPixel(first.left, first.top) != codeColor)
        assertEquals("first line ends square", codeColor, bitmap.getPixel(first.right - 1, first.top))
        assertEquals("last line starts square", codeColor, bitmap.getPixel(last.left, last.top))
        assertTrue(bitmap.getPixel(last.right - 1, last.top) != codeColor)
    }

    @Test fun wrappedRtlCodeStartsOnTheRightAndEndsOnTheLeft() {
        val content = "<code>שלום עולם שלום עולם שלום</code>"
        val original = HaLocale.current
        val view = try {
            HaLocale.set(FrontendLocale(language = "en"), notify = false)
            val english = render(150, content)
            val lines = english.layout
            assertEquals(android.text.Layout.DIR_LEFT_TO_RIGHT, lines.getParagraphDirection(0))
            assertTrue(lines.lineCount >= 2)
            val image = draw(english)
            val start = image.boundsOf(codeColor, 0, lines.getLineBottom(0))
            val end = image.boundsOf(codeColor, lines.getLineTop(lines.lineCount - 1), image.height)
            assertTrue(image.getPixel(start.left, start.top) != codeColor)
            assertEquals(codeColor, image.getPixel(start.right - 1, start.top))
            assertEquals(codeColor, image.getPixel(end.left, end.top))
            assertTrue(image.getPixel(end.right - 1, end.top) != codeColor)
            HaLocale.set(FrontendLocale(language = "he"), notify = false)
            render(150, content)
        } finally {
            HaLocale.set(original, notify = false)
        }
        val layout = view.layout
        assertEquals(android.text.Layout.DIR_RIGHT_TO_LEFT, layout.getParagraphDirection(0))
        assertTrue(layout.lineCount >= 2)
        val bitmap = draw(view)
        val first = bitmap.boundsOf(codeColor, 0, layout.getLineBottom(0))
        val last = bitmap.boundsOf(codeColor, layout.getLineTop(layout.lineCount - 1), bitmap.height)
        assertTrue(bitmap.getPixel(first.right - 1, first.top) != codeColor)
        assertEquals(codeColor, bitmap.getPixel(first.left, first.top))
        assertEquals(codeColor, bitmap.getPixel(last.right - 1, last.top))
        assertTrue(bitmap.getPixel(last.left, last.top) != codeColor)
    }

    @Test fun removingPaddingKeepsTheRoundedFontBox() {
        val view = render(324, sheet = "ha-markdown-element code { padding: 0 }")
        val bitmap = draw(view)
        val box = bitmap.boundsOf(codeColor)
        assertTrue("font box $box", box.height() in 21..23)
        assertTrue(bitmap.getPixel(box.left, box.top) != codeColor)
    }

    @Test fun aCardBackgroundVariableDoesNotRebindTheRootCodeColor() {
        val view = render(324, cardSheet = "ha-card { --primary-background-color: #ae3423 }")
        assertEquals(codeColor, colorBelow(draw(view), view, "on"))
    }

    private val codeColor = Color.rgb(17, 17, 17)

    // Sample below the baseline, inside the word so neither caret is at a bidi boundary.
    private fun colorBelow(bitmap: Bitmap, view: TextView, word: String): Int {
        val x = view.layout.getPrimaryHorizontal(view.text.indexOf(word) + 1)
        return bitmap.getPixel(x.toInt(), view.baseline + 4)
    }

    private fun draw(text: TextView) = Bitmap.createBitmap(text.width, text.height, Bitmap.Config.ARGB_8888).also {
        text.draw(Canvas(it))
    }

    private fun Bitmap.boundsOf(color: Int, top: Int = 0, bottom: Int = height) = Rect().also { box ->
        for (y in top until bottom) for (x in 0 until width) {
            if (getPixel(x, y) == color) box.union(x, y, x + 1, y + 1)
        }
    }

    @Test fun roundedBackgroundIncludesBothPadsButDoesNotFillTheLineBox() {
        for (dark in listOf(true, false)) {
            val view = render(324, dark = dark)
            val bitmap = draw(view)
            val color = if (dark) Color.rgb(17, 17, 17) else Color.rgb(250, 250, 250)
            val box = bitmap.boundsOf(color)
            assertTrue("background $box", box.width() in 35..38 && box.height() in 27..30)
            assertTrue("rounded corner", bitmap.getPixel(box.left, box.top) != color)
            val layout = view.layout
            assertEquals(box.left + 7f, layout.getPrimaryHorizontal(layout.text.indexOf("on")), 1f)
            assertEquals(box.right.toFloat(), layout.getPrimaryHorizontal(layout.text.indexOf('.')), 1f)
            assertEquals(render(324, "Kitchen light is on.").height, view.height)
        }
    }
}
