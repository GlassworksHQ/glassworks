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
    ): TextView {
        val theme = testTheme(dark)
        val card = MarkdownCardView(
            testContext(activity, theme = theme.copy(vars = theme.vars + vars)),
            LovelaceParser.parseCard(JSONObject().put("type", "markdown").put("content", content)),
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

    private fun draw(text: TextView) = Bitmap.createBitmap(text.width, text.height, Bitmap.Config.ARGB_8888).also {
        text.draw(Canvas(it))
    }

    private fun Bitmap.boundsOf(color: Int) = Rect().also { box ->
        for (y in 0 until height) for (x in 0 until width) {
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
