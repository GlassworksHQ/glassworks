/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import kotlin.math.roundToInt

/**
 * Pure-JVM helpers for baking gradients into 8-bit bitmaps without banding. Compute in float,
 * then round with triangular dither.
 *
 * Why: dark, low-contrast gradients (a glow at alpha 0.13 over #0a0b0f) only span a handful of
 * 8-bit levels, so plain rounding draws visible rings. ±1 LSB triangular (TPDF) noise before
 * rounding trades the rings for fine grain that the eye averages away, and keeps the local mean
 * equal to the float value.
 */
object Soft {
    fun smoothstep(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** CSS-style ease-in-out cubic (the voice prototype's `ease`). */
    fun easeInOutCubic(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).let { it * it * it } / 2f
    }
}

/** Triangular (TPDF) dither noise in (-1, 1) LSB from a deterministic xorshift32 generator, or [amount] of it. */
class Dither(seed: Int = 0x2545F491, amount: Float = 1f) {
    private val unit = amount / 256f
    private var s = if (seed == 0) 1 else seed
    private var bits = 0
    private var left = 0

    private fun next(): Int {
        var x = s
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        s = x
        return x
    }

    private fun byte(): Int {
        if (left == 0) { bits = next(); left = 4 }
        val b = bits and 0xFF
        bits = bits ushr 8
        left--
        return b
    }

    /** `rand() - rand()`, each uniform on [0, 1) in 1/256 steps: triangular on (-1, 1), mean 0. */
    fun noise(): Float = (byte() - byte()) * unit

    /** [v] on the 0..255 scale, rounded after adding dither noise, clamped to 0..255. */
    fun quantize(v: Float): Int = (v + noise()).roundToInt().coerceIn(0, 255)
}

/** A gradient stop at [pos], rgb 0..255 unpremultiplied, [a] 0..1. */
data class Stop(val pos: Float, val r: Int, val g: Int, val b: Int, val a: Float) {
    companion object {
        fun rgb(pos: Float, rgb: Int, a: Float) = Stop(pos, (rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF, a)
    }
}

object FloatImage {
    /** Premultiplied colour of [stops] at position [p] into out[r, g, b, a]. */
    fun sample(stops: List<Stop>, p: Float, smooth: Boolean, out: FloatArray) {
        val first = stops.first()
        val last = stops.last()
        val (s0, s1, k) = when {
            p <= first.pos -> Triple(first, first, 0f)
            p >= last.pos -> Triple(last, last, 0f)
            else -> {
                var i = 1
                while (stops[i].pos < p) i++
                val lo = stops[i - 1]; val hi = stops[i]
                val t = if (hi.pos > lo.pos) (p - lo.pos) / (hi.pos - lo.pos) else 1f
                Triple(lo, hi, if (smooth) Soft.smoothstep(t) else t)
            }
        }
        val a0 = s0.a; val a1 = s1.a
        out[0] = lerp(s0.r / 255f * a0, s1.r / 255f * a1, k)
        out[1] = lerp(s0.g / 255f * a0, s1.g / 255f * a1, k)
        out[2] = lerp(s0.b / 255f * a0, s1.b / 255f * a1, k)
        out[3] = lerp(a0, a1, k)
    }

    private fun lerp(x: Float, y: Float, k: Float) = x + (y - x) * k
}
