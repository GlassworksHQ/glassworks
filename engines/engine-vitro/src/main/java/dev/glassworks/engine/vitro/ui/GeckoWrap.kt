package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Paint
import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AlignmentSpan
import android.widget.TextView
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
     * box, never inside a word. With [preLine] a "\n" starts a line too (`white-space: pre-line`); [nowrap] keeps each
     * paragraph on one line (`white-space: nowrap`). Runs of spaces count as one (the collapsing of white space).
     */
    fun breakLines(text: CharSequence, adv: IntArray, box: Long, preLine: Boolean, nowrap: Boolean): List<Line> {
        val lines = ArrayList<Line>()
        val n = text.length
        var pos = 0
        while (true) {
            var paragraphEnd = pos
            while (paragraphEnd < n && !(preLine && text[paragraphEnd] == '\n')) paragraphEnd++
            wrapParagraph(text, adv, box, pos, paragraphEnd, nowrap, lines)
            if (paragraphEnd >= n) break
            pos = paragraphEnd + 1
        }
        return lines
    }

    private fun isSpace(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\r'

    private fun wrapParagraph(text: CharSequence, adv: IntArray, box: Long, from: Int, to: Int, nowrap: Boolean, out: MutableList<Line>) {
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
            while (j < to && !isSpace(text[j])) j++
            var word = 0L
            for (k in i until j) word += adv[k]
            if (lineEnd == lineStart && width == 0L) {
                // The first word of a line always goes on it, wider than the box or not.
                lineStart = i
                lineEnd = j
                width = word
            } else {
                // One space between words, as collapsed: the advance of the space that follows the last word.
                val space = adv[lineEnd].toLong()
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

    /** One line as it shows: its [text] (cut, with its "…" where there is one) and whether it's start-aligned. */
    class Shown(val text: String, val startAligned: Boolean)

    /**
     * The lines of [text] as GeckoView shows them in a [box] device px wide box drawn with [paint] at [density]:
     * wrapped at spaces, each line that overflows cut by its own `text-overflow: ellipsis`, and, with [clamp] lines
     * (`-webkit-line-clamp`), the last of them ending in "…" when more text follows. A line that fits is centered or
     * not as the block's `text-align` says (the caller's); a cut line, or one still wider than the box, starts at the
     * box's start.
     */
    fun show(source: CharSequence, paint: Paint, box: Float, density: Float, clamp: Int, preLine: Boolean, nowrap: Boolean): List<Shown> {
        val text = collapse(source, preLine)
        if (text.isEmpty()) return emptyList()
        val au = GeckoTextCut.appUnitsPerDevPx(density)
        val adv = GeckoTextCut.advances(text, paint, au)
        val boxAu = GeckoTextCut.toAppUnits(box, au)
        val marker = GeckoTextCut.markerWidth(paint, au)
        val lines = breakLines(text, adv, boxAu, preLine, nowrap)
        val shown = ArrayList<Shown>()
        for ((index, line) in lines.withIndex()) {
            if (index >= clamp) break
            val part = text.subSequence(line.start, line.end)
            val partAdv = adv.copyOfRange(line.start, line.end)
            if (index == clamp - 1 && lines.size > clamp) {
                val keep = GeckoTextCut.keepForClamp(part, partAdv, boxAu, marker)
                shown += Shown(part.substring(0, keep.coerceAtMost(part.length)).trimEnd() + GeckoTextCut.ELLIPSIS, true)
                continue
            }
            when (val keep = GeckoTextCut.keep(part, partAdv, boxAu, marker)) {
                GeckoTextCut.WHOLE -> shown += Shown(part.toString(), false)
                GeckoTextCut.CLIP -> shown += Shown(clipped(part, partAdv, boxAu), true)
                else -> shown += Shown(part.substring(0, min(keep, part.length)) + GeckoTextCut.ELLIPSIS, true)
            }
        }
        return shown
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

    /** The whole-text spans of [source] (a line box, a font), to carry over to a text built from its lines. */
    fun wholeSpans(source: CharSequence): List<Any> {
        if (source !is Spanned || source.isEmpty()) return emptyList()
        return source.getSpans(0, source.length, Any::class.java).filter { source.getSpanStart(it) == 0 && source.getSpanEnd(it) == source.length }
    }
}

/**
 * A TextView that shows its text as GeckoView wraps and cuts it ([GeckoWrap]): the lines are broken at spaces, each
 * overflowing line carries its own "…", and the line boxes (the spans the caller set over its whole text) apply to every
 * line. [getText] answers what the layout shows, so TalkBack gets the whole text through [setContentDescription].
 *
 * Only a text with a width to wrap in changes: with no width offered (wrap_content, unbounded) it shows whole.
 */
open class GeckoWrapText(context: Context) : TextView(context) {
    /** How many lines the block keeps before its clamping "…" (`-webkit-line-clamp`); no clamp by default. */
    var clampLines: Int = Int.MAX_VALUE
        set(v) { if (field != v) { field = v; relayout() } }

    /** `white-space: pre-line`: a "\n" in the text starts a line. */
    var preLine: Boolean = false
        set(v) { if (field != v) { field = v; relayout() } }

    /** `white-space: nowrap`: the text stays on one line, and is cut there. */
    var nowrap: Boolean = false
        set(v) { if (field != v) { field = v; relayout() } }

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

    private var setting = false
    private var shownKey: String? = null

    private fun relayout() {
        shownKey = null
        requestLayout()
    }

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        if (!setting) {
            wholeText = text ?: ""
            shownKey = null
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val limit = limit(widthMeasureSpec)
        // A block that wraps and doesn't clamp (the date's) leaves a text Gecko breaks between characters to Android.
        val android = !nowrap && clampLines == Int.MAX_VALUE && GeckoWrap.breaksBetweenChars(wholeText)
        if (gecko && !android && limit != null && wholeText.isNotEmpty()) {
            val box = (limit - compoundPaddingLeft - compoundPaddingRight).toFloat()
            show(box)
        } else if ((!gecko || android) && shownKey != null) {
            restoreWhole()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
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

    private fun show(box: Float) {
        val key = "$box|${paint.textSize}|${paint.typeface}|${paint.letterSpacing}|$clampLines|$preLine|$nowrap|$centerLines|${System.identityHashCode(wholeText)}"
        if (key == shownKey) return
        shownKey = key
        val lines = GeckoWrap.show(wholeText.toString(), paint, box, resources.displayMetrics.density, clampLines, preLine, nowrap)
        val built = SpannableStringBuilder()
        val starts = ArrayList<Int>()
        for ((i, line) in lines.withIndex()) {
            if (i > 0) built.append('\n')
            starts += built.length
            built.append(line.text)
        }
        for ((i, line) in lines.withIndex()) {
            val end = if (i + 1 < starts.size) starts[i + 1] else built.length
            val alignment = if (centerLines && !line.startAligned) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL
            built.setSpan(AlignmentSpan.Standard(alignment), starts[i], end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // The caller's line boxes and fonts, over every line.
        for (span in GeckoWrap.wholeSpans(wholeText)) built.setSpan(span, 0, built.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        // A cut line's "…" is a run of its own, as Gecko's marker is, so the letter before it isn't kerned against it.
        for ((i, line) in lines.withIndex()) {
            if (line.startAligned && line.text.endsWith(GeckoTextCut.ELLIPSIS)) {
                val end = starts[i] + line.text.length
                built.setSpan(GeckoMarkerRun(), end - 1, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        setting = true
        try {
            super.setText(built, BufferType.SPANNABLE)
        } finally {
            setting = false
        }
        contentDescription = if (built.toString() == wholeText.toString()) null else wholeText.toString()
    }

    private fun restoreWhole() {
        shownKey = null
        setting = true
        try {
            super.setText(wholeText, BufferType.NORMAL)
        } finally {
            setting = false
        }
        contentDescription = null
    }
}
