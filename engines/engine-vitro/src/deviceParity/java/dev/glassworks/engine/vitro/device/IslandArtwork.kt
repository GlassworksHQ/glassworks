/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import org.json.JSONArray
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
                val report = reports.optJSONObject(ids.optString(i)) ?: continue
                val rect = rects.optJSONArray(i) ?: continue
                val left = rect.optInt(0)
                val top = rect.optInt(1)
                val xs = maxOf(left, 0) until minOf(left + rect.optInt(2), width)
                val ys = maxOf(top, 0) until minOf(top + rect.optInt(3), height)
                fun matches(samples: JSONArray, background: Boolean): Boolean {
                    var seen = 0
                    var matched = 0
                    for (j in 0 until samples.length()) {
                        val point = samples.optJSONObject(j) ?: continue
                        val x = point.optDouble("x") * density
                        val y = point.optDouble("y") * density
                        val rgb = point.optInt("rgb", -1)
                        if (!x.isFinite() || !y.isFinite() || rgb < 0) continue
                        val cx = left + x.roundToInt()
                        val cy = top + y.roundToInt()
                        if (cx !in xs || cy !in ys) continue
                        seen++
                        if (visible(cx, cy, xs, ys, rgb, pixel)) matched++
                    }
                    // A label or a control can cover part of a background. Judge each album
                    // separately so one loaded card cannot hide a stale neighbour.
                    return if (background) matched * 3 >= seen * 2 else matched == seen
                }
                val thumbnails = report.optJSONArray("thumbnails")
                if (thumbnails != null && !matches(thumbnails, background = false)) return true
                val covers = report.optJSONArray("covers") ?: continue
                for (j in 0 until covers.length()) {
                    if (!matches(covers.optJSONArray(j) ?: continue, background = true)) return true
                }
            }
        }
        return false
    }

    /** Once the pages report ready and the slots are drawn, only a still, current frame can end the hold early. */
    fun waitOutcome(still: Boolean, artPending: Boolean, heldMs: Long, holdMs: Long): String? = when {
        still && !artPending -> "in and still"
        heldMs <= holdMs -> null
        artPending -> "out of time waiting for island artwork"
        else -> "in, still changing after $holdMs ms"
    }

    // Compare the same 5 x 5 patch as the page. A single matching pixel on the speaker icon
    // says little about the album. Loaded b591-style patches differed by at most 5 levels.
    // Even for a solid cover matching the speaker centre, its other patches differed by up to 44.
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
        return abs(red / count - ((rgb shr 16) and 255)) <= 24 &&
            abs(green / count - ((rgb shr 8) and 255)) <= 24 &&
            abs(blue / count - (rgb and 255)) <= 24
    }
}
