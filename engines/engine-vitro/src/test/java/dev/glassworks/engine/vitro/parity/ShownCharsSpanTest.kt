/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import dev.glassworks.engine.vitro.device.ShownChars
import dev.glassworks.engine.vitro.ui.ExactTextClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * #3124 review: [ShownChars.span] measures a surrogate pair (an emoji) as one char, on a right-to-left line and at a
 * wrapped line's end, where measuring each half alone could put one at a caret with no width.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShownCharsSpanTest {
    private val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { textSize = 30f }

    private fun layout(text: String, width: Int): Layout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width).setIncludePad(false).build()

    private fun assertWhole(layout: Layout, line: Int, at: Int) {
        val text = layout.text
        assertEquals(2, ShownChars.Graphemes(text).units(at, layout.getLineEnd(line)))
        val (l, r) = ShownChars.span(layout, line, at, 0f, 0f, null, bidi = true, count = 2)
        val w = Layout.getDesiredWidth(text, at, at + 2, paint)
        assertTrue("a pair has its glyph's width ($l to $r, $w)", w > 0f && abs((r - l) - w) < 1f)
    }

    @Test
    fun aClipReadsTheWholeGraphemeAtItsMiddle() {
        val flag = "\uD83C\uDDE8\uD83C\uDDE6"
        val coder = "\uD83D\uDC69\u200D\uD83D\uDCBB"
        for (cluster in listOf(flag, coder, "\uD83D\uDC4D\uD83C\uDFFD", "\u2764\uFE0F", "e\u0301")) {
            val text = "A$cluster!"
            val count = ShownChars.Graphemes(text).units(1, text.length)
            assertEquals(cluster, cluster.length, count)
            val exact = object : ExactTextClip {
                override val textShiftPx = 0f
                override val clipRightPx = 20f
                override fun drawnSpan(offset: Int) = if (offset == 2) 10f to 30f else 10f to 10f
            }
            val (l, r) = ShownChars.span(layout(text, 500), 0, 1, 0f, 0f, exact, count = count)
            assertEquals(cluster, 10f to 30f, l to r)
            val edge = ShownChars.Edges(0, 20, exact.clipRightPx)
            assertTrue(edge.shows(l, r))
            assertFalse(edge.sure(l, r))
            assertTrue(edge.may(l, r))
            assertFalse(ShownChars.Edges(0, 19, 19f).may(l, r))
        }
    }

    @Test
    fun aPairOnARightToLeftLineIsMeasuredWhole() {
        val text = "אבג \uD83D\uDCA1 דהו"
        assertWhole(layout(text, 2000), 0, text.indexOf('\uD83D'))
    }

    @Test
    fun aPairEndingAWrappedRightToLeftLineIsMeasuredWhole() {
        val text = "אבג\uD83D\uDCA1דהוזחט"
        val first = Layout.getDesiredWidth(text, 0, 5, paint)
        val l = layout(text, kotlin.math.ceil(first).toInt() + 1)
        assertTrue("wrapped after the emoji", l.lineCount > 1 && l.getLineEnd(0) == 5)
        assertWhole(l, 0, 3)
    }
}
