/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.text.BoringLayout
import android.text.Layout
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GeckoUnderlineText
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * A Markdown block's text that wraps, broken where GeckoView breaks it (#3612). In a cell a fraction of a px wide the page
 * has that fraction for a line and a view doesn't: "Line 1" is 56.15 px, fits the 56.5 px of a card in a horizontal stack
 * at 150 CSS px, and wrapped in the view's 56.
 *
 * The lines are laid out in the exact width rounded up, and stay when none is wider than the exact width; else in it
 * rounded down. The view keeps its width either way. Still wrong: a text with one line that needs the fraction and
 * another that, in the wider box, takes a word that doesn't fit the exact width. It's laid out in the narrower box, and
 * the first line wraps early.
 */
internal class MdWrapText(context: Context) : GeckoUnderlineText(context) {
    /** Whether the lines are laid out in another width than the view's. */
    private var otherWidth = false

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        // TextView lays a new text out in the last layout's width when it keeps its height, without a measure.
        if (otherWidth) requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        otherWidth = false
        val size = measuredWidth
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.EXACTLY) return
        val exact = ExactOrigin.exactWidthOf(this, size) ?: return
        if (abs(exact - size) < TOLERANCE_PX) return
        // One line in the narrower box is one in the wider too.
        val wide = ceil(exact - TOLERANCE_PX).toInt()
        if (size < wide && lineCount <= 1) return
        fun layOut(width: Int) {
            if (width != size || otherWidth) super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
            otherWidth = width != size
        }
        layOut(wide)
        if (widestLine() > exact - compoundPaddingLeft - compoundPaddingRight + TOLERANCE_PX) layOut(floor(exact).toInt())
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
