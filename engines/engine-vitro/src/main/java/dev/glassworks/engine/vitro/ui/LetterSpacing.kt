/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.Spanned
import android.view.Gravity
import android.widget.TextView

/**
 * Minikin LayoutCore adds half the spacing at either edge. Since Android 15, TextLine's TEXT_RUN_FLAG_*_EDGE
 * and Canvas.drawText's WHOLE_LINE let Layout.cpp remove those halves (letter_spacing_justification).
 * Check the renderer once: a single spaced H gets no extra width when both edges are trimmed.
 */
internal object LetterSpacing {
    private val plain = Paint(Paint.LINEAR_TEXT_FLAG).apply { textSize = 32f }
    private val spaced = Paint(plain).apply { letterSpacing = 0.5f }
    val trimsEdges = spaced.measureText("H") == plain.measureText("H")

    /** Minikin excludes connected scripts such as Arabic. A run without edge flags reveals whether
     * the leading letter actually carries spacing. The first excluded script starts at U+0600. */
    fun applies(lines: Layout, line: Int): Boolean {
        val text = lines.text
        var start = lines.getLineStart(line)
        val end = lines.getLineEnd(line)
        while (start < end && (text[start] == '\u200e' || text[start] == '\u200f')) start++
        if (start == end || text[start] < '\u0600') return true
        val cp = Character.codePointAt(text, start)
        if (!Character.isLetter(cp)) return true
        val to = start + Character.charCount(cp)
        return spaced.getRunAdvance(text, start, to, start, to, false, to) !=
            plain.getRunAdvance(text, start, to, start, to, false, to)
    }

    /** Distance to move the letters towards their start. GeckoView 159 puts all the spacing after each
     * cluster (nsTextFrame.cpp, model 0) and aligns that whole advance, including the last space.
     * A trimmed line lacks one space in its advance, or half a space if the other end is an unspaced marker.
     */
    fun shift(spacing: Float, rtl: Boolean, aligned: Float, marker: Boolean): Float {
        val towardStart = if (rtl) spacing else -spacing
        if (!trimsEdges) return towardStart / 2f
        return towardStart * aligned * if (marker) 0.5f else 1f
    }
}

/** The fraction of a change in line width that moves its start: 0 at start, 1 at end. */
private fun TextView.alignmentFraction(lines: Layout, line: Int, rtl: Boolean): Float =
    when (lines.getParagraphAlignment(line)) {
        Layout.Alignment.ALIGN_NORMAL -> 0f
        Layout.Alignment.ALIGN_OPPOSITE -> 1f
        Layout.Alignment.ALIGN_CENTER -> 0.5f
        else -> {
            val right = Gravity.getAbsoluteGravity(gravity, layoutDirection) and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.RIGHT
            if (right == rtl) 0f else 1f
        }
    }

/** A cut's unspaced LRM/RLM gets the outer edge flag itself. The next run still has both halves. */
private fun Layout.startsWithUnspacedMark(line: Int): Boolean {
    val s = text as? Spanned ?: return false
    val i = getLineStart(line)
    return i < s.length && (s[i] == '\u200e' || s[i] == '\u200f') &&
        s.getSpans(i, i + 1, ZeroSpacingRun::class.java).isNotEmpty()
}

private fun Layout.markerAt(end: Int): GeckoMarkerRun? {
    val s = text as? Spanned ?: return null
    if (end <= 0 || s[end - 1] != '…') return null
    return s.getSpans(end - 1, end, GeckoMarkerRun::class.java).firstOrNull()
}

/** Single lines already shifted by [GeckoTextCentre] or [rtlLeftOrigin]. */
private fun TextView.hasExactOrigin(lines: Layout): Boolean = when (this) {
    is GeckoCutText -> centreExactly && GeckoTextCentre.isHorizontallyCentred(gravity, layoutDirection) ||
        rtlEllipsis && lines.getParagraphDirection(0) == Layout.DIR_RIGHT_TO_LEFT && gravity and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.LEFT
    is GeckoWrapText -> centerLines && lines.getParagraphAlignment(0) == Layout.Alignment.ALIGN_CENTER
    else -> false
}

/** Draw within the caller's existing clip. Only the ink moves, never the layout, the box, or the cut. */
internal fun TextView.drawCssLayout(canvas: Canvas, lines: Layout) {
    val spacing = paint.letterSpacing * paint.textSize * paint.textScaleX
    if (spacing == 0f || lines.lineCount == 0) return lines.draw(canvas)
    val last = lines.lineCount - 1
    var first = 0
    while (first <= last) {
        val rtl = lines.getParagraphDirection(first) == Layout.DIR_RIGHT_TO_LEFT
        val end = lines.getLineVisibleEnd(first)
        val applies = LetterSpacing.applies(lines, first)
        val marker = if (applies) lines.markerAt(end) else null
        if (last == 0 && marker == null && hasExactOrigin(lines)) return lines.draw(canvas)
        val aligned = if (LetterSpacing.trimsEdges) alignmentFraction(lines, first, rtl) else 0f
        val dx = when {
            !applies -> 0f
            marker != null && LetterSpacing.trimsEdges && lines.startsWithUnspacedMark(first) -> if (rtl) spacing / 2f else -spacing / 2f
            else -> LetterSpacing.shift(spacing, rtl, aligned, marker != null)
        }
        // Draw consecutive lines together unless the direction, alignment or marker changes the shift.
        var through = first
        if (marker == null) {
            while (through < last && lines.getParagraphDirection(through + 1) == lines.getParagraphDirection(first) &&
                (!LetterSpacing.trimsEdges || alignmentFraction(lines, through + 1, rtl) == aligned) &&
                LetterSpacing.applies(lines, through + 1) == applies &&
                lines.markerAt(lines.getLineVisibleEnd(through + 1)) == null) through++
        }
        val save = canvas.save()
        if (first != 0 || through != last) {
            val bounds = canvas.clipBounds
            if (first != 0) bounds.top = lines.getLineTop(first)
            if (through != last) bounds.bottom = lines.getLineBottom(through)
            canvas.clipRect(bounds)
        }
        canvas.translate(dx, 0f)
        if (marker == null) lines.draw(canvas) else {
            // The prefix has spacing on its marker side, but the marker itself has none. Keep the full
            // gap before the dots, including when spacing is negative and the two runs overlap.
            // On API 35 measuring up to end - 1 trims the prefix's last half-space. Measure
            // the whole line instead and take off the unspaced marker's fractional advance.
            val edge = lines.getPrimaryHorizontal(if (rtl || LetterSpacing.trimsEdges) end else end - 1)
            val ink = marker.drawPrefix { lines.draw(canvas) }
            val dots = GeckoTextCut.ELLIPSIS
            val x = when {
                rtl -> edge - spacing / 2f
                LetterSpacing.trimsEdges -> edge + spacing / 2f - ink.getRunAdvance(dots, 0, 1, 0, 1, false, 1)
                else -> edge + spacing / 2f
            }
            canvas.drawText(dots, x, (lines.getLineBaseline(first) + ink.baselineShift).toFloat(), ink)
        }
        canvas.restoreToCount(save)
        first = through + 1
    }
}
