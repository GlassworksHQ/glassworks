/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.content.Context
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
        return (0 until l.lineCount).none { l.getEllipsisCount(it) > 0 } && HeadingWidth.longest(this, paint) <= room
    }

    private fun sizeFor(room: Int): Float {
        val p = TextPaint(paint)
        p.textSize = full
        val word = HeadingWidth.longest(this, p)
        if (word <= room) return full
        val least = full * LEAST
        p.textSize = (full * (room - 1) / word).coerceAtLeast(least)
        // Letters don't get narrower quite in proportion to their size.
        while (p.textSize > least && HeadingWidth.longest(this, p) > room) p.textSize = (p.textSize - 0.5f).coerceAtLeast(least)
        return p.textSize
    }

    private companion object {
        const val LEAST = 0.7f
    }
}
