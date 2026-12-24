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

    /** Main thread. */
    fun say(text: String) { line.text = text }

    /** Any thread. */
    fun show(picture: Picture) = preview.show(picture)

    private class Preview(context: Context, private val radius: Float, private val mirrored: Boolean) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = 0x14ffffff }
        @Volatile private var bitmap: Bitmap? = null

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val w = MeasureSpec.getSize(widthSpec)
            // 4:3 when there's room, less on a short panel, so the line under it stays on the card.
            val room = if (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(heightSpec)
            setMeasuredDimension(w, minOf(w * 3 / 4, room, (resources.displayMetrics.heightPixels * 0.55f).toInt()))
        }

        fun show(picture: Picture) {
            val pixels = IntArray(picture.luma.size) { (picture.luma[it].toInt() and 0xFF) * 0x010101 or BLACK }
            bitmap = Bitmap.createBitmap(pixels, picture.width, picture.height, Bitmap.Config.ARGB_8888)
            postInvalidate()
        }

        override fun onDraw(canvas: Canvas) {
            bitmap?.let { b ->
                // It fills the frame, cut at the sides, and turned like a mirror so a hand moves the way it looks.
                val scale = maxOf(width / b.width.toFloat(), height / b.height.toFloat())
                paint.color = BLACK
                paint.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    setLocalMatrix(Matrix().apply {
                        setScale(if (mirrored) -scale else scale, scale)
                        postTranslate((width + (if (mirrored) 1 else -1) * b.width * scale) / 2, (height - b.height * scale) / 2)
                    })
                }
            }
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
        }

        private companion object { const val BLACK = 0xff000000.toInt() }
    }
}
