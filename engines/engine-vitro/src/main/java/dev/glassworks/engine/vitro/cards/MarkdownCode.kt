/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Paint
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.LineBackgroundSpan
import android.text.style.MetricAffectingSpan
import android.widget.TextView
import kotlin.math.ceil

/** Horizontal padding participates in wrapping. Keep each pad with its text and leave the code itself breakable. */
internal fun SpannableStringBuilder.codePadding(px: Float) {
    if (px <= 0f) return
    append(CODE_PAD)
    setSpan(CodePadding(px), length - 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
}

// Android treats a ReplacementSpan as an object and allows a break before the closing pad.
// A nonbreaking space has a real advance and stays attached to the word and its punctuation.
private const val CODE_PAD = "\u00a0"

private class CodePadding(private val width: Float) : MetricAffectingSpan() {
    override fun updateDrawState(tp: TextPaint) = updateMeasureState(tp)

    override fun updateMeasureState(tp: TextPaint) {
        tp.letterSpacing = 0f
        val advance = tp.getRunAdvance(CODE_PAD, 0, 1, 0, 1, false, 1)
        if (advance > 0f) tp.textScaleX *= width / advance
    }
}

/**
 * Gecko paints the code's font box plus vertical padding, without adding the padding to the line height.
 * Draw behind the original styled runs so code can still wrap and keep links and nested emphasis.
 */
internal class MdCodeBackground(
    private val view: TextView,
    color: Int,
    style: MdStyle,
    dp: Float,
    metrics: FloatArray,
) : LineBackgroundSpan {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).also { it.color = color }
    private val above = ceil(metrics[0]) + style.padding[0] * dp
    private val below = ceil(metrics[1]) + style.padding[2] * dp
    private val radius = style.borderRadius * dp

    override fun drawBackground(
        canvas: Canvas, paint: Paint, left: Int, right: Int, top: Int, baseline: Int, bottom: Int,
        text: CharSequence, start: Int, end: Int, lineNumber: Int,
    ) {
        val spans = text as? Spanned ?: return
        val layout = view.layout ?: return
        val from = maxOf(start, spans.getSpanStart(this))
        val to = minOf(end, spans.getSpanEnd(this))
        if (from >= to) return
        val x = layout.getPrimaryHorizontal(from)
        val edge = if (to < end || to == text.length) layout.getPrimaryHorizontal(to)
            else if (layout.getParagraphDirection(lineNumber) < 0) layout.getLineLeft(lineNumber) else layout.getLineRight(lineNumber)
        canvas.drawRoundRect(minOf(x, edge), baseline - above, maxOf(x, edge), baseline + below, radius, radius, fill)
    }
}
