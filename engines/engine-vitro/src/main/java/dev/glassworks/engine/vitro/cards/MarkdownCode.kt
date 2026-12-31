/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.LineBackgroundSpan
import android.text.style.MetricAffectingSpan
import android.widget.TextView
import kotlin.math.ceil
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.CastingText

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
 * A parent BackgroundColorSpan would draw over the code during Android's text pass. Collect code
 * boxes and their ancestors in the order the renderer finishes them, then paint from outside in.
 * Android keeps the markers with their text when a line is clamped or a template changes.
 */
internal class MdInlineBackgrounds(private val view: TextView) : LineBackgroundSpan {
    private val boxes = ArrayList<Box>()

    fun add(sb: SpannableStringBuilder, start: Int, s: MdStyle, opacity: Float, dp: Float, metrics: FloatArray?) {
        val color = MarkdownInline.scaleAlpha(s.background ?: return, opacity)
        // Immediately after visiting this element's children, the last box belongs to a child
        // exactly when it starts inside this element. Unrelated backgrounds keep Android's span.
        val containsCode = boxes.lastOrNull()?.let { sb.getSpanStart(it) >= start } == true
        // Android's would cast a shadow with the text it's drawn with.
        val span = if (metrics != null || containsCode || (view as? CastingText)?.cast != null) Box(color, s, dp, metrics).also { boxes.add(it) }
            else BackgroundColorSpan(color)
        sb.setSpan(span, start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    fun attach(sb: SpannableStringBuilder) {
        if (boxes.isNotEmpty()) sb.setSpan(this, 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    override fun drawBackground(
        canvas: Canvas, paint: Paint, left: Int, right: Int, top: Int, baseline: Int, bottom: Int,
        text: CharSequence, start: Int, end: Int, lineNumber: Int,
    ) {
        val spans = text as? Spanned ?: return
        val layout = view.layout ?: return
        fun all() = drawBoxes(canvas, spans, layout, baseline, start, end, lineNumber)
        (view as? CastingText)?.cast?.beneath(canvas, ::all) ?: all()
    }

    private fun drawBoxes(canvas: Canvas, spans: Spanned, layout: Layout, baseline: Int, start: Int, end: Int, lineNumber: Int) {
        for (index in boxes.indices.reversed()) {
            val box = boxes[index]
            val first = spans.getSpanStart(box)
            val last = spans.getSpanEnd(box)
            val from = maxOf(start, first)
            val to = minOf(end, last)
            if (from >= to) continue
            box.draw(canvas, layout, lineNumber, from, to, from == first, to == last, baseline)
        }
    }

    private class Box(color: Int, style: MdStyle, dp: Float, metrics: FloatArray?) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).also { it.color = color }
        private val above = metrics?.let { ceil(it[0]) + style.padding[0] * dp }
        private val below = metrics?.let { ceil(it[1]) + style.padding[2] * dp }
        private val radius = style.borderRadius * dp
        private val path = Path()
        private val pieces = Region()
        private val clip = Region()
        private val rect = Rect()
        private val radii = FloatArray(8)

        fun draw(
            canvas: Canvas, layout: Layout, line: Int, from: Int, to: Int, first: Boolean, last: Boolean, baseline: Int,
        ) {
            // A bidi selection can have gaps containing a neighbor's glyphs. Take a horizontal
            // slice of its path, clipped to this line's actual text (a selection can include its gutter).
            val y = layout.getLineTop(line)
            clip.set(layout.getLineLeft(line).roundToInt(), y, layout.getLineRight(line).roundToInt(), y + 1)
            layout.getSelectionPath(from, to, path)
            if (!pieces.setPath(path, clip)) return
            val bounds = pieces.bounds
            val rtl = layout.getParagraphDirection(line) == Layout.DIR_RIGHT_TO_LEFT
            val top = above?.let { baseline - it } ?: y.toFloat()
            val bottom = below?.let { baseline + it } ?: layout.getLineBottom(line).toFloat()
            val iterator = RegionIterator(pieces)
            while (iterator.next(rect)) {
                // CSS box-decoration-break: slice. Only the outside ends have rounded corners.
                val left = rect.left == bounds.left && (if (rtl) last else first)
                val right = rect.right == bounds.right && (if (rtl) first else last)
                radii.fill(if (left) radius else 0f)
                radii.fill(if (right) radius else 0f, 2, 6)
                path.rewind()
                path.addRoundRect(rect.left.toFloat(), top, rect.right.toFloat(), bottom, radii, Path.Direction.CW)
                canvas.drawPath(path, fill)
            }
        }
    }
}
