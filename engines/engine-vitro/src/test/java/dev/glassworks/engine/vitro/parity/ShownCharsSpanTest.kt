/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import dev.glassworks.engine.vitro.device.ShownChars
import org.junit.Assert.assertEquals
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
        assertEquals(2, ShownChars.units(text, at, layout.getLineEnd(line)))
        val (l, r) = ShownChars.span(layout, line, at, 0f, 0f, null, bidi = true, count = 2)
        val w = Layout.getDesiredWidth(text, at, at + 2, paint)
        assertTrue("a pair has its glyph's width ($l to $r, $w)", w > 0f && abs((r - l) - w) < 1f)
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
