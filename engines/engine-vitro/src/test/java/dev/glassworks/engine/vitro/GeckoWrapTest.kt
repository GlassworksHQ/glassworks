/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Paint
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.DateCardView
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.GeckoWrap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Gecko's line breaking and per-line cut ([GeckoWrap]) on the two cards where the device run showed Android do it
 * differently (#1405's date card, #1311's Bubble name), and the date card's line boxes ([DateCardView.FlowLineSpan]).
 * The widths are in app units (40 a device px at 1.5): a stand-in font where every letter is 1000 and a space 400,
 * so what's checked is where Gecko puts the breaks and the ellipsis, not a font's own widths.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GeckoWrapTest {
    private fun advances(text: String) = IntArray(text.length) { if (text[it] == ' ') 400 else 1000 }

    private fun lines(text: String, box: Long, preLine: Boolean = false, nowrap: Boolean = false) =
        GeckoWrap.breakLines(text, advances(text), box, preLine, nowrap).map { text.substring(it.start, it.end) }

    @Test
    fun aLineBreaksAtASpaceAndNeverInsideAWord() {
        // "Thursday," (9 letters) is wider than a 6-letter box: Android broke it ("Thurs" / "day,"); Gecko keeps it whole.
        assertEquals(listOf("Thursday,", "November", "12"), lines("Thursday, November 12", 6000))
        // The words that fit share a line: "Thursday," + " " + "12" is 11400 wide.
        assertEquals(listOf("Thursday, 12", "November"), lines("Thursday, 12 November", 11400))
        assertEquals(listOf("Thursday,", "12 November"), lines("Thursday, 12 November", 11399))
    }

    @Test
    fun breakWordSplitsAWordWiderThanTheLineAtTheLastLetterThatFits() {
        // `overflow-wrap: anywhere; word-break: break-word` (ha-alert's `.main-content`): a word wider than the box goes
        // on its own line and breaks inside where the next letter wouldn't fit, never cut with an "…"; words that fit
        // still break at spaces.
        fun broken(text: String, box: Long) =
            GeckoWrap.breakLines(text, advances(text), box, false, false, breakWord = true).map { text.substring(it.start, it.end) }
        assertEquals(listOf("abc", "def", "ghi", "j"), broken("abcdefghij", 3000))
        // The broken word's last piece goes on with the words that follow, where they fit: "g" + " " + "to" is 3400.
        assertEquals(listOf("go", "abc", "def", "g to"), broken("go abcdefg to", 3500))
        assertEquals(listOf("Unable to", "load"), broken("Unable to load", 9400))
        // Without it, the long word stays whole on its line, for the "…" to cut.
        assertEquals(listOf("go", "abcdefg", "to"), lines("go abcdefg to", 3500))
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun changingNowrapOrBreakWordAfterALayoutLaysTheTextOutAgain() {
        // Each of GeckoWrapText's options asks for a new layout when it changes, so a caller that flips one on a view
        // already laid out sees its lines change without measuring it itself.
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val view = dev.glassworks.engine.vitro.ui.GeckoWrapText(activity).apply { text = "one two three four" }
        val root = android.widget.FrameLayout(activity).apply { addView(view, android.widget.FrameLayout.LayoutParams(60, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)) }
        activity.setContentView(root)
        fun lay() {
            root.measure(android.view.View.MeasureSpec.makeMeasureSpec(400, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        }
        lay()
        assertTrue("wrapped: ${view.lineCount}", view.lineCount > 1)
        assertFalse(view.isLayoutRequested)
        view.nowrap = true
        assertTrue("nowrap asks for a layout", view.isLayoutRequested)
        lay()
        assertEquals(1, view.lineCount)
        view.breakWord = true
        assertTrue("breakWord asks for a layout", view.isLayoutRequested)
    }

    @Test
    fun spacesCollapseAndAHardBreakNeedsPreLine() {
        // Runs of white space are one space; a newline is a space, unless the block is `pre-line`.
        assertEquals("a b", GeckoWrap.collapse("  a \t  b  ", false))
        assertEquals("12/11 2026", GeckoWrap.collapse("12/11\n2026", false))
        assertEquals("12/11\n2026", GeckoWrap.collapse("12/11 \n  2026", true))
        assertEquals(listOf("a b"), lines("a b", 100_000))
        assertEquals(listOf("12/11", "2026"), lines("12/11\n2026", 100_000, preLine = true))
        assertEquals(listOf("one two three"), lines("one two three", 2000, nowrap = true))
    }

    @Test
    fun aForcedBreakThatEndsTheTextStartsNoLine() {
        // CSS starts no line box after a `pre-line` break at the end of the block; one before it is still a line.
        assertEquals(listOf("12"), lines("12\n", 100_000, preLine = true))
        assertEquals(listOf("12", ""), lines("12\n\n", 100_000, preLine = true))
        assertEquals(listOf(""), lines("\n", 100_000, preLine = true))
    }

    /** The keep of [text]'s first line cut at [box], as the card shows it. */
    private fun cut(text: String, box: Long, marker: Int = 1200): String {
        val line = GeckoWrap.breakLines(text, advances(text), box, false, false).first()
        val part = text.substring(line.start, line.end)
        val keep = GeckoTextCut.keep(part, advances(part), box, marker)
        return if (keep == GeckoTextCut.WHOLE) part else part.take(keep) + "…"
    }

    @Test
    fun anOverflowingWordKeepsTheLettersThatFitBeforeTheEllipsis() {
        // A 5000 box less the "…" (1200) holds 3 letters.
        assertEquals("Thu…", cut("Thursday,", 5000))
        assertEquals("Thursday,", cut("Thursday,", 9000))
    }

    @Test
    fun aClampedTextEndsItsLastLineWithItsOwnWordsNotAFillOfTheNext() {
        // `-webkit-line-clamp: 2` over "Upstairs Guest Bedroom ..." in an 8200 box: "Upstairs" fills line 1, line 2 is
        // "Guest" (the next word, "Bedroom", didn't fit it), and the "…" goes after it: "Guest…", where Android's
        // END ellipsis filled the line from what followed ("Guest Bed…"; parity case m-bubble-state-wrap-sensor-long-name).
        val text = "Upstairs Guest Bedroom Reading Nook"
        val adv = advances(text)
        val box = 8200L
        val wrapped = GeckoWrap.breakLines(text, adv, box, false, false)
        assertEquals(listOf("Upstairs", "Guest", "Bedroom", "Reading", "Nook"), wrapped.map { text.substring(it.start, it.end) })
        val second = wrapped[1]
        val part = text.substring(second.start, second.end)
        val keep = GeckoTextCut.keepForClamp(part, advances(part), box, 1200)
        assertEquals("Guest…", part.take(keep) + "…")
        // And a last line that fills the box is trimmed to fit with its "…": 6400 less the 1200 marker is 5200, 5 letters.
        val full = "Window By The"
        assertEquals(5, GeckoTextCut.keepForClamp(full, advances(full), 6400, 1200))
        // No room for even one letter: the "…" alone.
        assertEquals(0, GeckoTextCut.keepForClamp("Window", advances("Window"), 1000, 1200))
    }

    @Test
    fun aLineBoxLandsItsBaselineOnTheDevicePxNearestItsExactPlace() {
        fun line(k: Int, fraction: Float, lh: Float, above: Float): Triple<Int, Int, Int> {
            val text = "a\n".repeat(k) + "b"
            val fm = Paint.FontMetricsInt()
            DateCardView.FlowLineSpan(lh, above, fraction).chooseHeight(text, text.length - 1, text.length, 0, 0, fm)
            return Triple(-fm.ascent, fm.descent, fm.descent - fm.ascent)
        }
        // The date at 150 px wide, large with a title (date-large-title): 60 px Roboto on a 72 px line, its first line
        // box 1/3 px above the whole px it's laid at. Ascent 56 and descent 15 (FreeType rounds both out), so 56.5 above
        // the baseline: it lands on 56, the 72 px line holds 56 + 16.
        val above = CssLineBoxSpan.geckoAbove(55.66f, 14.65f, 60f, 72f)
        assertEquals(56.5f, above, 0.001f)
        assertEquals(Triple(56, 16, 72), line(0, -1f / 3f, 72f, above))
        assertEquals(Triple(56, 16, 72), line(1, -1f / 3f, 72f, above))
        // The title on its 43.2 px line (36 px Roboto: 34 and 9 out of 43.2): 34.1 above, baseline 34 where Blink's
        // split put it at 33 (the device drew the title 1 px lower than Vitro did).
        val title = CssLineBoxSpan.geckoAbove(33.4f, 8.79f, 36f, 43.2f)
        assertEquals(34.1f, title, 0.001f)
        assertEquals(34, line(0, 0f, 43.2f, title).first)
        // 1.2 × 28 px = 50.4 device px a line: the exact tops 0, 50.4, 100.8 snap to 0, 50, 101, so the lines are 50, 51
        // and 50 tall, not 50 each (the third line of the medium date, "12", sits 1 px lower).
        val medium = (0..2).map { line(it, 0f, 50.4f, 38f).third }
        assertEquals(listOf(50, 51, 50), medium)
    }

    @Test
    fun aNarrowBoxPutsEachWordOfTheDateOnALineOfItsOwn() {
        // The cut is of the line, not the text: "Thur…" on one line and "Nov…" on the next, never joined by a space.
        val lines = lines("Thursday, November 12", 6000)
        assertEquals(3, lines.size)
        assertFalse(lines.any { it.contains(' ') })
        assertTrue(lines.last() == "12")
    }
}
