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
 * The players' glyphs the video and music panes and the audio halo share (Play, Pause, Close, skip, previous and next,
 * volume, the sources), drawn on a 24-unit grid centered on (cx, cy) at [size] px: drawn for Glassworks, nothing taken
 * from another player. Strokes are 1.8 units, as the panel's other icons. A pane draws its own on the same grid with
 * [grid], [stroke] and [fill].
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

    /** A round arrow with 10 in it: back ([forward] false) or forward. */
    fun skip(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, forward: Boolean, p: Paint, text: Paint) = grid(c, cx, cy, size) {
        stroke(p, color)
        if (!forward) { c.save(); c.scale(-1f, 1f, 12f, 12f) }
        rect.set(3.5f, 3.5f, 20.5f, 20.5f)
        c.drawArc(rect, -60f, 300f, false, p)
        path.reset(); path.moveTo(16.2f, 1.6f); path.lineTo(16.3f, 5.1f); path.lineTo(12.9f, 5.6f)
        c.drawPath(path, p)
        if (!forward) c.restore()
        text.color = color
        text.textSize = 8.2f
        text.textAlign = Paint.Align.CENTER
        c.drawText("10", 12f, 12f - (text.ascent() + text.descent()) / 2, text)
    }

    /** Previous ([forward] false) or next: a bar and a triangle. */
    fun track(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, forward: Boolean, p: Paint) = grid(c, cx, cy, size) {
        if (!forward) { c.save(); c.scale(-1f, 1f, 12f, 12f) }
        fill(p, color); p.pathEffect = CornerPathEffect(1.2f)
        path.reset(); path.moveTo(6f, 5.5f); path.lineTo(16.5f, 12f); path.lineTo(6f, 18.5f); path.close()
        c.drawPath(path, p)
        p.pathEffect = null
        rect.set(16.8f, 5.5f, 19.2f, 18.5f); c.drawRoundRect(rect, 1.2f, 1.2f, p)
        if (!forward) c.restore()
    }

    fun volume(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, level: Float, muted: Boolean, p: Paint) = grid(c, cx, cy, size) {
        stroke(p, color)
        path.reset(); path.moveTo(3.5f, 9.5f); path.lineTo(7f, 9.5f); path.lineTo(11.5f, 5.5f); path.lineTo(11.5f, 18.5f)
        path.lineTo(7f, 14.5f); path.lineTo(3.5f, 14.5f); path.close()
        c.drawPath(path, p)
        if (muted || level <= 0f) {
            c.drawLine(15.5f, 9.5f, 20.5f, 14.5f, p); c.drawLine(20.5f, 9.5f, 15.5f, 14.5f, p)
            return@grid
        }
        rect.set(10.5f, 8.5f, 17.5f, 15.5f); c.drawArc(rect, -50f, 100f, false, p)
        if (level > 0.5f) { rect.set(9f, 5f, 21f, 19f); c.drawArc(rect, -50f, 100f, false, p) }
    }

    /** Home Assistant as a source: a house. */
    fun home(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, p: Paint) = grid(c, cx, cy, size) {
        stroke(p, color)
        path.reset(); path.moveTo(4f, 11f); path.lineTo(12f, 4f); path.lineTo(20f, 11f)
        path.moveTo(6.5f, 9.5f); path.lineTo(6.5f, 19.5f); path.lineTo(17.5f, 19.5f); path.lineTo(17.5f, 9.5f)
        c.drawPath(path, p)
        rect.set(10f, 13.5f, 14f, 19.5f); c.drawRect(rect, p)
    }

    /** Something cast to the panel: a screen with waves at its corner. */
    fun cast(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, p: Paint) = grid(c, cx, cy, size) {
        stroke(p, color)
        path.reset(); path.moveTo(3.5f, 8f); path.lineTo(3.5f, 6.5f); path.quadTo(3.5f, 5f, 5f, 5f); path.lineTo(19f, 5f)
        path.quadTo(20.5f, 5f, 20.5f, 6.5f); path.lineTo(20.5f, 17.5f); path.quadTo(20.5f, 19f, 19f, 19f); path.lineTo(14f, 19f)
        c.drawPath(path, p)
        rect.set(-0.5f, 11f, 12.5f, 24f); c.drawArc(rect, 270f, 90f, false, p)
        rect.set(-0.5f, 15f, 8.5f, 24f); c.drawArc(rect, 270f, 90f, false, p)
        fill(p, color); c.drawCircle(3.8f, 19.2f, 1.2f, p)
    }

    /** A group of speakers (Music Assistant): two cabinets side by side. */
    fun speakers(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, p: Paint) = grid(c, cx, cy, size) {
        stroke(p, color)
        rect.set(3f, 4.5f, 11f, 19.5f); c.drawRoundRect(rect, 2f, 2f, p)
        rect.set(13f, 4.5f, 21f, 19.5f); c.drawRoundRect(rect, 2f, 2f, p)
        c.drawCircle(7f, 14f, 2.4f, p); c.drawCircle(17f, 14f, 2.4f, p)
        fill(p, color); c.drawCircle(7f, 8f, 1f, p); c.drawCircle(17f, 8f, 1f, p)
    }

    /** A phone (AirPlay's sender). */
    fun phone(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, p: Paint) = grid(c, cx, cy, size) {
        stroke(p, color)
        rect.set(6.5f, 2.5f, 17.5f, 21.5f); c.drawRoundRect(rect, 2.6f, 2.6f, p)
        c.drawLine(10.5f, 18.5f, 13.5f, 18.5f, p)
    }

    /** An upward chevron: pull up. */
    fun chevronUp(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, p: Paint) = grid(c, cx, cy, size) {
        stroke(p, color); p.strokeWidth = 2.2f
        path.reset(); path.moveTo(6f, 15f); path.lineTo(12f, 9f); path.lineTo(18f, 15f)
        c.drawPath(path, p)
    }
}
