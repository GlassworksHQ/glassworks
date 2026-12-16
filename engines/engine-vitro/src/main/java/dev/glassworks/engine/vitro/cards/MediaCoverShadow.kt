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
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * more-info-media_player.ts:812-819 (20261125.1) uses 0 2px 8px rgba(0,0,0,.15)
 * in both themes. As in DrawerShadow, clamp the inner edge of a cached corner across
 * each straight side. Mirror horizontally, with separate top and bottom profiles.
 */
internal class MediaCoverShadow(dp: Float, radius: Float) {
    private val dy = 2f * dp
    private val sigma = 4f * dp
    private val pad = ceil(4 * sigma + dy).toInt()
    private val top = corner(radius, dy)
    private val bottom = corner(radius, -dy)

    private fun corner(radius: Float, offset: Float): Paint {
        val size = pad * 2
        val side = shadowCoverage(size, pad.toFloat(), sigma)
        val edge = shadowCoverage(size, pad + offset, sigma)
        val pixels = IntArray(size * size) { i ->
            val x = i % size
            val y = i / size
            // An outer shadow ends at the rounded outline, even while the artwork is loading.
            val dx = (pad + radius - x - 0.5f).coerceAtLeast(0f)
            val dy = (pad + radius - y - 0.5f).coerceAtLeast(0f)
            if (dx * dx + dy * dy <= radius * radius) 0
            else (255 * 0.15 * side[x] * edge[y]).roundToInt() shl 24
        }
        val bitmap = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
        return Paint().apply { shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
    }

    fun draw(canvas: Canvas, tile: View) {
        val w = tile.width + 2 * pad
        val h = tile.height + 2 * pad
        val left = (w / 2).toFloat()
        val upper = (h / 2).toFloat()
        canvas.save()
        canvas.translate((tile.left - pad).toFloat(), (tile.top - pad).toFloat())
        canvas.drawRect(0f, 0f, left, upper, top)
        canvas.translate(w.toFloat(), 0f)
        canvas.scale(-1f, 1f)
        canvas.drawRect(0f, 0f, w - left, upper, top)
        canvas.translate(0f, h.toFloat())
        canvas.scale(1f, -1f)
        canvas.drawRect(0f, 0f, w - left, h - upper, bottom)
        canvas.translate(w.toFloat(), 0f)
        canvas.scale(-1f, 1f)
        canvas.drawRect(0f, 0f, left, h - upper, bottom)
        canvas.restore()
    }
}
