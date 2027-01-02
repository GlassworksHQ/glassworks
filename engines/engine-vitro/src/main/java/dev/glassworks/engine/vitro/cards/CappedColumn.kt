/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Rect
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A column as tall as its content, at most [capFraction] of what its parent offers and [capBelow] less than it
 * (the dialog's `100vh - 80px`, the sheet's `min(90vh, 100vh - 48px)`), with the sheet's [handle] drawn on top.
 */
@SuppressLint("ViewConstructor")
internal class CappedColumn(private val ctx: VitroCardContext) : LinearLayout(ctx.context) {
    var capFraction = 1f
    var capBelow = 0
    var handle: android.graphics.drawable.Drawable? = null
    private val handleRect = Rect()

    internal fun handleBounds(): Rect? {
        if (handle == null || width <= 0 || height <= 0) return null
        val w = ctx.px(40f)
        val left = (width - w) / 2
        val top = ctx.px(6f)
        handleRect.set(left, top, left + w, top + ctx.px(4f))
        return handleRect
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(heightMeasureSpec)
        val offered = MeasureSpec.getSize(heightMeasureSpec)
        if (mode == MeasureSpec.UNSPECIFIED || mode == MeasureSpec.EXACTLY || offered <= 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cap(offered), MeasureSpec.AT_MOST))
    }

    /** The most it takes of [offered]. */
    fun cap(offered: Int): Int = min((offered * capFraction).roundToInt(), offered - capBelow).coerceAtLeast(0)

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        // ha-bottom-sheet's handle: 40 × 4 px in the divider color, centred on the sheet's top 16 px.
        handle?.let { h ->
            handleBounds()?.let { r ->
                h.setBounds(r)
                h.draw(canvas)
            }
        }
    }
}
