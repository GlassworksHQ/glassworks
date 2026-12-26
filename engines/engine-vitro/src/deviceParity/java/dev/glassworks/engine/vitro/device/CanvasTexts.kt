/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.view.View

/**
 * The texts a view draws on its own canvas (a thermostat's dial, a gauge's value, a tapped chart's box), read by having it
 * draw once more on a canvas that writes them down: each with its place, size and paint, as drawn (#4409). No view
 * has to report anything, so what's read can't differ from what's drawn.
 *
 * A text drawn under a rotation or outside the clip isn't read. A layer's own opacity isn't in the paint's color.
 */
internal object CanvasTexts {
    /** One drawn text, in the view's px: [paint] at the size it's drawn, [left] to [right] around its characters. */
    class Drawn(val text: String, val left: Float, val right: Float, val baseline: Float, val paint: TextPaint)

    /** What [view] draws, in the order it draws it. */
    fun read(view: View): List<Drawn> {
        if (view.width <= 0 || view.height <= 0) return emptyList()
        // Only the bounds and the clip are read, so a byte a pixel does.
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ALPHA_8)
        return try {
            Recorder(bitmap).also(view::draw).texts
        } finally {
            bitmap.recycle()
        }
    }

    private class Recorder(bitmap: Bitmap) : Canvas(bitmap) {
        val texts = ArrayList<Drawn>()
        private val at = Matrix()
        private val values = FloatArray(9)

        private fun note(whole: String, x: Float, y: Float, paint: Paint) {
            // White space at either end isn't part of what the web probe reads, and moves the start.
            val start = whole.indexOfFirst { !blank(it) }
            if (start < 0 || Color.alpha(paint.color) == 0) return
            val end = whole.indexOfLast { !blank(it) } + 1
            @Suppress("DEPRECATION")
            getMatrix(at)
            at.getValues(values)
            if (values[Matrix.MSKEW_X] != 0f || values[Matrix.MSKEW_Y] != 0f) return
            val wide = paint.measureText(whole)
            val from = when (paint.textAlign) {
                Paint.Align.CENTER -> x - wide / 2
                Paint.Align.RIGHT -> x - wide
                else -> x
            }
            val fm = paint.fontMetrics
            // What leads a right-to-left line stands at its right.
            val rtl = TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(whole, 0, whole.length)
            val before = if (rtl) paint.measureText(whole, end, whole.length) else paint.measureText(whole, 0, start)
            val box = RectF(from + before, y + fm.ascent, 0f, y + fm.descent)
            box.right = box.left + paint.measureText(whole, start, end)
            if (box.width() <= 0f || quickReject(box, EdgeType.AA)) return
            at.mapRect(box)
            val scaled = TextPaint().apply { set(paint); textAlign = Paint.Align.LEFT; textSize = paint.textSize * values[Matrix.MSCALE_Y] }
            texts += Drawn(whole.substring(start, end), box.left, box.right, y * values[Matrix.MSCALE_Y] + values[Matrix.MTRANS_Y], scaled)
        }

        private fun blank(c: Char) = c.isWhitespace() || c == '\u00A0' || c == '\u200E' || c == '\u200F'

        override fun drawText(text: CharArray, index: Int, count: Int, x: Float, y: Float, paint: Paint) = note(String(text, index, count), x, y, paint)
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) = note(text, x, y, paint)
        override fun drawText(text: String, start: Int, end: Int, x: Float, y: Float, paint: Paint) = note(text.substring(start, end), x, y, paint)
        override fun drawText(text: CharSequence, start: Int, end: Int, x: Float, y: Float, paint: Paint) = note(text.substring(start, end), x, y, paint)
        override fun drawTextRun(text: CharArray, index: Int, count: Int, contextIndex: Int, contextCount: Int, x: Float, y: Float, isRtl: Boolean, paint: Paint) =
            note(String(text, index, count), x, y, paint)
        override fun drawTextRun(text: CharSequence, start: Int, end: Int, contextStart: Int, contextEnd: Int, x: Float, y: Float, isRtl: Boolean, paint: Paint) =
            note(text.substring(start, end), x, y, paint)
    }
}
