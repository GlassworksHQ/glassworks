/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Paint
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
import kotlin.math.max
import kotlin.math.min

/**
 * Where the device run's dump reads each char of a right-to-left line ([ShownChars.span]): where it is drawn. Reading a
 * line's last char to the line's right edge put a right-to-left run's leftmost glyph outside the run's box (VitroDump:
 * the union of its chars' spans), so every Hebrew text's box came out one glyph short on its left ("קירור" 38 device px
 * where GeckoView's is 48), and the weight and width gates read the glyph the box cut (#3056).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 34], application = Application::class)
class ShownCharsBidiTest {
    private val width = 400

    private fun layout(text: String, w: Int = width): Layout =
        StaticLayout.Builder.obtain(text, 0, text.length, TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 21f }, w)
            .setIncludePad(false).build()

    /** Each char's span on [line], as VitroDump reads it. */
    private fun spans(l: Layout, line: Int = 0): List<Pair<Float, Float>> =
        (l.getLineStart(line) until l.getLineEnd(line)).map { ShownChars.span(l, line, it, 0f, 0f, null) }

    /** The run's box across [line] as VitroDump makes it: the union of its non-space chars' spans. */
    private fun box(l: Layout, line: Int = 0): Pair<Float, Float> {
        var left = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        for ((i, s) in spans(l, line).withIndex()) {
            val ch = l.text[l.getLineStart(line) + i]
            if (ch.isWhitespace() || ch == '\u00A0') continue
            left = min(left, s.first)
            right = max(right, s.second)
        }
        return left to right
    }

    @Test
    fun aRightToLeftRunsBoxHoldsItsLeftmostGlyph() {
        // The climate dialog's Hebrew texts, and the select menus' cut values as GeckoCutText lays them out (a U+200F
        // for the page's direction, the kept text, then the "…").
        for (text in listOf("קירור", "סלון", "טמפרטורה נוכחית", "\u200FTurbo 2 מהי…", "\u200Fעוצמה rbo 2…")) {
            val l = layout(text)
            assertEquals(text, Layout.DIR_RIGHT_TO_LEFT, l.getParagraphDirection(0))
            val (left, right) = box(l)
            assertTrue("$text has width", l.getLineMax(0) > 10f)
            assertEquals("$text: box left at the line's leftmost glyph", l.getLineLeft(0), left, 0.5f)
            assertEquals("$text: box right at the line's rightmost glyph", l.getLineRight(0), right, 0.5f)
        }
    }

    @Test
    fun eachCharIsReadWhereItIsDrawnAcrossDirectionRuns() {
        // Latin and Hebrew runs in one right-to-left line: each char has its own place, side by side, so their widths
        // add up to the line's and none overlaps another (a char read to the line's edge, or across the other run's
        // caret, overlaps its neighbours).
        for (text in listOf("\u200FTurbo 2 מהירות", "עוצמה Turbo 2 גבוהה", "Turbo 2 (מהירות)")) {
            val l = layout(text)
            val s = spans(l).filter { it.second > it.first }.sortedBy { it.first }
            assertEquals(text, l.getLineMax(0), s.sumOf { (it.second - it.first).toDouble() }.toFloat(), 0.5f)
            for (k in 1 until s.size) assertTrue("$text: ${s[k - 1]} and ${s[k]} overlap", s[k].first >= s[k - 1].second - 0.5f)
        }
    }

    @Test
    fun aWrappedRightToLeftWordsLineKeepsItsCharsOnTheLine() {
        // A Hebrew word too long for its box wraps inside the word: the line's last char ends where the next line starts.
        // Its box is its own line's glyphs, never the paragraph's edge a two-line highlight fills out to (CodeRabbit
        // r4985861286). Only lines that leave room before that edge can tell the two apart.
        val word = "טמפרטורהנוכחיתבסלוןהגדולוהמרווח"
        var checked = 0
        for (w in 80..260 step 9) {
            val l = layout(word, w)
            for (line in 0 until l.lineCount - 1) {
                if (l.getLineEnd(line) <= l.getLineStart(line) || w - l.getLineMax(line) < 2f) continue
                val (left, right) = box(l, line)
                assertEquals("w=$w line $line: box left", l.getLineLeft(line), left, 0.5f)
                assertEquals("w=$w line $line: box right", l.getLineRight(line), right, 0.5f)
                checked++
            }
        }
        assertTrue("some wrapped line leaves room before the paragraph's edge ($checked)", checked > 0)
    }

    @Test
    fun aLeftToRightLineIsReadAsBefore() {
        val l = layout("Hallway Ceiling Light")
        val end = l.getLineEnd(0)
        for (o in 0 until end) {
            val x1 = if (o + 1 < end) l.getPrimaryHorizontal(o + 1) else l.getLineRight(0)
            assertEquals(l.getPrimaryHorizontal(o) to x1, ShownChars.span(l, 0, o, 0f, 0f, null))
        }
    }
}
