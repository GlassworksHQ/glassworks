/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Paint
import android.text.Layout
import android.text.Spanned
import android.text.TextPaint
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import android.text.style.ScaleXSpan
import android.widget.TextView

/**
 * Whether [l]'s first line is taller than [view]'s own font makes it: Android's fallback line spacing sized it to a
 * fallback face's ascent or descent, a Hebrew name's Noto Sans Hebrew (about 1.4 em against Roboto's 1.17). GeckoView
 * keeps a line box on the first available font's metrics, whatever face draws its glyphs (#3072). Font padding,
 * a line height span or a taller inline box can also grow the line. Those have their own alignment (#3102).
 * [GeckoCutText.lineBoxShiftPx] calls this only for a single line when its layout changes.
 */
internal fun fallbackGrew(l: Layout, view: TextView): Boolean {
    if (view.includeFontPadding) return false
    val own = view.paint.fontMetricsInt
    if (l.getLineAscent(0) >= own.ascent && l.getLineDescent(0) <= own.descent) return false
    val t = l.text as? Spanned ?: return true
    val end = l.getLineEnd(0)
    if (t.getSpans(0, end, LineHeightSpan::class.java).isNotEmpty()) return false
    return !t.hasTallerRun(0, end, view.paint, own)
}

/** Compare only this line's runs with the primary face, including overlapping sizes and baseline shifts. */
internal fun Spanned.hasTallerRun(start: Int, end: Int, base: TextPaint, own: Paint.FontMetricsInt): Boolean {
    var at = start
    while (at < end) {
        val next = nextSpanTransition(at, end, MetricAffectingSpan::class.java)
        if (tallerRun(at, next, base, own)) return true
        at = next
    }
    return false
}

/**
 * Measure overlapping spans together as Android does. A smaller unit or an image within the font's bounds
 * leaves the baseline correction in place (#3132). A [ReplacementSpan] supplies its own box in getSize.
 */
private fun Spanned.tallerRun(start: Int, end: Int, base: TextPaint, own: Paint.FontMetricsInt): Boolean {
    val spans = getSpans(start, end, MetricAffectingSpan::class.java)
    if (spans.none { it.sizesLine() }) return false
    val paint = TextPaint().apply { set(base) }
    var replacement: ReplacementSpan? = null
    for (span in spans) {
        if (!span.sizesLine() || getSpanStart(span) == getSpanEnd(span)) continue
        if (span is ReplacementSpan) replacement = span else span.updateMeasureState(paint)
    }
    val metrics = paint.fontMetricsInt
    replacement?.getSize(paint, this, start, end, metrics)
    return metrics.ascent + minOf(0, paint.baselineShift) < own.ascent ||
        metrics.descent + maxOf(0, paint.baselineShift) > own.descent
}

/** These spans affect shaping without introducing their own CSS inline box. */
internal fun MetricAffectingSpan.sizesLine(): Boolean = this !is GeckoMarkerRun && this !is ScaleXSpan && this !is ElegantRun
