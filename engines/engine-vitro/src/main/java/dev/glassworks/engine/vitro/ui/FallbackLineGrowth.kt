/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Paint
import android.text.Layout
import android.text.Spanned
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.text.style.ScaleXSpan
import android.widget.TextView

/**
 * Whether [l]'s first line is taller than [view]'s own font makes it: Android's fallback line spacing sized it to a
 * fallback face's ascent or descent, a Hebrew name's Noto Sans Hebrew (about 1.4 em against Roboto's 1.17). GeckoView
 * keeps a line box on the first available font's metrics, whatever face draws its glyphs (#3072). Not with font
 * padding, or with a line height span that sets the line itself. Nor with a span that may size the line itself (an
 * image, a larger size, another face: any [MetricAffectingSpan] on the first line, [ReplacementSpan]s included, but the
 * ellipsis marker, a horizontal scale and the fallback face selector, which change no line's height): GeckoView sizes such a line from that inline box too, so it isn't
 * centered on the view's font (#3102). Read only when [GeckoCutText.lineBoxShiftPx] lays a new line out, never per
 * frame.
 */
internal fun fallbackGrew(l: Layout, view: TextView): Boolean {
    if (view.includeFontPadding) return false
    val t = l.text
    // Only the first line's spans: one on a later line doesn't size this one. A horizontal scale sizes no line.
    val end = l.getLineEnd(0)
    if (t is Spanned && t.getSpans(0, end, LineHeightSpan::class.java).isNotEmpty()) return false
    if (t is Spanned && t.getSpans(0, end, MetricAffectingSpan::class.java).any { it.sizesLine() }) return false
    val own = Paint.FontMetricsInt().also { view.paint.getFontMetricsInt(it) }
    return l.getLineAscent(0) < own.ascent || l.getLineDescent(0) > own.descent
}

/** These spans affect shaping without introducing their own CSS inline box. */
internal fun MetricAffectingSpan.sizesLine(): Boolean = this !is GeckoMarkerRun && this !is ScaleXSpan && this !is ElegantRun
