/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Region
import android.text.Layout
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import android.text.style.UpdateAppearance
import android.widget.TextView
import dev.glassworks.platform.Platform
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Text Vitro underlines as GeckoView does ([GeckoUnderline]). It draws nothing itself, so Android's own underline stays
 * off; [color] is the decorating element's `color`.
 */
class GeckoUnderlineSpan(val color: Int) : CharacterStyle(), UpdateAppearance {
    override fun updateDrawState(tp: TextPaint) = Unit
}

/** A TextView whose whole text [GeckoUnderline.draw] can underline. */
internal interface UnderlinesAll {
    /** Underlines the whole text in the text's color, as a link's `text-decoration: underline` does. */
    val underlineAll: Boolean
}

/** A TextView that draws its [GeckoUnderlineSpan]s, or with [underlineAll] all its text, as GeckoView underlines. */
open class GeckoUnderlineText(context: Context) : CastingText(context), UnderlinesAll {
    override var underlineAll = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** The widest of the lines it's broken into, px (0: not broken): a piece too long for the room runs past it in one, as in CSS. */
    internal var widestLine = 0
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val least = widestLine + compoundPaddingLeft + compoundPaddingRight
        val narrow = widestLine > 0 && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && MeasureSpec.getSize(widthMeasureSpec) < least
        super.onMeasure(if (narrow) MeasureSpec.makeMeasureSpec(least, MeasureSpec.EXACTLY) else widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDraw(canvas: Canvas) {
        // The underlines' own shadow lies under the letters.
        if (cast?.shapes == true) GeckoUnderline.draw(this, canvas, shadows = true)
        super.onDraw(canvas)
        if (!TextCast.sharpPass) GeckoUnderline.draw(this, canvas)
    }
}

/** A [GeckoCutText] that is a link, all of it underlined. */
internal class UnderlinedCutText(context: Context) : GeckoCutText(context), UnderlinesAll {
    override val underlineAll = true

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        GeckoUnderline.draw(this, canvas)
    }
}

/**
 * `text-decoration: underline` as GeckoView, the panels' web engine, draws it (the defaults HA's pages keep:
 * `text-decoration-thickness`, `text-underline-offset` and `-position` auto, `text-decoration-skip-ink: auto`).
 *
 * - **Where:** the font's underline (its `post` table, gfxFT2FontBase.cpp), at least 1 px under the baseline and
 *   1/16 em (`ComputeDecorationLineOffset`, nsTextFrame.cpp), and lifted into the descent when it would pass it
 *   (`gfxFont::SanitizeMetrics`). The line's top is the baseline less that offset rounded to a device pixel
 *   (`GetTextDecorationRectInternal`, nsCSSRendering.cpp): Roboto's 1.54 px at 21 px puts it 2 px down.
 * - **How thick:** the font's thickness, truncated to whole device pixels and never under one (`SnapBorderWidth`):
 *   one pixel, crisp, where Android's own underline straddles two at a fractional offset.
 * - **Skip ink:** where a glyph's outline crosses the line's band (padded by a quarter of the thickness, at most
 *   0.75 CSS px, when it is thicker than 1 CSS px), the line stops short of it by the thickness, at least 1 CSS px and
 *   at most a fifth of the font size, and a piece shorter than half that (or 1 px) is dropped
 *   (`PaintDecorationLine`, `SkipInk`, `GetPositioning`, nsCSSRendering.cpp). So "Help" underlines with a gap
 *   around the "p".
 *
 * Text a [ReplacementSpan] draws (an icon, an image) is an atomic inline in CSS and gets no underline.
 */
object GeckoUnderline {
    /** Roboto's underline (post table: -150 and 100 of 2048 units) where Android can't read the font's own. */
    private const val ROBOTO_POSITION_EM = 150f / 2048f
    private const val ROBOTO_THICKNESS_EM = 100f / 2048f

    /** How finely a glyph's outline is sampled against the line's band, in steps per device pixel. */
    private const val SAMPLES = 8f

    /** The line's geometry for text in [paint], in device px from the baseline (down is positive). */
    internal class Line(
        /** The font's underline top under the baseline, unrounded: where skip ink measures glyphs. */
        val offset: Float,
        /** The drawn line's top under a whole-pixel baseline. */
        val top: Int,
        val thickness: Int,
    )

    internal fun lineFor(paint: Paint): Line {
        val size = paint.textSize
        val position: Float
        val rawThickness: Float
        if (Platform.hasPaintUnderlineMetrics) {
            position = paint.underlinePosition
            rawThickness = paint.underlineThickness
        } else {
            position = ROBOTO_POSITION_EM * size
            rawThickness = ROBOTO_THICKNESS_EM * size
        }
        // gfxFont's metrics are y-up: the underline's top at -position, at least 1 px under the baseline.
        var underlineSize = max(1f, rawThickness)
        var underlineOffset = min(-position, -1f)
        val maxDescent = ceil(paint.fontMetrics.descent)
        if (underlineSize - underlineOffset > maxDescent) {
            if (underlineSize > maxDescent) underlineSize = max(maxDescent, 1f)
            underlineOffset = underlineSize - maxDescent
        }
        underlineOffset = min(underlineOffset, -size / 16f)
        val thickness = max(1, underlineSize.toInt())
        return Line(-underlineOffset, -floor(underlineOffset + 0.5f).toInt(), thickness)
    }

    /** Draws [view]'s underlines over its text, in the coordinates [TextView.onDraw] draws in. [shadows]: their `text-shadow` instead. */
    fun draw(view: TextView, canvas: Canvas, shadows: Boolean = false) {
        val layout = view.layout ?: return
        val text = layout.text
        val all = (view as? UnderlinesAll)?.underlineAll == true
        val runs = ArrayList<Triple<Int, Int, Int>>()
        if (all) {
            runs += Triple(0, text.length, view.currentTextColor)
        } else if (text is Spanned) {
            val spans = text.getSpans(0, text.length, GeckoUnderlineSpan::class.java)
            if (spans.isEmpty()) return
            spans.sortBy { text.getSpanStart(it) }
            for (s in spans) {
                val start = text.getSpanStart(s)
                val end = text.getSpanEnd(s)
                if (start >= end) continue
                // One element's runs (a bold word in a link) are one decoration, as GeckoView draws it.
                val last = runs.lastOrNull()
                if (last != null && last.second == start && last.third == s.color) runs[runs.size - 1] = Triple(last.first, end, s.color)
                else runs += Triple(start, end, s.color)
            }
        }
        if (runs.isEmpty()) return
        val density = view.resources.displayMetrics.density
        val cast = if (shadows) (view as? CastingText)?.cast else null
        val reach = cast?.reach ?: 0f
        canvas.save()
        val big = view.height.toFloat() + 10_000f
        canvas.clipRect(
            view.compoundPaddingLeft + view.scrollX - reach, -big,
            view.width - view.compoundPaddingRight + view.scrollX + reach, big,
        )
        canvas.translate(view.totalPaddingLeft.toFloat(), view.totalPaddingTop.toFloat())
        val painter = Painter(view.paint, text, layout, density, cast)
        for (line in 0 until layout.lineCount) {
            val lineStart = layout.getLineStart(line)
            val visibleEnd = layout.getLineVisibleEnd(line)
            for ((start, end, color) in runs) {
                val a = max(start, lineStart)
                val b = min(end, visibleEnd)
                if (a < b) painter.drawRun(canvas, line, a, b, color)
            }
        }
        canvas.restore()
    }

    private class Painter(private val base: TextPaint, private val text: CharSequence, private val layout: Layout, density: Float, private val cast: TextCast?) {
        private val oneCssPx = density
        private val string = text.toString()
        private val wp = TextPaint()
        private val fill = Paint().apply { style = Paint.Style.FILL }
        private val path = Path()
        private val scale = Matrix().apply { setScale(SAMPLES, SAMPLES) }
        private val region = Region()
        private val clip = Region()

        /** [wp] as the text draws at [i]: the view's paint with the spans there applied. */
        private fun paintAt(i: Int): TextPaint {
            wp.set(base)
            if (text is Spanned) {
                for (s in text.getSpans(i, i + 1, CharacterStyle::class.java)) {
                    if (s is MetricAffectingSpan) s.updateMeasureState(wp)
                    s.updateDrawState(wp)
                }
            }
            return wp
        }

        private fun replaced(i: Int): Boolean =
            text is Spanned && text.getSpans(i, i + 1, ReplacementSpan::class.java).isNotEmpty()

        /** The underline of [a]..[b] on [line], split around atomic inlines. */
        fun drawRun(canvas: Canvas, line: Int, a: Int, b: Int, color: Int) {
            var i = a
            while (i < b) {
                if (replaced(i)) { i++; continue }
                var j = i
                while (j < b && !replaced(j)) j++
                drawPiece(canvas, line, i, j, color)
                i = j
            }
        }

        private fun drawPiece(canvas: Canvas, line: Int, a: Int, b: Int, color: Int) {
            val p = paintAt(a)
            val geometry = lineFor(p)
            val baseline = layout.getLineBaseline(line)
            val ellipsisCount = layout.getEllipsisCount(line)
            val ellipsisAt = layout.getLineStart(line) + layout.getEllipsisStart(line)
            val ellipsized = ellipsisCount > 0 && b > ellipsisAt
            val textEnd = if (ellipsized) max(a, ellipsisAt) else b
            val x0 = layout.getPrimaryHorizontal(a)
            val x1 = when {
                ellipsized -> layout.getPrimaryHorizontal(ellipsisAt) + p.measureText("…")
                // It goes on in the next line: up to this one's end, the left in a right-to-left paragraph.
                b < text.length && layout.getLineForOffset(b) != line ->
                    layout.getLineLeft(line) + if (layout.getParagraphDirection(line) == Layout.DIR_RIGHT_TO_LEFT) 0f else layout.getLineMax(line)
                else -> layout.getPrimaryHorizontal(b)
            }
            val left = min(x0, x1)
            val right = max(x0, x1)
            val thickness = geometry.thickness.toFloat()
            // The band glyphs are measured in: the font's line, padded when it is thicker than 1 CSS px.
            val pad = if (thickness > oneCssPx) min(0.25f * thickness, 0.75f * oneCssPx) else 0f
            val bandTop = baseline + geometry.offset - pad
            val bandBottom = baseline + geometry.offset + thickness + pad
            val intercepts = ArrayList<FloatArray>()
            var i = a
            while (i < textEnd) {
                val n = Character.charCount(Character.codePointAt(string, i))
                if (!Character.isWhitespace(Character.codePointAt(string, i))) {
                    val gp = paintAt(i)
                    val adv = gp.measureText(string, i, i + n)
                    val h = layout.getPrimaryHorizontal(i)
                    val x = if (layout.isRtlCharAt(i)) h - adv else h
                    path.rewind()
                    gp.getTextPath(string, i, i + n, x, baseline.toFloat(), path)
                    path.transform(scale)
                    clip.set(
                        floor((x - adv) * SAMPLES).toInt(), floor(bandTop * SAMPLES).toInt(),
                        ceil((x + 2 * adv + gp.textSize) * SAMPLES).toInt(), ceil(bandBottom * SAMPLES).toInt(),
                    )
                    if (region.setPath(path, clip)) {
                        val r = region.bounds
                        intercepts += floatArrayOf(r.left / SAMPLES, r.right / SAMPLES)
                    }
                }
                i += n
            }
            fill.color = color
            if (cast != null) {
                cast.shape(fill)
                // A blurred shadow alone, as good as: the line itself comes over the letters.
                if (!TextCast.sharpPass) fill.color = (color and 0xFFFFFF) or (1 shl 24)
            }
            val top = (baseline + geometry.top).toFloat()
            val bottom = top + geometry.thickness
            if (intercepts.isEmpty()) {
                canvas.drawRect(floor(left + 0.5f), top, floor(right + 0.5f), bottom, fill)
                return
            }
            intercepts.sortBy { it[0] }
            // SkipInk: the pieces between intercepts, each kept `padding` clear of the glyphs on both sides.
            val padding = min(max(thickness, oneCssPx), p.textSize / 5f)
            val drawStart = left - padding
            val drawEnd = right + padding
            for (k in 0..intercepts.size) {
                val start = if (k == 0) drawStart else max(intercepts[k - 1][1], drawStart)
                val end = if (k == intercepts.size) drawEnd else min(intercepts[k][0], drawEnd)
                val width = end - start - 2 * padding
                if (width < max(padding * 0.5f, 1f)) continue
                val x = start + padding
                canvas.drawRect(floor(x + 0.5f), top, floor(x + width + 0.5f), bottom, fill)
            }
        }
    }
}
