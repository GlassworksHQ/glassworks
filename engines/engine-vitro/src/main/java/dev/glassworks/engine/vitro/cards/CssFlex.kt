/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.Layout
import android.widget.TextView

/** CSS flexbox's shrinking of a row's items (CSS Flexbox 1, 9.7). */
internal object CssFlex {
    /** [text]'s width in [view]'s face, device px, unrounded: `Paint.measureText` rounds it up to a whole px. */
    fun width(view: TextView, text: CharSequence = view.text): Float = Layout.getDesiredWidth(text, view.paint)

    /**
     * The widths of a row's items when their [base] widths don't fit in [room]: each gives way by its flex-shrink
     * [factors] times its base width, and one that would end under its [least] width keeps that instead, the others
     * making up for it. Items that fit stay as they are, and none is under 0.
     */
    fun shrink(base: FloatArray, factors: FloatArray, least: FloatArray, room: Float): FloatArray {
        val out = base.copyOf()
        val fixed = BooleanArray(base.size)
        while (true) {
            val over = base.indices.sumOf { (if (fixed[it]) out[it] else base[it]).toDouble() } - room
            val weight = base.indices.filter { !fixed[it] }.sumOf { (factors[it] * base[it]).toDouble() }
            if (over <= 0 || weight <= 0) return out
            for (i in base.indices) if (!fixed[i]) out[i] = (base[i] - over * factors[i] * base[i] / weight).toFloat()
            val under = base.indices.filter { !fixed[it] && out[it] < least[it] }
            if (under.isEmpty()) return out
            for (i in under) {
                fixed[i] = true
                out[i] = least[i]
            }
        }
    }
}
