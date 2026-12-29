/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.Shader
import dev.glassworks.engine.vitro.theme.CssBackground

/** Ordered dithering for opaque, dark page gradients on hardware missing Skia's GPU dither. */
internal object PageDither {
    fun accepts(bg: CssBackground): Boolean {
        if (bg.layers.size !in 1..3 || bg.hasImages || bg.layers.any { it.tile != null }) return false
        if (!opaqueBottom(bg)) {
            val base = bg.color ?: return false
            if (Color.alpha(base) != 255 || !dark(base)) return false
        }
        return bg.layers.all { layer ->
            layer.stops.all { dark(it.color) } && layer.stops.any { it.color != layer.stops.first().color }
        }
    }

    private fun opaqueBottom(bg: CssBackground) = bg.layers.last().stops.all { Color.alpha(it.color) == 255 }

    // Keep each visible sRGB component below 128.
    private fun dark(color: Int) = Color.alpha(color) == 0 || (color and 0x00808080) == 0

    private fun solid(color: Int) = LinearGradient(0f, 0f, 1f, 0f, color, color, Shader.TileMode.CLAMP)

    /** Fold the original shaders bottom up, applying the noise once, before quantization. */
    fun paint(bg: CssBackground, bounds: Rect, shaders: List<Shader>): Paint {
        val opaque = opaqueBottom(bg)
        var field: Shader = if (opaque) shaders.first() else solid(requireNotNull(bg.color))
        val start = if (opaque) 1 else 0
        for (i in start until shaders.size) {
            field = ComposeShader(field, shaders[i], PorterDuff.Mode.SRC_OVER)
        }
        val tile = BitmapShader(Noise.bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        if (bounds.left != 0 || bounds.top != 0) {
            tile.setLocalMatrix(Matrix().apply { setTranslate(bounds.left.toFloat(), bounds.top.toFloat()) })
        }
        // Mask to 1/255 alpha. SRC_ATOP gives (254*C + N)/255 for opaque channel C
        // and gray sample N. Restore the slope and center it to get C + (N - 127.5)/254.
        val noise = ComposeShader(tile, solid(0x01000000), PorterDuff.Mode.DST_IN)
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isFilterBitmap = false
            shader = ComposeShader(field, noise, PorterDuff.Mode.SRC_ATOP)
            colorFilter = Noise.center
        }
    }

    // Only the immutable lookup and color transform are shared, never shader matrices.
    private object Noise {
        val bitmap = Bitmap.createBitmap(IntArray(64) { index ->
            val x = index % 8
            val y = index / 8
            var rank = 0
            for (bit in 0..2) {
                rank = rank * 4 + (((x xor y) shr bit) and 1) * 2 + ((y shr bit) and 1)
            }
            // Complementary Bayer ranks sum to 255, with no net color shift.
            val gray = rank * 4 + if (rank < 32) 2 else 1
            Color.rgb(gray, gray, gray)
        }, 8, 8, Bitmap.Config.ARGB_8888)

        private const val K = 255f / 254f
        private const val B = -0.5f * K
        val center = ColorMatrixColorFilter(floatArrayOf(
            K, 0f, 0f, 0f, B,
            0f, K, 0f, 0f, B,
            0f, 0f, K, 0f, B,
            0f, 0f, 0f, 1f, 0f,
        ))
    }
}
