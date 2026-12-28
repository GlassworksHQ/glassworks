/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Whether a line that the two sides say is cut differently ([ParityGates.cutProblems]) looks different where it's cut.
 *
 * Each side counts its cut from its own glyph box, and for the same letters those can differ in height: Vitro's box for a
 * clock's digits is taller than the page's, and a fallback font's is shorter. What's cut of the empty part is nothing
 * anyone sees, so the amounts alone fail cards that are drawn the same (every clock, in the full draw of 2026-12-28).
 */
internal object CutInk {
    /** One side's screenshot, and where its card starts on it. */
    class Side(val px: IntArray, val w: Int, val h: Int, val x: Int, val y: Int)

    /** The share of the text's contrast a pixel has to be off by: under it, it's the soft edge of the same letter. */
    private const val INK = 1.0 / 3

    /** The contrast assumed for a text whose color the page doesn't give, in luma. */
    private const val UNKNOWN = 128.0

    /** The least contrast counted with, in luma: under it, noise between the two pictures would count as letters. */
    private const val FAINT = 36.0

    /**
     * How many rows differ between the two sides' edges, at the line's top or its bottom, whichever has more: rows in which
     * one side has a pixel of the text's strength that the other doesn't have there or a column beside it. A line without a
     * box on both sides can't be looked at: every row then counts.
     */
    fun rows(pair: ParityGates.TextPair, web: Side, vitro: Side): Int {
        val w = pair.web.box ?: return Int.MAX_VALUE
        val run = pair.vitro ?: return Int.MAX_VALUE
        val v = run.box ?: return Int.MAX_VALUE
        // Rows and columns from here on count from the card's corner, which is how the two pictures line up.
        val webTop = w[1] - web.y + pair.web.cutTop
        val vitroTop = v[1] - vitro.y + run.cutTop
        val webEnd = w[1] - web.y + w[3] - pair.web.cutBottom
        val vitroEnd = v[1] - vitro.y + v[3] - run.cutBottom
        val columns = min(w[0] - web.x, v[0] - vitro.x) until max(w[0] - web.x + w[2], v[0] - vitro.x + v[2])
        val least = INK * max(contrast(pair.web, web), FAINT)
        fun band(a: Double, b: Double) =
            (floor(min(a, b)).toInt() until ceil(max(a, b)).toInt()).count { y -> columns.any { x -> differs(web, vitro, x, y, least) } }
        return max(band(webTop, vitroTop), band(webEnd, vitroEnd))
    }

    private fun differs(a: Side, b: Side, x: Int, y: Int, least: Double): Boolean = unmatched(a, b, x, y, least) || unmatched(b, a, x, y, least)

    /** [a]'s pixel at ([x], [y]) is [least] off from [b]'s there and from the ones beside it. */
    private fun unmatched(a: Side, b: Side, x: Int, y: Int, least: Double): Boolean {
        val at = luma(a, x, y) ?: return false
        val near = (x - 1..x + 1).mapNotNull { luma(b, it, y) }
        return near.isNotEmpty() && near.all { abs(it - at) >= least }
    }

    private fun luma(s: Side, x: Int, y: Int): Double? {
        val sx = s.x + x
        val sy = s.y + y
        return if (sx in 0 until s.w && sy in 0 until s.h) ParityGates.luma(s.px[sy * s.w + sx]) else null
    }

    private fun contrast(run: ParityGates.Run, s: Side): Double {
        val color = run.color ?: return UNKNOWN
        val b = run.box ?: return UNKNOWN
        val xs = max(0, b[0]) until min(s.w, b[0] + b[2])
        val ys = max(0, b[1]) until min(s.h, b[1] + b[3])
        if (xs.isEmpty() || ys.isEmpty()) return UNKNOWN
        val inBox = IntArray(xs.count() * ys.count())
        var k = 0
        for (y in ys) for (x in xs) inBox[k++] = s.px[y * s.w + x]
        return abs(ParityGates.luma(color) - ParityGates.luma(ParityGates.background(inBox)))
    }
}
