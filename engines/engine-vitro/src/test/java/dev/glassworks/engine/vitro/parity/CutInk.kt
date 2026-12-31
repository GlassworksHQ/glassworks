/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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

    /** How far from the ground to the text's color a pixel has to be to count as a letter's: under it, it's a soft edge. */
    private const val INK = 1.0 / 3

    /** The contrast assumed for a text whose color the page doesn't give, in luma. */
    private const val UNKNOWN = 128.0

    /** The least contrast counted with, in luma: under it, noise between the two pictures would count as letters. */
    private const val FAINT = 36.0

    /** What a letter's pixel looks like on one side: [ground] in luma, and how much [darker] or lighter than it, at least [least]. */
    private class Look(val ground: Double, val darker: Boolean?, val least: Double) {
        /** Only toward the text's own color: a shape's edge under the text (a badge's pill, a header) is no letter. */
        fun isInk(luma: Double): Boolean = when (darker) {
            true -> ground - luma >= least
            false -> luma - ground >= least
            null -> abs(luma - ground) >= least
        }
    }

    /**
     * How many rows differ between the two sides' edges, at the line's top or its bottom, whichever has more: rows in which
     * one side has a letter's pixel and the other has none there or a column beside it. A line without a
     * box on both sides can't be looked at: every row then counts.
     *
     * A whole text a px or two higher or lower isn't cut, and its place has a gate of its own ([ParityGates.placeProblems]).
     * So where the boxes are one height, the rows are also lined up by them, and the better fit counts.
     */
    fun rows(pair: ParityGates.TextPair, web: Side, vitro: Side): Int {
        val w = pair.web.box ?: return Int.MAX_VALUE
        val run = pair.vitro ?: return Int.MAX_VALUE
        val v = run.box ?: return Int.MAX_VALUE
        val off = if (abs(w[3] - v[3]) > 1) 0 else ((v[1] - vitro.y + v[3] / 2.0) - (w[1] - web.y + w[3] / 2.0)).roundToInt()
        return setOf(0, off).minOf { rows(pair.web, w, run, v, web, Side(vitro.px, vitro.w, vitro.h, vitro.x, vitro.y + it)) }
    }

    private fun rows(webRun: ParityGates.Run, w: IntArray, run: ParityGates.Run, v: IntArray, web: Side, vitro: Side): Int {
        // Rows and columns from here on count from the card's corner, which is how the two pictures line up.
        val webTop = w[1] - web.y + webRun.cutTop
        val vitroTop = v[1] - vitro.y + run.cutTop
        val webEnd = w[1] - web.y + w[3] - webRun.cutBottom
        val vitroEnd = v[1] - vitro.y + v[3] - run.cutBottom
        val columns = min(w[0] - web.x, v[0] - vitro.x) until max(w[0] - web.x + w[2], v[0] - vitro.x + v[2])
        val webLook = look(webRun, web)
        val vitroLook = look(run, vitro)
        fun ink(s: Side, look: Look, x: Int, y: Int) = luma(s, x, y)?.let(look::isInk)
        // Off the picture there's nothing to compare with.
        fun alone(a: Side, al: Look, b: Side, bl: Look, x: Int, y: Int): Boolean {
            if (ink(a, al, x, y) != true) return false
            val near = (x - 1..x + 1).mapNotNull { ink(b, bl, it, y) }
            return near.isNotEmpty() && near.none { it }
        }
        fun band(a: Double, b: Double) = (floor(min(a, b)).toInt() until ceil(max(a, b)).toInt()).count { y ->
            columns.any { x -> alone(web, webLook, vitro, vitroLook, x, y) || alone(vitro, vitroLook, web, webLook, x, y) }
        }
        return max(band(webTop, vitroTop), band(webEnd, vitroEnd))
    }

    private fun luma(s: Side, x: Int, y: Int): Double? {
        val sx = s.x + x
        val sy = s.y + y
        return if (sx in 0 until s.w && sy in 0 until s.h) ParityGates.luma(s.px[sy * s.w + sx]) else null
    }

    private fun look(run: ParityGates.Run, s: Side): Look {
        val b = run.box
        val xs = if (b == null) IntRange.EMPTY else max(0, b[0]) until min(s.w, b[0] + b[2])
        val ys = if (b == null) IntRange.EMPTY else max(0, b[1]) until min(s.h, b[1] + b[3])
        if (xs.isEmpty() || ys.isEmpty()) return Look(0.0, null, INK * UNKNOWN)
        val inBox = IntArray(xs.count() * ys.count())
        var k = 0
        for (y in ys) for (x in xs) inBox[k++] = s.px[y * s.w + x]
        val ground = ParityGates.luma(ParityGates.background(inBox))
        val color = run.color ?: return Look(ground, null, INK * UNKNOWN)
        val away = ParityGates.luma(color) - ground
        return Look(ground, away < 0, INK * max(abs(away), FAINT))
    }
}
