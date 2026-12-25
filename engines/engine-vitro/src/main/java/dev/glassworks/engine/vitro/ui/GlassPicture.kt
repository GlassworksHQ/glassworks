/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import dev.glassworks.engine.vitro.cards.CssFilter
import dev.glassworks.engine.vitro.theme.BackdropFilter
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * A dashboard's still background, blurred once for all the see-through cards over it (#4227), small: one pixel stands for
 * [step] by [step] of the page's. Android blurs only what's behind a window, and only from Android 12 on.
 *
 * A browser blurs each card's own piece and mirrors it at the card's edges. Here a card's edge also takes a little of what's
 * just outside it: another picture for each place a card can have would be work on every frame of a scroll.
 */
internal class GlassPicture private constructor(val bitmap: Bitmap, val step: Int) {
    /** The page's background at twice the size it's blurred at, so that a photo's detail is averaged and not skipped. */
    class Source(val bitmap: Bitmap, val step: Int)

    companion object {
        /** How wide a blur is at most in the small picture, px: past it, a picture half the size can't be told apart. */
        private const val MAX_DEVIATION = 4f

        /** The page's px for one of the small picture's, for a blur of [deviation] of them: at least 2, so it's a quarter of the page's memory at most. */
        fun stepFor(deviation: Float): Int {
            var step = 2
            while (deviation / step > MAX_DEVIATION && step < 32) step *= 2
            return step
        }

        /**
         * The first half, on the main thread, where drawables are drawn: [background], whose bounds are the page's, over the
         * page's own color [under]. Null for an empty page.
         */
        fun draw(background: Drawable, under: Int, deviation: Float): Source? {
            val b = background.bounds
            if (b.isEmpty) return null
            val step = stepFor(deviation)
            val small = Bitmap.createBitmap(ceil(b.width() / step.toFloat()).toInt() * 2, ceil(b.height() / step.toFloat()).toInt() * 2, Bitmap.Config.ARGB_8888)
            Canvas(small).apply {
                drawColor(OPAQUE or under)
                scale(2f / step, 2f / step)
                translate(-b.left.toFloat(), -b.top.toFloat())
                background.draw(this)
            }
            return Source(small, step)
        }

        /** The other half, on any thread. It recycles [from]'s picture. [deviation]: the filter's blur in the page's px. */
        fun blur(from: Source, filter: BackdropFilter, deviation: Float): GlassPicture {
            val w = from.bitmap.width / 2
            val h = from.bitmap.height / 2
            val px = halved(from.bitmap, w, h)
            from.bitmap.recycle()
            var bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            fun colored(steps: List<android.graphics.ColorMatrix>) {
                val now = CssFilter.applySteps(bitmap, steps)
                if (now !== bitmap) bitmap.recycle()
                bitmap = now
            }
            bitmap.setPixels(px, 0, w, 0, 0, w, h)
            if (filter.before.isNotEmpty()) {
                colored(filter.before)
                bitmap.getPixels(px, 0, w, 0, 0, w, h)
            }
            val weights = weights(deviation / from.step)
            bitmap.setPixels(pass(pass(px, w, h, weights), h, w, weights), 0, w, 0, 0, w, h)
            colored(filter.after)
            return GlassPicture(bitmap, from.step)
        }

        /** Each four pixels' average. The page's background is opaque. */
        private fun halved(from: Bitmap, w: Int, h: Int): IntArray {
            val rows = IntArray(w * 4)
            val out = IntArray(w * h)
            for (y in 0 until h) {
                from.getPixels(rows, 0, w * 2, 0, y * 2, w * 2, 2)
                for (x in 0 until w) {
                    val a = rows[x * 2]
                    val b = rows[x * 2 + 1]
                    val c = rows[w * 2 + x * 2]
                    val d = rows[w * 2 + x * 2 + 1]
                    out[y * w + x] = OPAQUE or (average(a, b, c, d, 16) shl 16) or (average(a, b, c, d, 8) shl 8) or average(a, b, c, d, 0)
                }
            }
            return out
        }

        private fun average(a: Int, b: Int, c: Int, d: Int, shift: Int): Int =
            ((a ushr shift and 0xFF) + (b ushr shift and 0xFF) + (c ushr shift and 0xFF) + (d ushr shift and 0xFF) + 2) / 4

        /** A Gaussian of [deviation] px from its middle on, three deviations wide. All of it adds up to 1. */
        private fun weights(deviation: Float): FloatArray {
            val half = FloatArray(ceil(3 * deviation).roundToInt() + 1) { exp(-(it * it) / (2 * deviation * deviation)) }
            val sum = 2 * half.sum() - half[0]
            return FloatArray(half.size) { half[it] / sum }
        }

        /** Blurs the lines of a [w] by [h] picture, mirrored at their ends, and turns it over its diagonal: twice is the whole blur. */
        private fun pass(px: IntArray, w: Int, h: Int, weights: FloatArray): IntArray {
            val out = IntArray(px.size)
            for (y in 0 until h) for (x in 0 until w) {
                var r = 0f
                var g = 0f
                var b = 0f
                for (d in 1 - weights.size until weights.size) {
                    val c = px[y * w + mirrored(x + d, w)]
                    val k = weights[abs(d)]
                    r += k * (c ushr 16 and 0xFF)
                    g += k * (c ushr 8 and 0xFF)
                    b += k * (c and 0xFF)
                }
                out[x * h + y] = OPAQUE or (r.roundToInt() shl 16) or (g.roundToInt() shl 8) or b.roundToInt()
            }
            return out
        }

        private fun mirrored(i: Int, n: Int): Int {
            var at = i
            while (at < 0 || at >= n) at = if (at < 0) -1 - at else 2 * n - 1 - at
            return at
        }

        private const val OPAQUE = 0xFF shl 24
    }
}
