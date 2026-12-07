/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import kotlin.math.roundToInt

/**
 * The box a one-line text run is weighed in, the same on both sides of the device run.
 *
 * Each side starts from Gecko's range rect: the font's ascent and descent, each rounded up to a device px, around the
 * baseline (VitroDump.run, `lib/devicepage.mjs`). When the run's `line-height` is well under that and under its font
 * size (at most [CUT] of each: a clock's digits at 0.8, its seconds and AM/PM at 0.9), the web probe cuts the box to the
 * line box, about the same middle, because the rows above and below belong to the lines next to it. Vitro's dump cuts
 * it the same way. A `line-height: 1` text (the calendar's "+1", 11 px on a 12 px line) is under 0.9 of its glyph box
 * but not of its font size, so the web keeps its glyph box (d562d8641), and Vitro's dump must too: cut to 18 rows where
 * the web weighed 21, the narrow "+1" read 17.6% light at 324 px (device run 2026-12-02). Without
 * that, a clock's seconds ("00", 10 px at `line-height: 0.9`) were weighed in an 18 device px box on Vitro's side and a
 * 14 px one on the web's, and Vitro's took in the tops of the "AM" under them: their brighter ink (0.6 opacity against
 * the seconds' 0.4) set the run's peak, and the same strokes weighed 12% light (#1347).
 */
internal object RunBox {
    /** A line box at most this share of the glyph box and of the font size is the one a run is weighed in (`lib/devicepage.mjs`). */
    const val CUT = 0.9f

    /**
     * The (top, height) in device px of a one-line run whose glyph box is [top] to [bottom], whose line box is
     * [lineHeight] tall and whose font is [fontPx] (device px; 0 when unknown): the line box about the glyph box's middle
     * when it is at most [CUT] of the glyph box and of the font size, rounded as the report rounds the web's box (its top
     * and its height each to the nearest px), else the glyph box itself.
     */
    fun cut(top: Int, bottom: Int, lineHeight: Float, fontPx: Float = 0f): Pair<Int, Int> {
        val h = bottom - top
        if (lineHeight <= 0f || h <= 0 || lineHeight > CUT * h) return top to h
        // The web compares CSS px in doubles (9 <= 0.9 * 10); a hundredth of a px absorbs the float's rounding here.
        if (fontPx > 0f && lineHeight > CUT * fontPx + 0.01f) return top to h
        val mid = (top + bottom) / 2f
        return (mid - lineHeight / 2f).roundToInt() to lineHeight.roundToInt()
    }
}
