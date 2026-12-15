/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * ha-bottom-sheet.ts rounds the body, but drawer.styles.js casts --wa-shadow-l from the rectangular
 * drawer. Only the area above its top edge is exposed. Cache one corner, extend its last column
 * across the straight edge and mirror it for the other side. No dashboard pixels are sampled.
 */
internal class DrawerShadow(dark: Boolean, dp: Float) {
    private val paint = Paint()
    private val height: Float

    init {
        val layers = DialogShadow.largeLayers(dark)
        // Four standard deviations from each inset edge is below one alpha level even in dark mode.
        val w = ceil(layers.maxOf { 2 * it.blur - it.spread } * dp).toInt()
        val h = ceil(layers.maxOf { 2 * it.blur - it.dy + it.spread } * dp).toInt()
        height = h.toFloat()
        val opacity = DoubleArray(w * h)
        for (layer in layers) {
            val sigma = layer.blur * dp / 2
            val side = coverage(w, -layer.spread * dp, sigma)
            val top = coverage(h, h + (layer.dy - layer.spread) * dp, sigma)
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                opacity[i] += (1 - opacity[i]) * layer.alpha * top[y] * side[x]
            }
        }
        val pixels = IntArray(w * h) { (opacity[it] * 255).roundToInt() shl 24 }
        val corner = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        paint.shader = BitmapShader(corner, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }

    /** A straight edge has a cumulative normal profile. Integrate up to each pixel centre in one pass. */
    private fun coverage(size: Int, edge: Float, sigma: Float): DoubleArray {
        val values = DoubleArray(size)
        val scale = 1 / (sigma * sqrt(2 * PI))
        var sum = 0.0
        for (i in floor(edge - 4 * sigma).toInt().coerceAtMost(0) until size) {
            val z = (i - edge) / sigma
            sum += exp(-0.5 * z * z) * scale
            if (i >= 0) values[i] = sum.coerceAtMost(1.0)
        }
        return values
    }

    fun draw(canvas: Canvas, panel: View) {
        if (panel.width <= 0 || panel.alpha <= 0f || panel.visibility != View.VISIBLE) return
        val leftWidth = (panel.width / 2).toFloat()
        paint.alpha = (panel.alpha * 255).roundToInt()
        canvas.save()
        canvas.translate(panel.x, panel.y - height)
        canvas.drawRect(0f, 0f, leftWidth, height, paint)
        canvas.translate(panel.width.toFloat(), 0f)
        canvas.scale(-1f, 1f)
        canvas.drawRect(0f, 0f, panel.width - leftWidth, height, paint)
        canvas.restore()
    }
}
