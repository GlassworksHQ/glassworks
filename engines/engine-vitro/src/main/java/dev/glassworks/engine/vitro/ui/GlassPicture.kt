/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PorterDuff
import android.graphics.drawable.Drawable
import dev.glassworks.engine.vitro.cards.CssFilter
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A dashboard's still background, blurred once for all the see-through cards over it (#4227), small: one pixel stands for
 * [step] by [step] of the page's. Android blurs only what's behind a window, and only from Android 12 on.
 *
 * A browser blurs each card's own piece and mirrors it at the card's edges. Here a card's edge also takes a little of what's
 * just outside it: another picture for each place a card can have would be work on every frame of a scroll.
 */
internal class GlassPicture private constructor(val bitmap: Bitmap, val step: Int) {
    /** The page's background, [w] by [h] px, not blurred yet. No bitmap: it can be dropped at any time, on any thread. */
    class Source(val px: IntArray, val w: Int, val h: Int, val step: Int, val opaque: Boolean = true)

    companion object {
        /** How wide a blur is at most in the small picture, px: past it, a picture half the size can't be told apart. */
        private const val MAX_DEVIATION = 3f

        /** How many of the small picture's rows are drawn at a time: a whole Shelly Wall Display XL's would be 4 MB for a moment. */
        private const val STRIP = 64

        /** The page's px for one of the small picture's, for a blur of [deviation] of them: at least 2, so it's a quarter of the page's memory at most. */
        fun stepFor(deviation: Float): Int {
            var step = 2
            while (deviation / step > MAX_DEVIATION && step < 32) step *= 2
            return step
        }

        /**
         * The first half, on any thread, for a [background] nobody else draws: it, whose bounds are the page's, over the
         * page's own color [under]. It's drawn at twice the small size, so that a photo's detail is averaged and not skipped.
         * Null, and so no blur, for an empty page, with no memory left, and for a picture only the GPU can draw.
         */
        fun draw(background: Drawable, under: Int, deviation: Float, opaque: Boolean = true): Source? {
            val b = background.bounds
            if (b.isEmpty) return null
            val step = stepFor(deviation)
            val w = ceil(b.width() / step.toFloat()).toInt()
            val h = ceil(b.height() / step.toFloat()).toInt()
            var strip: Bitmap? = null
            return try {
                val px = IntArray(w * h)
                val bitmap = Bitmap.createBitmap(w * 2, min(STRIP, h) * 2, Bitmap.Config.ARGB_8888).also { strip = it }
                for (top in 0 until h step STRIP) {
                    Canvas(bitmap).apply {
                        if (opaque) drawColor(OPAQUE or under) else drawColor(0, PorterDuff.Mode.CLEAR)
                        translate(0f, -2f * top)
                        scale(2f / step, 2f / step)
                        translate(-b.left.toFloat(), -b.top.toFloat())
                        background.draw(this)
                    }
                    halve(bitmap, px, w, top, min(STRIP, h - top), opaque)
                }
                Source(px, w, h, step, opaque)
            } catch (_: OutOfMemoryError) {
                null
            } catch (_: IllegalArgumentException) {
                null // Canvas: "Software rendering doesn't support hardware bitmaps"
            } finally {
                strip?.recycle()
            }
        }

        /** The other half, on any thread, once: it works in [from]'s own pixels. [deviation]: the filter's blur in the page's px. Null with no memory left. */
        fun blur(from: Source, filter: BackdropFilter, deviation: Float): GlassPicture? {
            val w = from.w
            val h = from.h
            val bitmap = try {
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            } catch (_: OutOfMemoryError) {
                return null
            }
            return try {
                val weights = weights(deviation / from.step)
                val px = from.px
                color(px, bitmap, w, h, filter.before)
                val turned = IntArray(px.size)
                pass(px, turned, w, h, weights, from.opaque)
                pass(turned, px, h, w, weights, from.opaque)
                color(px, bitmap, w, h, filter.after)
                bitmap.setPixels(px, 0, w, 0, 0, w, h)
                GlassPicture(bitmap, from.step)
            } catch (_: OutOfMemoryError) {
                bitmap.recycle()
                null
            }
        }

        /** Puts [px] through the color functions [steps], worked out in [bitmap]. */
        private fun color(px: IntArray, bitmap: Bitmap, w: Int, h: Int, steps: List<android.graphics.ColorMatrix>) {
            if (steps.isEmpty()) return
            bitmap.setPixels(px, 0, w, 0, 0, w, h)
            val now = CssFilter.applySteps(bitmap, steps)
            now.getPixels(px, 0, w, 0, 0, w, h)
            if (now !== bitmap) now.recycle()
        }

        /** Each four pixels' average of [from]'s first [rows] pairs of rows, into [out] from its row [top] on. */
        private fun halve(from: Bitmap, out: IntArray, w: Int, top: Int, rows: Int, opaque: Boolean) {
            val two = IntArray(w * 4)
            for (y in 0 until rows) {
                from.getPixels(two, 0, w * 2, 0, y * 2, w * 2, 2)
                for (x in 0 until w) {
                    val a = two[x * 2]
                    val b = two[x * 2 + 1]
                    val c = two[w * 2 + x * 2]
                    val d = two[w * 2 + x * 2 + 1]
                    if (opaque) {
                        out[(top + y) * w + x] = OPAQUE or (average(a, b, c, d, 16) shl 16) or (average(a, b, c, d, 8) shl 8) or average(a, b, c, d, 0)
                    } else {
                        val aa = a ushr 24 and 0xFF
                        val ba = b ushr 24 and 0xFF
                        val ca = c ushr 24 and 0xFF
                        val da = d ushr 24 and 0xFF
                        val sumA = aa + ba + ca + da
                        if (sumA == 0) {
                            out[(top + y) * w + x] = 0
                        } else {
                            fun premul(shift: Int) = (((a ushr shift and 0xFF) * aa + (b ushr shift and 0xFF) * ba + (c ushr shift and 0xFF) * ca + (d ushr shift and 0xFF) * da + sumA / 2) / sumA).coerceIn(0, 255)
                            val avgA = (sumA + 2) / 4
                            out[(top + y) * w + x] = (avgA shl 24) or (premul(16) shl 16) or (premul(8) shl 8) or premul(0)
                        }
                    }
                }
            }
        }

        private fun average(a: Int, b: Int, c: Int, d: Int, shift: Int): Int =
            ((a ushr shift and 0xFF) + (b ushr shift and 0xFF) + (c ushr shift and 0xFF) + (d ushr shift and 0xFF) + 2) / 4

        /** A Gaussian of [deviation] px from its middle on, three deviations wide. All of it adds up to 1. */
        private fun weights(deviation: Float): FloatArray {
            val half = FloatArray(ceil(3 * deviation).roundToInt() + 1) { exp(-(it * it) / (2 * deviation * deviation)) }
            val sum = 2 * half.sum() - half[0]
            return FloatArray(half.size) { half[it] / sum }
        }

        /** Blurs the lines of [px], [w] by [h], mirrored at their ends, into [out], turned over its diagonal: twice is the whole blur. */
        private fun pass(px: IntArray, out: IntArray, w: Int, h: Int, weights: FloatArray, opaque: Boolean) {
            for (y in 0 until h) for (x in 0 until w) {
                var a = 0f
                var r = 0f
                var g = 0f
                var b = 0f
                for (d in 1 - weights.size until weights.size) {
                    val c = px[y * w + mirrored(x + d, w)]
                    val k = weights[abs(d)]
                    if (opaque) {
                        r += k * (c ushr 16 and 0xFF)
                        g += k * (c ushr 8 and 0xFF)
                        b += k * (c and 0xFF)
                    } else {
                        val ka = k * (c ushr 24 and 0xFF)
                        a += ka
                        r += ka * (c ushr 16 and 0xFF)
                        g += ka * (c ushr 8 and 0xFF)
                        b += ka * (c and 0xFF)
                    }
                }
                out[x * h + y] = if (opaque) {
                    OPAQUE or (r.roundToInt().coerceIn(0, 255) shl 16) or (g.roundToInt().coerceIn(0, 255) shl 8) or b.roundToInt().coerceIn(0, 255)
                } else if (a < 0.5f) {
                    0
                } else {
                    (a.roundToInt().coerceIn(0, 255) shl 24) or
                        ((r / a).roundToInt().coerceIn(0, 255) shl 16) or
                        ((g / a).roundToInt().coerceIn(0, 255) shl 8) or
                        (b / a).roundToInt().coerceIn(0, 255)
                }
            }
        }

        private fun mirrored(i: Int, n: Int): Int {
            var at = i
            while (at < 0 || at >= n) at = if (at < 0) -1 - at else 2 * n - 1 - at
            return at
        }

        private const val OPAQUE = 0xFF shl 24
    }
}
