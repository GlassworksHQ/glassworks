/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * Ported to Kotlin from zrender 6.1.0 (https://github.com/ecomfe/zrender), Copyright (c) 2017, Baidu Inc., under the BSD
 * 3-Clause License (LICENSES/BSD-3-Clause.txt): `src/graphic/helper/parseText.ts`. Changed: only how a plain
 * text wraps and is cut short.
 *
 * [ZrText.fit] is ported from the Home Assistant frontend 20261125.5 (https://github.com/home-assistant/frontend,
 * `src/components/chart/fit-label-font-size.ts`), Copyright Home Assistant contributors, under the Apache License 2.0
 * (LICENSES/Apache-2.0.txt). Changed: translated to Kotlin.
 */

package dev.glassworks.engine.vitro.cards

import kotlin.math.floor

/** How ECharts' canvas library lays its texts out (zrender 6.1.0, `src/graphic/helper/parseText.ts`). */
internal object ZrText {
    /**
     * `isWordBreakChar`: whether a line may end before or after [ch]: a space and `,&?/;]`, and anything outside the
     * alphabets zrender knows, such as Chinese and Japanese.
     */
    fun breaks(ch: Char): Boolean = when (ch.code) {
        in 0x20..0x24F, in 0x370..0x10FF, in 0x1200..0x13FF, in 0x1E00..0x206F -> ch in " ,&?/;]"
        else -> true
    }

    /**
     * `measureCharWidth` at [sizeCss] px: an ASCII letter's own width, rounded to Gecko's canvas app units when [au] > 0
     * (`AppUnitsPerDevPixel = round(60 / density)`, 40 at 1.5x, where `CanvasRenderingContext2D.measureText` shapes the
     * `sizeCss` font in app units and divides by [au]; #4192), and for any other that of a Chinese one, as wide as the
     * text is high.
     */
    fun charWidth(ch: Char, sizeCss: Float = 12f, au: Int = 0): Double {
        if (ch.code > 127) return sizeCss.toDouble()
        // Asked for each letter of each name on every draw, at sizes that follow the readings: worked out once for them all.
        if (asciiWidths[ch.code].isNaN()) asciiWidths[ch.code] = ChartView.width(ch.toString(), EM)
        val raw = (asciiWidths[ch.code] * sizeCss / EM).toDouble()
        return if (au > 0) floor(raw * au + 0.5) / au else raw
    }

    /** Roboto's em, at which [ChartView.width] measures: a width follows from it for any size without rounding. */
    private const val EM = 2048f
    private val asciiWidths = FloatArray(128) { Float.NaN }

    /**
     * `overflow: "truncate"`: [text] as it is where [room] holds it, else what a guess of its letters' widths and then of
     * its share gives, twice at most, before "...". [width] is a text's own.
     */
    fun truncate(text: String, room: Double, width: (String) -> Double, charWidth: (Char) -> Double): String {
        val box = maxOf(0.0, room - 1)
        if (box == 0.0) return ""
        var wide = width(text)
        if (wide <= box) return text
        val dots = if (width(DOTS) > box) "" else DOTS
        val content = box - if (dots.isEmpty()) 0.0 else width(dots)
        var line = text
        for (j in 0..1) {
            if (wide <= content) break
            line = line.take(if (j > 0) (if (wide > 0) (line.length * content / wide).toInt() else 0) else {
                var sum = 0.0
                line.takeWhile { (sum < content).also { _ -> sum += charWidth(it) } }.length
            })
            wide = width(line)
        }
        return line + dots
    }

    private const val DOTS = "..."

    /** What [breaks] everywhere: outside the alphabets zrender knows. */
    private val OTHER_LETTERS = Regex("[^\\u0020-\\u024F\\u0370-\\u10FF\\u1200-\\u13FF\\u1E00-\\u206F]")

    /**
     * `fitLabelFontSize` (HA's fit-label-font-size.ts): the largest size up to [sizeCss] at which [text], wrapped in
     * [width], is no higher than [height] and no word is broken.
     */
    fun fit(text: String, sizeCss: Float, width: Float, height: Float, au: Int = 0): Float {
        fun lines(of: String, room: Double) = wrap(of, room) { charWidth(it, sizeCss, au) }
        val room = maxOf(width - 1.0, 1.0)
        // A smaller letter in the same box wraps as this one does in a wider one.
        fun roomAt(size: Double) = room * sizeCss / size
        val plain = text.split('\n').size
        // As ECharts measures it: with its border.
        val whole = plain * sizeCss + 2.0
        val words = text.split(' ', ',', '&', '?', '/', ';', ']').flatMap { w -> w.split(OTHER_LETTERS) }.filter { it.isNotEmpty() }
        val most = height / whole * sizeCss
        fun fits(size: Double): Boolean {
            val at = roomAt(size)
            if (words.any { lines(it, at).size > 1 }) return false
            return size <= most * (whole / (whole + (lines(text, at).size - plain) * sizeCss))
        }
        var low = 0.0
        var high = minOf(sizeCss.toDouble(), most)
        if (fits(high)) low = high else repeat(10) {
            val middle = (low + high) / 2
            if (fits(middle)) low = middle else high = middle
        }
        // A space that starts a line would indent it.
        val space = charWidth(' ', sizeCss, au)
        repeat(3) {
            val at = roomAt(low)
            if (text.split('\n').any { p -> lines(p, at).drop(1).any { it.startsWith(' ') } }) low = room * sizeCss / (at + space)
        }
        return low.toFloat()
    }

    /**
     * `wrapText` for `overflow: "break"`: [text]'s lines in a box [width] wide, its characters as wide as [measure] gives
     * them one by one. A word too long for a line is broken where it's full, and a space that doesn't fit starts the next.
     */
    fun wrap(text: String, width: Double, measure: (Char) -> Double): List<String> {
        val lines = ArrayList<String>()
        val line = StringBuilder()
        val word = StringBuilder()
        var wordWidth = 0.0
        var used = 0.0
        for (ch in text) {
            if (ch == '\n') {
                lines += line.toString() + word
                line.setLength(0); word.setLength(0)
                wordWidth = 0.0
                used = 0.0
                continue
            }
            val w = measure(ch)
            val inWord = !breaks(ch)
            if (used + w > width) {
                if (used == 0.0) {
                    if (inWord) {
                        lines += word.toString()
                        word.setLength(0); word.append(ch)
                        wordWidth = w
                    } else lines += ch.toString()
                } else if (line.isNotEmpty() || word.isNotEmpty()) {
                    if (inWord) {
                        if (line.isEmpty()) {
                            line.append(word)
                            word.setLength(0)
                            wordWidth = 0.0
                        }
                        lines += line.toString()
                        line.setLength(0)
                        word.append(ch)
                        wordWidth += w
                        used = wordWidth
                    } else {
                        line.append(word)
                        word.setLength(0)
                        wordWidth = 0.0
                        lines += line.toString()
                        line.setLength(0); line.append(ch)
                        used = w
                    }
                }
                continue
            }
            used += w
            if (inWord) {
                word.append(ch)
                wordWidth += w
            } else {
                line.append(word).append(ch)
                word.setLength(0)
                wordWidth = 0.0
            }
        }
        line.append(word)
        if (line.isNotEmpty()) lines += line.toString()
        return lines
    }
}
