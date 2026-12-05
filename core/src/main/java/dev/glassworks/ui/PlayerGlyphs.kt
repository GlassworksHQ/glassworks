/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.graphics.Canvas
import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * The players' glyphs the video and music panes share (Play, Pause, Close, the note), drawn on a 24-unit grid
 * centered on (cx, cy) at [size] px: drawn for Glassworks, nothing taken from another player. Strokes are 1.8 units, as
 * the panel's other icons. The video pane draws its own (skip, volume, cast) on the same grid with [grid], [stroke]
 * and [fill].
 */
object PlayerGlyphs {
    private val path = Path()
    private val rect = RectF()

    inline fun grid(c: Canvas, cx: Float, cy: Float, size: Float, block: () -> Unit) {
        c.save()
        c.translate(cx - size / 2, cy - size / 2)
        c.scale(size / 24f, size / 24f)
        block()
        c.restore()
    }

    fun stroke(p: Paint, color: Int) = p.apply {
        reset(); isAntiAlias = true; style = Paint.Style.STROKE; strokeWidth = 1.8f
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; this.color = color
    }

    fun fill(p: Paint, color: Int) = p.apply { reset(); isAntiAlias = true; style = Paint.Style.FILL; this.color = color }

    fun play(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, p: Paint) = grid(c, cx, cy, size) {
        path.reset(); path.moveTo(7.5f, 4.8f); path.lineTo(19.5f, 12f); path.lineTo(7.5f, 19.2f); path.close()
        fill(p, color); p.pathEffect = CornerPathEffect(1.6f)
        c.drawPath(path, p)
        p.pathEffect = null
    }

    fun pause(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, p: Paint) = grid(c, cx, cy, size) {
        fill(p, color)
        rect.set(6f, 5f, 10f, 19f); c.drawRoundRect(rect, 1.4f, 1.4f, p)
        rect.set(14f, 5f, 18f, 19f); c.drawRoundRect(rect, 1.4f, 1.4f, p)
    }

    fun close(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, p: Paint) = grid(c, cx, cy, size) {
        stroke(p, color); p.strokeWidth = 2f
        c.drawLine(6.5f, 6.5f, 17.5f, 17.5f, p); c.drawLine(17.5f, 6.5f, 6.5f, 17.5f, p)
    }

    /** The card's picture when there is no cover: a note. */
    fun note(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, p: Paint) = grid(c, cx, cy, size) {
        stroke(p, color)
        c.drawLine(9f, 17f, 9f, 5.5f, p); path.reset(); path.moveTo(9f, 5.5f); path.lineTo(19f, 4f); path.lineTo(19f, 15.5f)
        c.drawPath(path, p)
        fill(p, color); c.drawCircle(6.6f, 17.2f, 2.6f, p); c.drawCircle(16.6f, 15.7f, 2.6f, p)
    }
}
