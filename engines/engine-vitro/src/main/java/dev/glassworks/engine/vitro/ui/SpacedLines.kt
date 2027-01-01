/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.LineBackgroundSpan
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.ceil

/** A replacement that draws the letters it stands for, with the line's spacing. */
internal abstract class SpacedWord : ReplacementSpan()

/**
 * Draw the original lines, with their original directions and metrics. Selecting a line through
 * [getLineForVertical] lets its ink cross either edge of a tight line box. Clipping the canvas there
 * would also select the next line, since Android includes the line at the clip's bottom.
 *
 * A line with different spacing in different runs (an image, an inline style or a cut's "…") needs
 * one pass per distinct shift. Hide the other ink in a drawing copy, preserving the exact advances
 * and shaping context of the whole line. Cache the copy and shifts until the layout changes.
 */
internal class SpacedLines(view: TextView, private val source: Layout) : Layout(
    SpannableStringBuilder(source.text), TextPaint(), source.width, source.alignment, source.spacingMultiplier, source.spacingAdd,
) {
    private val original = source.text
    private val size = source.paint.textSize
    private val spacing = source.paint.letterSpacing
    private val scale = source.paint.textScaleX
    private val gravity = view.gravity
    private val direction = view.layoutDirection
    private var line = 0
    private var active = 0f
    private val copy = text as SpannableStringBuilder
    private val clip = Rect()
    private var inkMargin = 0f
    private val shifts = Array(source.lineCount) { index -> shifts(view, index) }
    private val commonShift = (shifts.firstOrNull { it.isNotEmpty() }?.first() ?: 0f).takeIf { dx ->
        shifts.all { it.isEmpty() || it.size == 1 && it[0] == dx }
    }
    private val backgrounds = copy.getSpans(0, copy.length, LineBackgroundSpan::class.java)

    init {
        // A Markdown code box belongs to the line, not to any pass over its glyphs.
        for (background in backgrounds) copy.removeSpan(background)
    }

    fun matches(view: TextView, layout: Layout): Boolean =
        source === layout && original === layout.text && width == layout.width && shifts.size == layout.lineCount &&
            size == layout.paint.textSize && spacing == layout.paint.letterSpacing && scale == layout.paint.textScaleX &&
            gravity == view.gravity && direction == view.layoutDirection

    fun drawLines(canvas: Canvas, shadow: Float) {
        // Only the source knows its justification. It can draw the whole visible range in one pass.
        commonShift?.let { dx ->
            if (dx == 0f) return source.draw(canvas)
            val save = canvas.save()
            canvas.translate(dx, 0f)
            source.draw(canvas)
            canvas.restoreToCount(save)
            return
        }
        if (!canvas.getClipBounds(clip)) return
        // A tight line can be much smaller than its font. Expand the search in pixels, not lines.
        val margin = ceil(inkMargin + shadow).toInt()
        val first = source.getLineForVertical(clip.top - margin)
        val last = source.getLineForVertical(clip.bottom + margin)
        paint.set(source.paint)
        if (backgrounds.isNotEmpty()) drawLineBackgrounds(canvas, first, last)
        for (i in first..last) {
            line = i
            for (dx in shifts[i]) {
                active = dx
                val save = canvas.save()
                canvas.translate(dx, 0f)
                draw(canvas)
                canvas.restoreToCount(save)
            }
        }
    }

    private fun drawLineBackgrounds(canvas: Canvas, first: Int, last: Int) {
        val spans = original as Spanned
        for (i in first..last) {
            for (background in backgrounds) {
                if (spans.getSpanStart(background) < getLineEnd(i) && spans.getSpanEnd(background) > getLineStart(i)) {
                    background.drawBackground(canvas, paint, 0, width, getLineTop(i), getLineBaseline(i), getLineBottom(i),
                        original, getLineStart(i), getLineEnd(i), i)
                }
            }
        }
    }

    private class Run(val start: Int, val end: Int, val spacing: Float, val image: ReplacementSpan?)

    private fun shifts(view: TextView, index: Int): FloatArray {
        val rtl = source.getParagraphDirection(index) == DIR_RIGHT_TO_LEFT
        val aligned = view.alignmentFraction(source, index, rtl)
        val end = source.getLineVisibleEnd(index)
        var start = source.getLineStart(index)
        if (start >= end) return floatArrayOf()
        val runs = ArrayList<Run>()
        val p = TextPaint()
        while (start < end) {
            val to = copy.nextSpanTransition(start, end, MetricAffectingSpan::class.java)
            p.set(source.paint)
            var image: ReplacementSpan? = null
            for (span in copy.getSpans(start, to, MetricAffectingSpan::class.java)) {
                if (span is ReplacementSpan && span !is SpacedWord) image = span else span.updateMeasureState(p)
            }
            inkMargin = maxOf(inkMargin, 2f * p.textSize + abs(p.baselineShift))
            val space = if (image == null && p.letterSpacing != 0f && LetterSpacing.applies(original, start, to))
                p.letterSpacing * p.textSize * p.textScaleX else 0f
            runs += Run(start, to, space, image)
            start = to
        }
        val first = runs.first().spacing
        if (runs.all { it.spacing == first }) return floatArrayOf(LetterSpacing.shift(first, rtl, aligned))

        // Restore the half-space trimmed at the start, then align the full width. Each run
        // still has its own leading half to remove. An unspaced run has no half to remove.
        val last = runs.last().spacing
        val origin = if (LetterSpacing.trimsEdges) (first - aligned * (first + last)) / 2f else 0f
        val offsets = linkedSetOf<Float>()
        for (run in runs) {
            val dx = if (rtl) run.spacing / 2f - origin else origin - run.spacing / 2f
            offsets += dx
            if (run.image == null) {
                copy.setSpan(Ink(dx), run.start, run.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                copy.removeSpan(run.image)
                copy.setSpan(Image(run.image, dx), run.start, run.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return offsets.toFloatArray()
    }

    private inner class Ink(private val dx: Float) : CharacterStyle() {
        override fun updateDrawState(tp: TextPaint) {
            if (active != dx) {
                tp.alpha = 0
                tp.bgColor = 0
                tp.clearShadowLayer()
            }
        }
    }

    private inner class Image(private val span: ReplacementSpan, private val dx: Float) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?) =
            span.getSize(paint, original, start, end, fm)

        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            if (active == dx) span.draw(canvas, original, start, end, x, top, y, bottom, paint)
        }
    }

    override fun getLineForVertical(vertical: Int) = line
    override fun getLineCount() = source.lineCount
    override fun getLineTop(line: Int) = source.getLineTop(line)
    override fun getLineDescent(line: Int) = source.getLineDescent(line)
    override fun getLineStart(line: Int) = source.getLineStart(line)
    override fun getParagraphDirection(line: Int) = source.getParagraphDirection(line)
    override fun getLineContainsTab(line: Int) = source.getLineContainsTab(line)
    override fun getLineDirections(line: Int): Directions = source.getLineDirections(line)
    override fun getTopPadding() = source.topPadding
    override fun getBottomPadding() = source.bottomPadding
    override fun getEllipsisStart(line: Int) = source.getEllipsisStart(line)
    override fun getEllipsisCount(line: Int) = source.getEllipsisCount(line)
}
