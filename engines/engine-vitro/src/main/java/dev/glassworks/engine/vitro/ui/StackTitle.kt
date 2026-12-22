/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Canvas
import android.view.View
import android.widget.LinearLayout

/**
 * A stack with a title over its cards (`hui-stack-card`). The title is a plain `h1.card-header`: the browser paints it
 * before anything positioned, so the cards beside the stack are over it, an earlier one's too when what's in it runs past
 * its edge (an area's inline controls over the next column's "Den"). Android draws each stack whole, after the one before
 * it, so a [HorizontalStackRow] whose cards spill draws its stacks' titles itself, first ([titleDrawer]).
 */
internal interface TitledStack {
    /**
     * The row that draws the title before its cards; null: the stack does, over its own. A new one redraws the stack and
     * both rows ([titleMoved]): on hardware each keeps what it last recorded, and the stack itself may not have changed.
     */
    var titleDrawer: HorizontalStackRow?

    /** Draws the title on [canvas], which is at the stack's own top left. */
    fun drawTitle(canvas: Canvas)
}

private fun titleMoved(stack: View, from: HorizontalStackRow?, to: HorizontalStackRow?) {
    if (from === to) return
    stack.invalidate()
    from?.invalidate()
    to?.invalidate()
}

/** [stackHost]'s column over a vertical stack, which keeps the exact heights. Its first child is the title. */
internal class TitledStackColumn(context: Context) : ExactStackColumn(context), TitledStack {
    override var titleDrawer: HorizontalStackRow? = null
        set(value) {
            val was = field
            field = value
            titleMoved(this, was, value)
        }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean =
        if (titleDrawer != null && child === getChildAt(0)) false else super.drawChild(canvas, child, drawingTime)

    override fun drawTitle(canvas: Canvas) {
        super.drawChild(canvas, getChildAt(0) ?: return, drawingTime)
    }
}

/** [stackHost]'s column over any other cards (a grid, a horizontal stack). Its first child is the title. */
internal class TitledColumn(context: Context) : LinearLayout(context), TitledStack {
    override var titleDrawer: HorizontalStackRow? = null
        set(value) {
            val was = field
            field = value
            titleMoved(this, was, value)
        }

    init { orientation = VERTICAL }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean =
        if (titleDrawer != null && child === getChildAt(0)) false else super.drawChild(canvas, child, drawingTime)

    override fun drawTitle(canvas: Canvas) {
        super.drawChild(canvas, getChildAt(0) ?: return, drawingTime)
    }
}
