/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.LeadingMarginSpan
import android.text.style.MetricAffectingSpan
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.GeckoWrap
import dev.glassworks.engine.vitro.ui.pageRtl

/**
 * A to-do item's summary or a part of its description: lines that break between words only, as `white-space: normal` breaks
 * them. A word wider than the row stays whole and is clipped at its edge, where Android would break it after any letter
 * ("Tow" / "els"). With [clampLines] the last line kept is the one it was, with "…" after it: Android fills it up from the
 * next. Its bold words, links and line boxes stay. In a right-to-left page, or a script that breaks between characters, the
 * lines are Android's.
 */
internal class TodoText(context: Context) : TextView(context) {
    /** The most lines it shows (`-webkit-line-clamp`). */
    var clampLines = Int.MAX_VALUE
        set(v) { if (field != v) { field = v; again() } }

    /** Something else follows it that isn't shown: its last line ends in "…" even when it's whole. */
    var moreFollows = false
        set(v) { if (field != v) { field = v; again() } }

    /** Whether its last line ends in the "…" of a cut. */
    var isCut = false
        private set

    private var whole: CharSequence = ""
    private var setting = false
    private var madeBox = -1
    private var madeSize = 0f
    private var madeTypeface: Typeface? = null

    private fun again() { madeBox = -1; requestLayout() }

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        if (setting) return
        whole = text ?: ""
        madeBox = -1
    }

    private fun show(text: CharSequence) {
        setting = true
        try { setText(text, BufferType.SPANNABLE) } finally { setting = false }
    }

    /** Changes the spans of the text, shown and whole, without breaking its lines again. */
    fun restyle(edit: (Spannable) -> Unit) {
        val shown = SpannableString(text).also(edit)
        whole = SpannableString(whole).also(edit)
        show(shown)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val box = MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight
        val p = paint
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED || whole.isEmpty() ||
            box == madeBox && p.textSize == madeSize && p.typeface === madeTypeface
        ) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        madeBox = box
        madeSize = p.textSize
        madeTypeface = p.typeface
        val au = GeckoTextCut.appUnitsPerDevPx(resources.displayMetrics.density)
        val indent = (whole as? Spanned)?.getSpans(0, 1, LeadingMarginSpan::class.java)?.sumOf { it.getLeadingMargin(true) } ?: 0
        val room = GeckoTextCut.toAppUnits((box - indent).coerceAtLeast(0).toFloat(), au)
        val own = !pageRtl(this) && !GeckoWrap.breaksBetweenChars(whole)
        val lines = if (own) overflowing(room, au) else null
        show(if (lines == null) whole else SpannableStringBuilder(whole).apply {
            for (i in lines.lastIndex downTo 1) replace(lines[i - 1].end, lines[i].start, "\n")
        })
        // Lines of its own never wrap again, and the view's edge clips what's too wide.
        setHorizontallyScrolling(lines != null)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val last = minOf(clampLines, lineCount) - 1
        isCut = last >= 0 && (lineCount > clampLines || moreFollows)
        if (isCut) {
            val shown = SpannableStringBuilder(text)
            val from = layout.getLineStart(last)
            var end = layout.getLineEnd(last)
            while (end > from && shown[end - 1].isWhitespace()) end--
            val keep = GeckoTextCut.keepForClamp(shown.subSequence(from, end), advances(shown, from, end, au), room, GeckoTextCut.markerWidth(p, au))
            end = from + minOf(keep, end - from)
            while (end > from && shown[end - 1].isWhitespace()) end--
            show(shown.replace(end, shown.length, GeckoTextCut.ELLIPSIS))
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
        val said = if (isCut || lines != null) whole.toString() else null
        if (contentDescription?.toString() != said) contentDescription = said
    }

    /** The lines of [whole] in [room] app units when one of its words is wider than that, else null: Android's are right. */
    private fun overflowing(room: Long, au: Int): List<GeckoWrap.Line>? {
        val adv = advances(whole, 0, whole.length, au)
        val lines = GeckoWrap.breakLines(whole, adv, room, preLine = true, nowrap = false, breakHyphens = true)
        return lines.takeIf { it.any { l -> (l.start until l.end).sumOf { i -> adv[i].toLong() } > room } }
    }

    /** The advances of [text] from [from] to [to], each part in its own font. */
    private fun advances(text: CharSequence, from: Int, to: Int, au: Int): IntArray {
        if (text !is Spanned) return GeckoTextCut.advances(text.subSequence(from, to), paint, au)
        val out = IntArray(to - from)
        var i = from
        while (i < to) {
            val end = text.nextSpanTransition(i, to, MetricAffectingSpan::class.java)
            val font = TextPaint(paint)
            text.getSpans(i, end, MetricAffectingSpan::class.java).forEach { it.updateMeasureState(font) }
            GeckoTextCut.advances(text.subSequence(i, end).toString(), font, au).copyInto(out, i - from)
            i = end
        }
        return out
    }
}
