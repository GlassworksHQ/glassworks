/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import kotlin.math.abs

/** A small glyph can change color without changing the mean of a region or the weight of its strokes (#3608). */
internal object DeviceTextColor {
    /** Same per-channel limit as [HostTextColor]. A device run also covers one- and two-character labels. */
    const val LIMIT = 16
    class Result(val checked: Int, val faded: Int, val problems: List<String>)

    fun check(pairs: List<ParityGates.TextPair>, web: CutInk.Side, vitro: CutInk.Side): Result {
        var checked = 0
        var faded = 0
        val problems = mutableListOf<String>()
        for (pair in pairs) {
            val v = pair.vitro ?: continue
            if (pair.problems.isNotEmpty() || !ParityGates.samePairedText(pair)) continue
            val a = sample(web, pair.web) ?: continue
            val b = sample(vitro, v) ?: continue
            if (apart(a.paper, b.paper) > LIMIT || apart(a.paper, a.ink) <= LIMIT) continue
            checked++
            if (pair.web.faded) faded++
            if (!a.matches(b)) {
                problems += "text color differs: “${pair.web.visible.take(40)}” web ${hex(a.ink)}, Vitro ${hex(b.ink)}"
            }
        }
        return Result(checked, faded, problems)
    }

    private class Sample(val paper: Int, val ink: Int, val second: Int, val pixels: IntArray) {
        private fun contains(c: Int) = pixels.any { apart(c, it) <= LIMIT }

        // A single pixel where two strokes cross can be brighter than either (a clock hand over a numeral).
        // Prefer a peak supported by another pixel when the strongest samples disagree.
        private fun supported() = if (pixels.count { apart(it, ink) <= LIMIT } > 1) ink else second

        fun matches(other: Sample): Boolean {
            if (apart(ink, other.ink) <= LIMIT) return true
            val a = supported()
            val b = other.supported()
            return apart(a, b) <= LIMIT || contains(b) && other.contains(a)
        }
    }

    private fun sample(side: CutInk.Side, run: ParityGates.Run): Sample? {
        val (x, y, w, h) = run.weighBox ?: run.box ?: return null
        if (w < 3 || h < 3 || x < 0 || y < 0 || x + w > side.w || y + h > side.h) return null
        val pixels = IntArray(w * h) { side.px[(y + it / w) * side.w + x + it % w] }
        val paper = ParityGates.background(pixels)
        var ink = paper
        var second = paper
        // A rounded crop can include a row or column of a neighbouring run. A stem on the
        // edge is still the label's when it reaches its own color (a narrow F).
        for (row in 1 until h - 1) for (col in 0 until w) {
            val pixel = pixels[row * w + col]
            if ((col == 0 || col == w - 1) && (run.color?.let { apart(pixel, it) <= LIMIT } != true)) continue
            if (distance(pixel, paper) > distance(ink, paper)) {
                second = ink
                ink = pixel
            } else if (distance(pixel, paper) > distance(second, paper)) second = pixel
        }
        return Sample(paper, ink, second, pixels)
    }

    private fun distance(a: Int, b: Int): Int {
        fun squared(shift: Int): Int {
            val d = (a shr shift and 255) - (b shr shift and 255)
            return d * d
        }
        return squared(16) + squared(8) + squared(0)
    }

    private fun apart(a: Int, b: Int): Int {
        fun delta(shift: Int) = abs((a shr shift and 255) - (b shr shift and 255))
        return maxOf(delta(16), delta(8), delta(0))
    }

    private fun hex(c: Int) = "#%06x".format(c and 0xffffff)
}
