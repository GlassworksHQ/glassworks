/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextUtils
import android.graphics.Typeface
import android.text.method.TransformationMethod
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.GeckoUnderlineText
import dev.glassworks.engine.vitro.ui.directionMark
import dev.glassworks.engine.vitro.ui.hebrewLine
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.ceil

/**
 * Minikin scans printable ASCII for '@' and breaks before dots. A leading LTR mark lets break-word
 * use the last fitting letter instead (#5032). Only the layout gets it, never the source or TalkBack.
 */
internal class MdMail {
    companion object : TransformationMethod {
        fun starts(text: Spanned) = text.getSpans(0, text.length, MdMail::class.java).map(text::getSpanStart).sortedDescending()

        fun display(text: CharSequence): CharSequence {
            if (text !is Spanned) return text
            val starts = starts(text)
            if (starts.isEmpty()) return text
            return SpannableStringBuilder(text).apply { for (at in starts) insert(at, "\u200E") }
        }

        override fun getTransformation(text: CharSequence?, view: View?): CharSequence? = text?.let(::display)
        override fun onFocusChanged(view: View?, sourceText: CharSequence?, focused: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) = Unit
    }
}

/**
 * HA Markdown inherits the page direction even when a paragraph starts in another script.
 * Android picks a fresh direction after each hard break. Set it before wrapping or cutting,
 * so an Arabic name on an English dashboard still has its °C on the right (#3188).
 */
internal fun TextView.markdownParagraphs(text: SpannableStringBuilder, runs: List<CssLineBoxSpan.Run>, align: String, rtl: Boolean = pageRtl(this)) {
    val endAligned = align == "end" || align == (if (rtl) "left" else "right")
    gravity = when {
        align == "center" -> Gravity.CENTER_HORIZONTAL
        endAligned -> Gravity.END
        else -> Gravity.START
    }
    textAlignment = when {
        align == "center" -> View.TEXT_ALIGNMENT_CENTER
        endAligned -> View.TEXT_ALIGNMENT_TEXT_END
        else -> View.TEXT_ALIGNMENT_TEXT_START
    }

    // Android moves the spans when a mark is inserted. CSS line boxes keep their own offsets,
    // including those shared with images that may learn their natural size after layout.
    fun shiftRuns(at: Int) {
        for (run in runs) {
            if (run.start >= at) run.start++
            if (run.end > at) run.end++
        }
    }
    var start = 0
    while (start < text.length) {
        val end = TextUtils.indexOf(text, '\n', start).let { if (it < 0) text.length else it }
        val mark = if (end > start) directionMark(this, rtl, text, start, end) else null
        if (mark != null) {
            if (contentDescription == null) contentDescription = text.toString()
            text.insert(start, mark.toString())
            shiftRuns(start)
        }
        start = end + if (mark == null) 1 else 2
    }
    if ('@' in text) {
        val addresses = MdMail.starts(text)
        if (addresses.isNotEmpty()) {
            if (contentDescription == null) contentDescription = text.toString()
            for (at in addresses) shiftRuns(at)
            if (this is MdWrapText) transformationMethod = MdMail
        }
    }
}

/**
 * On normal lines, including an alert's title and body, GeckoView counts Noto Sans Hebrew's taller box.
 * Give just those characters their box so a Latin line in the same paragraph keeps its own height.
 */
internal fun MutableList<CssLineBoxSpan.Run>.addHebrewBoxes(source: String, text: CharSequence, start: Int, sizePx: Float) {
    val (above, below) = hebrewLine(source, sizePx) ?: return
    // Whitespace has collapsed and case conversion may have changed offsets. Use the rendered range.
    var at = start
    while (at < text.length) {
        if (text[at] !in '\u0590'..'\u05FF') {
            at++
            continue
        }
        val from = at
        while (at < text.length && text[at] in '\u0590'..'\u05FF') at++
        add(CssLineBoxSpan.Run(from, at, above.toFloat(), below.toFloat()))
    }
}

/** Hang the outside marker in the list's inline-start padding, beyond its item's text box. */
internal fun FrameLayout.addMarkdownMarker(marker: View, width: Int, height: Int, rtl: Boolean = pageRtl(this)) {
    val side = if (rtl) Gravity.RIGHT else Gravity.LEFT
    addView(marker, FrameLayout.LayoutParams(width, height, side).apply {
        if (rtl) rightMargin = -width else leftMargin = -width
    })
}

/**
 * A Markdown block's inline text when the block doesn't wrap or stops after some lines, as GeckoView draws it:
 *
 * - **[noWrap]** (`white-space: nowrap` or `pre`): lines break only where the text does (`<br>`, a `pre` newline). A
 *   line wider than the box runs past it: the view is as wide as that line, so whatever clips it cuts it there (the
 *   block's own [MdBox] with `overflow: hidden`, else the card's edge). Only text with no box of its own around it
 *   (the root's) [clips] itself at its box.
 * - **[ellipsis]** (`text-overflow: ellipsis` on a box with `overflow: hidden`): each line that doesn't fit ends in
 *   "…", every line on its own, cut where Android's own END ellipsis cuts it (a character or two off Gecko's). Where
 *   no character fits before it, Gecko drops the marker and the line is only clipped.
 * - **[clampLines]** (`display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: N`): the text breaks
 *   into lines as usual, and when there are more than N, the Nth line's content is followed by "…" and the rest is
 *   left out. Where the line and its "…" don't fit, Android's END ellipsis cuts the line to make room, as Gecko
 *   removes characters before its marker. The block is N lines tall.
 *
 * Only blocks with one of these use this view, so plain Markdown text keeps its own, cheaper path. While the text fits,
 * the view shows it whole. Otherwise its layout shows the cut ([Shown], a transformation like [GeckoCutText]'s), and
 * [getText] keeps the whole text, for TalkBack and for an in-place update, which sets a new whole text and is cut
 * again at once ([recut]).
 *
 * Two edge cases are drawn more simply than the browser: a centered block with a line past the box centers its other
 * lines on that line rather than on the box, and a clamped block that doesn't clip leaves out the lines after the
 * clamp, which the browser would draw over what follows.
 */
internal class MdLineText(
    context: Context,
    private val noWrap: Boolean,
    private val ellipsis: Boolean,
    private val clampLines: Int,
    private val clips: Boolean,
) : GeckoUnderlineText(context) {
    override val cutsItself: Boolean get() = clips

    /** The text the caller set, and whether this view is changing how it shows it (which sets the text again). */
    private var whole: CharSequence = ""
    private var setting = false

    /** What the shown text was made from: the whole text, the box (px) and the paint. */
    private var madeFor: CharSequence? = null
    private var madeBox = -1
    private var madeSize = 0f
    private var madeTypeface: Typeface? = null
    private var madeSpacing = 0f
    private var madeFeatures: String? = null

    /** The widest line of the shown text in px, when it doesn't fit the box (a `nowrap` line); else 0. */
    private var widest = 0

    /** Whether the view shows a cut of [whole] rather than [whole] itself. */
    private var cutShown = false

    /** Shows [shown] for a text equal to [source] (the view's own, whole), and any other text as it is. */
    private class Shown(private val source: String, private val shown: CharSequence) : TransformationMethod {
        override fun getTransformation(text: CharSequence?, view: View?): CharSequence? =
            if (text != null && TextUtils.equals(text, source)) shown else text

        override fun onFocusChanged(view: View?, sourceText: CharSequence?, focused: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) = Unit
    }

    init {
        if (clampLines > 0) {
            maxLines = clampLines
            ellipsize = TextUtils.TruncateAt.END
        }
    }

    /** The specs of the last measure, and of the measure the last layout pass used ([recut] measures there again). */
    private var measuredWidthSpec = 0
    private var measuredHeightSpec = 0
    private var lastWidthSpec = 0
    private var lastHeightSpec = 0

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        if (setting) return
        // Equal text is cut again too: an inline image that loaded sets the same text again (MarkdownRenderer) because
        // its span is wider now, and the old cut, made for the narrower span, would break the line in two.
        whole = text ?: ""
        madeFor = null
        widest = 0
        recut()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        lastWidthSpec = measuredWidthSpec
        lastHeightSpec = measuredHeightSpec
        super.onLayout(changed, left, top, right, bottom)
    }

    /**
     * Cuts a new text (an in-place update) at once. TextView skips the measure when a view as wide as its parent keeps
     * its height (a clamped block always does), and would draw the new text with Android's own clamp, its last line
     * filled to the box. So the view measures and lays itself out again at its last specs, and asks its parents for a
     * pass only when its size changes, as [GeckoCutText] does.
     */
    private fun recut() {
        if (isLayoutRequested || !isLaidOut) return
        val w = width
        val h = height
        forceLayout()
        measure(lastWidthSpec, lastHeightSpec)
        if (measuredWidth != w || measuredHeight != h) {
            requestLayout()
            return
        }
        layout(left, top, right, bottom)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measuredWidthSpec = widthMeasureSpec
        measuredHeightSpec = heightMeasureSpec
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            // A min- or max-content measure (a table column): the whole text, as its widths are the text's own.
            showWhole()
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val size = MeasureSpec.getSize(widthMeasureSpec)
        val box = size - compoundPaddingLeft - compoundPaddingRight
        fit(box)
        if (widest > box) {
            // The text is laid out as wide as its widest line, so Android never breaks it. Text that clips itself keeps
            // the view to its box, which cuts the line there; otherwise the view spills past it, to whatever clips it.
            super.onMeasure(MeasureSpec.makeMeasureSpec(widest + compoundPaddingLeft + compoundPaddingRight, MeasureSpec.EXACTLY), heightMeasureSpec)
            if (clips) setMeasuredDimension(size, measuredHeight)
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    /** Shows [whole] cut for a box [box] px wide, unless that's already what it shows. */
    private fun fit(box: Int) {
        val p = paint
        if (madeFor === whole && madeBox == box && madeSize == p.textSize && madeTypeface === p.typeface &&
            madeSpacing == p.letterSpacing && madeFeatures == p.fontFeatureSettings
        ) {
            return
        }
        val display = MdMail.display(whole)
        val cut = if (box > 0 && display.isNotEmpty()) cut(display, box) else null
        if (cut != null || display !== whole) {
            show(Shown(whole.toString(), cut ?: display))
            cutShown = true
        } else {
            showWhole()
        }
        widest = if (noWrap) widestLine(cut ?: whole, box) else 0
        madeFor = whole
        madeBox = box
        madeSize = p.textSize
        madeTypeface = p.typeface
        madeSpacing = p.letterSpacing
        madeFeatures = p.fontFeatureSettings
    }

    /** [text] cut for a box [box] px wide, or null when it shows whole. */
    private fun cut(text: CharSequence, box: Int): CharSequence? {
        var out: SpannableStringBuilder? = null
        var clampedEnd = -1
        val end = if (clampLines > 0) clampEnd(text, box) else -1
        if (end >= 0) {
            val sb = SpannableStringBuilder(text)
            sb.delete(end, sb.length)
            // Gecko puts its marker after the line's last glyph: the spaces and break that ended the line go.
            var e = sb.length
            while (e > 0 && (sb[e - 1] == ' ' || sb[e - 1] == '\n')) e--
            sb.delete(e, sb.length)
            sb.append(ELLIPSIS)
            clampedEnd = sb.length
            out = sb
        }
        if (noWrap && (ellipsis || clampedEnd >= 0)) {
            val sb = out ?: SpannableStringBuilder(text)
            // Last line first, so a cut doesn't move the lines before it.
            var lineEnd = sb.length
            var changed = false
            while (lineEnd >= 0) {
                val lineStart = TextUtils.lastIndexOf(sb, '\n', lineEnd - 1) + 1
                // Without text-overflow, only the clamped line's "…" makes room for itself.
                if ((ellipsis || lineEnd == clampedEnd) && ellipsizeLine(sb, lineStart, lineEnd, box)) changed = true
                lineEnd = lineStart - 1
            }
            if (changed || out != null) out = sb
        }
        return out
    }

    /**
     * Where the text of [clampLines] lines ends, laid out as this view lays it out in a box [box] px wide, or -1 when
     * it has no more lines than that. A `nowrap` text breaks only at its own newlines.
     */
    private fun clampEnd(text: CharSequence, box: Int): Int {
        if (noWrap) {
            var at = -1
            repeat(clampLines) {
                at = TextUtils.indexOf(text, '\n', at + 1)
                if (at < 0) return -1
            }
            return at
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, box)
            .setBreakStrategy(breakStrategy)
            .setHyphenationFrequency(hyphenationFrequency)
            .setIncludePad(includeFontPadding)
            .setLineSpacing(lineSpacingExtra, lineSpacingMultiplier)
            .build()
        return if (layout.lineCount > clampLines) layout.getLineEnd(clampLines - 1) else -1
    }

    /** Ends [sb]'s line [start] to [end] in "…" where it is wider than [box]. True when it cut. */
    private fun ellipsizeLine(sb: SpannableStringBuilder, start: Int, end: Int, box: Int): Boolean {
        if (end <= start || Layout.getDesiredWidth(sb, start, end, paint) <= box) return false
        var cutStart = -1
        var cutEnd = -1
        TextUtils.ellipsize(sb.subSequence(start, end), paint, box.toFloat(), TextUtils.TruncateAt.END, false) { s, e ->
            cutStart = s
            cutEnd = e
        }
        // Not one character before the "…": Gecko drops the marker, and the line is only clipped.
        if (cutStart <= 0 || cutEnd <= cutStart || (0 until cutStart).all { sb[start + it].isBidiControl() }) return false
        sb.replace(start + cutStart, start + cutEnd, ELLIPSIS)
        // The line boxes' inline runs count characters: those after the cut move back with the text.
        for (span in sb.getSpans(0, sb.length, CssLineBoxSpan::class.java)) {
            val flags = sb.getSpanFlags(span)
            val at = sb.getSpanStart(span)
            val to = sb.getSpanEnd(span)
            sb.removeSpan(span)
            sb.setSpan(span.cut(start + cutStart, cutEnd - cutStart), at, to, flags)
        }
        return true
    }

    /** The widest line of [text] in whole px (one over, so Android never breaks it), or 0 when every line fits [box]. */
    private fun widestLine(text: CharSequence, box: Int): Int {
        var w = 0f
        var start = 0
        while (start <= text.length) {
            val nl = TextUtils.indexOf(text, '\n', start).let { if (it < 0) text.length else it }
            if (nl > start) w = maxOf(w, Layout.getDesiredWidth(text, start, nl, paint))
            start = nl + 1
        }
        // A line within a px of the box could still break on rounding: it gets the px too.
        return if (w > box - 1) ceil(w).toInt() + 1 else 0
    }

    private fun showWhole() {
        if (!cutShown) return
        cutShown = false
        // The next measure with a width cuts it again.
        madeFor = null
        show(null)
    }

    /** Lays the text out through [method] (TextView sets its text again for it, which isn't a new text). */
    private fun show(method: TransformationMethod?) {
        setting = true
        try {
            transformationMethod = method
        } finally {
            setting = false
        }
    }

    private companion object {
        const val ELLIPSIS = "…"
    }
}
