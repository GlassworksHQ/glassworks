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
    // Both dumps show one line of the same text and color. One origin moves a pixel toward
    // the common edge while the rounded width shrinks a pixel. Only that side can overhang.
    class Edge(val box: IntArray, val color: Int, val step: Int, val webExtends: Boolean)

    fun matched(pairs: List<ParityGates.TextPair>, wr: IntArray, vr: IntArray, margin: Int): List<Edge> = pairs.mapNotNull { pair ->
        val web = pair.web
        val vitro = pair.vitro ?: return@mapNotNull null
        if (pair.problems.isNotEmpty() || web.lines != 1 || vitro.lines != 1 || web.visible.isBlank() ||
            !ParityGates.samePairedText(pair)) return@mapNotNull null
        val color = web.color ?: return@mapNotNull null
        if (color != vitro.color) return@mapNotNull null
        val a = web.box ?: return@mapNotNull null
        val b = vitro.box ?: return@mapNotNull null
        if (a[1] - wr[1] != b[1] - vr[1] || a[3] != b[3] || kotlin.math.abs(a[2] - b[2]) != 1) return@mapNotNull null
        val left = a[0] - wr[0]
        val other = b[0] - vr[0]
        val step = when {
            left == other -> -1
            left + a[2] == other + b[2] -> 1
            else -> return@mapNotNull null
        }
        Edge(intArrayOf(minOf(left, other) + margin, a[1] - wr[1] + margin, maxOf(a[2], b[2]), a[3]), color, step, a[2] < b[2])
    }

    fun forInk(
        boxes: List<IntArray>, edges: List<Edge>, a: IntArray, b: IntArray,
        w: Int, h: Int, sw: Int, sh: Int,
    ): BooleanArray {
        val sx = w.toDouble() / sw
        val sy = h.toDouble() / sh
        val mask = ParityGates.boxMask(boxes, sw, sh, sx, sy)
        for (edge in edges) {
            val (left, top, width, height) = edge.box
            val right = left + width
            if (width < 2 || height <= 0 || left < 1 || top < 1 || right >= w || top + height >= h) continue
            val column = if (edge.step < 0) left - 1 else right
            val x = if (edge.step < 0) (left / sx).toInt() - 1 else ceil(right / sx).toInt()
            if (x !in 0 until sw || column + edge.step !in 0 until w) continue
            val xs = ParityDiff.sourcePixels(x, sx, w)
            if (column !in xs) continue
            val inner = if (edge.webExtends) b else a
            val outer = if (edge.webExtends) a else b
            for (y in (top / sy).toInt() until ceil((top + height) / sy).toInt()) {
                val i = y * sw + x
                if (mask[i]) continue
                val ys = ParityDiff.sourcePixels(y, sy, h)
                if (ys.first < top || ys.last >= top + height) continue
                mask[i] = overhang(inner, outer, w, xs, ys, column, edge)
            }
        }
        return mask
    }

    private fun overhang(
        inner: IntArray, outer: IntArray, w: Int, xs: IntRange, ys: IntRange, column: Int, edge: Edge,
    ): Boolean {
        var changed = false
        for (row in ys) {
            val start = row * w
            // Every other source pixel in the sample must be unchanged.
            if (xs.any { col -> col != column && !same(inner[start + col], outer[start + col]) }) return false
            val p = start + column
            if (same(inner[p], outer[p])) continue
            if (!shifted(inner, outer, p, edge.step) || !textStroke(inner, outer, w, p, edge)) return false
            changed = true
        }
        return changed
    }

    // Follow the connected stroke from just inside the unshifted run. It must contain
    // the reported text color, stay inside the line and move with the run as a whole.
    // A border crossing the box continues past it, even if it has the text color.
    private fun textStroke(inner: IntArray, outer: IntArray, w: Int, p: Int, edge: Edge): Boolean {
        val (x, y, width, height) = edge.box
        val bg = inner[p]
        val todo = ArrayDeque<Int>()
        val seen = HashSet<Int>()
        todo.add(p - edge.step)
        var core = false
        while (todo.isNotEmpty()) {
            val i = todo.removeFirst()
            if (!seen.add(i) || same(inner[i], bg)) continue
            if (i % w !in x until x + width || i / w !in y until y + height) return false
            if (!same(inner[i], outer[i + edge.step])) return false
            if (same(inner[i], edge.color) && same(outer[i + edge.step], edge.color)) core = true
            for (dy in -1..1) for (dx in -1..1) todo.add(i + dy * w + dx)
        }
        return core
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
