/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import kotlin.math.ceil

/** ha-camera-stream-badge.ts backdrop-filter. Only the player's two picture layers contribute,
 * never the overlay, the rest of the sheet or another window. One sample per four CSS pixels
 * makes the 8px Gaussian two samples wide, independent of display density. */
internal class CameraBadgeBackdrop(private val poster: View, private val stream: ViewGroup, dp: Float) {
    private val step = 4f * dp
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val texturePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val transform = Matrix()
    private var tile: Bitmap? = null
    private var video: Bitmap? = null
    private var pixels = IntArray(0)
    private var scratch = IntArray(0)

    fun clear() {
        paint.shader = null
        tile = null
        video = null
    }

    fun draw(canvas: Canvas, badge: View, pill: RectF) {
        if (badge.alpha == 0f || pill.isEmpty) return
        val frame = badge.parent as? ViewGroup ?: return
        // Include three sigma around the pill, extending the player's edge pixels at its bounds.
        val pad = step * RADIUS
        val x = (badge.left - pad).coerceAtLeast(0f)
        val y = (badge.top - pad).coerceAtLeast(0f)
        val w = ceil((minOf(badge.right + pad, frame.width.toFloat()) - x) / step).toInt()
        val h = ceil((minOf(badge.bottom + pad, frame.height.toFloat()) - y) / step).toInt()
        if (w <= 0 || h <= 0) return
        val sample = tile.fit(w, h)
        if (tile !== sample) {
            tile = sample
            pixels = IntArray(w * h)
            scratch = IntArray(w * h)
            paint.shader = BitmapShader(sample, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        sample.eraseColor(Color.BLACK)
        Canvas(sample).apply {
            scale(1f / step, 1f / step)
            translate(-x, -y)
            picture(poster)
            picture(stream)
        }
        sample.getPixels(pixels, 0, w, 0, 0, w, h)
        blur(pixels, scratch, w, h)
        blur(scratch, pixels, h, w)
        sample.setPixels(pixels, 0, w, 0, 0, w, h)
        transform.setScale(step, step)
        transform.postTranslate(x - badge.left, y - badge.top)
        paint.shader.setLocalMatrix(transform)
        canvas.drawRoundRect(pill, pill.height() / 2, pill.height() / 2, paint)
    }

    private fun Bitmap?.fit(w: Int, h: Int) = this?.takeIf { width == w && height == h }
        ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

    private fun Canvas.picture(view: View) {
        if (view.visibility != View.VISIBLE || view.alpha == 0f || view.width <= 0 || view.height <= 0) return
        val saved = save()
        translate(view.left.toFloat(), view.top.toFloat())
        concat(view.matrix)
        if (clipRect(0, 0, view.width, view.height)) when (view) {
            is ViewGroup -> for (i in 0 until view.childCount) picture(view.getChildAt(i))
            // A software canvas cannot draw a TextureView. Ask it for a small copy only
            // when it actually intersects the sample. Never reuse a previous frame on failure.
            is TextureView -> if (view.isAvailable) {
                val target = video.fit(ceil(view.width / step).toInt(), ceil(view.height / step).toInt())
                video = target
                target.eraseColor(Color.TRANSPARENT)
                val frame = try {
                    view.getBitmap(target)
                } catch (_: IllegalStateException) {
                    // The output can disappear between isAvailable and the actual buffer read.
                    null
                }
                frame?.let {
                    scale(view.width.toFloat() / it.width, view.height.toFloat() / it.height)
                    drawBitmap(it, 0f, 0f, texturePaint)
                }
            }
            else -> view.draw(this)
        }
        restoreToCount(saved)
    }

    // Transpose as we go so the same horizontal filter does both passes.
    private fun blur(src: IntArray, dest: IntArray, width: Int, height: Int) {
        for (y in 0 until height) for (x in 0 until width) {
            var r = 256
            var g = 256
            var b = 256
            for (i in WEIGHTS.indices) {
                val pixel = src[y * width + (x + i - RADIUS).coerceIn(0, width - 1)]
                r += Color.red(pixel) * WEIGHTS[i]
                g += Color.green(pixel) * WEIGHTS[i]
                b += Color.blue(pixel) * WEIGHTS[i]
            }
            dest[x * height + y] = Color.rgb(r shr 9, g shr 9, b shr 9)
        }
    }

    private companion object {
        const val RADIUS = 6
        // exp(-x² / 8), normalized to 512 for fixed-point RGB.
        val WEIGHTS = intArrayOf(1, 4, 14, 33, 62, 90, 104, 90, 62, 33, 14, 4, 1)
    }
}
