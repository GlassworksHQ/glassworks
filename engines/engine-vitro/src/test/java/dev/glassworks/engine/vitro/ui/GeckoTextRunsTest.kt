/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.app.Application
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View.MeasureSpec
import dev.glassworks.ui.Inter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** #2195: a CSS text's glyphs drawn in the quarter-px bins GeckoView draws them in ([GeckoTextRuns], [GeckoBins]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GeckoTextRunsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    /** The text calls a draw makes: each run's first char, end and x. */
    private class Recorder : Canvas() {
        val runs = mutableListOf<Triple<Int, Int, Float>>()
        override fun drawTextRun(text: CharSequence, start: Int, end: Int, contextStart: Int, contextEnd: Int, x: Float, y: Float, isRtl: Boolean, paint: Paint) {
            runs += Triple(start, end, x)
        }
        override fun drawText(text: String, start: Int, end: Int, x: Float, y: Float, paint: Paint) {
            runs += Triple(start, end, x)
        }
    }

    private fun cssPaint(weight: Int, sizePx: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = VitroFonts.typeface(activity, weight, sizePx)
        textSize = sizePx
        setCssText()
    }

    /**
     * The issue's label: "Add target", 14 px Inter Medium at 1x, its line from x 53 and from every app unit after it.
     * Each glyph is drawn at its run's start plus Android's advances within the run, and must land in the bin Gecko's
     * start of it does. Android's advances fall a few hundredths of a px a glyph behind Gecko's, so one run drawn from
     * Gecko's start put three glyphs a bin early at 53 (the two "t"s and the "r").
     */
    @Test
    fun addTargetsGlyphsLandInGeckosBins() {
        assertEquals("glyphs out of Gecko's bin", emptyList<String>(), sweep("Add target", cssPaint(Inter.MEDIUM, 14f), 1f).first)
    }

    private fun androidStarts(t: String, p: Paint): FloatArray {
        val w = FloatArray(t.length).also { p.getTextWidths(t, 0, t.length, it) }
        return FloatArray(t.length + 1).also { a -> for (i in t.indices) a[i + 1] = a[i] + w[i] }
    }

    /**
     * [t] drawn by [GeckoTextRuns.draw] from x 53 and from every app unit after it, at [density]: the glyphs that miss
     * Gecko's bin (each drawn at its run's start plus Android's advances within the run), and the most runs drawn.
     */
    private fun sweep(t: String, p: Paint, density: Float): Pair<List<String>, Int> {
        val android = androidStarts(t, p)
        val runs = GeckoTextRuns()
        val gecko = runs.starts(t, p, density).copyOf()
        val au = GeckoTextCut.appUnitsPerDevPx(density)
        val missed = mutableListOf<String>()
        var most = 0
        for (k in 0 until au) {
            val x0 = 53f + k / au.toFloat()
            val canvas = Recorder()
            runs.draw(canvas, t, x0, 20f, p, density)
            most = maxOf(most, canvas.runs.size)
            for ((start, end, x) in canvas.runs) for (j in start until end) {
                val drawn = GeckoBins.of(x + android[j] - android[start])
                val geckos = geckoBin(53L * au + k, gecko[j], au)
                if (drawn != geckos) missed += "x0=53+$k/$au '${t[j]}' bin $drawn, Gecko's $geckos"
            }
        }
        return missed to most
    }

    /**
     * The quarter-px bin GeckoView draws a glyph in, from a line start of [lineAu] app units and the glyph's start
     * [start] px into the line: in whole app units, as Gecko has it, so a position on an edge is exactly on it and goes
     * right. `floor(pos / 0.25 + 0.5)` with pos = posAu / [au].
     */
    private fun geckoBin(lineAu: Long, start: Float, au: Int): Long {
        val posAu = lineAu + Math.round(start * au)
        return Math.floorDiv(8 * posAu + au, 2L * au)
    }

    /**
     * Bubble Card's marquee draws a long name in as many runs as it takes, as it did before the bin rule: the line's
     * cap ([GeckoBins.MAX_RUNS], [GeckoTextRuns.drawLine]) isn't the marquee's. A name of a few room names at 13 px /
     * 600 at 1.5x needs more than four runs at some fraction, and every glyph stays in Gecko's bin.
     */
    @Test
    fun aLongMarqueeNameKeepsEveryGlyphInGeckosBins() {
        val (missed, most) = sweep("Kitchen Pendant Light · Living Room Floor Lamp · Hallway Ceiling", cssPaint(600, 19.5f), 1.5f)
        assertTrue("more than the line's cap at some fraction, $most at most", most > GeckoBins.MAX_RUNS)
        assertEquals("glyphs out of Gecko's bin", emptyList<String>(), missed)
    }

    /**
     * A label measured with letter spacing that then drops it draws its runs at the starts of the text as it is now,
     * never at the spaced ones: the spacing is part of what the starts were measured for (as are the scale, the flags
     * and the hinting).
     */
    @Test
    fun aLabelThatDropsItsSpacingDrawsAtTheUnspacedStarts() {
        val t = "Add target"
        val v = line(t) { letterSpacing = 0.05f }
        assertEquals("spaced, drawn whole", false, v.drawsInRuns())
        v.letterSpacing = 0f
        v.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val unspaced = GeckoTextRuns().starts(t, v.paint, 1f)
        val canvas = Recorder()
        v.draw(canvas)
        val drawnAt = canvas.runs.map { (start, _, x) -> start to x }
        val geckoAt = canvas.runs.map { (start, _, _) -> start to v.compoundPaddingLeft + unspaced[start] }
        assertTrue("drawn", canvas.runs.isNotEmpty())
        // A run on a bin's edge is drawn a thousandth of a px right of its start (GeckoBins.NUDGE).
        for ((d, g) in drawnAt.zip(geckoAt)) assertEquals("run from char ${d.first}", g.second, d.second, 0.002f)
    }

    /**
     * A label its parent lays out at a whole px and then moves by a fraction (HaButton centres its label with
     * `translationX`, "Add target" among them): its glyphs land in the bins of where it's drawn, translation included.
     */
    @Test
    fun aLabelMovedByAFractionKeepsItsGlyphsInGeckosBins() {
        val t = "Add target"
        val v = line(t)
        val android = androidStarts(t, v.paint)
        val gecko = GeckoTextRuns().starts(t, v.paint, 1f)
        val missed = mutableListOf<String>()
        for (k in 0 until 60) {
            v.translationX = k / 60f
            val canvas = Recorder()
            v.draw(canvas)
            assertTrue("drawn in runs at $k/60", canvas.runs.isNotEmpty() && v.drawsInRuns())
            for ((start, end, x) in canvas.runs) for (j in start until end) {
                val drawn = GeckoBins.of(v.translationX + x + android[j] - android[start])
                val geckos = geckoBin(k + 60L * v.compoundPaddingLeft, gecko[j], 60)
                if (drawn != geckos) missed += "$k/60 '${t[j]}' bin $drawn, Gecko's $geckos"
            }
        }
        assertEquals("glyphs out of Gecko's bin", emptyList<String>(), missed)
    }

    private fun line(text: String, width: Int = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), setup: GeckoCutText.() -> Unit = {}): GeckoCutText =
        GeckoCutText(activity).apply {
            layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            textSize = 14f
            cssTypeface = VitroFonts.typeface(activity, Inter.MEDIUM, 14f)
            includeFontPadding = false
            this.text = text
            setup()
            measure(width, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            layout(0, 0, measuredWidth, measuredHeight)
        }

    private fun narrow(px: Int) = MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY)

    /**
     * A card sets its text on every render, mostly the same text as a new object: the line's measured runs stand for it,
     * nothing is prepared again (no spans read, no copy, no lookup), and it still draws in runs. Counted, not timed.
     */
    @Test
    fun theSameTextSetAgainPreparesNothing() {
        val v = line("Add target")
        assertTrue("in runs", v.drawsInRuns())
        val prepared = v.runPreparations()
        v.text = String("Add target".toCharArray())
        v.text = android.text.SpannedString("Add target")
        // The next frame lays it out again (a wrap-content TextView drops its layout on a new text).
        v.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        assertEquals("prepared again for the same text", prepared, v.runPreparations())
        assertTrue("still in runs", v.drawsInRuns())
        v.text = "Add targets"
        assertEquals("a new text, prepared once", prepared + 1, v.runPreparations())
    }

    /**
     * The fallback gate: only a whole CSS line set from the left draws in runs. Everything else draws as TextView
     * draws it, as before: a wrapped text, one cut with a "…", a right-to-left one, an emoji, and a hinted paint.
     */
    @Test
    fun onlyAWholeCssLineDrawsInRuns() {
        assertTrue("a plain line", line("Add target").drawsInRuns())
        val wrapped = line("Add target and more", narrow(60)) { maxLines = 3 }
        assertTrue("it wraps", wrapped.layout.lineCount > 1)
        assertEquals("a wrapped text", false, wrapped.drawsInRuns())
        val cut = line("Add target and more", narrow(60)) { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        assertEquals("a text cut with a marker", false, cut.drawsInRuns())
        // `maxLines = 1` with no ellipsis, too narrow for the text: a line drawn in runs holds the whole text.
        val first = line("Add target and more", narrow(60)) { maxLines = 1 }
        val l = first.layout
        assertTrue(
            "${l.lineCount} line(s), the first to ${l.getLineEnd(0)} of ${first.text.length}, in runs ${first.drawsInRuns()}",
            !first.drawsInRuns() || (l.lineCount == 1 && l.getLineEnd(0) == first.text.length),
        )
        // A cut Android makes as Gecko would: the view keeps Android's own "…" on its layout, no cut of its own.
        val own = (40..240 step 4).map { w -> line("Add target and more", narrow(w)) { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END } }
            .firstOrNull { it.layout.getEllipsisCount(0) > 0 && it.transformationMethod?.javaClass?.simpleName != "Cut" }
        assertTrue("some width keeps Android's own ellipsis", own != null)
        assertEquals("a text Android cut with its own marker", false, own!!.drawsInRuns())
        assertEquals("right to left", false, line("הוסף יעד").drawsInRuns())
        assertEquals("an emoji", false, line("Add 🎯").drawsInRuns())
        assertEquals("a hinted paint", false, line("Add target") { paintFlags = paintFlags and CSS_TEXT_FLAGS.inv(); paint.hinting = Paint.HINTING_ON }.drawsInRuns())
        assertEquals("letter spacing", false, line("Add target") { letterSpacing = 0.05f }.drawsInRuns())
        assertEquals("centred", false, line("Add target", narrow(200)) { gravity = android.view.Gravity.CENTER }.drawsInRuns())
    }
}
