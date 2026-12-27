/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/** Lanczos-2 for a flat PNG drawn small. A filtered bitmap draw takes just two rows, missing a wall between
 * them (#4687). Each pass here sees the whole footprint. Only the rows for one vertical kernel are live. */
internal class PlanFilter(private val source: Bitmap, private val width: Int, private val height: Int, sample: Int) {
    private class Axis(input: Int, output: Int, sample: Int) {
        private val scale = input.toDouble() / output
        val taps = ceil(4 * scale).toInt()
        val start = IntArray(output)
        val weights = FloatArray(output * taps)

        init {
            // Android takes pixel 1 of each pair, 2 of each four, etc. Its center lies half an original
            // pixel beyond the block center. Measure the output centers from that first sample.
            val offset = if (sample > 1) 0.5 / sample else 0.0
            for (i in 0 until output) {
                val center = (i + 0.5) * scale - 0.5 - offset
                val first = floor(center - 2 * scale).toInt() + 1
                start[i] = maxOf(0, first)
                var sum = 0.0
                for (j in first until first + taps) {
                    val distance = (j - center) / scale
                    if (distance >= 2) break
                    val x = PI * distance
                    val weight = if (x == 0.0) 1.0 else 2 * sin(x) * sin(x / 2) / (x * x)
                    val at = j.coerceIn(0, input - 1) - start[i]
                    weights[i * taps + at] += weight.toFloat()
                    sum += weight
                }
                for (j in 0 until taps) weights[i * taps + j] /= sum.toFloat()
            }
        }
    }

    private val across = Axis(source.width, width, sample)
    private val down = Axis(source.height, height, sample)
    private val pixels = IntArray(source.width)
    private val previous = IntArray(source.width)
    private val rows = Array(minOf(source.height, down.taps)) { FloatArray(width * 4) }
    private val line = FloatArray(width * 4)

    /** getPixels returns straight color. Multiply by alpha before either pass, and undo that only on output. */
    private fun horizontal(y: Int) {
        source.getPixels(pixels, 0, source.width, 0, y, source.width, 1)
        val row = rows[y % rows.size]
        // Long straight walls leave many consecutive rows identical.
        if (y > 0 && pixels.contentEquals(previous)) {
            rows[(y - 1) % rows.size].copyInto(row)
            return
        }
        pixels.copyInto(previous)
        for (x in 0 until width) {
            val first = across.start[x]
            var a = 0f
            var r = 0f
            var g = 0f
            var b = 0f
            for (i in 0 until minOf(across.taps, pixels.size - first)) {
                val c = pixels[first + i]
                val weight = across.weights[x * across.taps + i] * (c ushr 24)
                a += weight
                r += weight * (c shr 16 and 255)
                g += weight * (c shr 8 and 255)
                b += weight * (c and 255)
            }
            row[4 * x] = a
            row[4 * x + 1] = r
            row[4 * x + 2] = g
            row[4 * x + 3] = b
        }
    }

    private fun channel(value: Float) = value.roundToInt().coerceIn(0, 255)

    fun draw(out: Bitmap) {
        var next = 0
        for (y in 0 until height) {
            line.fill(0f)
            val first = down.start[y]
            for (i in 0 until minOf(down.taps, source.height - first)) {
                val index = first + i
                if (index == next) horizontal(next++)
                val row = rows[index % rows.size]
                val weight = down.weights[y * down.taps + i]
                for (j in row.indices) line[j] += weight * row[j]
            }
            for (x in 0 until width) {
                val at = 4 * x
                val a = line[at]
                pixels[x] = if (a < 0.5f) 0 else (channel(a) shl 24) or
                    (channel(line[at + 1] / a) shl 16) or (channel(line[at + 2] / a) shl 8) or channel(line[at + 3] / a)
            }
            out.setPixels(pixels, 0, width, 0, y, width, 1)
        }
    }
}
