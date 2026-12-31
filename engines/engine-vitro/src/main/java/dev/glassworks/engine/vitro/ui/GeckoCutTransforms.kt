/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Rect
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.TransformationMethod
import android.text.style.MetricAffectingSpan
import android.view.View

/** Narrow helpers keeping [Cut] and [Directed] private to this file. */
internal object GeckoCutTransforms {
    fun isCut(method: TransformationMethod?): Boolean = method is Cut
    fun isRtlCut(method: TransformationMethod?): Boolean = (method as? Cut)?.rtl != null
    fun cutInner(method: TransformationMethod?): TransformationMethod? = (method as? Cut)?.inner
    fun unwrapCut(method: TransformationMethod?): TransformationMethod? = if (method is Cut) method.inner else method
    fun cutMatches(
        method: TransformationMethod?, keep: Int, inner: TransformationMethod?, rtl: String?, ltr: String?, keepAscent: Int, keepDescent: Int,
    ): Boolean = method is Cut && method.keep == keep && method.inner === inner && method.rtl == rtl && method.ltr == ltr &&
        method.keepAscent == keepAscent && method.keepDescent == keepDescent
    fun cut(
        inner: TransformationMethod?, keep: Int, rtl: String?, ltr: String? = null, keepAscent: Int = 0, keepDescent: Int = 0,
    ): TransformationMethod = Cut(inner, keep, rtl, ltr, keepAscent, keepDescent)
    fun directedMark(method: TransformationMethod?): Char? = (method as? Directed)?.mark
    fun unwrapDirected(method: TransformationMethod?): TransformationMethod? = if (method is Directed) method.inner else method
    fun directed(inner: TransformationMethod?, mark: Char): TransformationMethod = Directed(inner, mark)
}

/** Shows this text through [method], or as it is with null: under the direction mark and the cut, which stay the view's own. */
internal fun GeckoCutText.showThrough(method: TransformationMethod?) {
    if (GeckoCutTransforms.unwrapDirected(GeckoCutTransforms.unwrapCut(transformationMethod)) === method) return
    clearCut()
    transformationMethod = method // The view puts its mark back as TextView sets the text again.
}

/**
 * The text cut after [keep] chars with "…" ([NativeCut.keep]'s answer), over [inner]'s transformation; or, in a menu
 * that reads right to left ([rtl]) or a left-to-right line with right-to-left text ([ltr]), the clusters Gecko keeps
 * from the visual start ([GeckoTextCut.rtlPrefix], [GeckoTextCut.ltrPrefix]). A right-to-left cut keeps the full text's
 * fallback ascent and descent ([keepAscent], [keepDescent]) when it leaves only Latin glyphs (#2292).
 */
private class Cut(
    val inner: TransformationMethod?,
    val keep: Int,
    val rtl: String?,
    val ltr: String? = null,
    val keepAscent: Int = 0,
    val keepDescent: Int = 0,
) : TransformationMethod {
    override fun getTransformation(source: CharSequence?, view: View?): CharSequence? {
        val t = inner?.getTransformation(source, view) ?: source ?: return null
        // No visual cluster fits with a marker. Clip the original line on
        // the left; add RLM only when the text isn't already RTL (letterSpacing widens a redundant U+200F).
        if (keep == GeckoTextCut.CLIP && rtl != null && !t.startsWith('\u200f') &&
            (view == null || directionMark(view, rtl = true, text = t) != null)) {
            return SpannableStringBuilder("\u200f").append(t).apply {
                setSpan(ZeroSpacingRun(), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        if (keep == GeckoTextCut.WHOLE || keep == GeckoTextCut.CLIP || keep >= t.length) return t
        // The "…" is a run of its own, as Gecko's marker is: a metric-affecting span makes Minikin shape it
        // apart, so it isn't kerned against the last kept char ("P…" drew its dots 2-3 px early, past the gate),
        // and clears letter-spacing so the marker takes its own unspaced width as Gecko's MakeEllipsisTextRun does.
        val prefix = when {
            rtl != null -> SpannableStringBuilder("\u200f$rtl").also { wholeSpans(t, it); unspaceBidiMarks(it) }
            ltr != null -> SpannableStringBuilder("\u200e$ltr").also { wholeSpans(t, it); unspaceBidiMarks(it) }
            else -> SpannableStringBuilder(t, 0, keep).also { unspaceBidiMarks(it) }
        }
        if ((rtl != null || ltr != null) && t is Spanned && t.getSpans(0, t.length, ElegantRun::class.java).isNotEmpty()) {
            prefix.applyElegantRuns()
        }
        return prefix.append(GeckoTextCut.ELLIPSIS).apply {
            setSpan(GeckoMarkerRun(), length - 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            // Keep the hidden fallback font's ascent/descent when an RTL cut leaves only Latin glyphs (#2292).
            if (keepAscent > 0 || keepDescent > 0) {
                setSpan(KeepLineMetricsSpan(keepAscent, keepDescent), 0, length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            }
        }
    }

    override fun onFocusChanged(view: View?, sourceText: CharSequence?, focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        inner?.onFocusChanged(view, sourceText, focused, direction, previouslyFocusedRect)
    }

    /** [t]'s spans over all of it (a chart legend's line box), over all of [cut], which keeps letters from its runs. */
    private fun wholeSpans(t: CharSequence, cut: SpannableStringBuilder) {
        if (t !is Spanned) return
        for (s in t.getSpans(0, t.length, Any::class.java)) {
            if (t.getSpanStart(s) == 0 && t.getSpanEnd(s) == t.length) cut.setSpan(s, 0, cut.length, t.getSpanFlags(s))
        }
    }
}

/** The text behind [mark], a zero-width direction mark the paragraph takes, over [inner]'s transformation. */
private class Directed(val inner: TransformationMethod?, val mark: Char) : TransformationMethod {
    override fun getTransformation(source: CharSequence?, view: View?): CharSequence? {
        val t = inner?.getTransformation(source, view) ?: source ?: return null
        // A text without spans stays a String: the cheaper layout, and the one a caller's own mark would get.
        return if (t is Spanned) SpannableStringBuilder(t).insert(0, mark.toString()) else mark + t.toString()
    }

    override fun onFocusChanged(view: View?, sourceText: CharSequence?, focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        inner?.onFocusChanged(view, sourceText, focused, direction, previouslyFocusedRect)
    }
}

/**
 * Clears letter-spacing on its span without changing font metrics, so Minikin neither widens zero-width direction
 * marks (LRM/RLM) nor adds letter-spacing to Gecko's ellipsis marker.
 */
internal open class ZeroSpacingRun : MetricAffectingSpan() {
    override fun updateMeasureState(textPaint: TextPaint) { textPaint.letterSpacing = 0f }
    override fun updateDrawState(textPaint: TextPaint) { textPaint.letterSpacing = 0f }
}

/**
 * Ends a shaping run and clears letter-spacing on a cut text's "…", so it is neither kerned against the last kept
 * glyph nor widened/shifted by letter-spacing, matching Gecko's `MakeEllipsisTextRun` ([GeckoCutText], [GeckoWrapText]).
 */
internal class GeckoMarkerRun : ZeroSpacingRun() {
    /** While [drawCssLayout] draws the prefix, leave the marker's advance and draw its ink separately. */
    private var apart = false
    private var ink: TextPaint? = null

    fun drawPrefix(draw: () -> Unit): TextPaint {
        val copy = ink ?: TextPaint().also { ink = it }
        apart = true
        try {
            draw()
        } finally {
            apart = false
        }
        return copy
    }

    override fun updateDrawState(textPaint: TextPaint) {
        super.updateDrawState(textPaint)
        if (apart) {
            ink?.set(textPaint)
            textPaint.alpha = 0
            textPaint.clearShadowLayer()
        }
    }
}

/** Clears letter-spacing on any LRM/RLM direction marks in [sb] so Minikin keeps them zero-width under letter-spacing. */
internal fun unspaceBidiMarks(sb: SpannableStringBuilder) {
    for (i in 0 until sb.length) {
        val c = sb[i]
        if (c == '\u200e' || c == '\u200f') {
            sb.setSpan(ZeroSpacingRun(), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}
