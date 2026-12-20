/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Typeface
import android.text.Layout
import android.text.TextPaint
import android.view.Gravity

/**
 * Exact horizontal centering offset for a single line laid out in a box wider than its text (#2235, #3002, #3003).
 *
 * HA centers the whole advance — including the trailing letter spacing Gecko puts after every letter (on the left of
 * a right-to-left letter) — to a fraction of a device px. Android's [Layout] draws a centered line from
 * `(left + right - (extent & ~1)) >> 1` with the extent signed: a left-to-right line starts there (its advance floored
 * to an even px), and a right-to-left line ends there and runs left (its advance taken up to an even px), with letter
 * spacing split half before and half after each glyph. In a box much wider than a short line that shifts Android's
 * draw up to 1 device px right of GeckoView's.
 *
 * Cached per `(layout, text, box, textSize, letterSpacing, typeface, appUnitsPerDevPx, direction)` so repeated layout
 * passes cost nothing without returning stale offsets after face, density, or bidi changes. Returns `0f` for empty,
 * multi-line, overflowing or ellipsized lines (Gecko starts an overflowing line at its box's start).
 */
internal class GeckoTextCentre {
    private var centredLayout: Layout? = null
    private var centredText: CharSequence? = null
    private var centredBox = 0
    private var centredSize = 0f
    private var centredSpacing = 0f
    private var centredTypeface: Typeface? = null
    private var centredAu = 0
    private var centredDir = 0
    private var cachedOffset = 0f

    fun offset(line: Layout?, text: CharSequence, box: Int, paint: TextPaint, dp: Float): Float {
        val size = paint.textSize
        val spacing = paint.letterSpacing
        val typeface = paint.typeface
        val au = GeckoTextCut.appUnitsPerDevPx(dp)
        val dir = if (line != null && line.lineCount > 0) line.getParagraphDirection(0) else 0
        if (line === centredLayout && text === centredText && box == centredBox &&
            size == centredSize && spacing == centredSpacing && typeface === centredTypeface &&
            au == centredAu && dir == centredDir
        ) return cachedOffset
        centredLayout = line
        centredText = text
        centredBox = box
        centredSize = size
        centredSpacing = spacing
        centredTypeface = typeface
        centredAu = au
        centredDir = dir
        cachedOffset = if (line != null && line.lineCount == 1 && text.isNotEmpty() && box > 0 && line.getEllipsisCount(0) == 0) {
            geckoCentreOffset(line, text, box, paint, dp)
        } else 0f
        return cachedOffset
    }

    companion object {
        fun isHorizontallyCentred(gravity: Int, layoutDirection: Int): Boolean =
            (Gravity.getAbsoluteGravity(gravity, layoutDirection) and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.CENTER_HORIZONTAL

        /** Where Android starts drawing a single horizontally centered line inside a [box]-px content area. */
        fun androidCentredLeft(line: Layout, box: Int, paint: TextPaint): Float {
            val spacing = paint.letterSpacing * paint.textSize
            val rtl = line.getParagraphDirection(0) == Layout.DIR_RIGHT_TO_LEFT
            val extent = line.getLineMax(0)
            val androidLeft = if (rtl) ((box - (-extent.toInt() and 1.inv())) shr 1) - extent
            else ((box - (extent.toInt() and 1.inv())) shr 1).toFloat()
            return androidLeft + spacing / 2f
        }

        fun geckoCentreOffset(line: Layout, text: CharSequence, box: Int, paint: TextPaint, dp: Float): Float {
            val au = GeckoTextCut.appUnitsPerDevPx(dp)
            val advance = GeckoTextCut.advances(text, paint, au).sum().toFloat() / au
            if (advance > box) return 0f
            val spacing = paint.letterSpacing * paint.textSize
            val rtl = line.getParagraphDirection(0) == Layout.DIR_RIGHT_TO_LEFT
            val gecko = (box - advance) / 2f + if (rtl) spacing else 0f
            return gecko - androidCentredLeft(line, box, paint)
        }
    }
}
