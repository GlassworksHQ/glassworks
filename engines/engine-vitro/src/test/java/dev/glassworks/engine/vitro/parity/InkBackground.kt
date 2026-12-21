/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.parity.ParityGates.INK_CUT
import dev.glassworks.engine.vitro.parity.ParityGates.InkDirection
import dev.glassworks.engine.vitro.parity.ParityGates.distance
import dev.glassworks.engine.vitro.parity.ParityGates.luma
import kotlin.math.abs
import kotlin.math.min

/** Estimate the background beneath text drawn across artwork. Each bucket holds count and RGB sums. */
internal object InkBackground {
    private fun mean(c: IntArray) =
        (0xff shl 24) or ((c[1] / c[0]) shl 16) or ((c[2] / c[0]) shl 8) or (c[3] / c[0])

    private val rank = compareBy<Map.Entry<Int, IntArray>>({ it.value[0] }, { -it.key })

    fun pick(counts: Map<Int, IntArray>, size: Int, text: Int): Int {
        val best = counts.maxWith(rank).value
        val bg = mean(best)
        if (best[0] * 2 > size) return bg
        // A solid accent can outrank either shade of a two-tone background, but not their sum.
        val group = majority(counts.values, best, size, text) ?: run {
            val second = counts.asSequence().filter { it.value !== best }.maxWith(rank).value
            majority(counts.values, second, size, text) ?: return bg
        }
        if (group.size == 2) {
            val a = mean(group[0])
            val b = mean(group[1])
            val accent = counts.asSequence().filter { it.value !in group }.maxWithOrNull(rank)?.value
            // Interpolating between the shades must not turn an entire band of artwork into
            // ink or vice versa. When they disagree, use the higher-contrast endpoint. A faint
            // antialiased edge can itself be the second shade and lies closer to the text.
            if (accent != null && InkDirection(a, text).accepts(mean(accent)) != InkDirection(b, text).accepts(mean(accent))) {
                val fg = luma(text)
                return if (abs(luma(a) - fg) >= abs(luma(b) - fg)) a else b
            }
        }
        // Balance similarly common shades. Limit gradient buckets to the average population.
        val cap = if (group.size == 2) (group[0][0] + 1) / 2 else size / counts.size
        val total = IntArray(4)
        for (bucket in group) {
            val votes = min(bucket[0], cap)
            total[0] += votes
            for (i in 1..3) total[i] += votes * (bucket[i] / bucket[0])
        }
        return mean(total)
    }

    private fun majority(counts: Collection<IntArray>, best: IntArray, size: Int, text: Int): List<IntArray>? {
        val bg = mean(best)
        val pooled = mutableListOf(best)
        var population = best[0]
        val base = luma(bg)
        val fg = luma(text)
        val contrast = distance(bg, text)
        for (bucket in counts) {
            if (bucket === best) continue
            val shade = mean(bucket)
            val y = luma(shade)
            if (abs(base - y) >= INK_CUT * min(abs(fg - base), abs(fg - y))) continue
            if (distance(bg, shade) >= INK_CUT * min(contrast, distance(shade, text))) continue
            population += bucket[0]
            pooled.add(bucket)
        }
        return pooled.takeIf { population * 2 > size }
    }
}
