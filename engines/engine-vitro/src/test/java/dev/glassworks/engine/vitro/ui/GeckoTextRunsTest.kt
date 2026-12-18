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
        val t = "Add target"
        val p = cssPaint(Inter.MEDIUM, 14f)
        val w = FloatArray(t.length).also { p.getTextWidths(t, 0, t.length, it) }
        val android = FloatArray(t.length + 1).also { a -> for (i in t.indices) a[i + 1] = a[i] + w[i] }
        val runs = GeckoTextRuns()
        val gecko = runs.starts(t, p, 1f).copyOf()
        val missed = mutableListOf<String>()
        for (k in 0 until 60) {
            val x0 = 53f + k / 60f
            val canvas = Recorder()
            runs.draw(canvas, t, x0, 20f, p, 1f)
            for ((start, end, x) in canvas.runs) for (j in start until end) {
                val drawn = GeckoBins.of(x + android[j] - android[start])
                val geckos = GeckoBins.of(x0 + gecko[j])
                if (drawn != geckos) missed += "x0=53+$k/60 '${t[j]}' bin $drawn, Gecko's $geckos"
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
