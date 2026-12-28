/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.shard.ShardTheme

/** What the camera sees, in grey, and a line on what to do. */
internal class ScanView(context: Context, theme: ShardTheme, mirrored: Boolean) : LinearLayout(context) {
    private val preview = Preview(context, theme.cornerRadiusPx / 2, mirrored)
    private val line: TextView = theme.body(context, "").apply { gravity = Gravity.CENTER }

    init {
        orientation = VERTICAL
        val gap = (14 * resources.displayMetrics.density).toInt()
        addView(preview, LayoutParams(-1, 0, 1f))
        addView(line, LayoutParams(-1, -2).apply { topMargin = gap })
    }

    /** Main thread. False while the card waits for room, or the screen is off. */
    var onVisibility: ((Boolean) -> Unit)? = null

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        onVisibility?.invoke(isVisible)
    }

    /** Main thread. */
    fun say(text: String) { line.text = text }

    /** Any thread. */
    fun show(picture: Picture) = preview.show(picture)

    /** Main thread. No picture, until the next one. */
    fun clear() = preview.clear()

    private class Preview(context: Context, private val radius: Float, private val mirrored: Boolean) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val place = Matrix()
        @Volatile private var bitmap: Bitmap? = null

        // Two pictures in turn, one on the screen while the next is drawn: a small panel hasn't the memory for a new one
        // eight times a second. The camera's thread.
        private val pictures = arrayOfNulls<Bitmap>(2)
        private var next = 0
        private var pixels = IntArray(0)

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val w = MeasureSpec.getSize(widthSpec)
            // 4:3 when there's room, less on a short panel, so the line under it stays on the card.
            val room = if (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(heightSpec)
            setMeasuredDimension(w, minOf(w * 3 / 4, room, (resources.displayMetrics.heightPixels * 0.55f).toInt()))
        }

        fun show(picture: Picture) {
            if (pixels.size != picture.luma.size) pixels = IntArray(picture.luma.size)
            for (n in pixels.indices) pixels[n] = (picture.luma[n].toInt() and 0xFF) * 0x010101 or BLACK
            val b = pictures[next]?.takeIf { it.width == picture.width && it.height == picture.height }
                ?: Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888).also { pictures[next] = it }
            b.setPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
            next = 1 - next
            bitmap = b
            postInvalidate()
        }

        fun clear() {
            bitmap = null
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            paint.shader = null
            paint.color = EMPTY
            bitmap?.let { b ->
                // It fills the frame, cut at the sides, and turned like a mirror so a hand moves the way it looks.
                val scale = maxOf(width / b.width.toFloat(), height / b.height.toFloat())
                paint.color = BLACK
                paint.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    place.setScale(if (mirrored) -scale else scale, scale)
                    place.postTranslate((width + (if (mirrored) 1 else -1) * b.width * scale) / 2, (height - b.height * scale) / 2)
                    setLocalMatrix(place)
                }
            }
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
        }

        private companion object {
            const val BLACK = 0xff000000.toInt()
            const val EMPTY = 0x14ffffff
        }
    }
}
