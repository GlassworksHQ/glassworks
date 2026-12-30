/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/**
 * The dial's `.info` column as flexbox shrinks it: the label and the current-temperature line (`.label`, `overflow:
 * hidden; min-height: 1.5em`) are the only items that can give, the target and the state hold their content's height.
 */
internal object GeckoInfoColumn {
    /**
     * The label's and the current line's heights once the column fits [room] (what the info leaves them after the
     * primary line and the gaps): each gives a share of the overflow in proportion to its height (`flex-shrink: 1`
     * scaled by the base size), none below [minH]. A [labelH] of 0 is no label (the extra-small dial hides it).
     */
    fun shrink(labelH: Float, curH: Float, minH: Float, room: Float): Pair<Float, Float> {
        if (labelH + curH <= room) return labelH to curH
        val out = FloatArray(2)
        shrinkInto(labelH, curH, minH, room, out)
        return out[0] to out[1]
    }

    /** Allocation-free [shrink] writing the resulting `(labelH, curH)` into [out]. */
    fun shrinkInto(labelH: Float, curH: Float, minH: Float, room: Float, out: FloatArray) {
        if (labelH + curH <= room) {
            out[0] = labelH
            out[1] = curH
            return
        }
        var o0 = labelH
        var o1 = curH
        var f0 = labelH <= minH
        var f1 = curH <= minH
        var over = o0 + o1 - room
        while (over > 0f) {
            val weight = (if (!f0) labelH else 0f) + (if (!f1) curH else 0f)
            if (weight <= 0f) break
            var given = 0f
            if (!f0) {
                val next = maxOf(minH, o0 - over * labelH / weight)
                if (next == minH) f0 = true
                given += o0 - next
                o0 = next
            }
            if (!f1) {
                val next = maxOf(minH, o1 - over * curH / weight)
                if (next == minH) f1 = true
                given += o1 - next
                o1 = next
            }
            over -= given
            if (given <= 0f) break
        }
        out[0] = o0
        out[1] = o1
    }
}

/**
 * One `ha-big-number`'s height in the info column: its whole part's line (1.12 em) beside its `.addon`, aligned to the
 * bottom (`align-items: flex-end`), as tall as the taller of the two. The addon stacks the decimals (a 1.33 line, and
 * `min-height: 1.33em`, so even with no decimals) under the unit (a 1.2 line), with 4 px of padding above and below.
 * At 32 px (the small dial) that's 38.55 CSS px against the whole part's 35.84: HA's column at w150 was 2.71 px taller
 * than Vitro's, its label 2 device px higher and its number and current temperature 2 lower (#2977). At 57 px it's
 * 62.4 against 63.84. A humidifier's unit sits beside the decimals (`unit-position="bottom"`), a row that never
 * outgrows the whole part.
 */
internal object GeckoBigNumber {
    fun height(bigPx: Float, decPx: Float, unitPx: Float, unitBeside: Boolean, dp: Float): Float {
        val whole = 1.12f * bigPx
        return if (unitBeside) whole else maxOf(whole, 1.33f * decPx + 1.2f * unitPx + 8f * dp)
    }
}
