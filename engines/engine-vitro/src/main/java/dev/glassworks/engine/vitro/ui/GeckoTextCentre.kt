/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Typeface
import android.text.BoringLayout
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Gravity
import dev.glassworks.platform.LayoutExtentCompat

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
 * Cached per `(layout, text, box, textSize, letterSpacing, typeface, textScaleX, fontFeatureSettings,
 * appUnitsPerDevPx, direction)` so repeated layout passes cost nothing without returning stale offsets after paint,
 * density, or bidi changes. Returns `0f` for empty, multi-line, overflowing or ellipsized lines (Gecko starts an
 * overflowing line at its box's start).
 */
internal class GeckoTextCentre {
    private var centredLayout: Layout? = null
    private var centredText: CharSequence? = null
    private var centredBox = 0
    private var centredSize = 0f
    private var centredSpacing = 0f
    private var centredTypeface: Typeface? = null
    private var centredScaleX = 1f
    private var centredFeatures: String? = null
    private var centredAu = 0
    private var centredDir = 0
    private var cachedOffset = 0f
    private var cachedAndroidLeft = 0f
    private var cachedRtlWidth = Float.NaN

    private fun refresh(line: Layout?, text: CharSequence, box: Int, paint: TextPaint, dp: Float) {
        val size = paint.textSize
        val spacing = paint.letterSpacing
        val typeface = paint.typeface
        val scaleX = paint.textScaleX
        val features = paint.fontFeatureSettings
        val au = GeckoTextCut.appUnitsPerDevPx(dp)
        val dir = if (line != null && line.lineCount > 0) line.getParagraphDirection(0) else 0
        if (line === centredLayout && text === centredText && box == centredBox &&
            size == centredSize && spacing == centredSpacing && typeface === centredTypeface &&
            scaleX == centredScaleX && features == centredFeatures &&
            au == centredAu && dir == centredDir
        ) return
        centredLayout = line
        centredText = text
        centredBox = box
        centredSize = size
        centredSpacing = spacing
        centredTypeface = typeface
        centredScaleX = scaleX
        centredFeatures = features
        centredAu = au
        centredDir = dir
        cachedRtlWidth = Float.NaN
        if (line != null && line.lineCount == 1 && text.isNotEmpty() && box > 0 && line.getEllipsisCount(0) == 0) {
            val left = androidCentredLeft(line, box, paint)
            cachedAndroidLeft = left
            cachedOffset = geckoCentreOffset(line, text, box, paint, dp, left)
        } else {
            cachedAndroidLeft = 0f
            cachedOffset = 0f
        }
    }

    fun offset(line: Layout?, text: CharSequence, box: Int, paint: TextPaint, dp: Float): Float {
        refresh(line, text, box, paint, dp)
        return cachedOffset
    }

    fun androidCentredLeft(line: Layout, text: CharSequence, box: Int, paint: TextPaint, dp: Float): Float {
        refresh(line, text, box, paint, dp)
        return cachedAndroidLeft
    }

    /** Undo the centering of a line laid out one pixel wider, keeping its paragraph's start at the box's start. */
    fun ownBoxOffset(line: Layout, text: CharSequence, box: Int, paint: TextPaint, dp: Float): Float {
        refresh(line, text, line.width, paint, dp)
        val left = if (centredDir == Layout.DIR_RIGHT_TO_LEFT) {
            if (cachedRtlWidth.isNaN()) cachedRtlWidth = line.getLineMax(0)
            box - cachedRtlWidth
        } else 0f
        val trailing = if (centredDir == Layout.DIR_RIGHT_TO_LEFT && !LetterSpacing.trimsEdges) paint.letterSpacing * paint.textSize else 0f
        return left + trailing - cachedAndroidLeft
    }

    companion object {
        fun isHorizontallyCentred(gravity: Int, layoutDirection: Int): Boolean =
            (Gravity.getAbsoluteGravity(gravity, layoutDirection) and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.CENTER_HORIZONTAL

        /** Where Android starts drawing [line]'s horizontally centered line [at] inside a [box]-px content area. */
        fun androidCentredLeft(line: Layout, box: Int, paint: TextPaint, at: Int = 0): Float {
            val spacing = paint.letterSpacing * paint.textSize
            val rtl = line.getParagraphDirection(at) == Layout.DIR_RIGHT_TO_LEFT
            // On API <= 34 (or when useBoundsForWidth is off on API 35+), BoringLayout.getLineMax returns its
            // ceil-rounded mMax, whereas Layout.drawText truncates the unrounded float extent from TextLine.metrics.
            // StaticLayout inherits Layout.getLineMax -> getLineExtent, so it handles spans and TextLine's edge flags
            // identically to Layout.drawText. When useBoundsForWidth is on (SDK 35+ default), BoringLayout.getLineMax
            // already calls super.getLineMax(0) and matches draw.
            val extent = if (line is BoringLayout && line.getEllipsisCount(0) == 0 && !line.getLineContainsTab(0) &&
                !LayoutExtentCompat.useBoundsForWidth(line)
            ) {
                val text = line.text
                val start = line.getLineStart(0)
                val end = line.getLineVisibleEnd(0)
                if (end <= start) 0f else {
                    val w = maxOf(line.width, line.getLineMax(0).toInt() + 1, 1)
                    val builder = StaticLayout.Builder.obtain(text, start, end, paint, w)
                        .setMaxLines(1)
                        .setIncludePad(false)
                    LayoutExtentCompat.matchFallbackSpacing(builder, line)
                    LayoutExtentCompat.disableBoundsForWidth(builder)
                    builder.build().getLineMax(0)
                }
            } else {
                line.getLineMax(at)
            }
            val androidLeft = if (rtl) ((box - (-extent.toInt() and 1.inv())) shr 1) - extent
            else ((box - (extent.toInt() and 1.inv())) shr 1).toFloat()
            return if (spacing == 0f || LetterSpacing.trimsEdges) androidLeft else androidLeft + spacing / 2f
        }

        fun geckoCentreOffset(
            line: Layout, text: CharSequence, box: Int, paint: TextPaint, dp: Float,
            androidLeft: Float = androidCentredLeft(line, box, paint),
        ): Float {
            val au = GeckoTextCut.appUnitsPerDevPx(dp)
            val advance = GeckoTextCut.advances(text, paint, au).sum().toFloat() / au
            if (advance > box) return 0f
            val spacing = paint.letterSpacing * paint.textSize
            val rtl = line.getParagraphDirection(0) == Layout.DIR_RIGHT_TO_LEFT
            val gecko = (box - advance) / 2f + if (rtl) spacing else 0f
            return gecko - androidLeft
        }
    }
}
