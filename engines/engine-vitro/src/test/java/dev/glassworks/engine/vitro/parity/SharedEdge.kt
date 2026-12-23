/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import org.json.JSONObject

/**
 * The px column where two texts of a page meet (mini-graph-card's "°C" and the "19.8" right of it in Hebrew, CI run
 * 51436899347). Boxes on HA's page end anywhere in a px, and a crop holds whole ones: with the unit's end at 639.5 and the
 * number's start there too, the number's crop took in the edge of the "°", 57 px wide where its digits are 54.
 * Vitro's texts end on whole px, so only the page's side reads that way.
 *
 * Ink in such a column is the run's own only where it touches ink of the run beside it ([drop]).
 */
object SharedEdge {
    class Sides(val left: Boolean, val right: Boolean)

    /**
     * Which end columns of [crop] (x, y, w, h px), text [at]'s in [dump], another text of its slot ends in. Its boxes are
     * CSS px in the page's view; a dump without a view is Vitro's, in whole px.
     */
    fun of(dump: JSONObject, at: Int, crop: IntArray?): Sides? {
        if (crop == null || !dump.has("viewX")) return null
        val texts = dump.getJSONArray("texts")
        val dpr = dump.optDouble("dpr", 1.0)
        val vx = dump.optInt("viewX"); val vy = dump.optInt("viewY")
        val slot = texts.getJSONObject(at).optInt("slot", -1)
        var left = false; var right = false
        for (i in 0 until texts.length()) {
            val t = texts.getJSONObject(i)
            if (i == at || t.optInt("slot", -1) != slot) continue
            val b = t.optJSONObject("weighBox") ?: t.optJSONObject("box") ?: continue
            val top = b.getDouble("y") * dpr + vy
            if (top >= crop[1] + crop[3] || top + b.getDouble("h") * dpr <= crop[1]) continue
            val start = b.getDouble("x") * dpr + vx
            val end = start + b.getDouble("w") * dpr
            val first = crop[0]; val last = crop[0] + crop[2] - 1
            // Its last px is the crop's first, and it has none further in; and the same at the other end.
            if (end > first + EPS && ceil(end - EPS).toInt() - 1 == first && start < first) left = true
            if (start < last + 1 - EPS && floor(start + EPS).toInt() == last && end > last + 1) right = true
        }
        return if (left || right) Sides(left, right) else null
    }

    /** Takes out of [on], [w] px wide, the ink of the columns [sides] names, stretch by stretch, where none of the next column's touches it. */
    fun drop(on: BooleanArray, w: Int, sides: Sides) {
        if (w < 2) return
        if (sides.left) column(on, w, 0, 1)
        if (sides.right) column(on, w, w - 1, w - 2)
    }

    private fun column(on: BooleanArray, w: Int, x: Int, inner: Int) {
        val h = on.size / w
        var y = 0
        while (y < h) {
            if (!on[y * w + x]) { y++; continue }
            var end = y
            while (end + 1 < h && on[(end + 1) * w + x]) end++
            if ((max(0, y - 1)..min(h - 1, end + 1)).none { on[it * w + inner] }) for (r in y..end) on[r * w + x] = false
            y = end + 1
        }
    }

    /** A box a rounding error past a px isn't in it. */
    private const val EPS = 0.01
}
