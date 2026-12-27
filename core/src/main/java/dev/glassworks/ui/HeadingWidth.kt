/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.text.Layout
import android.util.TypedValue
import android.widget.TextView

/** Fit the widest word in a heading, leaving line breaks between words. Never shrink below its unscaled size. */
internal class HeadingWidth(private val title: TextView, normalSp: Float) {
    private val full = title.textSize
    private val normal = normalSp * title.resources.displayMetrics.density
    private val word = longest(title)

    /** A wider window gives the words their requested size back. The two layers of Welcome break alike. */
    fun fit(width: Int, other: TextView? = null) {
        // Leave two pixels for rounding as Android breaks the line.
        val size = if (width <= 0 || word <= width) full else (full * (width - 2) / word).coerceAtLeast(normal)
        if (title.textSize != size) title.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        if (other != null && other.textSize != size) other.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
    }

    companion object {
        // Android keeps the space before French punctuation with the word.
        private val words = Regex("\\S+(?:\\s+[?!:;»])?")

        /** Measure the actual spans, including the heavier type of the name on Welcome. */
        fun longest(view: TextView) = words.findAll(view.text).maxOfOrNull {
            Layout.getDesiredWidth(view.text, it.range.first, it.range.last + 1, view.paint)
        } ?: 0f
    }
}
