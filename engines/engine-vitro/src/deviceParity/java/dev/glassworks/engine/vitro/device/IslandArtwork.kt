/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A settled island can still show an earlier frame. In b591 (#3230) the speaker had left the DOM and
 * the album cover had decoded, but two identical screenshots still showed the speaker. Check the
 * decoded patch colours against the surface before accepting a still frame. This is a wait signal
 * only. The parity report always judges the captured image with its usual thresholds.
 */
internal object IslandArtwork {
    fun pending(
        slots: List<JSONObject>, reports: JSONObject?, density: Float, width: Int, height: Int,
        pixel: (Int, Int) -> Int,
    ): Boolean {
        if (reports == null) return false
        for (slot in slots) {
            val ids = slot.optJSONArray("islandIds") ?: continue
            val rects = slot.optJSONArray("islandRects") ?: continue
            for (i in 0 until ids.length()) {
                val samples = reports.optJSONObject(ids.optString(i))?.optJSONArray("thumbnails") ?: continue
                val rect = rects.optJSONArray(i) ?: continue
                val left = rect.optInt(0)
                val top = rect.optInt(1)
                val xs = maxOf(left, 0) until minOf(left + rect.optInt(2), width)
                val ys = maxOf(top, 0) until minOf(top + rect.optInt(3), height)
                for (j in 0 until samples.length()) {
                    val point = samples.optJSONObject(j) ?: continue
                    val x = point.optDouble("x") * density
                    val y = point.optDouble("y") * density
                    val rgb = point.optInt("rgb", -1)
                    if (!x.isFinite() || !y.isFinite() || rgb < 0) continue
                    val cx = left + x.roundToInt()
                    val cy = top + y.roundToInt()
                    if (cx !in xs || cy !in ys) continue
                    if (!visible(cx, cy, xs, ys, rgb, pixel)) return true
                }
            }
        }
        return false
    }

    // Compare the same 5 x 5 patch as the page. A single matching pixel on the speaker icon
    // says little about the album. Allow channel drift from the compositor's resampling.
    private fun visible(x: Int, y: Int, xs: IntRange, ys: IntRange, rgb: Int, pixel: (Int, Int) -> Int): Boolean {
        var red = 0
        var green = 0
        var blue = 0
        var count = 0
        for (py in maxOf(ys.first, y - 2)..minOf(ys.last, y + 2)) {
            for (px in maxOf(xs.first, x - 2)..minOf(xs.last, x + 2)) {
                val argb = pixel(px, py)
                red += (argb shr 16) and 255
                green += (argb shr 8) and 255
                blue += argb and 255
                count++
            }
        }
        return abs(red / count - ((rgb shr 16) and 255)) <= 48 &&
            abs(green / count - ((rgb shr 8) and 255)) <= 48 &&
            abs(blue / count - (rgb and 255)) <= 48
    }
}
