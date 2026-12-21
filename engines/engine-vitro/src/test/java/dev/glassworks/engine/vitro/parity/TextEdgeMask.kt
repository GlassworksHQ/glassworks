/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import kotlin.math.ceil

/**
 * A text box ends at the rounded advance. A glyph can paint one device pixel beyond it (#3432).
 * At the edge, check the original stroke before box filtering: the same one-pixel shift can give
 * different sample colors depending on which rows the crop height puts together.
 */
internal object TextEdgeMask {
    fun forInk(
        text: List<IntArray>, other: List<IntArray>, a: IntArray, b: IntArray,
        w: Int, h: Int, sw: Int, sh: Int,
    ): BooleanArray {
        val sx = w.toDouble() / sw
        val sy = h.toDouble() / sh
        val mask = ParityGates.boxMask(text + other, sw, sh, sx, sy)
        for (box in text) {
            if (box[2] < 2 || box[3] <= 0) continue
            val left = box[0]
            val right = left + box[2]
            // Only the first unmasked sample on either side, never a row outside the text.
            fun edge(x: Int, column: Int, step: Int) {
                if (x !in 0 until sw || column - 2 * step !in 0 until w || column + step !in 0 until w) return
                val xs = ParityDiff.sourcePixels(x, sx, w)
                if (column !in xs) return
                val top = (box[1] / sy).toInt().coerceAtLeast(0)
                val bottom = ceil((box[1] + box[3]) / sy).toInt().coerceAtMost(sh)
                for (y in top until bottom) {
                    val i = y * sw + x
                    if (mask[i]) continue
                    val ys = ParityDiff.sourcePixels(y, sy, h)
                    if (ys.first < box[1] || ys.last >= box[1] + box[3]) continue
                    mask[i] = overhang(a, b, w, xs, ys, column, step)
                }
            }
            edge((left / sx).toInt() - 1, left - 1, -1)
            edge(ceil(right / sx).toInt(), right, 1)
        }
        return mask
    }

    // Classify from source pixels alone, independently of the sampled verdict. Every
    // changed pixel must be in the edge column and show the same direction of shift.
    private fun overhang(
        a: IntArray, b: IntArray, w: Int, xs: IntRange, ys: IntRange, column: Int, step: Int,
    ): Boolean {
        var changed = false
        var aExtends = true
        var bExtends = true
        for (row in ys) for (col in xs) {
            val p = row * w + col
            if (same(a[p], b[p])) continue
            if (col != column) return false
            changed = true
            aExtends = aExtends && shifted(b, a, p, step)
            bExtends = bExtends && shifted(a, b, p, step)
            if (!aExtends && !bExtends) return false
        }
        return changed
    }

    private fun same(a: Int, b: Int) = ParityGates.yiq(a, b) <= ParityDiff.MAX_DELTA

    // The inner stroke, edge and background must all line up after shifting by one
    // device pixel. A lone mark outside the box has no contrasting stroke inside it.
    private fun shifted(inner: IntArray, outer: IntArray, p: Int, step: Int): Boolean =
        !same(outer[p - step], outer[p + step]) &&
            same(inner[p - 2 * step], outer[p - step]) &&
            same(inner[p - step], outer[p]) &&
            same(inner[p], outer[p + step])
}
