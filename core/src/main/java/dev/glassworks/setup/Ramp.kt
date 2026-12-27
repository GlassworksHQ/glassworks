/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import dev.glassworks.platform.AppWindow

/** A gradient in the plate's coordinates. [own] maps its bitmap there, when it has one. */
internal class Ramp private constructor(private val shader: Shader, private val own: Matrix? = null) {
    /** [place] is the painter's scratch matrix, set afresh for each stroke or fill. */
    fun at(place: Matrix): Shader {
        if (own != null) place.preConcat(own)
        shader.setLocalMatrix(place)
        return shader
    }

    /**
     * Android 8 adds its dither after the path mask. Even outside the plate, a dozen overlapping gradients brighten
     * the same pixels over and over (#4709). Only there, sample the gradient once and move the picture with the plate.
     */
    class Factory(val pictures: Boolean = AppWindow.dithersOutsidePaths) {
        var bytes = 0
            private set

        /** From [x0], [y0] to [x1], [y1], and on in its end colors. */
        fun line(x0: Float, y0: Float, x1: Float, y1: Float, colors: IntArray, at: FloatArray? = null): Ramp {
            if (!pictures) return Ramp(LinearGradient(x0, y0, x1, y1, colors, at, Shader.TileMode.CLAMP))
            val dx = x1 - x0
            val dy = y1 - y0
            return picture(LONG, 1, LinearGradient(0f, 0f, LONG.toFloat(), 0f, colors, at, Shader.TileMode.CLAMP),
                floatArrayOf(dx / LONG, -dy, x0, dy / LONG, dx, y0, 0f, 0f, 1f))
        }

        /** Around 0, 0 as far as 1, and on in its last color. */
        fun round(colors: IntArray, at: FloatArray): Ramp {
            if (!pictures) return Ramp(RadialGradient(0f, 0f, 1f, colors, at, Shader.TileMode.CLAMP))
            val middle = SIDE / 2f
            // All of the picture's edge has the last color, which goes on from there.
            val r = middle - 1
            return picture(SIDE, SIDE, RadialGradient(middle, middle, r, colors, at, Shader.TileMode.CLAMP),
                floatArrayOf(1 / r, 0f, -middle / r, 0f, 1 / r, -middle / r, 0f, 0f, 1f))
        }

        private fun picture(w: Int, h: Int, of: Shader, own: FloatArray): Ramp {
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(b).drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = of })
            bytes += b.allocationByteCount
            return Ramp(BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP), Matrix().apply { setValues(own) })
        }
    }

    private companion object {
        const val LONG = 256
        const val SIDE = 64
    }
}
