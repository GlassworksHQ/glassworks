/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.CardSpill
import dev.glassworks.engine.vitro.ui.pageRtl
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.ceil

/**
 * A text that wraps as CSS does without `overflow-wrap` or `overflow`: a word wider than the box stays whole on a line of
 * its own, starts at the box's start whatever the `text-align`, and runs past the box and its card. A plain TextView breaks
 * such a word after any letter. Give the text with [showText]; its spans (line boxes, an icon) stay.
 */
internal class WholeWordText(context: Context) : TextView(context) {
    private var whole: CharSequence = ""
    private var wide: List<IntRange> = emptyList()
    private val spill = CardSpill(this)

    /** The lines are lower than their letters (`line-height: 1`): the text shows past its box, which its parent mustn't clip. */
    var tightLines = false

    fun showText(value: CharSequence) {
        whole = value
        wide = emptyList()
        text = value
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val box = MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight
            val now = wordsWiderThan(box)
            if (now != wide) {
                wide = now
                text = if (now.isEmpty()) whole else SpannableStringBuilder(whole).apply {
                    for (w in now) setSpan(WholeWord(), w.first, w.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            updateSpill()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** The parts of the text between two places where a line may end that don't fit in [box] px, without their last spaces. */
    private fun wordsWiderThan(box: Int): List<IntRange> {
        if (box <= 0 || whole.isEmpty()) return emptyList()
        val s = whole.toString()
        if (paint.measureText(s) <= box) return emptyList()
        val found = ArrayList<IntRange>()
        val breaks = BreakIterator.getLineInstance(Locale.ROOT).apply { setText(s) }
        var from = breaks.first()
        var to = breaks.next()
        while (to != BreakIterator.DONE) {
            var end = to
            while (end > from && s[end - 1].isWhitespace()) end--
            if (end > from && paint.measureText(s, from, end) > box) found += from until end
            from = to
            to = breaks.next()
        }
        return found
    }

    private fun updateSpill() = if (wide.isEmpty()) spill.unspill() else spill.spill()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateSpill()
    }

    override fun onDetachedFromWindow() {
        spill.unspill()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val lines = layout
        if (wide.isEmpty() && !tightLines || lines == null) return super.onDraw(canvas)
        // TextView clips its text to its own box.
        paint.color = currentTextColor
        canvas.save()
        canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
        lines.draw(canvas)
        canvas.restore()
    }

    /** One word that Android mustn't break, drawn from the box's start. */
    private inner class WholeWord : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            fm?.let(paint::getFontMetricsInt)
            return ceil(paint.measureText(text, start, end)).toInt()
        }

        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val from = if (pageRtl(this@WholeWordText)) layout.width - paint.measureText(text, start, end) else 0f
            canvas.drawText(text, start, end, from, y.toFloat(), paint)
        }
    }
}
