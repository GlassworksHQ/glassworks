/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.Spanned
import android.text.TextDirectionHeuristics
import android.text.style.MetricAffectingSpan
import android.view.Gravity
import android.widget.TextView
import dev.glassworks.engine.vitro.R
import dev.glassworks.engine.vitro.cards.LetterSpacingSpan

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
    fun applies(text: CharSequence, from: Int, end: Int): Boolean {
        var start = from
        while (start < end && (text[start] == '\u200e' || text[start] == '\u200f')) start++
        if (start == end || text[start] < '\u0600') return true
        val cp = Character.codePointAt(text, start)
        if (!Character.isLetter(cp)) return true
        val to = start + Character.charCount(cp)
        return spaced.getRunAdvance(text, start, to, start, to, false, to) !=
            plain.getRunAdvance(text, start, to, start, to, false, to)
    }

    /** A uniform line: GeckoView 159 (nsTextFrame.cpp, model 0) puts the entire space after
     * each cluster, then aligns the whole advance. Minikin either splits or trims the outer space. */
    fun shift(spacing: Float, rtl: Boolean, aligned: Float): Float =
        (if (rtl) spacing else -spacing) * if (trimsEdges) aligned else 0.5f

    /** A whole string drawn directly with Canvas.drawText at a physical left edge. */
    fun leftOffset(paint: Paint, text: String): Float {
        if (paint.letterSpacing == 0f || !applies(text, 0, text.length)) return 0f
        val rtl = TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(text, 0, text.length)
        return shift(paint.letterSpacing * paint.textSize * paint.textScaleX, rtl, if (rtl) 1f else 0f)
    }
}

private inline fun <reified T> CharSequence?.hasSpan(): Boolean =
    this is Spanned && nextSpanTransition(-1, length, T::class.java) < length

internal fun CharSequence?.hasInlineSpacing(): Boolean = hasSpan<LetterSpacingSpan>()

/** The fraction of a change in line width that moves its start: 0 at start, 1 at end. */
internal fun TextView.alignmentFraction(lines: Layout, line: Int, rtl: Boolean): Float =
    when (lines.getParagraphAlignment(line)) {
        Layout.Alignment.ALIGN_NORMAL -> 0f
        Layout.Alignment.ALIGN_OPPOSITE -> 1f
        Layout.Alignment.ALIGN_CENTER -> 0.5f
        else -> {
            val right = Gravity.getAbsoluteGravity(gravity, layoutDirection) and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.RIGHT
            if (right == rtl) 0f else 1f
        }
    }

/** Single lines already shifted by [GeckoTextCentre] or [rtlLeftOrigin]. */
private fun TextView.hasExactOrigin(lines: Layout): Boolean = when (this) {
    is GeckoCutText -> centreExactly && GeckoTextCentre.isHorizontallyCentred(gravity, layoutDirection) ||
        rtlEllipsis && lines.getParagraphDirection(0) == Layout.DIR_RIGHT_TO_LEFT && gravity and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.LEFT
    is GeckoWrapText -> hasExactCentre
    else -> false
}

/** Draw within the caller's existing clip. Only the ink moves, never the layout, the box, or the cut. */
internal fun TextView.drawCssLayout(canvas: Canvas, lines: Layout) {
    val spacing = paint.letterSpacing * paint.textSize * paint.textScaleX
    if (lines.lineCount == 0 || spacing == 0f && !lines.text.hasInlineSpacing()) return lines.draw(canvas)
    if (lines.lineCount == 1 && hasExactOrigin(lines) && !lines.text.hasSpan<GeckoMarkerRun>()) return lines.draw(canvas)
    if (lines.lineCount == 1 && (lines.text !is Spanned || !LetterSpacing.trimsEdges && !lines.text.hasSpan<MetricAffectingSpan>())) {
        if (!LetterSpacing.applies(lines.text, 0, lines.text.length)) return lines.draw(canvas)
        val rtl = lines.getParagraphDirection(0) == Layout.DIR_RIGHT_TO_LEFT
        val dx = LetterSpacing.shift(spacing, rtl, if (LetterSpacing.trimsEdges) alignmentFraction(lines, 0, rtl) else 0f)
        val save = canvas.save()
        canvas.translate(dx, 0f)
        lines.draw(canvas)
        canvas.restoreToCount(save)
        return
    }
    val old = getTag(R.id.vitro_spaced_layout) as? SpacedLines
    val plan = if (old != null && old.matches(this, lines)) old else SpacedLines(this, lines).also {
        setTag(R.id.vitro_spaced_layout, it)
    }
    plan.drawLines(canvas, (this as? CastingText)?.cast?.reach ?: 0f)
}
