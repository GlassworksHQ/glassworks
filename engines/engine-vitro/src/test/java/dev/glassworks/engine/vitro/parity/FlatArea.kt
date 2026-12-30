/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import kotlin.math.sqrt

/** A small shift in the color of a whole surface can escape every 16 px mean in [ParityDiff]. */
object FlatArea {
    private const val TILE = 8
    private const val MIN_TILES = 16
    private const val CAP = 64

    data class Fill(val web: Int, val vitro: Int, val tiles: Int) {
        // Start at 32 × 32 CSS px worth of fill. Double the weight at 64 × 64 and stop there.
        val score = sqrt(ParityGates.yiq(web, vitro) * minOf(tiles, CAP) / MIN_TILES)
        private fun hex(color: Int) = "#" + (color and 0xffffff).toString(16).padStart(6, '0')
        override fun toString() = "${tiles * TILE * TILE} CSS px², web ${hex(web)}, Vitro ${hex(vitro)}"
    }

    class Screen(val pixels: IntArray, val width: Int, val height: Int, val slot: IntArray) {
        fun offset(x: Int, y: Int) = (slot[1] + y) * width + slot[0] + x

        fun solid(start: Int, size: Int): Boolean {
            val color = pixels[start]
            for (row in 0 until size) {
                val i = start + row * width
                for (j in i until i + size) if (pixels[j] != color) return false
            }
            return true
        }
    }

    /** Only complete tiles inside both visible cells. A region mask touching even one pixel breaks the fill. */
    fun worst(web: Screen, vitro: Screen, density: Float, masks: List<IntArray>, margin: Int): Fill? {
        // Rounding 10.65 up at 213 dpi would leave only four full tiles in 40 CSS px.
        val step = (TILE * density).toInt().coerceAtLeast(1)
        val a = web.slot
        val b = vitro.slot
        val x0 = maxOf(0, -a[0], -b[0])
        val y0 = maxOf(0, -a[1], -b[1])
        val cols = (minOf(a[2], b[2], web.width - a[0], vitro.width - b[0]) - x0) / step
        val rows = (minOf(a[3], b[3], web.height - a[1], vitro.height - b[1]) - y0) / step
        if (cols <= 0 || rows <= 0 || cols * rows < MIN_TILES) return null
        val tiles = LongArray(cols * rows)
        var count = 0
        for (row in 0 until rows) for (col in 0 until cols) {
            val x = x0 + col * step
            val y = y0 + row * step
            val i = web.offset(x, y)
            val j = vitro.offset(x, y)
            val src = web.pixels[i]
            val dst = vitro.pixels[j]
            if (src == dst || !web.solid(i, step) || !vitro.solid(j, step)) continue
            if (masks.any { r ->
                    x + margin < r[0] + r[2] && x + margin + step > r[0] &&
                        y + margin < r[1] + r[3] && y + margin + step > r[1]
                }) continue
            tiles[row * cols + col] = (src.toLong() shl 32) or (dst.toLong() and 0xffffffffL)
            count++
        }
        return if (count < MIN_TILES) null else strongest(tiles, cols)
    }

    /** Four-connected tiles of one ordered color pair. Zero marks absent and visited tiles. */
    private fun strongest(tiles: LongArray, cols: Int): Fill? {
        val queue = IntArray(tiles.size)
        var best: Fill? = null
        for (start in tiles.indices) {
            val pair = tiles[start]
            if (pair == 0L) continue
            var size = 0
            fun visit(i: Int) {
                if (tiles[i] == pair) {
                    tiles[i] = 0L
                    queue[size++] = i
                }
            }
            visit(start)
            var head = 0
            while (head < size) {
                val i = queue[head++]
                if (i >= cols) visit(i - cols)
                if (i + cols < tiles.size) visit(i + cols)
                if (i % cols > 0) visit(i - 1)
                if (i % cols < cols - 1) visit(i + 1)
            }
            if (size < MIN_TILES) continue
            val fill = Fill((pair shr 32).toInt(), pair.toInt(), size)
            if (best == null || fill.score > best.score) best = fill
        }
        return best
    }
}
