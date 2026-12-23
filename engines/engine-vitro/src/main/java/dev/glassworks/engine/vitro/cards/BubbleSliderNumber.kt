/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.view.View
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.floor

/**
 * The number a finger slides to (`.bubble-range-value`), over the card while it slides: 14 px from its end and 6 px in, at
 * its start or in its middle ([side]). As large as the card and drawn by itself, so a new number is only drawn again. In
 * a text view each asked the whole page for a layout, a third of a frame's time on a wall panel.
 */
@SuppressLint("ViewConstructor")
internal class BubbleSliderNumber(private val ctx: VitroCardContext, size: Float = SIZE, private val side: () -> Side) : View(ctx.context) {
    enum class Side { LEFT, CENTER, RIGHT }

    /** Bubble's text on its line, for its paint and where its baseline is. */
    private val line = BubbleTextLine(ctx, size, 400, scrolling = false)

    init { VitroAccess.notAControl(this); visibility = GONE }

    var text: String = ""
        set(v) { if (field != v) { field = v; invalidate() } }

    var shown: Boolean = false
        set(v) { field = v; visibility = if (v) VISIBLE else GONE }

    override fun onDraw(canvas: Canvas) {
        val gap = GAP * ctx.dp
        val wide = line.paint.measureText(text)
        val x = when (side()) {
            Side.LEFT -> gap
            Side.CENTER -> (width - wide) / 2f
            Side.RIGHT -> width - gap - wide
        }
        val top = (height - LINE * ctx.dp * ctx.theme.fontScale) / 2f
        canvas.drawText(text, x, floor(top + line.exactBaseline() + 0.5f), line.paint)
    }

    private companion object {
        const val SIZE = 14f
        const val LINE = 18f
        const val GAP = 20f
    }
}
