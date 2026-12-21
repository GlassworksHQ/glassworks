/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.text.Spanned
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.text.style.MetricAffectingSpan
import dev.glassworks.engine.vitro.cards.MdSizeSpan

/** Offsets into the original layout. A link can change the ink without changing the line. */
internal data class RunColor(val start: Int, val end: Int, val color: Int) {
    /** Android applies the paint spans in getSpans order. Keep the view paint untouched. */
    fun paint(text: CharSequence, base: TextPaint): TextPaint {
        if (text !is Spanned || start == end || start == 0 && end == text.length) return base
        return TextPaint().apply {
            set(base)
            for (span in text.getSpans(start, start + 1, MetricAffectingSpan::class.java)) span.updateMeasureState(this)
        }
    }

    companion object {
        fun ranges(text: CharSequence, base: Int): List<RunColor> {
            // MarkdownRenderer.styleRun supplies a size and foreground for every styled piece.
            // Leave other views (including the logbook's composite labels) as one run.
            if (text !is Spanned || text.getSpans(0, text.length, MdSizeSpan::class.java).isEmpty()) {
                return listOf(RunColor(0, text.length, base))
            }
            val ranges = mutableListOf<RunColor>()
            var start = 0
            while (start < text.length) {
                val end = text.nextSpanTransition(start, text.length, ForegroundColorSpan::class.java)
                val previous = ranges.lastOrNull()
                // Android draws these in getSpans order, so the last foreground wins.
                // A clamp can append an unstyled marker just beyond the link's spans.
                val foreground = text.getSpans(start, end, ForegroundColorSpan::class.java).lastOrNull()
                val marker = end == start + 1 && text[start] == '…'
                val color = foreground?.foregroundColor ?: if (marker && previous != null) previous.color else base
                // A weight or font change alone does not split the paragraph.
                if (previous?.color == color) ranges[ranges.lastIndex] = previous.copy(end = end)
                else ranges += RunColor(start, end, color)
                start = end
            }
            return ranges
        }
    }
}
