/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.GeckoWrapText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The view side of Gecko's wrap ([GeckoWrapText]): what a measure leaves alone (the text and its layout pass when the
 * lines don't change), the caller's own description, the clamp CSS drops as invalid, a trailing forced break, and the
 * unbounded lines of a start-aligned text. Native graphics: the line breaks need real text widths.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class GeckoWrapTextTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    /** A wrap view that counts the layout passes it asks for. */
    private class Counting(context: android.content.Context) : GeckoWrapText(context) {
        var asked = 0
        override fun requestLayout() {
            asked++
            super.requestLayout()
        }
    }

    private fun view(text: String, setup: GeckoWrapText.() -> Unit = {}) = Counting(activity).apply {
        layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        textSize = 16f
        setup()
        this.text = text
    }

    private fun GeckoWrapText.layoutAt(widthPx: Int) {
        forceLayout()
        measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private val long = "Upstairs Guest Bedroom Reading Nook Temperature"

    private fun markerRuns(v: GeckoWrapText): Int =
        (v.text as android.text.Spanned).getSpans(0, v.text.length, dev.glassworks.engine.vitro.ui.GeckoMarkerRun::class.java).size

    @Test
    fun onlyACutLineGetsTheMarkersRunNotOneWhoseOwnTextEndsInAnEllipsis() {
        // "Wait for it…" fits whole: its "…" is the text's own, not Gecko's marker.
        val own = view("Wait for it…")
        own.layoutAt(400)
        assertEquals(0, markerRuns(own))
        // A clamped text ends in the marker, and so gets its run.
        val cut = view(long) { clampLines = 1 }
        cut.layoutAt(150)
        assertTrue(cut.text.toString().endsWith("…"))
        assertEquals(1, markerRuns(cut))
        // A line cut with its own "…" kept before the cut: the run is on the marker, the last char.
        val spans = cut.text as android.text.Spanned
        val run = spans.getSpans(0, spans.length, dev.glassworks.engine.vitro.ui.GeckoMarkerRun::class.java).single()
        assertEquals(spans.length - 1, spans.getSpanStart(run))
    }

    /** A right-to-left page cuts a line at its left: an English one loses its first letters, and keeps its last word (#3027). */
    @Test
    fun aRightToLeftPageCutsTheStartOfAnEnglishLine() {
        val before = HaLocale.current
        fun lastLine(language: String): String {
            HaLocale.set(before.copy(language = language), notify = false)
            val v = view("Downstairs Temperature Reading") { clampLines = 2; pageParagraph = true }
            v.layoutAt(150)
            return v.text.toString().substringAfterLast('\n').filterNot { it in '\u200e'..'\u200f' }
        }
        try {
            assertTrue(lastLine("en"), lastLine("en").startsWith("Temp") && lastLine("en").endsWith("…"))
            val he = lastLine("he")
            assertTrue(he, he.endsWith("ture…") && !he.startsWith("T"))
        } finally {
            HaLocale.set(before, notify = false)
        }
    }

    @Test
    fun aMeasureWhoseLinesDontChangeKeepsTheTextAndAsksForNoLayout() {
        val v = view(long)
        v.layoutAt(150)
        val shown = v.text
        assertTrue("the text wraps", v.text.toString().contains('\n'))
        v.asked = 0
        // The same specs again, and a px wider, where the same words still fill each line.
        v.layoutAt(150)
        v.layoutAt(151)
        assertSame("the same lines keep the text they were set as", shown, v.text)
        assertEquals("and ask for no layout pass", 0, v.asked)
        assertEquals(long, v.contentDescription.toString())
    }

    @Test
    fun theCallersOwnDescriptionStays() {
        val v = view(long) { contentDescription = "Guest room" }
        v.layoutAt(150)
        assertTrue(v.text.toString().contains('\n'))
        assertEquals("Guest room", v.contentDescription.toString())
        // Cleared, the view describes itself with its whole text again.
        v.contentDescription = null
        assertEquals(long, v.contentDescription.toString())
    }

    @Test
    fun aClampOfZeroOrLessIsNoClamp() {
        val none = view(long).apply { layoutAt(150) }.text.toString()
        for (clamp in listOf(0, -1)) {
            val v = view(long) { clampLines = clamp }
            v.layoutAt(150)
            assertEquals("clamp $clamp", none, v.text.toString())
        }
        assertFalse(none.endsWith("…"))
    }

    @Test
    fun aForcedBreakThatEndsTheTextStartsNoLine() {
        val v = view("Thursday\n") { preLine = true }
        v.layoutAt(400)
        assertEquals("Thursday", v.text.toString())
        assertEquals(1, v.lineCount)
        val two = view("Thursday\n\n") { preLine = true }
        two.layoutAt(400)
        assertEquals(2, two.lineCount)
    }

    @Test
    fun startAlignedLinesLayOutUnboundedAndCenteredOnesInTheBox() {
        val start = view(long)
        start.layoutAt(150)
        val lines = start.text.toString().split('\n')
        assertTrue(lines.size > 1)
        assertTrue("unbounded: Android can't wrap a line again", start.layout.width > start.width)
        assertEquals("one layout line to a Gecko line", lines.size, start.lineCount)
        for (i in 0 until start.lineCount) assertEquals(0f, start.layout.getLineLeft(i))
        assertEquals(0, start.scrollX)
        val centered = view(long) { centerLines = true }
        centered.layoutAt(150)
        assertEquals("centered lines keep the box", 150, centered.layout.width)
        // Caller-set scrolling stays when the view stops wrapping.
        val caller = view(long) { setHorizontallyScrolling(true) }
        caller.layoutAt(150)
        caller.gecko = false
        caller.layoutAt(150)
        assertEquals(long, caller.text.toString())
        assertTrue(caller.layout.width > 150)
        assertNull(caller.contentDescription)
    }
}
