/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.text.Spanned
import android.text.style.ForegroundColorSpan
import dev.glassworks.engine.vitro.cards.MdSizeSpan

/** Offsets into the original layout. A link can change the ink without changing the line. */
internal data class RunColor(val start: Int, val end: Int, val color: Int) {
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
                val color = text.getSpans(start, end, ForegroundColorSpan::class.java).lastOrNull()?.foregroundColor ?: base
                // A weight or font change alone does not split the paragraph.
                val previous = ranges.lastOrNull()
                if (previous?.color == color) ranges[ranges.lastIndex] = previous.copy(end = end)
                else ranges += RunColor(start, end, color)
                start = end
            }
            return ranges
        }
    }
}
