/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.AbsoluteSizeSpan
import android.text.style.LineHeightSpan
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TodoText
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs
import kotlin.math.floor

/**
 * A wrapped text breaks into the same lines on both sides, or the host fails it (#2589): the bounds and the first line's
 * position can match while HA fits on one line what Vitro wraps, or ends a line at "Window" where Vitro ends it at "The".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ParityWrapTest {
    private val slot = FrameLayout(RuntimeEnvironment.getApplication())

    private fun label(value: String, width: Int, setup: TextView.() -> Unit = {}): TextView = TextView(slot.context).apply {
        text = value
        textSize = 14f
        includeFontPadding = false
        setup()
        slot.addView(this, FrameLayout.LayoutParams(width, 300))
    }

    /**
     * HA's run, as the capture records it: [h] its range's height; at revision 2 [breaks], where each later line starts,
     * and [lh], its line height; at revision 3 [shown], the lines of it that show where an ancestor cuts it vertically;
     * at revision 4 [cut], where a line clamp's ellipsis cuts the last of them.
     */
    private fun ha(text: String, h: Double, breaks: List<Int>? = null, clipped: Boolean = false, lh: Number? = null, weight: Int = 400, size: Int = 14, shown: Int? = null, cut: Int? = null) = JSONObject()
        .put("slot", 0).put("text", text).put("size", size).put("weight", weight).put("clipped", clipped)
        .put("x", 0).put("y", 0).put("w", 120).put("h", h)
        .apply { if (breaks != null) put("breaks", JSONArray(breaks)) }
        .apply { if (lh != null) put("lh", lh) }
        .apply { if (shown != null) put("shown", shown) }
        .apply { if (cut != null) put("cut", cut) }

    private fun reference(textRev: Int, texts: List<JSONObject>) = ParityReference(File("none.png"), JSONObject()
        .put("slots", JSONArray().put(JSONObject("""{"x":0,"y":0,"w":480,"h":600}""")))
        .put("texts", JSONArray(texts))
        .apply { if (textRev > 1) put("textRev", textRev) })

    /** [textRev]: the reference's text revision; 1 is one taken before #2589 (no `textRev`). [density]: device px per CSS px. */
    private fun measure(textRev: Int, vararg texts: JSONObject, density: Float = 1f, view: View = slot): ParityMeasure {
        layout()
        val ref = reference(textRev, texts.toList())
        val case = ParityCase.parse("wrap", JSONObject("""{"card":{"type":"tile"}}"""))
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        try {
            val render = VitroRender(bitmap, density, listOf(CssRect(0.0, 0.0, 480.0, 600.0)), listOf(view), slot, emptyList(), emptyList(), emptyList())
            return ParityCompare.measureStructure(case, ref, render)
        } finally {
            bitmap.recycle()
        }
    }

    private fun layout() {
        slot.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        slot.layout(0, 0, 480, 600)
    }

    /** HA's range height for [lines] lines at [tv]'s line height: one line's glyph height in 14 px Roboto, then a line each. */
    private fun height(tv: TextView, lines: Int, lineHeight: Double = tv.lineHeight.toDouble()): Double = C14 + (lines - 1) * lineHeight

    /** Where Vitro's layout starts each later line (Minikin's breaks, as the view laid it out). */
    private fun vitroBreaks(tv: TextView): List<Int> = (1 until tv.layout.lineCount).map { tv.layout.getLineStart(it) }

    private fun wraps(m: ParityMeasure) = m.over(Threshold()).filter { "break into lines differently" in it }

    /** The start of the word before the one at [at]: a break one word earlier. */
    private fun wordBefore(text: String, at: Int) = text.lastIndexOf(' ', at - 2) + 1

    @Test
    fun aReferenceBeforeTextRevisionTwoIsJudgedByTheLineCountItsHeightGives() {
        // s-bubble-scrolling_effect-false: HA's one line, Vitro's two; the reference has no line starts at all.
        val tv = label(LIGHT, 150)
        layout()
        assertEquals("the setup: Vitro wraps once", 2, tv.layout.lineCount)
        val reason = wraps(measure(1, ha(LIGHT, height(tv, 1)))).single()
        assertTrue(reason, "1 line(s) in HA" in reason && "2 in Vitro" in reason)
        // Two lines on both sides passes; three in HA fails.
        assertEquals(emptyList<String>(), wraps(measure(1, ha(LIGHT, height(tv, 2)))))
        assertEquals(1, wraps(measure(1, ha(LIGHT, height(tv, 3)))).size)
        // And HA's two lines against Vitro's one.
        slot.removeAllViews()
        val wide = label(LIGHT, 470)
        assertEquals(1, wraps(measure(1, ha(LIGHT, height(wide, 2)))).size)
    }

    @Test
    fun theLineCountTakesTheLineHeightIntoAccount() {
        // Sensor numbers from #2589's reference: 13 px Roboto, 15.2 px of glyphs and lines 17.8 px apart.
        assertEquals(1, ParityCompare.haLines(15.2, 15.2, 17.8))
        assertEquals(2, ParityCompare.haLines(33.0, 15.2, 17.8))
        // 14 px text: three lines at a 1.5 line height are as tall as a fourth line would make them at 1.2.
        val c = 16.4
        val at15 = 21.0
        val at12 = 16.8
        assertEquals(3, ParityCompare.haLines(c + 2 * at15, c, at15))
        assertEquals(4, ParityCompare.haLines(c + 2 * at15, c, at12))
        assertEquals(3, ParityCompare.haLines(c + 2 * at12, c, at12))
        // Through the host: a 1.2 and a 1.5 line height, each at its own count.
        for (lineHeight in listOf(17, 21)) {
            slot.removeAllViews()
            val tv = label(SENSOR, 150) { setLineHeight(lineHeight) }
            layout()
            assertEquals("line height $lineHeight", emptyList<String>(), wraps(measure(1, ha(SENSOR, height(tv, tv.layout.lineCount)))))
        }
    }

    @Test
    fun atTextRevisionTwoADifferentBreakFailsAndSaysWhere() {
        // m-bubble-state-wrap-sensor-long-name: two lines on both sides, HA's first ending a word earlier.
        val tv = label(SENSOR, 300)
        layout()
        val vitro = vitroBreaks(tv)
        assertEquals("the setup: Vitro wraps once", 1, vitro.size)
        val ha = listOf(wordBefore(SENSOR, vitro[0]))
        val m = measure(2, ha(SENSOR, height(tv, 2), ha, lh = tv.lineHeight))
        val reason = wraps(m).single()
        val haWord = SENSOR.substring(ha[0]).substringBefore(' ')
        val vitroWord = SENSOR.substring(vitro[0]).substringBefore(' ')
        assertTrue(reason, "line 2" in reason && "“$haWord”" in reason && "“$vitroWord”" in reason)
        // A known drift can't take it in: no baseline entry records a wrap.
        assertTrue(ParityBaseline.worseThan(JSONObject(), m).any { "break into lines differently" in it })
        // The same breaks pass.
        assertEquals(emptyList<String>(), wraps(measure(2, ha(SENSOR, height(tv, 2), vitro, lh = tv.lineHeight))))
    }

    /** A break only the layout has (an address's, a hyphenated state's) isn't one of the text's characters (#4110). */
    @Test
    fun aBreakPutInByTheLayoutIsntReadAsText() {
        fun at(text: String, shown: String) = ParityViews.withBreaks(text, shown)?.toList()
        assertEquals(listOf(0, 1, 2, 4, 5), at("a-lam", "a-l\nam"))
        assertEquals(listOf(0, 1, 3, 4), at("a-la", "a-\u200bla"))
        assertEquals("a line break of the text's own stays its own", listOf(0, 1, 3), at("a\nb", "a\n\u200bb"))
        assertEquals("an inserted break can precede a retained space", listOf(0, 2, 3), at("a b", "a\n b"))
        assertEquals("a zero-width break cannot replace a space", null, at("a b", "a\u200bb\n"))
        for (other in listOf("a-la", "a-lb\n", "a-\u2026la", "a- la")) assertEquals(other, null, at("a-la", other))
    }

    @Test
    fun aMinimumWidthAlertBreaksInsideWordsAndInPlaceOfSpaces() {
        val source = "WW WW"
        val tv = TodoText(slot.context).apply {
            text = source
            wrap = TodoText.Wrap.ALERT_MINIMUM
        }
        slot.addView(tv, FrameLayout.LayoutParams(32, 300))
        layout()
        assertEquals("W\nW\nW\nW", tv.layout.text.toString())
        val lines = ha(source, height(tv, 4), listOf(1, 3, 4), lh = tv.lineHeight)
        assertEquals(emptyList<String>(), wraps(measure(2, lines)))
        assertEquals("a missing letter is not a break", null, ParityViews.withBreaks(source, "W\nW\nW\n"))
    }

    @Test
    fun aVitroLineStartCountsInTheCollapsedTextAsHaRecordsIt() {
        // Vitro's source has runs of spaces (a template's output): its line starts are offsets into that source, and
        // HA's into the collapsed text. The same breaks pass; one a word earlier fails.
        val tv = label(SENSOR.replace(" ", "   "), 300)
        layout()
        val vitro = vitroBreaks(tv).map { at -> tv.text.substring(0, at).replace(Regex("\\s+"), " ").length }
        assertEquals("the setup: Vitro wraps once", 1, vitro.size)
        assertEquals(emptyList<String>(), wraps(measure(2, ha(SENSOR, height(tv, 2), vitro, lh = tv.lineHeight))))
        assertEquals(1, wraps(measure(2, ha(SENSOR, height(tv, 2), listOf(wordBefore(SENSOR, vitro[0])), lh = tv.lineHeight))).size)
    }

    @Test
    fun atTextRevisionTwoAWrappedTextWithoutLineStartsOrItsLineHeightFails() {
        val tv = label(SENSOR, 300)
        layout()
        val vitro = vitroBreaks(tv)
        val neither = wraps(measure(2, ha(SENSOR, height(tv, 2)))).single()
        assertTrue(neither, "no line starts or line height at text revision 2" in neither)
        val noBreaks = wraps(measure(2, ha(SENSOR, height(tv, 2), lh = tv.lineHeight))).single()
        assertTrue(noBreaks, "no line starts at text revision 2" in noBreaks)
        val noHeight = wraps(measure(2, ha(SENSOR, height(tv, 2), vitro))).single()
        assertTrue(noHeight, "no line height at text revision 2" in noHeight)
        // One line needs none.
        slot.removeAllViews()
        val wide = label(LIGHT, 470)
        assertEquals(emptyList<String>(), wraps(measure(2, ha(LIGHT, height(wide, 1)))))
    }

    @Test
    fun aTextHaCutsOrVitroElidesIsNotJudgedHere() {
        // Where each engine cuts a long text is the device run's to judge (its `text-cut` check), not a wrap.
        val tv = label(SENSOR, 150)
        layout()
        assertEquals(emptyList<String>(), wraps(measure(1, ha(SENSOR, height(tv, 1), clipped = true))))
        slot.removeAllViews()
        val cut = label(SENSOR, 150) { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        assertEquals(emptyList<String>(), wraps(measure(2, ha(SENSOR, height(cut, 3), listOf(9, 20), lh = 17))))
    }

    @Test
    fun atTextRevisionTwoTheLineCountUsesTheLineHeightHaRecorded() {
        // Vitro's lines are 17 px apart; HA's record says 40. Its 57 px tall text is two of HA's lines, where Vitro's
        // spacing would count three: the count that decides whether line starts are due is HA's.
        val tv = label(SENSOR, 150) { setLineHeight(17) }
        layout()
        val reason = wraps(measure(2, ha(SENSOR, C14 + 40, lh = 40))).single()
        assertTrue(reason, "2 line(s) by its height" in reason)
    }

    @Test
    fun aVitroLineHeightOffByThirtyPercentStillCountsTwoLines() {
        // A reference before revision 2 has no line height of HA's: the step between its lines is Vitro's. Two lines
        // still count as two with Vitro's 30 % over or under HA's.
        for (off in listOf(0.7, 1.3)) {
            assertEquals("off by $off", 2, ParityCompare.haLines(15.2 + 17.8, 15.2, 17.8 * off))
            assertEquals("off by $off", 1, ParityCompare.haLines(15.2, 15.2, 17.8 * off))
        }
        // Through the host: Vitro's lines 17 px apart, HA's 17 / 1.3 and 17 / 0.7.
        val tv = label(LIGHT, 150) { setLineHeight(17) }
        layout()
        assertEquals("the setup: Vitro wraps once", 2, tv.layout.lineCount)
        for (haLine in listOf(17 / 1.3, 17 / 0.7)) {
            assertEquals("HA's lines $haLine px apart", emptyList<String>(), wraps(measure(1, ha(LIGHT, height(tv, 2, haLine)))))
        }
    }

    @Test
    fun beforeTextRevisionTwoTheStepIsTheLineSpacingVitroLaysOut() {
        // s1 markdown-cardmod-line-clamp: Vitro's markdown sets its 22.4 px lines with a span, which the TextView's own
        // line height (16 px) doesn't hold. HA's three lines, 60.8 px tall, are Vitro's three.
        val tv = label("", 190) { text = SpannableString(SENSOR).apply { setSpan(LineHeightSpan.Standard(22), 0, length, Spanned.SPAN_INCLUSIVE_EXCLUSIVE) } }
        layout()
        assertEquals("the setup: three lines", 3, tv.layout.lineCount)
        assertTrue("the setup: the TextView's own line height isn't the span's (${tv.lineHeight})", tv.lineHeight < 19)
        assertEquals(emptyList<String>(), wraps(measure(1, ha(SENSOR, height(tv, 3, 22.0)))))
        val four = wraps(measure(1, ha(SENSOR, height(tv, 4, 22.0)))).single()
        assertTrue(four, "4 line(s) in HA" in four && "3 in Vitro" in four)
        // A larger last word makes Vitro's last line taller: the step is still the spacing of its own lines.
        slot.removeAllViews()
        val word = SENSOR.lastIndexOf(' ') + 1
        val mixed = label("", 220) { text = SpannableString(SENSOR).apply { setSpan(AbsoluteSizeSpan(28), word, length, Spanned.SPAN_INCLUSIVE_EXCLUSIVE) } }
        layout()
        val baselines = (0 until mixed.layout.lineCount).map { mixed.layout.getLineBaseline(it) }
        assertEquals("the setup: three lines", 3, baselines.size)
        assertTrue("the setup: a taller last line ($baselines)", baselines[2] - baselines[1] > baselines[1] - baselines[0] + 6)
        assertEquals(emptyList<String>(), wraps(measure(1, ha(SENSOR, height(mixed, 3, (baselines[1] - baselines[0]).toDouble())))))
    }

    @Test
    fun aSpanSizedTextStepsByTheSpacingVitroLaysItOutWith() {
        // A markdown heading: 28 px text in a span, in a TextView whose own paint is 14 px. Its lines are laid out
        // 28 px text apart already: the step is that, not that scaled again by HA's size over the paint's.
        val tv = label("", 400) { text = SpannableString(SENSOR).apply { setSpan(AbsoluteSizeSpan(28), 0, length, Spanned.SPAN_INCLUSIVE_EXCLUSIVE) } }
        layout()
        val baselines = (0 until tv.layout.lineCount).map { tv.layout.getLineBaseline(it) }
        assertEquals("the setup: three lines", 3, baselines.size)
        val step = (baselines[1] - baselines[0]).toDouble()
        assertEquals(emptyList<String>(), wraps(measure(1, ha(SENSOR, 1.17 * 28 + 2 * step, size = 28))))
        assertEquals(1, wraps(measure(1, ha(SENSOR, 1.17 * 28 + 3 * step, size = 28))).size)
    }

    @Test
    fun aBlankLineVitroKeepsStartsALineAsTheRecordDoes() {
        // "alpha", a blank line, "beta" (HA's pre-line text, a template's newlines): Vitro starts a line at the blank
        // one and at "beta", both at offset 6 of the collapsed "alpha beta", as the capture records them.
        val tv = label("alpha\n\nbeta", 300)
        layout()
        assertEquals("the setup: three lines", 3, tv.layout.lineCount)
        assertEquals(emptyList<String>(), wraps(measure(2, ha("alpha beta", height(tv, 3), listOf(6, 6), lh = tv.lineHeight))))
        val one = wraps(measure(2, ha("alpha beta", height(tv, 3), listOf(6), lh = tv.lineHeight))).single()
        assertTrue(one, "(2 line(s) vs 3)" in one)
    }

    @Test
    fun aBaselineUpdateNeverTakesAWrapIn() {
        // An update run accepts drift it can record in baseline.json; a wrap it can't, so it fails the run (and
        // commits nothing) as an ordinary one does.
        val tv = label(LIGHT, 150)
        layout()
        val frame = ParityFrame.load().first()
        val case = ParityCase.parse("wrap", JSONObject("""{"card":{"type":"tile"}}"""))
        val wrapped = measure(1, ha(LIGHT, height(tv, 1)))
        val bounds = measure(1, ha(LIGHT, height(tv, 2)))
        val wrap = ParityResult("committed", frame, case, ParityStatus.REGRESSION, wrapped, wraps(wrapped), emptyList(), null)
        val drift = ParityResult("committed", frame, case, ParityStatus.REGRESSION, bounds, listOf("bounds Δ4.0 px > 3.0"), emptyList(), null)
        assertEquals(listOf(wrap), fatalResults(listOf(wrap, drift), acceptDrift = true))
        assertEquals(listOf(wrap, drift), fatalResults(listOf(wrap, drift), acceptDrift = false))
    }

    @Test
    fun aLineStartPastTheTextFailsWithAReasonNotAnException() {
        // A reference written wrong (an offset past its text): the case fails and says so; the run goes on.
        val tv = label(SENSOR, 300)
        layout()
        val reason = wraps(measure(2, ha(SENSOR, height(tv, 2), listOf(SENSOR.length + 5), lh = tv.lineHeight))).single()
        assertTrue(reason, "past its ${SENSOR.length} characters" in reason)
    }

    @Test
    fun oneLinesGlyphHeightComesFromHaOneLineTextsInTheSameStyle() {
        val t = ha(SENSOR, 40.0)
        fun c(vararg others: JSONObject): Double = reference(1, listOf(t, *others)).texts.let { all -> ParityCompare.contentHeight(all, all.first()) }
        // No sibling: Roboto's ascent plus descent at 14 px.
        assertEquals(C14, c(), 0.01)
        // A one-line sibling in the same size and weight gives it.
        assertEquals(15.9, c(ha("Kitchen", 15.9), ha("Hall", 16.2)), 0.001)
        // Not one in another weight, one HA cuts, one that wraps, or one too tall for a line.
        assertEquals(C14, c(ha("Kitchen", 15.9, weight = 500), ha("Hall", 15.0, clipped = true), ha("Den", 14.0, listOf(4), lh = 17), ha("Attic", 21.0)), 0.01)
    }

    /** Where Vitro's layout of [text] at [width] starts each later line, laid out whole. */
    private fun wholeBreaks(text: String, width: Int): List<Int> {
        val tv = label(text, width)
        layout()
        return vitroBreaks(tv).also { slot.removeAllViews() }
    }

    @Test
    fun aClampVitroElidesIsJudgedByTheLinesHaShowsAndAHiddenLineStartIsNeverCompared() {
        // markdown-cardmod-line-clamp's first paragraph (#2987): HA lays out three lines and shows two
        // (-webkit-line-clamp: 2), Vitro clamps it at two with "…". Vitro's elided match is judged by the lines that show.
        val whole = wholeBreaks(SENSOR, 190)
        assertEquals("the setup: three lines", 2, whole.size)
        val clamp = label(SENSOR, 190) { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        layout()
        assertTrue("the setup: Vitro elides it", ParityViews.elided(clamp, 0, SENSOR.length))
        val h = height(clamp, 3)
        val m = measure(3, ha(SENSOR, h, whole, lh = clamp.lineHeight, shown = 2))
        assertEquals(emptyList<String>(), wraps(m))
        assertEquals("a match, not an elided note", false, m.texts.single().elided)
        // The hidden line's start is never compared, wrong or not; a shown line's start a word earlier fails.
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, listOf(whole[0], whole[1] - 4), lh = clamp.lineHeight, shown = 2))))
        val earlier = wraps(measure(3, ha(SENSOR, h, listOf(wordBefore(SENSOR, whole[0]), whole[1]), lh = clamp.lineHeight, shown = 2))).single()
        assertTrue(earlier, "line 2" in earlier && "(2 line(s) vs 2)" in earlier)
    }

    /** A view that cuts its own text holds the "…" and nothing after it (GeckoWrapText): the matched text is longer than what it holds (#3798). */
    @Test
    fun aClampThatHoldsItsOwnEllipsisIsComparedByWhatItShows() {
        val whole = wholeBreaks(SENSOR, 190)
        assertEquals("the setup: three lines", 2, whole.size)
        val at = SENSOR.substring(0, whole[1]).trimEnd().length - 4
        val tv = label(SENSOR.substring(0, at) + "…", 190)
        layout()
        assertEquals("the setup: two lines, broken where the whole text is", listOf(whole[0]), vitroBreaks(tv))
        val h = height(tv, 3)
        fun differs(breaks: List<Int> = whole, cut: Int = at) = wraps(measure(5, ha(SENSOR, h, breaks, lh = tv.lineHeight, shown = 2, cut = cut)))
        assertEquals(emptyList<String>(), differs())
        val line = differs(breaks = listOf(wordBefore(SENSOR, whole[0]), whole[1])).single()
        assertTrue(line, "line 2" in line)
        val ellipsis = differs(cut = at - 6).single()
        assertTrue(ellipsis, "ellipsis follows" in ellipsis)
        // HA's box holds the hidden third line too, whose half would be 8 px of offset.
        assertEquals("its middle is the two lines' that show", 0.0, measure(5, ha(SENSOR, h, whole, lh = tv.lineHeight, shown = 2, cut = at)).texts.single().dy!!, 1.0)
    }

    @Test
    fun aClampVitroLosesFailsOnTheLineHaHides() {
        // Vitro drawing all three lines of a text HA clamps at two: the line nobody sees in HA shows in Vitro.
        val tv = label(SENSOR, 190)
        layout()
        val breaks = vitroBreaks(tv)
        assertEquals("the setup: three lines", 2, breaks.size)
        val reason = wraps(measure(3, ha(SENSOR, height(tv, 3), breaks, lh = tv.lineHeight, shown = 2))).single()
        assertTrue(reason, "(2 line(s) vs 3)" in reason)
        // HA showing all three passes.
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, height(tv, 3), breaks, lh = tv.lineHeight))))
    }

    @Test
    fun beforeTextRevisionThreeAClampVitroElidesIsStillOnlyNoted() {
        // A reference without the count, at revision 2 or 3: Vitro's elided match is noted, not judged, as before #2987.
        val whole = wholeBreaks(SENSOR, 190)
        val clamp = label(SENSOR, 190) { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        layout()
        for (rev in listOf(2, 3)) {
            val m = measure(rev, ha(SENSOR, height(clamp, 3), whole, lh = clamp.lineHeight))
            assertEquals("revision $rev", emptyList<String>(), wraps(m))
            assertEquals("revision $rev", true, m.texts.single().elided)
        }
    }

    @Test
    fun aVitroLineItsParentClipsAwayDoesntShow() {
        // A max-height that hides its overflow (#2987): Vitro's text laid out whole, three lines, in a box that clips it
        // to two. Against HA's two of three it passes; against HA's three, at revision 3, it fails. At revision 2 a text
        // without the count is judged by Vitro's laid-out lines, as before.
        val whole = wholeBreaks(SENSOR, 190)
        val box = FrameLayout(slot.context)
        val tv = TextView(slot.context).apply { text = SENSOR; textSize = 14f; includeFontPadding = false }
        box.addView(tv, FrameLayout.LayoutParams(190, 300))
        slot.addView(box, FrameLayout.LayoutParams(190, 300))
        layout()
        assertEquals("the setup: three lines", 3, tv.layout.lineCount)
        val twoLines = tv.layout.getLineBottom(1)
        box.layoutParams = FrameLayout.LayoutParams(190, twoLines)
        layout()
        assertEquals("the setup: the box is two lines tall", twoLines, box.height)
        assertTrue("the setup: the box clips its children", box.clipChildren)
        val h = height(tv, 3)
        val m = measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight, shown = 2))
        assertEquals(emptyList<String>(), wraps(m))
        // Vitro's range is the whole text here, as HA's box is: placed by the whole of both.
        val dy = m.texts.single().dy!!
        assertTrue("dy $dy", abs(dy) < tv.lineHeight / 4.0)
        val reason = wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight))).single()
        assertTrue(reason, "(3 line(s) vs 2)" in reason)
        assertEquals(emptyList<String>(), wraps(measure(2, ha(SENSOR, h, whole, lh = tv.lineHeight))))
    }

    /**
     * Vitro's [text] laid out whole at 190 px in a box that clips it: [above] px of it cut from above (the text moved up
     * in the box), and the box [height] tall. The box sits [down] px down the slot, 100 by default, so what it cuts from
     * above is still in the slot, as in a card: only the box hides it.
     */
    private fun cutText(text: String, above: Int, height: Int, down: Int = 100): TextView {
        val box = FrameLayout(slot.context)
        val tv = TextView(slot.context).apply { this.text = text; textSize = 14f; includeFontPadding = false }
        box.addView(tv, FrameLayout.LayoutParams(190, FrameLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = -above })
        slot.addView(box, FrameLayout.LayoutParams(190, height).apply { topMargin = down })
        layout()
        assertEquals("the setup: the box is $height px tall", height, box.height)
        assertEquals("the setup: the text is $above px up in it", -above, tv.top)
        return tv
    }

    @Test
    fun aTextCutFromAboveComparesItsLinesUpToTheLastThatShows() {
        // #2987: a text whose first two lines its box hides from above, and whose last line shows. HA's record has no
        // count (its last line shows), so at revision 3 every line start is compared, the hidden ones' too: both sides
        // laid them out.
        val whole = wholeBreaks(SENSOR, 190)
        assertEquals("the setup: three lines", 2, whole.size)
        val probe = label(SENSOR, 190)
        layout()
        val twoUp = probe.layout.getLineBottom(1)
        val h = height(probe, 3)
        val lh = probe.lineHeight
        slot.removeAllViews()
        cutText(SENSOR, twoUp, 300)
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, whole, lh = lh))))
        // A line start a word earlier in a hidden line still fails: it's compared.
        val earlier = wraps(measure(3, ha(SENSOR, h, listOf(wordBefore(SENSOR, whole[0]), whole[1]), lh = lh))).single()
        assertTrue(earlier, "line 2" in earlier)
    }

    /** HA texts the host doesn't find in Vitro's views, or Vitro texts it finds that HA doesn't show. */
    private fun unmatched(m: ParityMeasure) = m.over(Threshold()).filter { "not found in Vitro's views" in it || "HA doesn't show" in it }

    @Test
    fun aTextWhoseFirstLinesAreAboveTheSlotIsMatchedByALaterLine() {
        // #3001: the box at the slot's top, the text moved up in it by its first two lines, so only its third line
        // shows, inside the slot. HA keeps the text (some of its range shows in the slot), its box starting two lines
        // above the slot. Vitro's occurrence is matched by the line that shows: found, its wrap judged, and no extra.
        val whole = wholeBreaks(SENSOR, 190)
        assertEquals("the setup: three lines", 2, whole.size)
        val probe = label(SENSOR, 190)
        layout()
        val twoUp = probe.layout.getLineBottom(1)
        val h = height(probe, 3)
        val lh = probe.lineHeight
        slot.removeAllViews()
        cutText(SENSOR, twoUp, 300, down = 0)
        val m = measure(3, ha(SENSOR, h, whole, lh = lh).put("y", -twoUp))
        assertEquals(emptyList<String>(), unmatched(m))
        assertTrue("found: ${m.texts.single()}", m.texts.single().sizeVitro != null)
        assertEquals(emptyList<String>(), wraps(m))
        // Its wrap is judged: a line start a word earlier fails.
        val earlier = wraps(measure(3, ha(SENSOR, h, listOf(wordBefore(SENSOR, whole[0]), whole[1]), lh = lh).put("y", -twoUp))).single()
        assertTrue(earlier, "line 2" in earlier)
    }

    @Test
    fun aTextWhoseLaterLinesAreBelowTheSlotIsMatchedByItsFirstButNotAWordInThem() {
        // #3001: the other way round, the box at the slot's bottom with only the text's first line in the slot. The
        // text is matched by that line; a word only its last line has is not in the slot, so it's no match.
        val whole = wholeBreaks(SENSOR, 190)
        val probe = label(SENSOR, 190)
        layout()
        val one = probe.layout.getLineBottom(0)
        val lastWord = SENSOR.substring(probe.layout.getLineStart(2)).trim().split(' ').last()
        assertTrue("the setup: \"$lastWord\" is on the last line only", SENSOR.indexOf(lastWord) >= probe.layout.getLineStart(2))
        slot.removeAllViews()
        cutText(SENSOR, 0, 300, down = 600 - one)
        val m = measure(3, ha(SENSOR, height(probe, 3), whole, lh = probe.lineHeight, shown = 1))
        assertEquals(emptyList<String>(), unmatched(m))
        assertTrue("found: ${m.texts.single()}", m.texts.single().sizeVitro != null)
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        try {
            val render = VitroRender(bitmap, 1f, listOf(CssRect(0.0, 0.0, 480.0, 600.0)), listOf(slot), slot, emptyList(), emptyList(), emptyList())
            val vt = render.texts(0).single()
            assertEquals(0, ParityCompare.shownOccurrence(render, vt, SENSOR, 0, render.slots[0]))
            assertEquals(-1, ParityCompare.shownOccurrence(render, vt, lastWord, 0, render.slots[0]))
            // The same word in a slot that takes in the box is found.
            assertTrue(ParityCompare.shownOccurrence(render, vt, lastWord, 0, CssRect(0.0, 0.0, 480.0, 1000.0)) > 0)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun aTextCutFromAboveAndBelowComparesTheLinesHaCountsFromItsFirst() {
        // #2987: four lines or more, the first two cut from above and all after the third from below. HA counts three
        // (its hidden first lines too); Vitro's lines up to its last that shows are compared, and one HA hides that
        // Vitro shows fails.
        val text = "$SENSOR $LIGHT"
        val probe = label(text, 190)
        layout()
        val layout = probe.layout
        assertTrue("the setup: four lines or more", layout.lineCount >= 4)
        val whole = vitroBreaks(probe)
        val h = height(probe, layout.lineCount)
        val lh = probe.lineHeight
        slot.removeAllViews()
        for (above in listOf(1, 2)) {
            val up = layout.getLineBottom(above - 1)
            cutText(text, up, layout.getLineBottom(2) - up)
            val shown = 3
            assertEquals("$above line(s) from above", emptyList<String>(), wraps(measure(3, ha(text, h, whole, lh = lh, shown = shown))))
            // HA showing a fourth line Vitro's box hides: Vitro has a line fewer.
            val reason = wraps(measure(3, ha(text, h, whole, lh = lh, shown = 4))).single()
            assertTrue("$above line(s) from above: $reason", "(4 line(s) vs 3)" in reason)
            slot.removeAllViews()
        }
    }

    @Test
    fun aClampVitroElidesIsPlacedByTheLinesHaShows() {
        // CodeRabbit r4976959703: HA's box is its whole text's, three lines, and Vitro's elided range its two. HA's centre
        // for dy is its first [RefText.shown] lines', as [ParityCompare.haLines] counts them: a glyph height and a line.
        val whole = wholeBreaks(SENSOR, 190)
        val clamp = label(SENSOR, 190) { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        layout()
        val lh = clamp.lineHeight
        val dy = measure(3, ha(SENSOR, height(clamp, 3), whole, lh = lh, shown = 2)).texts.single().dy!!
        assertTrue("dy $dy, a line ${lh}", abs(dy) < lh / 4.0)
    }

    @Test
    fun aVitroLineShowsWhenMoreThanHalfACssPixelOfItsGlyphsDoes() {
        // CodeRabbit r4976959714: the capture's rule for HA's lines (more than half a CSS px of a glyph shows) on Vitro's.
        // Three lines in a box that clips the third a pixel or two into its glyphs.
        val whole = wholeBreaks(SENSOR, 190)
        val box = FrameLayout(slot.context)
        val tv = TextView(slot.context).apply { text = SENSOR; textSize = 14f; includeFontPadding = false }
        box.addView(tv, FrameLayout.LayoutParams(190, FrameLayout.LayoutParams.WRAP_CONTENT))
        slot.addView(box, FrameLayout.LayoutParams(190, 300))
        layout()
        assertEquals("the setup: the same breaks", whole, vitroBreaks(tv))
        val glyphTop = tv.layout.getLineBaseline(2) + tv.paint.ascent()
        val h = height(tv, 3)
        val lh = tv.lineHeight
        fun clipAt(px: Int): Float {
            box.layoutParams = FrameLayout.LayoutParams(190, px)
            layout()
            assertEquals("the setup: the box is $px px tall", px, box.height)
            return px - glyphTop
        }
        fun twoOfThree(density: Float) = wraps(measure(3, ha(SENSOR, h, whole, lh = lh, shown = 2), density = density))
        // A device pixel or less of the third line's glyphs at density 3 is a third of a CSS px: hidden, as HA hides it.
        val pixel = clipAt(floor(glyphTop).toInt() + 1)
        assertTrue("the setup: $pixel px", pixel > 0f && pixel <= 1f)
        assertEquals(emptyList<String>(), twoOfThree(3f))
        // One to two device pixels: at density 4 half a CSS px or less, hidden; at density 1 more, so it shows.
        val two = clipAt(floor(glyphTop).toInt() + 2)
        assertTrue("the setup: $two px", two > 1f && two <= 2f)
        assertEquals(emptyList<String>(), twoOfThree(4f))
        val reason = twoOfThree(1f).single()
        assertTrue(reason, "(2 line(s) vs 3)" in reason)
    }

    @Test
    fun aVitroLineTallerThanItsGlyphsShowsByItsGlyphs() {
        // #2987: a line height (LineHeightSpan.Standard, as a markdown card's) puts a line's box above its glyphs. A box
        // that ends between the third line's top and its glyphs hides it: HA's two of three pass, its three fail.
        val whole = wholeBreaks(SENSOR, 190)
        val box = FrameLayout(slot.context)
        val tv = TextView(slot.context).apply {
            text = SpannableString(SENSOR).apply { setSpan(LineHeightSpan.Standard(32), 0, length, Spanned.SPAN_INCLUSIVE_EXCLUSIVE) }
            textSize = 14f
            includeFontPadding = false
        }
        box.addView(tv, FrameLayout.LayoutParams(190, FrameLayout.LayoutParams.WRAP_CONTENT))
        slot.addView(box, FrameLayout.LayoutParams(190, 300))
        layout()
        assertEquals("the setup: the same breaks", whole, vitroBreaks(tv))
        val glyphTop = tv.layout.getLineBaseline(2) + tv.paint.ascent()
        val cut = floor(glyphTop).toInt() - 2
        assertTrue("the setup: the third line's box starts at ${tv.layout.getLineTop(2)}, above $cut", tv.layout.getLineTop(2) < cut - 2)
        box.layoutParams = FrameLayout.LayoutParams(190, cut)
        layout()
        val h = height(tv, 3, 32.0)
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, whole, lh = 32, shown = 2))))
        val reason = wraps(measure(3, ha(SENSOR, h, whole, lh = 32))).single()
        assertTrue(reason, "(3 line(s) vs 2)" in reason)
    }

    @Test
    fun aVitroTextItsParentClipsToItsFirstLineComparesNoLaterLine() {
        // #2987: a box one line tall. No later line shows, so none is compared: HA's one of three passes, its three fail.
        val whole = wholeBreaks(SENSOR, 190)
        val box = FrameLayout(slot.context)
        val tv = TextView(slot.context).apply { text = SENSOR; textSize = 14f; includeFontPadding = false }
        box.addView(tv, FrameLayout.LayoutParams(190, FrameLayout.LayoutParams.WRAP_CONTENT))
        slot.addView(box, FrameLayout.LayoutParams(190, 300))
        layout()
        val one = tv.layout.getLineBottom(0)
        box.layoutParams = FrameLayout.LayoutParams(190, one)
        layout()
        assertEquals("the setup: the box is one line tall", one, box.height)
        val h = height(tv, 3)
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight, shown = 1))))
        val reason = wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight))).single()
        assertTrue(reason, "(3 line(s) vs 1)" in reason)
    }

    @Test
    fun aVitroLineItsParentsClipBoundsHideDoesntShow() {
        // CodeRabbit r4977605209: Markdown's MdBox clips `overflow: hidden` by its clip bounds, with clipChildren off. A
        // box 40 px down the slot whose clip bounds show two of the text's three lines: HA's two of three pass, its
        // three fail.
        val whole = wholeBreaks(SENSOR, 190)
        val box = FrameLayout(slot.context).apply { clipChildren = false }
        val tv = TextView(slot.context).apply { text = SENSOR; textSize = 14f; includeFontPadding = false }
        box.addView(tv, FrameLayout.LayoutParams(190, FrameLayout.LayoutParams.WRAP_CONTENT))
        slot.addView(box, FrameLayout.LayoutParams(190, 300).apply { topMargin = 40 })
        layout()
        assertEquals("the setup: the same breaks", whole, vitroBreaks(tv))
        box.clipBounds = android.graphics.Rect(0, 0, 190, tv.layout.getLineBottom(1))
        val h = height(tv, 3)
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight, shown = 2))))
        val reason = wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight))).single()
        assertTrue(reason, "(3 line(s) vs 2)" in reason)
    }

    @Test
    fun aVitroLineItsOwnBoxCutsDoesntShow() {
        // #3025 (s-date-date_size-large): a date card's flex column shrinks the date's box below its three lines, and the
        // parent clips the text at that box, its own bounds, not the column's. HA shows two of three lines; Vitro's third
        // line is past its box, so it doesn't show either, and they agree. Read against the column's bounds, the third
        // line counted as shown.
        val whole = wholeBreaks(SENSOR, 190)
        val box = FrameLayout(slot.context)
        val tv = TextView(slot.context).apply { text = SENSOR; textSize = 14f; includeFontPadding = false }
        box.addView(tv, FrameLayout.LayoutParams(190, FrameLayout.LayoutParams.WRAP_CONTENT))
        slot.addView(box, FrameLayout.LayoutParams(190, 300).apply { topMargin = 40 })
        layout()
        assertEquals("the setup: the same breaks", whole, vitroBreaks(tv))
        tv.layoutParams = FrameLayout.LayoutParams(190, tv.layout.getLineBottom(1))
        layout()
        assertTrue("the setup: the box clips its children", box.clipChildren)
        val h = height(tv, 3)
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight, shown = 2))))
        val reason = wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight))).single()
        assertTrue(reason, "(3 line(s) vs 2)" in reason)
    }

    /**
     * [SENSOR] in three lines, in a box two of them tall that doesn't clip its children itself, under [outer] in the
     * slot: whether the third line shows is up to the views above the box.
     */
    private fun threeLinesInATwoLineBox(outer: android.view.ViewGroup = slot): Pair<TextView, FrameLayout> {
        val tv = TextView(slot.context).apply { text = SENSOR; textSize = 14f; includeFontPadding = false }
        val box = FrameLayout(slot.context).apply { clipChildren = false }
        box.addView(tv, FrameLayout.LayoutParams(190, FrameLayout.LayoutParams.WRAP_CONTENT))
        outer.addView(box, FrameLayout.LayoutParams(190, 300).apply { topMargin = 40 })
        if (outer !== slot) slot.addView(outer, FrameLayout.LayoutParams(480, 400))
        layout()
        tv.layoutParams = FrameLayout.LayoutParams(190, tv.layout.getLineBottom(2))
        box.layoutParams = FrameLayout.LayoutParams(190, tv.layout.getLineBottom(1)).apply { topMargin = 40 }
        layout()
        assertEquals("the setup: three lines", 3, tv.lineCount)
        return tv to box
    }

    @Test
    fun aLineANestedAncestorCutsDoesntShow() {
        // The box doesn't clip the text; its parent clips the box at the box's own bounds, which hide the third line.
        val whole = wholeBreaks(SENSOR, 190)
        val outer = FrameLayout(slot.context)
        val (tv, _) = threeLinesInATwoLineBox(outer)
        assertTrue("the setup: the outer view clips its children", outer.clipChildren)
        val h = height(tv, 3)
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight, shown = 2))))
        // Nothing above the box clips: all three lines show, past the box.
        outer.clipChildren = false
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight))))
        val reason = wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight, shown = 2))).single()
        assertTrue(reason, "(2 line(s) vs 3)" in reason)
    }

    @Test
    fun theSlotsViewIsCutAtItsOwnBoundsWhereItsParentClips() {
        // #3171 review: the box is the slot's own view, and the screen around it clips it at its bounds, as a grid clips
        // a card that overflows its cell: the third line, past the card, doesn't show.
        val whole = wholeBreaks(SENSOR, 190)
        val (tv, box) = threeLinesInATwoLineBox()
        val h = height(tv, 3)
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight, shown = 2), view = box)))
        // A screen that doesn't clip it shows the third line.
        slot.clipChildren = false
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight), view = box)))
    }

    @Test
    fun aLineAPaddedParentCutsDoesntShowThoughNothingAboveItClips() {
        // #3171 (Codacy): a parent with padding clips its children at its padded content box (clipToPadding, on by
        // default), though it doesn't clip them at their own bounds and the view above it lets their overflow through.
        // The box is the text's three lines tall, a line of it padding: the third line is in the padding, and hidden.
        val whole = wholeBreaks(SENSOR, 190)
        val outer = FrameLayout(slot.context).apply { clipChildren = false }
        val (tv, box) = threeLinesInATwoLineBox(outer)
        box.setPadding(0, 0, 0, tv.layout.getLineBottom(2) - tv.layout.getLineBottom(1))
        box.layoutParams = FrameLayout.LayoutParams(190, tv.layout.getLineBottom(2)).apply { topMargin = 40 }
        layout()
        assertTrue("the setup: the box clips to its padding", box.clipToPadding && !box.clipChildren)
        val h = height(tv, 3)
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight, shown = 2))))
        // A box that doesn't clip to its padding shows the third line.
        box.clipToPadding = false
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight))))
    }

    @Test
    fun aLineATextViewsOwnPaddingHidesDoesntShow() {
        // #3172: TextView.onDraw clips its text to its padded box, though nothing above it clips: the view is its three
        // lines tall, a line of it bottom padding, so the third line is drawn in the padding, and cut there.
        val whole = wholeBreaks(SENSOR, 190)
        val outer = FrameLayout(slot.context).apply { clipChildren = false }
        val (tv, box) = threeLinesInATwoLineBox(outer)
        box.layoutParams = FrameLayout.LayoutParams(190, 300).apply { topMargin = 40 }
        val three = tv.layout.getLineBottom(2)
        val line = three - tv.layout.getLineBottom(1)
        tv.setPadding(0, 0, 0, line)
        tv.layoutParams = FrameLayout.LayoutParams(190, three)
        layout()
        assertEquals("the setup: still three lines", 3, tv.lineCount)
        val h = height(tv, 3)
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight, shown = 2))))
        // With no padding the view draws all three.
        tv.setPadding(0, 0, 0, 0)
        layout()
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight))))
    }

    @Test
    fun aMaxLinesTextItsOwnBoxHoldsShowsEveryLine() {
        // #3186 review: a TextView of at most two lines, not ellipsized, keeps all three in its layout; made as tall as
        // that layout, it draws the third. Its extended padding (the box's room below two lines) isn't clipped: TextView
        // is scrolled to its end, as far as its text space, the box less its compound padding, lets it scroll.
        val whole = wholeBreaks(SENSOR, 190)
        val outer = FrameLayout(slot.context).apply { clipChildren = false }
        val (tv, box) = threeLinesInATwoLineBox(outer)
        box.layoutParams = FrameLayout.LayoutParams(190, 300).apply { topMargin = 40 }
        tv.maxLines = 2
        val three = tv.layout.height
        tv.layoutParams = FrameLayout.LayoutParams(190, three)
        layout()
        assertEquals("the setup: three lines laid out", 3, tv.layout.lineCount)
        assertTrue("the setup: room below two lines", tv.extendedPaddingBottom > tv.compoundPaddingBottom)
        val h = height(tv, 3)
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight))))
    }

    @Test
    fun aScaledTextIsCutWhereItsDrawn() {
        // #3172: the box is two lines tall and its parent clips it there; the text, scaled to half its height from its
        // top, draws its three lines in a line and a half of it, so all three show.
        val whole = wholeBreaks(SENSOR, 190)
        val outer = FrameLayout(slot.context)
        val (tv, _) = threeLinesInATwoLineBox(outer)
        tv.pivotX = 0f
        tv.pivotY = 0f
        tv.scaleY = 0.5f
        val h = height(tv, 3)
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight))))
        // Unscaled, the box hides the third line.
        tv.scaleY = 1f
        assertEquals(emptyList<String>(), wraps(measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight, shown = 2))))
    }

    @Test
    fun aTextRotatedOffTheAxesFailsLoudly() {
        // #3186 (Codacy): a clip rotated by other than a quarter turn isn't a box on the screen, and its bounding box
        // would count text it hides as shown. The host refuses to judge it instead. A half turn is a box, and judged.
        val whole = wholeBreaks(SENSOR, 190)
        val (tv, _) = threeLinesInATwoLineBox(FrameLayout(slot.context))
        val h = height(tv, 3)
        tv.rotation = 45f
        val e = assertThrows(IllegalStateException::class.java) { measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight)) }
        assertTrue(e.message, "rotated clip not modelled" in e.message.orEmpty())
        tv.rotation = 0f
        tv.rotationX = 10f
        assertThrows(IllegalStateException::class.java) { measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight)) }
        tv.rotationX = 0f
        tv.rotation = 180f
        measure(3, ha(SENSOR, h, whole, lh = tv.lineHeight))
    }

    @Test
    fun anUnclippedNumeralRotated30DegreesIsJudgedAtItsRotatedScreenPlace() {
        // An analog clock's rotated dial numeral fits completely inside its own TextView and every ancestor clip, so no
        // rotated clip needs to be modelled: it is allowed and measured at its rotated screen bounding box.
        val dial = FrameLayout(slot.context).apply {
            clipChildren = false
            clipToPadding = false
        }
        val tv = TextView(slot.context).apply {
            text = "XII"
            textSize = 14f
            includeFontPadding = false
        }
        dial.addView(tv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = 160
            topMargin = 120
        })
        slot.addView(dial, FrameLayout.LayoutParams(360, 360))
        layout()
        tv.pivotX = tv.width / 2f
        tv.pivotY = tv.height / 2f
        tv.rotation = 30f

        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        try {
            val render = VitroRender(bitmap, 1f, listOf(CssRect(0.0, 0.0, 480.0, 600.0)), listOf(slot), slot, emptyList(), emptyList(), emptyList())
            val vt = render.texts(0).single()
            val (rx, rCenter, rSize) = render.rangeMetrics(vt, vt.offsets.first(), vt.offsets.last())
            val fm = vt.paint.fontMetrics
            val unrotatedLeft = 160f + vt.originX + vt.layout!!.getLineLeft(0)
            val unrotatedRight = 160f + vt.originX + vt.layout.getLineRight(0)
            val unrotatedTop = 120f + vt.originY + vt.layout.getLineBaseline(0) + fm.ascent
            val unrotatedBottom = 120f + vt.originY + vt.layout.getLineBaseline(0) + fm.descent
            val expected = android.graphics.RectF(unrotatedLeft, unrotatedTop, unrotatedRight, unrotatedBottom).also { rect ->
                android.graphics.Matrix().apply { setRotate(30f, 160f + tv.width / 2f, 120f + tv.height / 2f) }.mapRect(rect)
            }
            assertEquals("rotated left edge in screen px", expected.left.toDouble(), rx, 0.2)
            assertEquals("rotated vertical center in screen px", ((expected.top + expected.bottom) / 2f).toDouble(), rCenter, 0.2)
            assertTrue("30° rotation shifts the bounding box left edge", unrotatedLeft - rx > 1.0)
            assertEquals(14.0, rSize, 0.1)

            val h = (expected.bottom - expected.top).toDouble()
            val haNum = ha("XII", h, lh = tv.lineHeight)
                .put("x", expected.left.toDouble())
                .put("y", expected.top.toDouble())
                .put("w", (expected.right - expected.left).toDouble())
            val m = measure(3, haNum)
            assertEquals(emptyList<String>(), m.over(Threshold()))
            val check = m.texts.single()
            assertTrue("horizontal offset within 0.5 px: ${check.dx}", kotlin.math.abs(check.dx ?: 99.0) <= 0.5)
            assertTrue("vertical offset within 0.5 px: ${check.dy}", kotlin.math.abs(check.dy ?: 99.0) <= 0.5)

            // As soon as a parent clip cuts into the 30°-rotated bounding box, the harness must throw again.
            slot.removeAllViews()
            val tightBox = FrameLayout(slot.context).apply { clipChildren = false }
            val outer = FrameLayout(slot.context) // clipChildren = true
            (tv.parent as? android.view.ViewGroup)?.removeView(tv)
            tightBox.addView(tv, FrameLayout.LayoutParams(tv.width, tv.height))
            outer.addView(tightBox, FrameLayout.LayoutParams(tv.width, tv.height).apply { leftMargin = 160; topMargin = 120 })
            slot.addView(outer, FrameLayout.LayoutParams(360, 360))
            layout()
            val clipped = assertThrows(IllegalStateException::class.java) { measure(3, haNum) }
            assertTrue(clipped.message, "rotated clip not modelled" in clipped.message.orEmpty())
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * HA's Hebrew number format puts a left-to-right mark before a negative number ("\u200e-19.4 °C"), and Vitro's text
     * holds it too. Neither engine draws it: the reader leaves bidi controls out of Vitro's text, and of HA's, so the run
     * is found (#3027).
     */
    @Test
    fun aDirectionMarkInHasTextIsntPartOfWhatsMatched() {
        val text = "\u200e-19.4 °C"
        label(text, 300)
        layout()
        val over = measure(3, ha(text, C14)).over(Threshold())
        assertFalse(over.toString(), over.any { "not found" in it || "doesn't show" in it })
    }

    /** Where Vitro's layout of [tv] cuts line [line] with an ellipsis, an offset into its own text; null where it doesn't. */
    private fun vitroCut(tv: TextView, line: Int): Int? =
        tv.layout.takeIf { it.getEllipsisCount(line) > 0 }?.let { it.getLineStart(line) + it.getEllipsisStart(line) }

    @Test
    fun atTextRevisionFiveAOneLineEllipsisIsComparedToACharacter() {
        // #3013: HA cuts a one-line name with `text-overflow: ellipsis` (a tile's `.primary`), Vitro ellipsizes it too;
        // where each one's ellipsis cuts it is compared, to a character either way, as a clamp's last line is.
        val name = label(SENSOR, 150) { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        layout()
        val at = checkNotNull(vitroCut(name, 0)) { "the setup: Vitro elides the name" }
        fun cut(rev: Int, cut: Int?) = wraps(measure(rev, ha(SENSOR, C14, clipped = true, cut = cut)))
        for (off in -1..1) assertEquals("HA's ellipsis $off from Vitro's", emptyList<String>(), cut(5, at + off))
        for (off in listOf(-2, 2)) {
            val reason = cut(5, at + off).single()
            assertTrue(reason, "line 1's ellipsis" in reason && SENSOR.substring(0, at + off).takeLast(8) + "” in HA" in reason)
        }
        // HA cuts it bare at revision 5 (an overflow clip, no ellipsis): Vitro's ellipsis is one HA doesn't draw.
        assertTrue("no ellipsis in HA" in cut(5, null).single())
        // Before revision 5 a one-line record has no cut, so it isn't compared.
        assertEquals(emptyList<String>(), cut(4, at - 5))
        assertEquals(emptyList<String>(), cut(4, null))
    }

    /** HA's "10:20 …" is recorded after its "0": one more letter in Vitro, "10:20 A…", is still one apart. Two letters aren't. */
    @Test
    fun aSpaceHaKeepsBeforeItsEllipsisIsNotInItsRecord() {
        val text = "November 12, 2026 at 10:20 AM"
        val space = text.lastIndexOf(' ')
        val name = label(text, 150) { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        // The width at which Vitro keeps the "A".
        val wide = (100..300).first { w ->
            name.layoutParams.width = w
            name.requestLayout()
            layout()
            vitroCut(name, 0) == space + 2
        }
        fun cut(cut: Int) = wraps(measure(5, ha(text, C14, clipped = true, cut = cut)))
        assertEquals("$wide px", emptyList<String>(), cut(space))
        assertTrue("a letter less than that in HA", "line 1's ellipsis" in cut(space - 1).single())
    }

    @Test
    fun atTextRevisionFiveAnEllipsisHaDrawsAndVitroDoesntFails() {
        // #3165 review: HA's ellipsis cuts a one-line name, Vitro cuts it bare at its box: the "…" is missing in Vitro.
        val name = label(SENSOR, 150) { isSingleLine = true; ellipsize = null }
        layout()
        assertEquals("the setup: Vitro cuts the name bare", null, vitroCut(name, 0))
        fun cut(cut: Int?) = wraps(measure(5, ha(SENSOR, C14, clipped = true, cut = cut)))
        val reason = cut(14).single()
        assertTrue(reason, "line 1's ellipsis" in reason && "in HA, no ellipsis in Vitro" in reason)
        // Both cut it bare: nothing to compare.
        assertEquals(emptyList<String>(), cut(null))
    }

    @Test
    fun anEllipsisVitroPlacesItselfIsComparedToo() {
        // GeckoCutText shows "Livi…" as its own text where Android's cut isn't Gecko's: the layout reports no ellipsis.
        val name = label(SENSOR, 300) {
            maxLines = 1
            transformationMethod = object : android.text.method.TransformationMethod {
                override fun getTransformation(source: CharSequence, view: View?): CharSequence = source.subSequence(0, minOf(9, source.length)).toString() + "…"
                override fun onFocusChanged(v: View?, t: CharSequence?, focused: Boolean, direction: Int, r: android.graphics.Rect?) = Unit
            }
        }
        layout()
        assertEquals("the setup: no ellipsis of Android's", null, vitroCut(name, 0))
        fun cut(cut: Int?) = wraps(measure(5, ha(SENSOR, C14, clipped = true, cut = cut)))
        for (off in -1..1) assertEquals("HA's ellipsis $off from Vitro's", emptyList<String>(), cut(9 + off))
        assertTrue("in Vitro" in cut(12).single())
        assertTrue("no ellipsis in HA" in cut(null).single())
    }

    /** A text shown as [shown], as GeckoCutText shows a cut it makes itself: [getText] keeps the whole. */
    private fun showing(value: String, width: Int, shown: String): TextView = label(value, width) {
        maxLines = 1
        // One line, however narrow the box. (A right-to-left line would start at the far end of the scrolled width.)
        setHorizontallyScrolling(width < 100)
        transformationMethod = object : android.text.method.TransformationMethod {
            override fun getTransformation(source: CharSequence, view: View?): CharSequence = shown
            override fun onFocusChanged(v: View?, t: CharSequence?, focused: Boolean, direction: Int, r: android.graphics.Rect?) = Unit
        }
    }

    private fun geckoCut(value: String, width: Int, sizePx: Float = 14f) = dev.glassworks.engine.vitro.ui.GeckoCutText(slot.context).apply {
        text = value
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sizePx)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        slot.addView(this, FrameLayout.LayoutParams(width, 300))
    }

    @Test
    fun aBoxTooNarrowForAnEllipsisHasNoneOnAPanel() {
        // #5245: Chromium keeps the "…" in a box no character fits beside, Gecko drops it and clips the text there.
        val name = "Office Blind"
        fun cut(cut: Int?) = measure(5, ha(name, C14, clipped = true, cut = cut)).let { m ->
            assertTrue("the setup: the name is found", m.texts.single().sizeVitro != null)
            wraps(m)
        }
        val narrow = geckoCut(name, 13)
        layout()
        assertFalse("the setup: Vitro draws none, as the panel", '…' in narrow.layout.text || narrow.layout.getEllipsisCount(0) > 0)
        for (at in 0..1) assertEquals("HA's first $at character(s) and a cut …", emptyList<String>(), cut(at))
        // A cut that's no place in the text is a reference written wrong, also here.
        for (wrong in listOf(-1, name.length + 1)) assertTrue("past its" in cut(wrong).single())
        // Where HA has room for more, Vitro's box is what's too narrow.
        assertTrue("no ellipsis in Vitro" in cut(2).single())
        assertTrue("no ellipsis in Vitro" in cut(7).single())
    }

    @Test
    fun anEllipsisThatFitsStillHasToBeDrawn() {
        // "O" (9.6 px) and "…" (9.4 px) fit in 20 px: a panel draws both, so a bare cut in Vitro fails.
        val bare = label("Office Blind", 20) { isSingleLine = true; ellipsize = null }
        layout()
        assertEquals("the setup: Vitro cuts it bare", null, vitroCut(bare, 0))
        val reason = wraps(measure(5, ha("Office Blind", C14, clipped = true, cut = 1))).single()
        assertTrue(reason, "no ellipsis in Vitro" in reason)
    }

    @Test
    fun anEllipsisNoPanelDrawsFails() {
        // Vitro's "…" where Gecko drops it, also when it's cut where Chromium's is: Chromium draws one no panel does, so
        // the same cut on both sides doesn't make it right.
        for (shown in listOf("O…", "…")) {
            slot.removeAllViews()
            showing("Office Blind", 13, shown)
            for (cut in 0..1) {
                val reason = wraps(measure(5, ha("Office Blind", C14, clipped = true, cut = cut))).single()
                assertTrue(reason, "no room for one on a panel" in reason)
            }
        }
    }

    @Test
    fun theNarrowBoxRuleFollowsTheMeasuredWidthsAtEveryDensity() {
        for (density in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) for (value in listOf("Office Blind", "Wide", "iPad", "21.5 °C")) {
            var rooms = 0
            for (width in 4..70) {
                slot.removeAllViews()
                val view = geckoCut(value, width, 14 * density)
                layout()
                val vt = VitroText(view, view.text, view.layout, 0f, 0f, view.paint, value, IntArray(value.length) { it })
                val narrow = PanelEllipsis.tooNarrow(vt, density)
                val kept = dev.glassworks.engine.vitro.ui.GeckoTextCut.keep(value, view.paint, width.toFloat(), density)
                assertEquals("“$value” in $width px at $density", kept == dev.glassworks.engine.vitro.ui.GeckoTextCut.CLIP, narrow)
                if (!narrow) rooms++
                view.afterInline = true
                assertFalse("beside an icon", PanelEllipsis.tooNarrow(vt, density))
            }
            assertTrue("both sides of the rule: $rooms", rooms in 1..66)
        }
    }

    @Test
    fun anEllipsisThatLeavesTheMiddleOutIsReadInMixedDirections() {
        // #5245: a right-to-left line cuts the English run at its left, its first letters. The capture records the end of what shows.
        val name = "עוצמה Turbo 2 גבוהה"
        fun cut(value: String, shown: String, cut: Int?): List<String> {
            slot.removeAllViews()
            showing(value, 300, shown)
            val m = measure(5, ha(value, C14, clipped = true, cut = cut))
            assertTrue("the setup: “$value” is found", m.texts.single().sizeVitro != null)
            return wraps(m)
        }
        for (off in -1..1) assertEquals(emptyList<String>(), cut(name, "עוצמה \u200erbo 2…", 13 + off))
        assertTrue("in Vitro" in cut(name, "עוצמה \u200erbo 2…", 9).single())
        // Its mirror: a left-to-right line cuts the Hebrew run at its right, its first letters, so its last ones show.
        val mirror = "Room המטבח הגדול"
        for (shown in listOf("\u200eRoom \u200fגדול…", "Room \u200fגדול…")) assertEquals(emptyList<String>(), cut(mirror, shown, mirror.length))
        assertTrue("in Vitro" in cut(mirror, "Room \u200fגדול…", 5).single())
        assertTrue("no ellipsis in HA" in cut(mirror, "Room \u200fגדול…", null).single())
        // A "…" that's really missing fails, in mixed and in plain text.
        for ((value, shown) in listOf(name to "עוצמה \u200erbo 2", mirror to "Room \u200fהגד", "Living Room Temperature" to "Living Roo")) {
            val reason = cut(value, shown, 10).single()
            assertTrue(reason, "no ellipsis in Vitro" in reason)
        }
        // A piece that isn't in the text, or is there twice, is no cut of it.
        assertTrue("no ellipsis in Vitro" in cut(name, "עוצמה \u200exyz…", 13).single())
        assertTrue("no ellipsis in Vitro" in cut("אב Turbo Turbo גד", "אב \u200erbo…", 8).single())
    }

    @Test
    fun atTextRevisionFourAClampsEllipsisIsComparedToACharacter() {
        // #2997: HA's line clamp and Vitro's both show two of three lines and start the second at the same word; where
        // each one's ellipsis cuts the second line is compared, to a character either way.
        val whole = wholeBreaks(SENSOR, 190)
        val clamp = label(SENSOR, 190) { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        layout()
        val at = checkNotNull(vitroCut(clamp, 1)) { "the setup: Vitro elides the second line" }
        val h = height(clamp, 3)
        val lh = clamp.lineHeight
        fun cut(rev: Int, cut: Int?) = wraps(measure(rev, ha(SENSOR, h, whole, lh = lh, shown = 2, cut = cut)))
        for (off in -1..1) assertEquals("HA's ellipsis $off from Vitro's", emptyList<String>(), cut(4, at + off))
        for (off in listOf(-2, 2)) {
            val reason = cut(4, at + off).single()
            assertTrue(reason, "line 2's ellipsis" in reason && SENSOR.substring(0, at + off).takeLast(8) + "” in HA" in reason)
        }
        // A cut past the text is a reference written wrong: it fails with that.
        assertTrue("past its", "past its" in cut(4, SENSOR.length + 1).single())
        // HA's second line has no ellipsis at revision 4: Vitro's is one HA doesn't draw.
        val none = cut(4, null).single()
        assertTrue(none, "no ellipsis in HA" in none)
        // Before revision 4 a record has no cut, so it isn't compared.
        assertEquals(emptyList<String>(), cut(3, at - 5))
        assertEquals(emptyList<String>(), cut(3, null))
    }

    @Test
    fun atTextRevisionFourAnEllipsisVitroDoesntDrawFails() {
        // #2997: a box two lines tall cuts Vitro's text with no ellipsis. HA's clamp with one fails; HA's max-height,
        // with the count and no cut, passes.
        val whole = wholeBreaks(SENSOR, 190)
        val box = FrameLayout(slot.context)
        val tv = TextView(slot.context).apply { text = SENSOR; textSize = 14f; includeFontPadding = false }
        box.addView(tv, FrameLayout.LayoutParams(190, FrameLayout.LayoutParams.WRAP_CONTENT))
        slot.addView(box, FrameLayout.LayoutParams(190, 300).apply { topMargin = 40 })
        layout()
        box.layoutParams = FrameLayout.LayoutParams(190, tv.layout.getLineBottom(1)).apply { topMargin = 40 }
        layout()
        assertEquals("the setup: no ellipsis", null, vitroCut(tv, 1))
        val h = height(tv, 3)
        assertEquals(emptyList<String>(), wraps(measure(4, ha(SENSOR, h, whole, lh = tv.lineHeight, shown = 2))))
        val reason = wraps(measure(4, ha(SENSOR, h, whole, lh = tv.lineHeight, shown = 2, cut = whole[1] - 4))).single()
        assertTrue(reason, "no ellipsis in Vitro" in reason)
    }

    @Test
    fun theCutCountsUtf16UnitsOfTheCollapsedText() {
        // #2997: the capture counts UTF-16 units of HA's collapsed text, as the host maps Vitro's layout into its own
        // collapsed text. Before Vitro's ellipsis: two emoji (two units, one code point each), a combining acute (a unit
        // of its own) and two double spaces HA collapses. HA's cut is Vitro's less those two spaces; one counted in code
        // points, graphemes or Vitro's raw text would be two or more away and fail.
        val raw = "\uD83D\uDE00\uD83D\uDE00 Upstairs  Gue\u0301st  Bedroom Reading Nook Temperature Next To The Window"
        val text = raw.replace("  ", " ")
        val doubles = listOf(raw.indexOf("  "), raw.lastIndexOf("  "))
        val whole = wholeBreaks(raw, 190).map { b -> b - doubles.count { it < b } }
        val clamp = label(raw, 190) { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        layout()
        val at = checkNotNull(vitroCut(clamp, 1)) { "the setup: Vitro elides the second line" }
        assertTrue("the setup: the emoji, accent and double spaces before the cut at $at", at > doubles[1])
        val haAt = at - 2
        val h = height(clamp, 3)
        fun cut(c: Int) = wraps(measure(4, ha(text, h, whole, lh = clamp.lineHeight, shown = 2, cut = c)))
        assertEquals(emptyList<String>(), cut(haAt))
        for (off in listOf(-2, 2)) assertEquals("HA's cut $off from Vitro's", 1, cut(haAt + off).size)
    }

    private companion object {
        const val SENSOR = "Upstairs Guest Bedroom Reading Nook Temperature Next To The Window"
        const val LIGHT = "Upstairs Guest Bedroom Reading Nook"

        /** One line's glyph height in 14 px Roboto (ascent + descent, 1.17 em), as the record's range height gives it. */
        const val C14 = 1.17 * 14
    }
}
