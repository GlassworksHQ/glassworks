/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.view.Gravity
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan

/** How far [view]'s one line is drawn from where Android puts it ([GeckoCutText.lineBoxShiftPx] says why). */
internal class LineBoxShift(private val view: TextView) {
    fun px(normal: NormalLine): Int {
        val l = view.layout ?: return 0
        if (l.lineCount != 1 || view.gravity and Gravity.VERTICAL_GRAVITY_MASK != Gravity.CENTER_VERTICAL) return 0
        val box = view.height - view.extendedPaddingTop - view.extendedPaddingBottom
        if (box <= 0) return 0
        val baseline = l.getLineBaseline(0)
        if (normal.line > 0) {
            if (shiftLayout === l && shiftBaseline == baseline && shiftHeight == l.height && shiftBox == box &&
                shiftSize == view.paint.textSize && shiftFace === view.paint.typeface &&
                shiftPadLeft == view.compoundPaddingLeft && shiftPadRight == view.compoundPaddingRight) return shift
            // Match Gecko's `line-height: normal` baseline inside the content box instead of TextView's int centering.
            shift = normal.above - baseline
            shiftLayout = l
            shiftBaseline = baseline
            shiftHeight = l.height
            shiftBox = box
            shiftSize = view.paint.textSize
            shiftFace = view.paint.typeface
            shiftPadLeft = view.compoundPaddingLeft
            shiftPadRight = view.compoundPaddingRight
            return shift
        }
        if (l.height <= box) return 0
        // Drawn every frame: the answer is kept for this layout, box and font.
        // TextView reuses one BoringLayout across texts, so the layout's own baseline and height are in the key:
        // includeFontPadding, or (Android 13 and later) a taller fallback glyph in the new text, moves them.
        if (shiftLayout === l && shiftBaseline == baseline && shiftHeight == l.height && shiftBox == box &&
            shiftSize == view.paint.textSize && shiftFace === view.paint.typeface &&
            shiftPadLeft == view.compoundPaddingLeft && shiftPadRight == view.compoundPaddingRight) return shift
        shift = 0
        if (view.compoundDrawables.none { it != null }) {
            view.paint.getFontMetrics(shiftMetrics)
            val (a, d) = CssLineBoxSpan.geckoAscentDescent(-shiftMetrics.ascent, shiftMetrics.descent, view.paint.textSize)
            if (a + d - box > 1 || fallbackGrew(l, view)) shift = kotlin.math.floor((box - a - d) / 2f + a + 0.5f).toInt() - baseline
        }
        shiftLayout = l
        shiftBaseline = baseline
        shiftHeight = l.height
        shiftBox = box
        shiftSize = view.paint.textSize
        shiftFace = view.paint.typeface
        shiftPadLeft = view.compoundPaddingLeft
        shiftPadRight = view.compoundPaddingRight
        return shift
    }

    /** The next [px] works it out anew. */
    fun forget() { shiftLayout = null }

    /** [px]'s last answer, and what it was for (a compound drawable changes the compound paddings). */
    private var shift = 0
    private var shiftLayout: Layout? = null
    private var shiftBaseline = 0
    private var shiftHeight = 0
    private var shiftBox = 0
    private var shiftSize = 0f
    private var shiftFace: Typeface? = null
    private var shiftPadLeft = 0
    private var shiftPadRight = 0
    private val shiftMetrics = Paint.FontMetrics()
}
