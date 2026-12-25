/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.max
import kotlin.math.pow

/**
 * The screen's colors, from the album's artwork: a small, blurred and darkened copy of it to draw across the screen, and one
 * lively color of it for the progress bar. White text reads on every pixel of the first, whatever the artwork
 * ([MIN_CONTRAST]), and the second stands out from it.
 */
internal class Backdrop(val pixels: IntArray, val accent: Int) {
    /** [SIZE] pixels a side: stretched over the screen, bilinear filtering hides how small it is. */
    fun bitmap(): Bitmap = Bitmap.createBitmap(pixels, SIZE, SIZE, Bitmap.Config.ARGB_8888)

    companion object {
        const val SIZE = 48
        const val MIN_CONTRAST = 5.0
        private const val BLUR = 5
        /** As light as a color can be with [MIN_CONTRAST] against white. */
        private val DARK = (1.05 / MIN_CONTRAST - 0.05) * 0.97

        fun of(artwork: Bitmap): Backdrop {
            val small = Bitmap.createScaledBitmap(artwork, SIZE, SIZE, true)
            val pixels = IntArray(SIZE * SIZE)
            small.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
            if (small !== artwork) small.recycle()
            return of(pixels)
        }

        /** [pixels]: [SIZE] by [SIZE]. */
        fun of(pixels: IntArray): Backdrop {
            val accent = accent(pixels)
            var soft = pixels
            repeat(3) { soft = turned(blurred(soft)); soft = turned(blurred(soft)) }
            // All of it by the same amount: pixel by pixel, a light artwork would show contours where the amount changes.
            val by = darkening(soft)
            return Backdrop(IntArray(soft.size) { scaled(soft[it], by) }, accent)
        }

        /** Each row, averaged over [BLUR] pixels to both sides. */
        private fun blurred(from: IntArray): IntArray {
            val out = IntArray(from.size)
            for (y in 0 until SIZE) for (x in 0 until SIZE) {
                var r = 0; var g = 0; var b = 0
                for (d in -BLUR..BLUR) {
                    val c = from[y * SIZE + (x + d).coerceIn(0, SIZE - 1)]
                    r += c shr 16 and 0xFF; g += c shr 8 and 0xFF; b += c and 0xFF
                }
                val n = 2 * BLUR + 1
                out[y * SIZE + x] = Color.rgb(r / n, g / n, b / n)
            }
            return out
        }

        private fun turned(from: IntArray) = IntArray(from.size) { from[it % SIZE * SIZE + it / SIZE] }

        private fun linear(c: Int) = (c / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }

        fun luminance(color: Int) =
            0.2126 * linear(Color.red(color)) + 0.7152 * linear(Color.green(color)) + 0.0722 * linear(Color.blue(color))

        fun contrast(a: Int, b: Int): Double {
            val (dark, light) = listOf(luminance(a), luminance(b)).sorted()
            return (light + 0.05) / (dark + 0.05)
        }

        private fun scaled(color: Int, by: Double) = Color.rgb(
            (Color.red(color) * by).toInt(), (Color.green(color) * by).toInt(), (Color.blue(color) * by).toInt())

        /** How much of their light [pixels] keep for white text to read on the lightest: three quarters at most. */
        private fun darkening(pixels: IntArray): Double {
            val lightest = pixels.maxByOrNull(::luminance) ?: return LIGHT
            var by = LIGHT
            while (luminance(scaled(lightest, by)) > DARK) by -= 0.01
            return by
        }

        /** The hue most of the artwork's strong colors share, light enough to stand out; white for a gray artwork. */
        private fun accent(pixels: IntArray): Int {
            val weight = FloatArray(HUES)
            val hsv = FloatArray(3)
            for (p in pixels) {
                Color.colorToHSV(p, hsv)
                weight[(hsv[0] / 360f * HUES).toInt().coerceIn(0, HUES - 1)] += hsv[1] * hsv[1] * hsv[2]
            }
            val best = weight.indices.maxByOrNull { weight[it] } ?: return Color.WHITE
            if (weight[best] < pixels.size * 0.01f) return Color.WHITE
            var saturation = 0.55f
            var color = Color.HSVToColor(floatArrayOf((best + 0.5f) * 360f / HUES, saturation, 1f))
            // 3:1 against the lightest backdrop there can be, as WCAG asks of a control.
            while (saturation > 0 && (luminance(color) + 0.05) / (DARK + 0.05) < 3.0) {
                saturation = max(0f, saturation - 0.05f)
                color = Color.HSVToColor(floatArrayOf((best + 0.5f) * 360f / HUES, saturation, 1f))
            }
            return color
        }

        private const val HUES = 24
        private const val LIGHT = 0.75
    }
}
