/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.content.Context
import android.os.Build
import android.text.Layout
import android.text.TextPaint
import android.util.TypedValue
import android.widget.TextView

/**
 * A short name, such as a page's on its tile. A word wider than its line gets smaller letters rather than broken in two
 * ("Erscheinungsbild" on a phone); a name of more words still wraps between them. Below [LEAST] of its size it breaks as any
 * text does.
 */
class WholeWords(context: Context) : TextView(context) {
    /** The size it was given, in px: a wider line gets it back. */
    private var full = textSize
    private var fitting = false

    init {
        // Android 6 to 9 cut words by their dictionary to fill a line; newer ones don't.
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
    }

    override fun setTextSize(unit: Int, size: Float) {
        super.setTextSize(unit, size)
        if (!fitting) full = textSize
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && room > 0) {
            val size = sizeFor(room)
            if (textSize != size) {
                fitting = true
                setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
                fitting = false
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Whether the whole name shows in [room] px and its maxLines, every word in one piece. Measures it: call it before the row's own pass. */
    fun fits(room: Int): Boolean {
        if (room <= 0) return false
        measure(MeasureSpec.makeMeasureSpec(room + paddingLeft + paddingRight, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val l = layout ?: return true
        return (0 until l.lineCount).none { l.getEllipsisCount(it) > 0 } && longest(paint) <= room
    }

    private fun sizeFor(room: Int): Float {
        val p = TextPaint(paint)
        p.textSize = full
        val word = longest(p)
        if (word <= room) return full
        val least = full * LEAST
        p.textSize = (full * (room - 1) / word).coerceAtLeast(least)
        // Letters don't get narrower quite in proportion to their size.
        while (p.textSize > least && longest(p) > room) p.textSize = (p.textSize - 0.5f).coerceAtLeast(least)
        return p.textSize
    }

    /** The widest piece Android keeps on one line: a word, or a part of one up to its slash ("Living/", "Dining"). */
    private fun longest(p: TextPaint): Float {
        val t = text
        var widest = 0f
        var from = 0
        for (to in breaks(t.toString())) {
            // The space a line ends with hangs over its edge.
            var end = to
            while (end > from && t[end - 1].isWhitespace()) end--
            if (end > from) widest = maxOf(widest, Layout.getDesiredWidth(t, from, end, p))
            from = to
        }
        return widest
    }

    /**
     * Where a line of [t] may end. Android's layout has ICU's rules (Android 6's java.text too), but none after a hyphen
     * unless it hyphenates: it would make "Einstellungs-PI" and "N" of a PIN that doesn't fit.
     */
    private fun breaks(t: String): List<Int> {
        val next: () -> Int = if (Build.VERSION.SDK_INT >= 24) android.icu.text.BreakIterator.getLineInstance(textLocale).also { it.setText(t) }::next
        else java.text.BreakIterator.getLineInstance(textLocale).also { it.setText(t) }::next
        return generateSequence { next().takeIf { it != java.text.BreakIterator.DONE } }.filter { it == t.length || t[it - 1] !in HYPHENS }.toList()
    }

    private companion object {
        const val LEAST = 0.7f
        const val HYPHENS = "-\u2010\u2013"
    }
}
