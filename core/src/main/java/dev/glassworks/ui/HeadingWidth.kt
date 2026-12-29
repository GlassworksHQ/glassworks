/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.text.Layout
import android.text.TextPaint
import android.util.TypedValue
import android.widget.TextView

/** Fit the widest word in a heading, leaving line breaks between words. Never shrink below its unscaled size. */
internal class HeadingWidth(private val title: TextView, normalSp: Float) {
    private val full = title.textSize
    private val normal = normalSp * title.resources.displayMetrics.density
    private val word = longest(title)
    private var lastWidth = 0

    /** A wider window gives the words their requested size back. The two layers of Welcome break alike. */
    fun fit(width: Int, other: TextView? = null) {
        if (width != lastWidth) {
            val size = sizeFor(width)
            if (title.textSize != size) title.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            lastWidth = width
        }
        if (other != null && other.textSize != title.textSize) other.setTextSize(TypedValue.COMPLEX_UNIT_PX, title.textSize)
    }

    private fun sizeFor(width: Int): Float {
        if (width <= 0 || word <= width) return full
        // Android 10 rounds individual letters. Even with two pixels to spare, a proportional estimate
        // can leave a word too wide. Check the actual advances before changing either view.
        val paint = TextPaint(title.paint)
        paint.textSize = (full * (width - 2) / word).coerceAtLeast(normal)
        while (paint.textSize > normal && longest(title, paint) > width) {
            paint.textSize = (paint.textSize - 1f).coerceAtLeast(normal)
        }
        return paint.textSize
    }

    companion object {
        // Android keeps the space before French punctuation with the word.
        private val words = Regex("\\S+(?:\\s+[?!:;»])?")

        /** Measure the actual spans, including the heavier type of the name on Welcome. */
        fun longest(view: TextView, paint: TextPaint = view.paint) = words.findAll(view.text).maxOfOrNull {
            Layout.getDesiredWidth(view.text, it.range.first, it.range.last + 1, paint)
        } ?: 0f
    }
}
