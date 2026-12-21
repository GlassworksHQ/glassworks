/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.parity.ParityGates.INK_DIRECTION
import dev.glassworks.engine.vitro.parity.ParityGates.INK_OVER
import dev.glassworks.engine.vitro.parity.ParityGates.NO_INK
import kotlin.math.abs

/** Paper visible in gaps between strokes. A distant patch of artwork gets no vote at a glyph edge. */
internal object LocalInk {
    // Two RGB levels per channel allow for dithering. Three consecutive samples distinguish
    // a patch of background from an antialiased edge or a single noisy pixel.
    private const val FLAT = 3 * 2 * 2
    private const val MIN_SQUARED = 3 * (NO_INK * 255) * (NO_INK * 255)
    private fun r(p: Int) = p shr 16 and 255
    private fun g(p: Int) = p shr 8 and 255
    private fun b(p: Int) = p and 255
    private fun sq(x: Int) = x * x
    private fun distance(a: Int, c: Int) = sq(r(a) - r(c)) + sq(g(a) - g(c)) + sq(b(a) - b(c))

    private fun spans(px: IntArray, w: Int, y: Int, color: Int): List<IntRange> {
        val line = mutableListOf<IntRange>()
        var i = y * w
        while (i < (y + 1) * w) {
            var j = i + 1
            while (j < (y + 1) * w && distance(px[i], px[j]) <= FLAT) j++
            if (j - i >= 3 && distance(px[i], color) >= MIN_SQUARED) line += i until j
            i = j
        }
        return line
    }

    // On a plain card a grid line may cover one or two rows, and a glyph crossbar
    // can reach the crop boundary. Look for a patch of paper wider than the strokes
    // on at least three rows before treating the backdrop as artwork.
    fun textured(px: IntArray, w: Int, color: Int, bg: Int): Boolean {
        var rows = 0
        for (y in 0 until px.size / w) {
            var paper = 0
            for (span in spans(px, w, y, color)) {
                if (distance(px[span.first], bg) > FLAT) paper += span.last - span.first + 1
            }
            if (paper * 2 > w && ++rows >= 3) return true
        }
        return false
    }

    // Projection onto the paper-to-core segment gives coverage even for colored or translucent text.
    private fun coverage(bg: Int, core: Int, p: Int): Double {
        val dr = r(core) - r(bg); val dg = g(core) - g(bg); val db = b(core) - b(bg)
        val vr = r(p) - r(bg); val vg = g(p) - g(bg); val vb = b(p) - b(bg)
        val dot = (dr * vr + dg * vg + db * vb).toDouble()
        val base = sq(dr) + sq(dg) + sq(db)
        if (base < MIN_SQUARED || dot <= 0 || dot > base * INK_OVER) return 0.0
        if (dot * dot < INK_DIRECTION * INK_DIRECTION * base * distance(p, bg)) return 0.0
        return (dot / base).coerceAtMost(1.0)
    }

    /** Use the observed core, even if it is only one pixel wide. Check its direction against the dump. */
    fun weight(px: IntArray, w: Int, color: Int, excluded: BooleanArray?): Double? {
        val core = px.minBy { distance(it, color) }
        // A tinted stroke can have a flat center. Paper must be at least halfway
        // back toward the background. A lone interior patch cannot support both ends of a row.
        // Cap this test by the usual paper contrast: on a two-tone row the farther
        // color must not cause us to erase the paper closer to the text.
        val reference = distance(ParityGates.background(px), core)
        val rows = List(px.size / w) { y ->
            val candidates = spans(px, w, y, core)
            val far = candidates.maxOfOrNull { distance(px[it.first], core) } ?: 0
            candidates.filter { 4 * distance(px[it.first], core) >= minOf(reference, far) }.let {
                if (it.size == 1 && it[0].first % w != 0 && it[0].last % w != w - 1) emptyList() else it
            }
        }
        val supported = rows.indices.filter { rows[it].isNotEmpty() }
        if (supported.isEmpty()) return null
        val result = DoubleArray(px.size)
        for (y in rows.indices) {
            // A horizontal stroke can cover a whole row. Borrow the paper at the same x from the nearest row.
            val source = if (rows[y].isNotEmpty()) y else supported.minBy { abs(it - y) }
            var left = -1
            fun gap(end: Int) {
                for (i in left + 1 until end) {
                    val side = if (left < 0 || end < w && end - i < i - left) end else left
                    val bg = px[source * w + side]
                    val k = y * w + i
                    if (ParityGates.InkDirection(bg, color).accepts(core)) result[k] = coverage(bg, core, px[k])
                }
            }
            for (span in rows[source]) {
                gap(span.first % w)
                left = span.last % w
                if (source != y) for (i in span) {
                    val k = y * w + i % w
                    if (ParityGates.InkDirection(px[i], color).accepts(core)) result[k] = coverage(px[i], core, px[k])
                }
            }
            gap(w)
        }
        if (excluded != null) for (i in result.indices) if (excluded[i]) result[i] = 0.0
        // An edge has a stroke beside it. An isolated blend in the artwork has none.
        for (i in result.indices) {
            if (result[i] < ParityGates.INK_CUT || result[i] >= 0.5) continue
            val x = i % w
            val y = i / w
            if ((maxOf(0, y - 1)..minOf(rows.lastIndex, y + 1)).none { row ->
                    (maxOf(0, x - 1)..minOf(w - 1, x + 1)).any { result[row * w + it] >= 0.5 }
                }) result[i] = 0.0
        }
        var mass = 0.0
        val edges = DoubleArray(w)
        for (i in result.indices) {
            val c = result[i]
            if (c < ParityGates.INK_CUT) continue
            mass += c
            edges[i % w] = maxOf(edges[i % w], c)
        }
        val first = edges.indexOfFirst { it > 0 }
        if (first < 0) return null
        val last = edges.indexOfLast { it > 0 }
        return mass / if (first == last) 1.0 else last - first - 1 + edges[first] + edges[last]
    }
}
