/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.parity.ParityGates.INK_CUT
import dev.glassworks.engine.vitro.parity.ParityGates.INK_OVER
import dev.glassworks.engine.vitro.parity.ParityGates.NO_INK
import dev.glassworks.engine.vitro.parity.ParityGates.Crossing
import dev.glassworks.engine.vitro.parity.ParityGates.Neighbour
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Eight-connected ink within a text box. Indices here refer to the crop, not the screenshot. */
internal class CrossingInk(
    private val width: Int, private val height: Int, private val x0: Int, private val y0: Int,
    private val bg: Double, private val contrast: DoubleArray, private val minGapPx: Double,
    private val contrastAt: (Int, Int) -> Double,
) {
    private val depth = ceil(minGapPx).toInt().coerceAtLeast(2)

    /** Remove only proven neighbours and normalize to the strongest retained target ink. */
    fun filter(on: BooleanArray, owners: List<Neighbour>, peak: Double, crossings: MutableList<Crossing>?): Double {
        val removed = mutableListOf<IntArray>()
        for (owner in owners) {
            val direction = separateBright(on, owner) ?: continue
            crossings?.add(Crossing(owner.text, direction))
            removed.add(owner.box)
        }
        dropForeignComponents(on, owners, crossings, removed)
        if (removed.isEmpty()) return peak
        var retained = 0.0
        for (i in on.indices) if (on[i]) retained = max(retained, contrast[i])
        val measured = min(peak, retained)
        restoreEdges(on, peak, measured, removed)
        return measured
    }

    private inline fun neighbours(i: Int, visit: (Int) -> Unit) {
        val x = i % width
        val y = i / width
        for (ny in max(0, y - 1)..min(height - 1, y + 1)) {
            for (nx in max(0, x - 1)..min(width - 1, x + 1)) visit(ny * width + nx)
        }
    }

    // The dump rounds horizontal bounds independently from the rasterizer. A stroke
    // touching the edge of the reported box can spill into the next column.
    private fun inkColumns(box: IntArray) = box[0] - 1..box[0] + box[2]

    private fun inside(box: IntArray, i: Int) =
        x0 + i % width in inkColumns(box) && y0 + i / width in box[1] until box[1] + box[3]

    /** Recover the target's faint edges without growing a halo from the discarded stroke. */
    private fun restoreEdges(on: BooleanArray, oldPeak: Double, peak: Double, removed: List<IntArray>) {
        if (peak >= oldPeak || peak < NO_INK) return
        val fringe = BooleanArray(on.size) { !on[it] && contrast[it] / oldPeak < INK_CUT && contrast[it] / peak >= INK_CUT }
        // Just outside the box, a pixel sharing an edge with a bright discarded stroke
        // belongs to it only if the target has no equally close contact. Never flood outwards.
        fun sharesEdge(a: Int, b: Int) = abs(a % width - b % width) + abs(a / width - b / width) == 1
        fun halo(source: Int, i: Int): Boolean {
            if (contrast[source] <= peak || !sharesEdge(source, i)) return false
            neighbours(i) { j -> if (on[j] && sharesEdge(j, i)) return false }
            return true
        }
        fun rejected(source: Int, i: Int) = removed.any { box ->
            inside(box, source) && (inside(box, i) || halo(source, i))
        }
        // First reject whole fringe components inside the removed box. Then recover those
        // touching the text. A detached grid line at w498 also lies between the two cuts.
        for (keep in listOf(false, true)) {
            val queue = ArrayDeque<Int>()
            for (i in on.indices) if (on[i] == keep && contrast[i] / oldPeak >= INK_CUT) queue.addLast(i)
            while (queue.isNotEmpty()) {
                val source = queue.removeFirst()
                neighbours(source) { i ->
                    if (fringe[i] && (keep || rejected(source, i))) {
                        fringe[i] = false
                        on[i] = keep
                        queue.addLast(i)
                    }
                }
            }
        }
    }

    /**
     * When opacity fades the link but not the day, antialiasing can join the two in the usual
     * binary mask. First follow the brighter stroke through the edge in its owner's box. Only
     * consider pixels on the far side of the first bright row, so the fill cannot climb the link.
     */
    private fun separateBright(on: BooleanArray, owner: Neighbour): Int? {
        val reported = abs(ParityGates.luma(owner.color ?: return null) - bg) / 255.0
        val b = owner.box
        val xs = b[0] until b[0] + b[2]
        val ys = b[1] until b[1] + b[3]
        val step = when {
            y0 !in ys && y0 + height - 1 + depth in ys -> 1
            y0 + height - 1 !in ys && y0 - depth in ys -> -1
            else -> return null
        }
        val edge = if (step > 0) height - 1 else 0
        var target = 0.0
        for (i in on.indices) if (on[i] && !inside(b, i)) {
            target = max(target, contrast[i])
        }
        if (target < NO_INK || reported < target * INK_OVER) return null
        // Trace the high-contrast core. A similar declared colour alone is not evidence.
        fun core(c: Double) = c > target && c <= reported * INK_OVER
        // Start beyond the edge. Only grow from pixels the same stroke can actually reach.
        val boundary = reachableColumns(xs, y0 + edge, step, ::core)
        if (boundary.isEmpty()) return null
        val connected = BooleanArray(on.size)
        val queue = ArrayDeque<Int>()
        fun visit(i: Int) {
            if (on[i] && !connected[i] && x0 + i % width in xs && y0 + i / width in ys && core(contrast[i])) {
                connected[i] = true
                queue.addLast(i)
            }
        }
        for (x in boundary) if (x - x0 in 0 until width) visit(edge * width + x - x0)
        var furthest = -1
        var peak = 0.0
        while (queue.isNotEmpty()) {
            val i = queue.removeFirst()
            furthest = max(furthest, abs(edge - i / width))
            peak = max(peak, contrast[i])
            neighbours(i, ::visit)
        }
        if (furthest !in depth - 1 until height / 2 || peak < max(target * INK_OVER, reported / INK_OVER)) return null
        for (i in connected.indices) if (connected[i]) {
            neighbours(i) { j ->
                // The core stays in the reported box. Only its immediate neighbours can
                // reach the extra column, and never a row beyond the owner's bounds.
                if (y0 + j / width in ys && abs(edge - j / width) <= furthest) on[j] = false
            }
        }
        return step
    }

    /** Columns on the edge reachable from [depth] rows beyond it, including diagonal steps. */
    private fun reachableColumns(
        xs: IntRange, edge: Int, step: Int, matches: (Double) -> Boolean,
    ): Set<Int> {
        val range = max(xs.first, x0 - depth)..min(xs.last, x0 + width - 1 + depth)
        var columns = range.filterTo(mutableSetOf()) { matches(contrastAt(it, edge + step * depth)) }
        for (d in depth - 1 downTo 1) {
            if (columns.isEmpty()) break
            val next = mutableSetOf<Int>()
            for (x in columns) for (nx in x - 1..x + 1) {
                if (nx in xs && matches(contrastAt(nx, edge + step * d))) next.add(nx)
            }
            columns = next
        }
        return columns.flatMapTo(mutableSetOf()) { (it - 1..it + 1).filter { x -> x in xs } }
    }

    private fun dropForeignComponents(
        on: BooleanArray, otherBoxes: List<Neighbour>, crossings: MutableList<Crossing>?, removed: MutableList<IntArray>,
    ) {
        val seen = BooleanArray(on.size)
        val stack = IntArray(on.size)
        class Comp(val minX: Int, val maxX: Int, val minY: Int, val maxY: Int, val pixels: IntArray)
        val inside = ArrayList<Comp>()
        val outside = ArrayList<Comp>()
        for (start in on.indices) {
            if (!on[start] || seen[start]) continue
            var sp = 0
            stack[sp++] = start
            seen[start] = true
            var minX = Int.MAX_VALUE; var maxX = -1; var minY = Int.MAX_VALUE; var maxY = -1
            val pixels = ArrayList<Int>()
            while (sp > 0) {
                val idx = stack[--sp]
                pixels += idx
                val dy = idx / width
                val dx = idx - dy * width
                if (dx < minX) minX = dx
                if (dx > maxX) maxX = dx
                if (dy < minY) minY = dy
                if (dy > maxY) maxY = dy
                neighbours(idx) { ni ->
                    if (on[ni] && !seen[ni]) {
                        seen[ni] = true
                        stack[sp++] = ni
                    }
                }
            }
            val ax0 = x0 + minX; val ax1 = x0 + maxX
            val ay0 = y0 + minY; val ay1 = y0 + maxY
            val whollyInside = otherBoxes.any { (ob) ->
                ax0 >= ob[0] && ax1 < ob[0] + ob[2] && ay0 >= ob[1] && ay1 < ob[1] + ob[3]
            }
            val comp = Comp(minX, maxX, minY, maxY, pixels.toIntArray())
            if (whollyInside) inside += comp else outside += comp
        }
        if (outside.isEmpty() || inside.isEmpty()) return
        // Ignore tiny unowned specks (e.g. a neighbouring icon tip at y=0..3) when measuring vertical gap and column span.
        val maxOutside = outside.maxOf { it.pixels.size }
        val anchors = outside.filter { it.pixels.size * 20 >= maxOutside }
        val anchorMinX = anchors.minOf { it.minX }
        val anchorMaxX = anchors.maxOf { it.maxX }
        val anchorPeak = anchors.maxOf { anchor -> anchor.pixels.maxOf { contrast[it] } }
        fun continues(cand: Comp, edge: Int, step: Int): Boolean {
            // Restrict this to ink between the target strokes. Leave a detached mark on its own
            // rows to the usual gap test, even if its box clips a pixel from another line.
            if (cand.minX <= anchorMinX || cand.maxX >= anchorMaxX) return false
            if (anchors.none { cand.minY <= it.maxY && it.minY <= cand.maxY }) return false
            // A thin glyph can be faint throughout. Keep it if it reaches the middle of our line,
            // even if a descender extends past the edge. The flood fill already connected the
            // component inside the box, so its height gives the depth on this side of the edge.
            if (cand.maxY - cand.minY + 1 !in depth..(height / 2)) return false
            // A one-pixel stem can begin just below the middle. A diagonal or a crossbar
            // gives independent evidence of a neighbour, but the stem alone does not.
            if (cand.minX == cand.maxX && cand.maxY - cand.minY + 1 == height / 2) return false
            val stroke = cand.pixels.maxOf { contrast[it] }
            val end = y0 + edge + step * depth
            return otherBoxes.any { (ob, color, text) ->
                // Opacity can fade a link without changing its reported text colour. A faint
                // component alone cannot establish ownership. Its peak and the neighbour's
                // declared contrast must agree and both differ from the anchor strokes.
                val reported = abs(ParityGates.luma(color ?: return@any false) - bg) / 255.0
                val low = min(stroke, reported)
                val high = max(stroke, reported)
                if (low < NO_INK || high > low * INK_OVER) return@any false
                val bright = low >= anchorPeak * INK_OVER
                if (!bright && high * INK_OVER > anchorPeak) return@any false
                val xs = ob[0] until ob[0] + ob[2]
                val ys = ob[1] until ob[1] + ob[3]
                if (x0 + cand.minX !in xs || x0 + cand.maxX !in xs ||
                    y0 + cand.minY !in ys || y0 + cand.maxY !in ys || end !in ys
                ) return@any false
                val boundary = reachableColumns(xs, y0 + edge, step) {
                    it in (INK_CUT * max(anchorPeak, stroke))..(reported * INK_OVER)
                }
                if (cand.pixels.none { it / width == edge && x0 + it % width in boundary }) return@any false
                crossings?.add(Crossing(text, step))
                if (bright) removed.add(ob)
                true
            }
        }
        for (cand in inside) {
            if ((cand.maxY == height - 1 && continues(cand, height - 1, 1)) ||
                (cand.minY == 0 && continues(cand, 0, -1))
            ) {
                for (idx in cand.pixels) on[idx] = false
                continue
            }
            // Condition (d): keep components overlapping the anchor ink's column span (with 1 px slack).
            if (cand.maxX >= anchorMinX - 1 && cand.minX <= anchorMaxX + 1) continue
            val gap = anchors.minOf { o ->
                when {
                    cand.maxY < o.minY -> o.minY - cand.maxY - 1
                    o.maxY < cand.minY -> cand.minY - o.maxY - 1
                    else -> -1
                }
            }
            if (gap >= minGapPx) {
                for (idx in cand.pixels) on[idx] = false
            }
        }
    }
}
