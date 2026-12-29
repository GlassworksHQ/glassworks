/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import kotlin.math.abs

/** The new positions of a wrapping flex row, in CSS px. Labels in one item wrap together. */
internal object ReflowPositions {
    class Label(val item: Int, val x: Double, val y: Double, val width: Double, val before: Double, val after: Double, val chip: Boolean = false)

    fun offsets(labels: List<Label>, center: Double, firstY: Double, available: Double, rtl: Boolean, touch: Boolean = false): List<Double> {
        val offsets = mutableListOf<Double>()
        var top = firstY - if (touch) 20.0 else HEIGHT / 2
        var start = 0
        while (start < labels.size) {
            var end = start
            var used = 0.0
            while (end < labels.size) {
                var next = end
                var width = if (end == start) 0.0 else GAP
                do {
                    val label = labels[next++]
                    width += label.before + label.width + label.after
                } while (next < labels.size && labels[next].item == labels[end].item)
                if (end > start && used + width > available) break
                used += width
                end = next
            }
            // A coarse pointer grows only rows with a toggle. A chip by itself remains 24 px.
            val height = if (touch && !labels[start].chip) 40.0 else HEIGHT
            val y = top + height / 2
            var cursor = -used / 2
            var previous: Double? = null
            for (i in start until end) {
                val label = labels[i]
                if (i > start && labels[i - 1].item != label.item) cursor += GAP
                cursor += label.before
                val expected = if (rtl) center - cursor - label.width else center + cursor
                val dx = label.x - expected
                // Two labels can move in opposite directions within the limit and lose the gap between them.
                offsets += maxOf(abs(dx), abs(label.y - y), abs(dx - (previous ?: dx)))
                previous = dx
                cursor += label.width + label.after
            }
            top += height + if (touch) 0.0 else GAP
            start = end
        }
        return offsets
    }

    // ha-chart-base.ts .chart-legend ul and li, 20260930.5 through 20261125.5.
    private const val GAP = 8.0
    private const val HEIGHT = 24.0
}
