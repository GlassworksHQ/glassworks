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
    /** How much further from its paper one side's core may be for both to be the text's own color. #3603's tint: 1.13. */
    private const val SAME_STRENGTH = 1.2
    private const val MIN_SQUARED = 3 * (NO_INK * 255) * (NO_INK * 255)
    private fun r(p: Int) = p shr 16 and 255
    private fun g(p: Int) = p shr 8 and 255
    private fun b(p: Int) = p and 255
    private fun sq(x: Int) = x * x
    private fun distance(a: Int, c: Int) = sq(r(a) - r(c)) + sq(g(a) - g(c)) + sq(b(a) - b(c))

    /** Whether two pixels are one color to this reader. */
    fun same(a: Int, c: Int) = distance(a, c) <= FLAT

    /** Even one strip of a second shade can pass for the antialiased tip of a clipped letter. */
    fun flatRow(px: IntArray, w: Int, y: Int, color: Int, bg: Int): Boolean =
        spans(px, w, y, color).all { same(px[it.first], bg) }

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

    // A stripe narrower than a horizontal sample can still show at both ends of
    // the column. The next pixel must match the slope or show ink on that paper.
    private fun verticalPaper(px: IntArray, w: Int, x: Int, color: Int, bg: Int? = null): ((Int) -> Int)? {
        val last = px.size / w - 1
        if (last < 3) return null
        val top = px[x]
        val bottom = px[last * w + x]
        if (bg != null && distance(top, bg) <= FLAT && distance(bottom, bg) <= FLAT) return null
        if (minOf(distance(top, color), distance(bottom, color)) < MIN_SQUARED) return null
        fun paper(y: Int): Int {
            fun channel(a: Int, b: Int) = (a * (last - y) + b * y + last / 2) / last
            return (channel(r(top), r(bottom)) shl 16) or (channel(g(top), g(bottom)) shl 8) or channel(b(top), b(bottom))
        }
        for (y in intArrayOf(1, last - 1)) {
            val observed = px[y * w + x]
            val expected = paper(y)
            if (distance(expected, observed) > FLAT && coverage(expected, color, observed) < ParityGates.INK_CUT) return null
        }
        return ::paper
    }

    // Look for another patch of paper in either direction. A side panel need not
    // fill most of a row. Require three adjacent rows of the same flat colour over
    // three columns to distinguish it from a grid line or an antialiased crossbar.
    // A gradient instead has broad rows of varying shades.
    fun textured(px: IntArray, w: Int, color: Int, bg: Int): Boolean {
        val stripes = Array(w) { x -> verticalPaper(px, w, x, color, bg) }
        var broadRows = 0
        for (y in 0 until px.size / w) {
            var paper = 0
            for (span in spans(px, w, y, color)) {
                // A neighbour stroke entering one end can imitate a gradient.
                // Every exposed patch along the column must agree with the slope.
                for (i in span) {
                    val x = i % w
                    val stripe = stripes[x] ?: continue
                    if (distance(px[i], stripe(y)) > FLAT) stripes[x] = null
                }
                val shade = px[span.first]
                if (distance(shade, bg) <= FLAT) continue
                paper += span.last - span.first + 1
                if (y < 2) continue
                var width = 0
                for (i in span) {
                    width = if (distance(px[i - w], shade) <= FLAT && distance(px[i - 2 * w], shade) <= FLAT) width + 1 else 0
                    if (width == 3) return true
                }
            }
            if (paper * 2 > w && ++broadRows == 3) return true
        }
        return stripes.any { it != null }
    }

    // A chip can be too shallow or too narrow for the 3 x 3 paper sample.
    // By default keep an ambiguous hairline. The paired reader can also
    // weigh the other strokes alone, so a matching fill cannot hide a change.
    fun removePanels(
        px: IntArray, w: Int, bg: Int, on: BooleanArray, contrast: DoubleArray, peak: Double,
        strokes: ParityGates.Strokes?, outside: (Int, Int) -> Int?,
    ) {
        strokes?.record(on, w)
        val core = peak * (1 - ParityGates.INK_CUT)
        fun paper(i: Int) = distance(px[i], bg) <= FLAT

        // Follow the fringe to paper or a core. Pixels beyond the crop only
        // establish continuity and never contribute to the measured mass.
        fun clearBeyond(i: Int, dx: Int, dy: Int, shade: Int): Boolean {
            var x = i % w
            var y = i / w
            while (true) {
                x += dx
                y += dy
                val pixel = outside(x, y) ?: return true
                if (distance(pixel, shade) > FLAT) return distance(pixel, bg) <= FLAT
            }
        }

        var followsStem = false
        fun clearSide(start: Int, end: Int, step: Int, bar: Boolean): Boolean {
            val x = start % w
            val rows = start until end step w
            if (x + step !in 0 until w) return rows.all { clearBeyond(it, step, 0, px[start]) }
            fun fringe(i: Int) = x + 2 * step in 0 until w && i in px.indices && on[i + step] && on[i + 2 * step] &&
                contrast[i + step] < core && contrast[i + 2 * step] >= core
            fun ramp(i: Int) = fringe(i) && contrast[start] <= contrast[i + step]
            // A diagonal stroke can join at a corner. Only a straight AA edge
            // continuing along a core can meet a paper patch there.
            if (rows.all { paper(it + step) }) {
                fun clear(i: Int, dy: Int) = i !in px.indices || paper(i + step) || ramp(i) && ramp(i + dy)
                return clear(start - w, -w) && clear(end, w)
            }
            // An interior bar may be brighter than a straight fringe continuing past it.
            if (bar && (fringe(start - w) || fringe(end)) && rows.all { fringe(it) }) return true
            if (ramp(start - w) || ramp(end)) return rows.all { paper(it + step) || ramp(it) }
            // The patch runs the full length of the stem. It might be a wider stroke.
            followsStem = true
            return rows.all { ramp(it) }
        }

        for (first in px.indices) {
            if (!on[first] || contrast[first] >= peak / 2 || first >= w && !paper(first - w)) continue
            val shade = px[first]
            val x = first % w
            fun same(i: Int) = on[i] && distance(px[i], shade) <= FLAT && (i < w || paper(i - w))
            if (x > 0 && same(first - 1)) continue
            var width = 1
            while (x + width < w && same(first + width)) width++
            var end = first
            var splitStem = false
            while (end < px.size) {
                val row = end until end + width
                if (row.any { !on[it] || distance(px[it], shade) > FLAT }) break
                if (width == 2 && row.sumOf { contrast[it] } >= core) splitStem = true
                end += w
            }
            if (end == first || end < px.size && (end until end + width).any { !paper(it) }) continue
            if (first < w && (first until first + width).any { !clearBeyond(it, 0, -1, shade) }) continue
            if (end >= px.size && (end - w until end - w + width).any { !clearBeyond(it, 0, 1, shade) }) continue
            // A dot or accent can be a flat rectangle separated from its stem by paper.
            fun aligned(i: Int) = (i % w until px.size step w).any { it !in first until end && on[it] }
            if ((first until first + width).any { aligned(it) }) continue
            // A two-column stroke can reach core strength even with no solid pixel.
            // Only try both readings for short bars between stems, away from the bounds.
            fun coreIn(columns: IntRange) = px.indices.any { on[it] && contrast[it] >= core && it % w in columns }
            fun interior() = coreIn(0 until x) && coreIn(x + width until w)
            val bar = width > 1 && end - first <= 2 * w && interior()
            if (splitStem && !bar) continue
            followsStem = false
            if (!clearSide(first, end, -1, bar) || !clearSide(first + width - 1, end + width - 1, 1, bar)) continue
            val vertical = width == 1 && end - first > w
            if (bar || (vertical || followsStem) && interior()) {
                if (strokes?.keep(x, first / w, width, (end - first) / w) != false) continue
            }
            for (k in first until end step w) on.fill(false, k, k + width)
        }
    }

    // Projection onto the paper-to-core segment gives coverage even for colored or translucent text.
    private fun coverage(bg: Int, core: Int, p: Int): Double {
        val dr = r(core) - r(bg); val dg = g(core) - g(bg); val db = b(core) - b(bg)
        val vr = r(p) - r(bg); val vg = g(p) - g(bg); val vb = b(p) - b(bg)
        val dot = (dr * vr + dg * vg + db * vb).toDouble()
        val base = sq(dr) + sq(dg) + sq(db)
        if (base < MIN_SQUARED || dot <= 0 || dot > base * INK_OVER) return 0.0
        if (dot * dot < INK_DIRECTION * INK_DIRECTION * base * distance(p, bg)) return 0.0
        // Projection alone accepts a red neighbour beside a grey stem. Bound the residual
        // perpendicular to the paper-to-core segment as a fraction of its full contrast.
        if (distance(p, bg) - dot * dot / base > maxOf(FLAT.toDouble(), base * ParityGates.INK_CUT * ParityGates.INK_CUT)) return 0.0
        return (dot / base).coerceAtMost(1.0)
    }

    // A gradient can cross from lighter than the ink to darker within one glyph.
    // Remove the paper-to-paper direction before measuring the component toward
    // the core. Only accept mixtures inside the triangle of the three colors.
    private class Gradient(val paper: Int, val other: Int, val core: Int) {
        private val axis = distance(paper, other).toDouble()
        private val stroke = distance(paper, core).toDouble()
        private val along = (axis + stroke - distance(other, core)) / 2
        private val normal = if (axis > 0) stroke - along * along / axis else 0.0
        val usable = along > stroke && normal >= MIN_SQUARED

        fun coverage(p: Int): Double? {
            // Dot products of RGB offsets from paper, via squared distances.
            val length = distance(paper, p)
            val shade = (axis + length - distance(other, p)) / 2
            val ink = (stroke + length - distance(core, p)) / 2
            val a = (ink - shade * along / axis) / normal
            val b = (shade - a * along) / axis
            if (b < -NO_INK || a + b > 1 + NO_INK || a !in -NO_INK..1.0 + NO_INK) return null
            if (length - a * ink - b * shade > FLAT) return null
            return a.coerceIn(0.0, 1.0)
        }
    }

    // A flat crossbar can look like a patch of paper. Trace the same cores and
    // antialiased edges to exposed paper on both sides of the bar before weighing it.
    private fun restoreCrossbars(
        px: IntArray, w: Int, paper: Int, core: Int, result: DoubleArray, excluded: BooleanArray?,
    ) {
        var previous = -1
        for (right in px.indices) {
            if (result[right] < 1 - ParityGates.INK_CUT || distance(px[right], core) > FLAT) continue
            val left = previous
            previous = right
            // A paper sample needs three pixels between the two antialiased edges.
            if (left < 0 || left / w != right / w || right - left < 6) continue
            if (excluded != null && (left..right).any { excluded[it] }) continue
            val a = left + 1
            val b = right - 1
            val first = coverage(paper, core, px[a])
            val last = coverage(paper, core, px[b])
            val fringe = if (first <= last) px[a] else px[b]
            val edge = minOf(first, last)
            if (edge < ParityGates.INK_CUT || (a + 1 until b).all { distance(px[it], paper) <= FLAT }) continue
            val stems = intArrayOf(left, a, b, right)
            fun exposed(step: Int): Boolean {
                var offset = step
                while (left + offset in px.indices) {
                    if (stems.any { distance(px[it], px[it + offset]) > FLAT }) break
                    if ((a + 1 until b).all { distance(px[it + offset], paper) <= FLAT }) return true
                    offset += step
                }
                return false
            }
            if (!exposed(-w) || !exposed(w)) continue
            // A detached patch or a dip below the fringe is paper. In either case
            // the unchanged edges still belong to their stems. Never lower valid local coverage.
            result[a] = maxOf(result[a], first)
            result[b] = maxOf(result[b], last)
            if ((a + 1 until b).all { coverage(paper, core, px[it]) >= edge || distance(px[it], fringe) <= FLAT }) {
                for (i in a + 1 until b) result[i] = maxOf(result[i], coverage(paper, core, px[i]))
            }
        }
    }

    /**
     * The core to weigh both sides against when each chose another one, or null when they chose the same or share neither.
     * A graph line that shows through a stem tints a few of its pixels, and two levels decide whether they support each
     * other: the tint was then the core on one side only, and the same digits weighed 12% apart. Two tints of one text stand
     * out about as much from their paper. A core that stands out far less is a thinner or fainter stroke, which the other
     * side can have too, as the soft edge of a full one. Weighed against that edge its full strokes would count for nothing.
     */
    fun sharedCore(web: ParityGates.Cores, vitro: ParityGates.Cores, color: Int): Int? =
        if (same(web.chosen, vitro.chosen) || !equallyStrong(web, vitro)) null
        else listOf(web.chosen, vitro.chosen).filter { web.has(it) && vitro.has(it) }.minByOrNull { distance(it, color) }

    private fun equallyStrong(a: ParityGates.Cores, b: ParityGates.Cores): Boolean {
        val first = distance(a.paper, a.chosen).toDouble()
        val second = distance(b.paper, b.chosen).toDouble()
        return maxOf(first, second) <= SAME_STRENGTH * SAME_STRENGTH * minOf(first, second)
    }

    /**
     * Use the observed core, even if it is only one pixel wide. Check its direction against the dump. [px] is a crop that starts
     * at the screen's row [originY]: the profile's top is the screen's, as the [silhouette]'s is already.
     */
    fun profile(
        px: IntArray, w: Int, color: Int, excluded: BooleanArray?, withColumns: Boolean,
        silhouette: ParityGates.Profile? = null, sharedCore: Int? = null, originY: Int,
    ): ParityGates.Profile? {
        // Prefer a supported stroke to a lone antialiased pixel near the declared color.
        val strokes = px.indices.filter { i ->
            (excluded == null || !excluded[i]) && (i >= w && distance(px[i], px[i - w]) <= FLAT ||
                i % w > 0 && distance(px[i], px[i - 1]) <= FLAT)
        }.mapTo(LinkedHashSet()) { px[it] }
        val core = sharedCore ?: strokes.minByOrNull { distance(it, color) } ?: return null
        // A tinted stroke can have a flat center. Paper must be at least halfway
        // back toward the background (one quarter of the squared distance). A lone interior patch cannot support both ends of a row.
        // Cap this test by the usual paper contrast: on a two-tone row the farther
        // color must not cause us to erase the paper closer to the text.
        val paper = ParityGates.background(px)
        val cores = ParityGates.Cores(core, strokes, paper)
        val reference = distance(paper, core)
        // A patch nearer the text than that counts if no farther color is in its row. The soft last row of a letter then counts by
        // itself (#5554), and one level in one pixel decides whether it does. Such a row lies on a full stroke and ends there: paper
        // can lie on a stroke too, but goes on in the next row.
        val near = List(px.size / w) { y ->
            val candidates = spans(px, w, y, core)
            val far = candidates.maxOfOrNull { distance(px[it.first], core) } ?: 0
            candidates.filter { 4 * distance(px[it.first], core) >= minOf(reference, far) }
        }
        fun beside(span: IntRange, fits: (Int) -> Boolean) = intArrayOf(-w, w).any { next ->
            var run = 0
            span.any { i -> run = if (i + next in px.indices && fits(px[i + next])) run + 1 else 0; run == 3 }
        }
        fun softEdge(span: IntRange): Boolean {
            val shade = px[span.first]
            return 4 * distance(shade, core) < reference && beside(span) { 4 * distance(it, core) < distance(shade, core) } &&
                !beside(span) { distance(it, shade) <= FLAT }
        }
        fun ends(row: List<IntRange>) = if (row.size == 1 && row[0].first % w != 0 && row[0].last % w != w - 1) emptyList() else row
        val firm = near.map { row -> ends(row.filterNot(::softEdge)) }
        // Without any paper left, a text is read as it was: it never passes for want of a background.
        val rows = if (firm.any { it.isNotEmpty() }) firm else near.map(::ends)
        val supported = rows.indices.filter { rows[it].isNotEmpty() }
        // A horizontal ramp may have no flat triples. In that case the column
        // ends must supply an independent background estimate for every pixel.
        val stripes = List(w) { x -> verticalPaper(px, w, x, color) }
        if (supported.isEmpty() && stripes.any { it == null }) return null
        val other = rows.asSequence().flatten().map { px[it.first] }.maxByOrNull { distance(it, paper) }
        val gradient = other?.let { Gradient(paper, it, core) }?.takeIf { it.usable }
        val result = DoubleArray(px.size)
        if (supported.isNotEmpty()) for (y in rows.indices) {
            // A horizontal stroke can cover a whole row. Borrow the paper at the same x from the nearest row.
            val source = if (rows[y].isNotEmpty()) y else supported.minBy { abs(it - y) }
            var left = -1
            fun gap(end: Int) {
                // A single blended pixel between two different patches can be the artwork's edge.
                if (left >= 0 && end < w && end == left + 2 && distance(px[source * w + left], px[source * w + end]) > FLAT &&
                    distance(px[y * w + left + 1], core) > FLAT) return
                // Matching paper on both sides gives a direct measurement.
                val flat = left >= 0 && end < w && distance(px[source * w + left], px[source * w + end]) <= FLAT
                val ramp = if (flat) null else gradient
                for (i in left + 1 until end) {
                    val side = if (left < 0 || end < w && end - i < i - left) end else left
                    val bg = px[source * w + side]
                    val k = y * w + i
                    if (ParityGates.InkDirection(bg, color).accepts(core)) result[k] = ramp?.coverage(px[k]) ?: coverage(bg, core, px[k])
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
        // Trust interpolation under a stroke only when visible horizontal paper
        // agrees. A horizontal band can otherwise look like a vertical gradient.
        val consistent = rows.indices.all { y ->
            rows[y].all { span -> span.all { k ->
                val stripe = stripes[k % w]
                stripe != null && distance(px[k], stripe(y)) <= FLAT
            } }
        }
        if (consistent) for (x in stripes.indices) {
            val stripe = stripes[x] ?: continue
            for (y in rows.indices) {
                val bg = stripe(y)
                val k = y * w + x
                result[k] = if (ParityGates.InkDirection(bg, color).accepts(core)) coverage(bg, core, px[k]) else 0.0
            }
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
        if (ParityGates.InkDirection(paper, color).accepts(core)) restoreCrossbars(px, w, paper, core, result, excluded)
        var mass = 0.0
        val edges = DoubleArray(w)
        val columns = if (withColumns) DoubleArray(w) else null
        var top = rows.size
        var bottom = -1
        for (i in result.indices) {
            val c = result[i]
            if (c < ParityGates.INK_CUT) continue
            mass += c
            top = minOf(top, i / w)
            bottom = i / w
            if (columns != null) columns[i % w] += c
            edges[i % w] = maxOf(edges[i % w], c)
        }
        val first = edges.indexOfFirst { it > 0 }
        if (first < 0) return null
        val last = edges.indexOfLast { it > 0 }
        val width = if (first == last) 1.0 else last - first - 1 + edges[first] + edges[last]
        // Without a flat patch the luma mask can count the ramp itself as ink.
        if (supported.isNotEmpty() && silhouette != null) return silhouette.copy(localWeight = mass / width, cores = cores)
        val shares = if (columns == null) emptyList() else (first..last).map { columns[it] / mass }
        return ParityGates.Profile(mass, last - first + 1, bottom - top + 1, originY + top, shares, localWeight = mass / width, cores = cores)
    }
}
