/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.text.BoringLayout
import android.text.Layout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GeckoUnderlineText
import dev.glassworks.engine.vitro.ui.TextCast
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * A Markdown block's text that wraps, broken where GeckoView breaks it (#3612). In a cell a fraction of a px wide the page
 * has that fraction for a line and a view doesn't: "Line 1" is 56.15 px, fits the 56.5 px of a card in a horizontal stack
 * at 150 CSS px, and wrapped in the view's 56.
 *
 * The lines are laid out in the exact width rounded up, and stay when none is wider than the exact width; else in it
 * rounded down. The view keeps its width either way. All its lines share that one choice, so a text with one line that
 * needs the fraction and another as wide as the rounded-up width, wider than the exact one, still wraps the first a word
 * early.
 */
internal class MdWrapText(context: Context) : GeckoUnderlineText(context) {
    /** Whether the last measure was in a width with a fraction, whose lines are checked against it. */
    private var fractional = false

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        // TextView lays a new text out in the last layout's width when it keeps its height, without a measure.
        if (fractional) requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = MeasureSpec.getSize(widthMeasureSpec)
        val exact = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) ExactOrigin.exactWidthOf(this, size) else null
        fractional = exact != null && abs(exact - size) >= TOLERANCE_PX
        if (exact == null || !fractional) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // The wider width first: it's the one that stays, so most texts are laid out once.
        super.onMeasure(MeasureSpec.makeMeasureSpec(ceil(exact - TOLERANCE_PX).toInt(), MeasureSpec.EXACTLY), heightMeasureSpec)
        if (widestLine() > exact - compoundPaddingLeft - compoundPaddingRight + TOLERANCE_PX) {
            super.onMeasure(MeasureSpec.makeMeasureSpec(floor(exact).toInt(), MeasureSpec.EXACTLY), heightMeasureSpec)
        }
        setMeasuredDimension(size, measuredHeight)
    }

    /** The widest line, unrounded: a [BoringLayout] answers its one line's width in whole px. */
    private fun widestLine(): Float = when (val l = layout) {
        null -> 0f
        is BoringLayout -> Layout.getDesiredWidth(l.text, paint)
        else -> (0 until l.lineCount).maxOfOrNull(l::getLineMax) ?: 0f
    }

    private companion object {
        /** Under an app unit (1/60 CSS px): what float sums of a line's advances are off by. */
        const val TOLERANCE_PX = 0.02f
    }
}

/** A run's color, opaque while its sharp `text-shadow` is drawn ([TextCast.ink]). */
internal class MdInkSpan(color: Int) : ForegroundColorSpan(color) {
    override fun updateDrawState(paint: TextPaint) {
        paint.color = TextCast.ink(foregroundColor)
    }
}
