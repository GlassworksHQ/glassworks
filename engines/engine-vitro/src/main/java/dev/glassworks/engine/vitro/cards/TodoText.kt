/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.Typeface
import android.text.Layout
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.method.TransformationMethod
import android.text.style.LeadingMarginSpan
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import android.view.View
import dev.glassworks.engine.vitro.ui.CssWrapText
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.GeckoUnderline
import dev.glassworks.engine.vitro.ui.GeckoWrap
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.TextCast
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.rtlByHand
import kotlin.math.abs

/**
 * A to-do item's summary or a part of its description: lines that break between words only, as `white-space: normal` breaks
 * them. A word wider than the row stays whole and is clipped at its edge, where Android would break it after any letter
 * ("Tow" / "els"). With [clampLines] the last line kept is the one it was, with "…" after it: Android fills it up from the
 * next. Its bold words, links and line boxes stay. [getText] keeps the whole text; the lines are how it's shown
 * (a transformation, as [MdLineText]'s). In a right-to-left page, or a script that breaks between characters, they're
 * Android's.
 */
internal class TodoText(context: Context) : CssWrapText(context) {
    /** An alert lets Android break words except where the text has only its fractional minimum width. */
    enum class Wrap { WORDS, ALERT, ALERT_MINIMUM }
    var wrap = Wrap.WORDS
        set(value) {
            if (field == value) return
            field = value
            // The margin can change without changing the rounded width of the view.
            madeBox = -1
            forceLayout()
        }

    /** The most lines it shows (`-webkit-line-clamp`). */
    var clampLines = Int.MAX_VALUE
        set(v) { if (field != v) { field = v; again() } }

    /** Something else follows it that isn't shown: its last line ends in "…" even when it's whole. */
    var moreFollows = false
        set(v) { if (field != v) { field = v; again() } }

    /** Whether its last line ends in the "…" of a cut. */
    var isCut = false
        private set

    /**
     * The width GeckoView gives it, device px, where its layout knows that to a fraction of a px: its lines break there, not at the
     * view's whole px. A date 47.9 px wide wraps in a box of 47.6, which a view of 48 px doesn't show (#4293).
     */
    var exactBox: Float? = null
        set(v) { if (field != v) { field = v; madeBox = -1; forceLayout() } }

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
        if (!hasInlineImages) MdCheckboxSpan.describe(whole)?.let { contentDescription = it }
    }

    /** The lines it shows in place of [whole], or null for that itself. */
    private var shown: CharSequence? = null

    private class Lines(private val whole: String, private val lines: CharSequence) : TransformationMethod {
        override fun getTransformation(text: CharSequence?, view: View?): CharSequence? = PageParagraph.getTransformation(if (TextUtils.equals(text, whole)) lines else text, view)

        override fun onFocusChanged(view: View?, sourceText: CharSequence?, focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) = Unit
    }

    private fun show(lines: CharSequence?) {
        val page = if (rtlByHand(this)) PageParagraph else null
        if (lines == null && shown == null && transformationMethod === page) return
        shown = lines
        setting = true
        try { transformationMethod = lines?.let { Lines(whole.toString(), it) } ?: page } finally { setting = false }
    }

    /** Its links' lines are crisp pixels that stop short of a "p" or an "@", as every other link's ([GeckoUnderline]). */
    override fun onDraw(canvas: Canvas) {
        if (cast?.shapes == true) GeckoUnderline.draw(this, canvas, shadows = true)
        super.onDraw(canvas)
        if (!TextCast.sharpPass) GeckoUnderline.draw(this, canvas)
    }

    /** Changes the spans of the text, shown and whole, without breaking its lines again. */
    fun restyle(edit: (Spannable) -> Unit) {
        whole = SpannableString(whole).also(edit)
        setting = true
        // Not as a Spannable: Android then lays it out for editing (DynamicLayout), which breaks on lines shorter than the text.
        try { setText(whole, BufferType.NORMAL) } finally { setting = false }
        show(shown?.let { SpannableString(it).also(edit) })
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
        val viewRoom = GeckoTextCut.toAppUnits((box - indent).coerceAtLeast(0).toFloat(), au)
        val room = exactBox?.takeIf { abs(it - box) < MOST_ROUNDED_AWAY }?.let { GeckoTextCut.toAppUnits((it - indent).coerceAtLeast(0f), au) } ?: viewRoom
        val own = !pageRtl(this) && !GeckoWrap.breaksBetweenChars(whole)
        val broken = if (!own) null else when (wrap) {
            Wrap.WORDS -> overflowing(room, au)
            Wrap.ALERT -> null
            Wrap.ALERT_MINIMUM -> alertLines(room, au)
        }
        val words = broken ?: if (wrap == Wrap.WORDS) otherLines(room, viewRoom, box - indent, au) else null
        // Lines of its own never wrap again, and the view's edge clips what's too wide.
        val lines = words?.let {
            SpannableStringBuilder(whole).apply { for (i in it.lastIndex downTo 1) replace(it[i - 1].end, it[i].start, "\n") }
        }
        if (wrap != Wrap.WORDS) {
            show(lines)
            setHorizontallyScrolling(lines != null && own)
            return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
        val laid = laidOut(lines ?: whole, if (lines == null || !own) box else WIDE)
        isCut = laid.lineCount > clampLines || moreFollows
        show(if (isCut) cut(lines ?: whole, laid, room, au) else lines)
        setHorizontallyScrolling(lines != null && own)
        // TalkBack reads what's shown, from its own transformation (and announces checkbox state when present).
        if (!hasInlineImages) {
            val said = MdCheckboxSpan.describe(whole) ?: if (shown != null) whole.toString() else null
            if (contentDescription?.toString() != said) contentDescription = said
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun laidOut(text: CharSequence, width: Int): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(0))
            .setBreakStrategy(breakStrategy).setHyphenationFrequency(hyphenationFrequency).setIncludePad(includeFontPadding).build()

    /** [text] up to the last line it keeps of [laid], and "…", which takes letters away only where the line has no room for it. */
    private fun cut(text: CharSequence, laid: StaticLayout, room: Long, au: Int): CharSequence {
        val last = minOf(clampLines, laid.lineCount) - 1
        val from = laid.getLineStart(last)
        var end = laid.getLineEnd(last)
        while (end > from && text[end - 1].isWhitespace()) end--
        val keep = GeckoTextCut.keepForClamp(text.subSequence(from, end), advances(text, from, end, au), room, GeckoTextCut.markerWidth(paint, au))
        end = from + minOf(keep, end - from)
        while (end > from && text[end - 1].isWhitespace()) end--
        return SpannableStringBuilder(text).apply { replace(end, length, GeckoTextCut.ELLIPSIS) }
    }

    /**
     * ha-alert's `.main-content` can break anywhere. At its minimum width the widest glyph gets exactly
     * its advance, even though [HaAlert] must give the view a whole number of pixels. At 1× "w" needs
     * 9.02 px. "Fi" would fit in the view's 10 px and a 9 px layout puts the space after "w" on a line
     * of its own (#5032). Leave wider lines to Android as before.
     */
    private fun alertLines(room: Long, au: Int): List<GeckoWrap.Line>? {
        val adv = advances(whole, 0, whole.length, au)
        val widest = adv.maxOrNull()?.toLong() ?: return null
        if (room < widest) return null
        return GeckoWrap.breakLines(whole, adv, widest, preLine = true, nowrap = false, breakWord = true)
    }

    /** The lines of [whole] in [room] app units when one of its words is wider than that, else null: Android's are right. */
    private fun overflowing(room: Long, au: Int): List<GeckoWrap.Line>? {
        val adv = advances(whole, 0, whole.length, au)
        val lines = GeckoWrap.breakLines(whole, adv, room, preLine = true, nowrap = false, breakHyphens = true)
        return lines.takeIf { it.any { l -> (l.start until l.end).sumOf { i -> adv[i].toLong() } > room } }
    }

    /**
     * The lines of [whole] in its exact [room], where Android's in the view ([viewRoom], [viewPx]) can be others: a line ends elsewhere for
     * the fraction of a px between the two, or fits as Gecko adds its letters up and not as Android does. Else null: Android's are
     * right. Right to left, or in a script Android breaks, only lines it won't break again in the view.
     */
    private fun otherLines(room: Long, viewRoom: Long, viewPx: Int, au: Int): List<GeckoWrap.Line>? {
        if (exactBox == null || whole.any { it == '\n' }) return null
        val adv = advances(whole, 0, whole.length, au)
        val lines = GeckoWrap.breakAnywhereAllowed(whole, adv, room)
        val wide = lines.any { Layout.getDesiredWidth(whole, it.start, it.end, paint) > viewPx }
        if (wide) return lines.takeUnless { pageRtl(this) || GeckoWrap.breaksBetweenChars(whole) }
        val inView = if (room == viewRoom) lines else GeckoWrap.breakAnywhereAllowed(whole, adv, viewRoom)
        return lines.takeIf { lines.map { it.start } != inView.map { it.start } }
    }

    /** The advances of [text] from [from] to [to], each part in its own font. */
    private fun advances(text: CharSequence, from: Int, to: Int, au: Int): IntArray {
        if (text !is Spanned) return GeckoTextCut.advances(text.subSequence(from, to), paint, au)
        val out = IntArray(to - from)
        var i = from
        while (i < to) {
            val end = text.nextSpanTransition(i, to, MetricAffectingSpan::class.java)
            val repl = text.getSpans(i, end, ReplacementSpan::class.java).firstOrNull()
            if (repl != null) {
                out[i - from] = GeckoTextCut.toAppUnits(repl.getSize(paint, text, i, end, null).toFloat(), au).toInt()
            } else {
                val font = TextPaint(paint)
                text.getSpans(i, end, MetricAffectingSpan::class.java).forEach { it.updateMeasureState(font) }
                GeckoTextCut.advances(text.subSequence(i, end).toString(), font, au).copyInto(out, i - from)
            }
            i = end
        }
        return out
    }

    private companion object {
        /** Wider than any line. */
        const val WIDE = 1 shl 20

        /** What whole-px paddings can leave out of a row's width, px: a box further off isn't this view's. */
        const val MOST_ROUNDED_AWAY = 4f
    }
}
