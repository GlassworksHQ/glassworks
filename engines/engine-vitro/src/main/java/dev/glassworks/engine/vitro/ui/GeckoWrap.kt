/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Paint
import android.graphics.Canvas
import android.graphics.Typeface
import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.AlignmentSpan
import android.widget.TextView
import dev.glassworks.platform.Platform
import kotlin.math.max
import kotlin.math.min

/**
 * How GeckoView wraps a text in a box and cuts what overflows, line by line (MPL-2.0 logic, ported; no code copied),
 * for the HA blocks that wrap and also say `overflow: hidden; text-overflow: ellipsis`: the date card's date
 * (`white-space: pre-line`), Bubble Card's name with `scrolling_effect: false` (`-webkit-line-clamp: 2`), a title that
 * is `nowrap`. Android's StaticLayout does three things there that Gecko doesn't:
 *
 *  - It breaks a word that is wider than the line, mid-word ("Thurs" / "day,"). Gecko breaks a line at a space only. A
 *    word wider than the box stays whole on its line, overflows it, and `text-overflow` cuts it with an "…"
 *    (nsLineBreaker, then TextOverflow.cpp per line): "Thur…" / "Nov…" in a 175 px box at 60 px.
 *  - It aligns an overflowing line like any other. A line wider than its box is start-aligned in CSS, whatever the
 *    block's `text-align` (CSS Text 3, 7.1), and only the lines that fit are centered.
 *  - It ends a clamped text by filling its last line from the text that follows ("Guest Bed…"). Gecko's line clamp lays
 *    the lines out first, and puts the "…" after the last kept line's own text ("Guest…": the next word didn't fit that
 *    line, so it isn't on it).
 *
 * Every width is in app units from [GeckoTextCut.advances], so a line fits or overflows where Gecko says it does.
 * What stays Android's: the glyphs, and where a break may fall (a space only: no hyphens, no CJK break between
 * characters).
 */
internal object GeckoWrap {
    /**
     * [text] with its white space collapsed as CSS does: a run of spaces or tabs is one space, and a newline is a space
     * (or, with [preLine], stays a break, with the spaces around it gone).
     */
    fun collapse(text: CharSequence, preLine: Boolean): String {
        val out = StringBuilder(text.length)
        var pendingSpace = false
        for (c in text) {
            when {
                c == '\n' && preLine -> { out.append('\n'); pendingSpace = false }
                isSpace(c) -> pendingSpace = out.isNotEmpty() && out.last() != '\n'
                else -> { if (pendingSpace) out.append(' '); pendingSpace = false; out.append(c) }
            }
        }
        return out.toString()
    }

    /** One line: the chars [start, end) of the text, with the spaces that wrapped it gone. */
    class Line(val start: Int, val end: Int)

    /**
     * The lines of [text] in a [box] app units wide, as Gecko breaks them: at a space where the next word would pass the
     * box, never inside a word. With [preLine] a "\n" starts a line too (`white-space: pre-line`), except one that ends
     * the text: a forced break at the end of a block starts no line after it ("12\n" is one line, "12\n\n" two);
     * [nowrap] keeps each paragraph on one line (`white-space: nowrap`). Runs of spaces count as one (the collapsing of
     * white space). With [breakWord] (`overflow-wrap: anywhere` / `word-break: break-word`) a word wider than the box goes
     * on a line of its own and breaks inside, after the last character that fits (at least one a line), instead of
     * overflowing for its `text-overflow` to cut. With [breakHyphens] a line may end after a hyphen between two letters
     * too ("All-" / "day"), as Unicode's line breaking lets it.
     */
    fun breakLines(
        text: CharSequence, adv: IntArray, box: Long, preLine: Boolean, nowrap: Boolean, breakWord: Boolean = false, breakHyphens: Boolean = false,
    ): List<Line> {
        val lines = ArrayList<Line>()
        val n = text.length
        var pos = 0
        while (true) {
            var paragraphEnd = pos
            while (paragraphEnd < n && !(preLine && text[paragraphEnd] == '\n')) paragraphEnd++
            wrapParagraph(text, adv, box, pos, paragraphEnd, nowrap, breakWord, breakHyphens && !nowrap, lines)
            if (paragraphEnd >= n) break
            pos = paragraphEnd + 1
            if (pos >= n) break
        }
        return lines
    }

    /**
     * The lines of [text], one paragraph, in a [box] app units wide, broken wherever Unicode's rules let a line end ([lineBreaks]):
     * as [breakLines], for a caller that asks how a fraction of a px changes the lines Android makes.
     */
    fun breakAnywhereAllowed(text: CharSequence, adv: IntArray, box: Long): List<Line> {
        val sums = LongArray(adv.size + 1)
        for (i in adv.indices) sums[i + 1] = sums[i] + adv[i]
        val out = ArrayList<Line>()
        var start = 0
        var end = 0
        var from = 0
        for (to in lineBreaks(text.toString())) {
            // The spaces a line ends in take no room.
            var last = to
            while (last > from && isSpace(text[last - 1])) last--
            if (end > start && sums[last] - sums[start] > box) {
                out += Line(start, end)
                start = from
            }
            end = last
            from = to
        }
        if (end > start) out += Line(start, end)
        return out
    }

    private fun isSpace(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\r'

    /** Whether a line may end after the hyphen at [at], in the word that starts at [from]: between two letters only. */
    private fun hyphenBreak(text: CharSequence, from: Int, at: Int, to: Int): Boolean =
        (text[at] == '-' || text[at] == '\u2010') && at > from && at + 1 < to && text[at - 1].isLetter() && text[at + 1].isLetter()

    private fun wrapParagraph(
        text: CharSequence, adv: IntArray, box: Long, from: Int, to: Int, nowrap: Boolean, breakWord: Boolean, breakHyphens: Boolean, out: MutableList<Line>,
    ) {
        var i = from
        while (i < to && isSpace(text[i])) i++
        if (i >= to) {
            out += Line(from, from)
            return
        }
        var lineStart = i
        var lineEnd = i
        var width = 0L
        while (i < to) {
            var j = i
            while (j < to && !isSpace(text[j])) {
                j++
                if (breakHyphens && hyphenBreak(text, i, j - 1, to)) break
            }
            var word = 0L
            for (k in i until j) word += adv[k]
            if (breakWord && !nowrap && word > box) {
                // The line so far ends before it, and the word fills lines of its own, the last of them open.
                if (!(lineEnd == lineStart && width == 0L)) out += Line(lineStart, lineEnd)
                var k = i
                while (k < j) {
                    var w = 0L
                    var e = k
                    while (e < j && (e == k || w + adv[e] <= box)) w += adv[e++]
                    if (e < j) out += Line(k, e) else { lineStart = k; lineEnd = e; width = w }
                    k = e
                }
            } else if (lineEnd == lineStart && width == 0L) {
                // The first word of a line always goes on it, wider than the box or not.
                lineStart = i
                lineEnd = j
                width = word
            } else {
                // One space between words, as collapsed: the advance of the space that follows the last word. None after a
                // hyphen the line could have ended at.
                val space = if (i > lineEnd) adv[lineEnd].toLong() else 0L
                if (nowrap || width + space + word <= box) {
                    width += space + word
                    lineEnd = j
                } else {
                    out += Line(lineStart, lineEnd)
                    lineStart = i
                    lineEnd = j
                    width = word
                }
            }
            i = j
            while (i < to && isSpace(text[i])) i++
        }
        out += Line(lineStart, lineEnd)
    }

    /**
     * One line as it shows: its [text] (cut, with its "…" where there is one), whether it's start-aligned, and whether
     * the "…" is Gecko's marker, put there by a cut ([cut]). A line whose own text ends in "…" isn't cut by that.
     */
    data class Shown(val text: String, val startAligned: Boolean, val cut: Boolean = false)

    /**
     * The lines of [text] as GeckoView shows them in a [box] device px wide box drawn with [paint] at [density]:
     * wrapped at spaces, each line that overflows cut by its own `text-overflow: ellipsis`, and, with [clamp] lines
     * (`-webkit-line-clamp`), the last of them ending in "…" when more text follows. A clamp of 0 or less is no clamp:
     * CSS takes only a positive count, and drops any other as invalid. A line that fits is centered or not as the
     * block's `text-align` says (the caller's); a cut line, or one still wider than the box, starts at the box's start.
     * In a right-to-left paragraph ([rtl]) that's its right, and what's cut is at its left: an English line loses its first
     * letters there ([GeckoTextCut.rtlPrefix]).
     */
    fun show(source: CharSequence, paint: Paint, box: Float, density: Float, clamp: Int, preLine: Boolean, nowrap: Boolean, breakWord: Boolean = false, breakHyphens: Boolean = false, rtl: Boolean = false): List<Shown> {
        @Suppress("NAME_SHADOWING") val clamp = if (clamp <= 0) Int.MAX_VALUE else clamp
        val text = collapse(source, preLine)
        if (text.isEmpty()) return emptyList()
        val au = GeckoTextCut.appUnitsPerDevPx(density)
        val adv = GeckoTextCut.advances(text, paint, au)
        val boxAu = GeckoTextCut.toAppUnits(box, au)
        val marker = GeckoTextCut.markerWidth(paint, au)
        val lines = breakLines(text, adv, boxAu, preLine, nowrap, breakWord, breakHyphens)
        val shown = ArrayList<Shown>()
        for ((index, line) in lines.withIndex()) {
            if (index >= clamp) break
            val part = text.subSequence(line.start, line.end)
            val partAdv = adv.copyOfRange(line.start, line.end)
            if (rtl) {
                shown += rightToLeft(part, partAdv, boxAu, marker, more = index == clamp - 1 && lines.size > clamp)
                continue
            }
            if (index == clamp - 1 && lines.size > clamp) {
                val keep = GeckoTextCut.keepForClamp(part, partAdv, boxAu, marker)
                shown += Shown(part.substring(0, keep.coerceAtMost(part.length)).trimEnd() + GeckoTextCut.ELLIPSIS, true, cut = true)
                continue
            }
            when (val keep = GeckoTextCut.keep(part, partAdv, boxAu, marker)) {
                GeckoTextCut.WHOLE -> shown += Shown(part.toString(), false)
                GeckoTextCut.CLIP -> shown += Shown(clipped(part, partAdv, boxAu), true)
                else -> shown += Shown(part.substring(0, min(keep, part.length)) + GeckoTextCut.ELLIPSIS, true, cut = true)
            }
        }
        return shown
    }

    /** [show]'s line in a right-to-left paragraph; [more]: text follows that isn't shown. */
    private fun rightToLeft(part: CharSequence, adv: IntArray, box: Long, marker: Int, more: Boolean): Shown {
        val width = adv.sumOf { it.toLong() }
        if (width + (if (more) marker else 0) <= box) return if (more) Shown("$part${GeckoTextCut.ELLIPSIS}", true, cut = true) else Shown(part.toString(), false)
        val kept = GeckoTextCut.visualPrefix(part, adv, box - marker, rtl = true)
        if (kept.isNotEmpty()) return Shown(kept + GeckoTextCut.ELLIPSIS, true, cut = true)
        return Shown(GeckoTextCut.visualPrefix(part, adv, box, rtl = true).ifEmpty { clipped(part, adv, box) }, true)
    }

    /** A line with no room for a character and the "…": Gecko draws it clipped at the box; the chars that end inside it. */
    private fun clipped(part: CharSequence, adv: IntArray, box: Long): String {
        var x = 0L
        var end = 0
        while (end < part.length && x + adv[end] <= box) x += adv[end++]
        return part.substring(0, max(1, end))
    }

    private fun CharSequence.substring(start: Int, end: Int): String = subSequence(start, end).toString()

    /**
     * Whether [text] has Thai, CJK or full-width characters, which Gecko breaks between words and characters with no space
     * in between (its line breaker's dictionary and ideographic rules). [GeckoWrap] breaks at spaces only, so such a text
     * would stay one word and be cut; [GeckoWrapText] leaves a wrapping block's text to Android there, which breaks
     * between those characters as well.
     */
    fun breaksBetweenChars(text: CharSequence): Boolean = text.any { it.code in 0x0E00..0x0EFF || it.code in 0x2E80..0xFAFF || it.code in 0xFF00..0xFFEF }

    /** Where [text]'s line-break opportunities end each run, by Unicode's rules, as Android lays text out ([Platform.lineBreaks]). */
    fun lineBreaks(text: String): List<Int> = Platform.lineBreaks(text)

    /** The whole-text spans of [source] (a line box, a font), to carry over to a text built from its lines. */
    fun wholeSpans(source: CharSequence): List<Any> {
        if (source !is Spanned || source.isEmpty()) return emptyList()
        return source.getSpans(0, source.length, Any::class.java).filter { source.getSpanStart(it) == 0 && source.getSpanEnd(it) == source.length }
    }
}

/**
 * A TextView that shows its text as GeckoView wraps and cuts it ([GeckoWrap]): the lines are broken at spaces, each
 * overflowing line carries its own "…", and the line boxes (the spans the caller set over its whole text) apply to every
 * line. [getText] answers what the layout shows, so TalkBack gets the whole text through [setContentDescription],
 * unless the caller has set a description of its own.
 *
 * Only a text with a width to wrap in changes: with no width offered (wrap_content, unbounded) it shows whole. A text
 * whose lines all start at the box's start lays out on unbounded lines, as [GeckoCutText] does, so Android never wraps
 * again a line Gecko says fits (its advances can add up to a hair more than the box) and draws a line Gecko clips as
 * clipped. A centered line ([centerLines]) can't: TextView centers an unbounded line in its whole width and scrolls the
 * first line into view, which moves every other line; those texts keep Android's bounded lines.
 */
open class GeckoWrapText(context: Context) : TextView(context), PicksLigatures {
    /** Its letters stay apart as GeckoView measures them ([cssNoOptionalLigatures]), picked by [wholeText]. */
    override var ligatureRule: CssLigatureRule? = null

    /** How many lines the block keeps before its clamping "…" (`-webkit-line-clamp`); 0 or less is no clamp, as in CSS. */
    var clampLines: Int = Int.MAX_VALUE
        set(v) { if (field != v) { field = v; relayout() } }

    /** `white-space: pre-line`: a "\n" in the text starts a line. */
    var preLine: Boolean = false
        set(v) { if (field != v) { field = v; relayout() } }

    /** `white-space: nowrap`: the text stays on one line, and is cut there. */
    var nowrap: Boolean = false
        set(v) { if (field != v) { field = v; relayout() } }

    /**
     * `overflow-wrap: anywhere` / `word-break: break-word`: a word wider than the box breaks inside, on lines of its own,
     * instead of being cut with an "…" ([GeckoWrap.breakLines]). Set it when the view is built.
     */
    var breakWord: Boolean = false
        set(v) { if (field != v) { field = v; relayout() } }

    /** A line may also end after a hyphen between two letters ([GeckoWrap.breakLines]). Set it when the view is built. */
    var breakHyphens: Boolean = false

    /**
     * Each line takes the page's direction ([pageRtl]), as HA's text inherits it, never its own first strong letter's,
     * Android's default: it then shows behind [directionMark]'s mark. Set it when the view is built.
     */
    internal var pageParagraph: Boolean = false

    /** A left-to-right paragraph explicitly aligned right, as in an untitled ha-alert on a Hebrew page. */
    internal var alignLtrRight: Boolean = false

    /** A line that fits is centered (`text-align: center`) instead of starting at the box's start. */
    var centerLines: Boolean = false
        set(v) { if (field != v) { field = v; relayout() } }

    /**
     * Turned off (false), the view is a plain TextView: for a text another path draws (a marquee). A measure with no
     * width to wrap in (an unbounded one, a parent asking how wide the text wants to be) leaves the lines as the last
     * bounded measure made them.
     */
    var gecko: Boolean = true
        set(v) { if (field != v) { field = v; relayout() } }

    /** The text the caller set: what [getText] would answer without the wrapping. */
    var wholeText: CharSequence = ""
        private set

    /** Draw offset placing a single centered line on GeckoView's exact center ([GeckoTextCentre], #3003). */
    internal var textOriginPx: Float = 0f
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }

    private val exactCentre = GeckoTextCentre()

    private var setting = false

    /** Whether the fields below still say what the shown lines were made from; [show] makes them again otherwise. */
    private var madeValid = false
    private var madeBox = 0f
    private var madeSize = 0f
    private var madeTypeface: Typeface? = null
    private var madeLetterSpacing = 0f
    private var madeClamp = 0
    private var madePreLine = false
    private var madeNowrap = false
    private var madeBreakWord = false
    private var madeCenter = false
    private var madeWhole: CharSequence? = null

    /** The lines the view shows as its text, and whether they were centered; null while it shows [wholeText] as set. */
    private var shownLines: List<GeckoWrap.Shown>? = null
    private var shownCenter = false

    /** The description the caller set, and the whole text this view describes itself with while its lines show less. */
    private var callerDescription: CharSequence? = null
    private var wrapDescription: CharSequence? = null

    /** The horizontal scrolling the caller asked for, and what this view turned on for its unbounded lines. */
    private var callerScrolling = false
    private var wrapScrolling = false

    init { cssNoOptionalLigatures() }

    private fun relayout() {
        madeValid = false
        requestLayout()
    }

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        if (!setting) {
            wholeText = text ?: ""
            ligatureRule?.pick(text)
            madeValid = false
            shownLines = null
        }
    }

    override fun setContentDescription(contentDescription: CharSequence?) {
        callerDescription = contentDescription
        super.setContentDescription(contentDescription ?: wrapDescription)
    }

    override fun setHorizontallyScrolling(whether: Boolean) {
        callerScrolling = whether
        super.setHorizontallyScrolling(whether || wrapScrolling)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val limit = limit(widthMeasureSpec)
        // A block that wraps and doesn't clamp (the date's) leaves a text Gecko breaks between characters to Android.
        val android = !nowrap && clampLines == Int.MAX_VALUE && GeckoWrap.breaksBetweenChars(wholeText)
        if (gecko && !android && limit != null && wholeText.isNotEmpty()) {
            val box = (limit - compoundPaddingLeft - compoundPaddingRight).toFloat()
            show(box)
        } else if ((!gecko || android) && shownLines != null) {
            restoreWhole()
        }
        // An alert's flex item hugs a short message. Once it wraps, its right edge is the
        // available edge, even when the longest broken line leaves room for part of a word.
        val fill = alignLtrRight && MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.AT_MOST && (shownLines?.size ?: 0) > 1
        val width = if (fill) MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.EXACTLY) else widthMeasureSpec
        super.onMeasure(width, heightMeasureSpec)
    }

    /** The widest the text may lay out: the parent's width when exact or at most, else [getMaxWidth]; null when unbounded. */
    private fun limit(widthMeasureSpec: Int): Int? {
        val size = MeasureSpec.getSize(widthMeasureSpec)
        val most = maxWidth.takeIf { it in 0 until Int.MAX_VALUE }
        return when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.EXACTLY -> size
            MeasureSpec.AT_MOST -> if (most != null) min(size, most) else size
            else -> most
        }
    }

    private fun wrappedLines(box: Float): List<GeckoWrap.Shown> {
        val text = wholeText
        val run = (text as? Spanned)?.getSpans(0, text.length, ElegantRun::class.java)?.firstOrNull()
        val measure = if (run == null) paint else TextPaint().apply {
            set(paint)
            run.updateMeasureState(this)
        }
        val lines = GeckoWrap.show(text, measure, box, resources.displayMetrics.density, clampLines, preLine, nowrap, breakWord, breakHyphens, rtl = pageParagraph && pageRtl(this))
        if (run == null) return lines
        return lines.map { line ->
            if (!line.cut || !GeckoTextCut.hasRtl(line.text)) line else fitMarker(line, measure, box)
        }
    }

    /** A joined Arabic letter may widen when it becomes final. Check the actual prefix and separate
     * marker run so Android cannot wrap the marker onto an extra line after Gecko's clamp. */
    private fun fitMarker(line: GeckoWrap.Shown, measure: TextPaint, box: Float): GeckoWrap.Shown {
        val shown = SpannableStringBuilder(line.text)
        shown.setSpan(GeckoMarkerRun(), shown.length - 1, shown.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (Layout.getDesiredWidth(shown, measure) <= box) return line
        val boundaries = java.text.BreakIterator.getCharacterInstance()
        boundaries.setText(line.text)
        do {
            val end = shown.length - 1
            if (end == 0) break
            var start = boundaries.preceding(end)
            // Removing a word's last remaining letter can expose a space. Trim it as the initial clamp does.
            while (start > 0 && shown[start - 1].isWhitespace()) start = boundaries.preceding(start)
            shown.delete(start, end)
        } while (Layout.getDesiredWidth(shown, measure) > box)
        return line.copy(text = shown.toString())
    }

    private fun show(box: Float) {
        val p = paint
        if (madeValid && box == madeBox && p.textSize == madeSize && p.typeface === madeTypeface &&
            p.letterSpacing == madeLetterSpacing && clampLines == madeClamp && preLine == madePreLine &&
            nowrap == madeNowrap && breakWord == madeBreakWord && centerLines == madeCenter && wholeText === madeWhole) return
        madeValid = true
        madeBox = box
        madeSize = p.textSize
        madeTypeface = p.typeface
        madeLetterSpacing = p.letterSpacing
        madeClamp = clampLines
        madePreLine = preLine
        madeNowrap = nowrap
        madeBreakWord = breakWord
        madeCenter = centerLines
        madeWhole = wholeText
        val lines = wrappedLines(box)
        // The same lines as shown (a new width they still fit the same way): the text, and its layout pass, stay.
        if (lines == shownLines && centerLines == shownCenter) return
        val built = SpannableStringBuilder()
        val starts = ArrayList<Int>(lines.size)
        for ((i, line) in lines.withIndex()) {
            if (i > 0) built.append('\n')
            starts += built.length
            if (pageParagraph || alignLtrRight) directionMark(this, !alignLtrRight && pageRtl(this), line.text)?.let { built.append(it) }
            built.append(line.text)
        }
        var centered = false
        for ((i, line) in lines.withIndex()) {
            val end = if (i + 1 < starts.size) starts[i + 1] else built.length
            val center = centerLines && !line.startAligned
            centered = centered || center
            val alignment = when {
                center -> Layout.Alignment.ALIGN_CENTER
                alignLtrRight -> Layout.Alignment.ALIGN_OPPOSITE
                else -> Layout.Alignment.ALIGN_NORMAL
            }
            built.setSpan(AlignmentSpan.Standard(alignment), starts[i], end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // The caller's line boxes and fonts, over every line.
        for (span in GeckoWrap.wholeSpans(wholeText)) built.setSpan(span, 0, built.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        // A cut line's "…" is a run of its own, as Gecko's marker is, so the letter before it isn't kerned against it.
        for ((i, line) in lines.withIndex()) {
            if (line.cut) {
                val end = if (i + 1 < starts.size) starts[i + 1] - 1 else built.length
                built.setSpan(GeckoMarkerRun(), end - 1, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        scrollLines(!centered && lines.isNotEmpty() && leftToRight(lines))
        setting = true
        try {
            super.setText(built, BufferType.SPANNABLE)
        } finally {
            setting = false
        }
        shownLines = lines
        shownCenter = centerLines
        describe(if (TextUtils.equals(built, wholeText)) null else wholeText.toString())
    }

    /**
     * Whether every line lays out left to right from the box's start: a right-to-left one starts at the box's end, which
     * an unbounded line doesn't have.
     */
    private fun leftToRight(lines: List<GeckoWrap.Shown>): Boolean {
        if (alignLtrRight || layoutDirection != LAYOUT_DIRECTION_LTR) return false
        if (pageParagraph) return !pageRtl(this)
        return lines.none { TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(it.text, 0, it.text.length) }
    }

    private fun scrollLines(on: Boolean) {
        if (on == wrapScrolling) return
        wrapScrolling = on
        super.setHorizontallyScrolling(callerScrolling || on)
    }

    /** Describes the view with [whole] while its lines show less of it, unless the caller described it itself. */
    private fun describe(whole: CharSequence?) {
        wrapDescription = whole
        if (callerDescription == null && !TextUtils.equals(contentDescription, whole)) super.setContentDescription(whole)
    }

    internal val hasExactCentre: Boolean get() = centerLines && shownLines?.singleOrNull()?.startAligned == false

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val l = layout
        textOriginPx = if (hasExactCentre && l != null && l.lineCount == 1) {
            exactCentre.offset(l, l.text, width - compoundPaddingLeft - compoundPaddingRight, paint, resources.displayMetrics.density)
        } else 0f
    }

    override fun onDraw(canvas: Canvas) {
        if (textOriginPx != 0f) {
            val save = canvas.save()
            canvas.translate(textOriginPx, 0f)
            super.onDraw(canvas)
            canvas.restoreToCount(save)
        } else if (paint.letterSpacing == 0f || !drawText(canvas, 0)) {
            super.onDraw(canvas)
        }
    }

    private fun restoreWhole() {
        madeValid = false
        shownLines = null
        scrollLines(false)
        setting = true
        try {
            super.setText(wholeText, BufferType.NORMAL)
        } finally {
            setting = false
        }
        describe(null)
    }
}
