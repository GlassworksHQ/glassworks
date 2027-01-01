/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Canvas
import android.view.Gravity
import android.widget.TextView

/** [ShowsInkPastLine.inkPast] for a text no box clips (CSS's `overflow: visible`, or `overflow-x: clip`). */
internal const val INK_FREE = 1 shl 14

/**
 * A text whose letters may show above and below its line box. A CSS line of `line-height: 1` is shorter than its font:
 * the tail of a "g" or a "y" hangs out of it, and shows as far as the element's own box lets it (its padding when it's
 * `overflow: hidden`, everywhere when it isn't). A TextView is as tall as its line and clips its text there, which cut
 * the tails off (#4002, #4003). The views around it must let it through too (`clipChildren`, `clipToPadding`).
 */
internal interface ShowsInkPastLine {
    /** How far past the view's top and bottom the letters show, in device px: 0 clips at the view, as TextView does. */
    var inkPast: Int
}

/** Shows this text's letters [px] device px past its line ([ShowsInkPastLine]). */
internal fun TextView.showInkPast(px: Int) {
    (this as? ShowsInkPastLine)?.inkPast = px
}

/**
 * Draws this view's laid-out text where TextView does, or [shift] px from its content's top, clipped where TextView
 * clips it across (or at [clipRight], or [side] px further out) and [past] px above and below the view. False with no layout yet: nothing drawn.
 */
internal fun TextView.drawText(canvas: Canvas, past: Int, shift: Int = 0, clipRight: Float? = null, side: Float = 0f): Boolean {
    val l = layout ?: return false
    paint.color = TextCast.ink(currentTextColor)
    paint.drawableState = drawableState
    val save = canvas.save()
    canvas.clipRect(
        compoundPaddingLeft + scrollX - side, (scrollY - past).toFloat(),
        clipRight ?: (width - compoundPaddingRight + scrollX + side), (scrollY + height + past).toFloat(),
    )
    val spare = if (shift != 0) 0 else height - extendedPaddingTop - extendedPaddingBottom - l.height
    val down = if (spare <= 0) 0 else when (gravity and Gravity.VERTICAL_GRAVITY_MASK) {
        Gravity.TOP -> 0
        Gravity.BOTTOM -> spare
        else -> spare shr 1
    }
    canvas.translate(compoundPaddingLeft.toFloat(), (extendedPaddingTop + down + shift).toFloat())
    drawCssLayout(canvas, l)
    canvas.restoreToCount(save)
    return true
}

/** A plain TextView that can show its letters past its line ([ShowsInkPastLine]). Built in code only. */
internal class InkText(context: Context) : CssWrapText(context), ShowsInkPastLine {
    override var inkPast = 0
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val reach = cast?.reach ?: 0f
        if (inkPast == 0 || !drawText(canvas, inkPast, side = reach)) super.onDraw(canvas)
    }

    /** A see-through text (`alpha`) with a layer of its own is cut at the view; a line's letters don't overlap. */
    override fun hasOverlappingRendering(): Boolean = inkPast == 0 && super.hasOverlappingRendering()
}
