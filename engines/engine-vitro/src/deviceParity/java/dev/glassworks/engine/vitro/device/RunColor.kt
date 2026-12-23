/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.text.Spanned
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.text.style.MetricAffectingSpan
import dev.glassworks.engine.vitro.cards.MdSizeSpan

/** Positions in the original layout, with the metrics Android applies to this piece of Markdown. */
internal data class RunColor(val start: Int, val end: Int, val color: Int, val paint: TextPaint) {
    // HA reports one text node even when Android switches fallback faces inside it.
    // Ignore only elegant height. Italic, monospace and letter-spaced runs need
    // their own ink comparisons even at the same size, color and weight.
    private fun sameStyle(other: TextPaint, foreground: Int): Boolean =
        color == foreground && paint.textSize == other.textSize && paint.typeface == other.typeface &&
            paint.isFakeBoldText == other.isFakeBoldText && paint.textSkewX == other.textSkewX &&
            paint.textScaleX == other.textScaleX && paint.letterSpacing == other.letterSpacing &&
            paint.baselineShift == other.baselineShift

    companion object {
        fun ranges(text: CharSequence, base: TextPaint): List<RunColor> {
            // MarkdownRenderer.styleRun supplies a size and foreground for every styled piece.
            // Leave other views (including the logbook's composite labels) as one run.
            if (text !is Spanned || text.getSpans(0, text.length, MdSizeSpan::class.java).isEmpty()) {
                return listOf(RunColor(0, text.length, base.color, base))
            }
            val ranges = mutableListOf<RunColor>()
            var start = 0
            while (start < text.length) {
                val nextColor = text.nextSpanTransition(start, text.length, ForegroundColorSpan::class.java)
                val end = text.nextSpanTransition(start, nextColor, MetricAffectingSpan::class.java)
                val previous = ranges.lastOrNull()
                val foreground = text.getSpans(start, end, ForegroundColorSpan::class.java).lastOrNull()
                val metrics = text.getSpans(start, end, MetricAffectingSpan::class.java)
                val color = foreground?.foregroundColor ?: base.color
                // MdLineText can append a bare marker beyond the styled text. Keep it with the cut run.
                val marker = end == start + 1 && text[start] == '…' && foreground == null && metrics.isEmpty()
                val paint = TextPaint().apply {
                    set(base)
                    for (span in metrics) span.updateMeasureState(this)
                }
                if (previous != null && (marker || previous.sameStyle(paint, color))) {
                    // Keep fallback measurement whichever script comes first. RunBox reads the
                    // original spans for each glyph, while Layout supplies their actual positions.
                    val measured = if (!marker && paint.isElegantTextHeight) paint else previous.paint
                    ranges[ranges.lastIndex] = previous.copy(end = end, paint = measured)
                } else {
                    ranges += RunColor(start, end, color, paint)
                }
                start = end
            }
            return ranges
        }
    }
}
