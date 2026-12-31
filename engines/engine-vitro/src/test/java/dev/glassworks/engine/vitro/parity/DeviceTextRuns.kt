/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import kotlin.math.roundToInt
import org.json.JSONObject

/** Convert the two device dumps to screen pixels before comparing the text and chrome. */
internal object DeviceTextRuns {
    /** One side's text run, in screen px. */
    fun read(
        dump: JSONObject,
        slot: Int,
        regions: List<ParityGates.ChromeRegion>,
        toPx: (JSONObject) -> IntArray?,
    ): List<ParityGates.Run> = read(dump, slot, regions, null, toPx)

    /** One side's text run, in screen px, dropping runs completely above or below [screenHeight] when given (#4767). */
    fun read(
        dump: JSONObject,
        slot: Int,
        regions: List<ParityGates.ChromeRegion>,
        screenHeight: Int?,
        toPx: (JSONObject) -> IntArray?,
    ): List<ParityGates.Run> {
        val cover = regions.firstOrNull { it.name == "sheet" || it.name == "popover" || it.name == "view-footer" }?.box
        val scale = if (dump.optBoolean("px")) 1.0 else dump.optDouble("dpr", 1.0)
        val out = ArrayList<ParityGates.Run>()
        val a = dump.optJSONArray("texts") ?: return out
        for (i in 0 until a.length()) {
            val t = a.getJSONObject(i)
            if (t.optInt("slot", -1) != slot) continue
            val box = t.optJSONObject("box")?.let(toPx)
            // Never keep text completely above or below the captured picture (#4767).
            if (screenHeight != null && box != null && (box[1] + box[3] <= 0 || box[1] >= screenHeight)) continue
            val weigh = t.optJSONObject("weighBox")?.let(toPx)
            val crop = uncovered(cover, weigh ?: box) ?: weigh
            out += ParityGates.Run(
                visible = t.optString("visible"), text = t.optString("text"), lines = t.optInt("lines", 1),
                box = box, size = t.optDouble("size", 0.0), weight = t.optInt("weight", 400),
                color = textColor(t.optString("color")), weighBox = crop,
                inner = t.optString("inner").takeIf { t.has("inner") }, outer = t.optString("outer").takeIf { t.has("outer") },
                faded = t.optBoolean("faded"), shared = SharedEdge.of(dump, i, crop ?: box), cut = t.optBoolean("cut"),
                cutTop = t.optDouble("cutTop", 0.0) * scale, cutBottom = t.optDouble("cutBottom", 0.0) * scale,
                covered = t.optBoolean("covered"),
            )
        }
        return out
    }

    /**
     * A dump's text color as ARGB: the web's CSS `rgb(r, g, b)` or `rgba(r, g, b, a)`, or Vitro's `#aarrggbb`. Null when
     * there's none or it's fully transparent (text drawn some other way): the run is then weighed without it.
     */
    private fun textColor(s: String): Int? {
        val c = s.trim()
        if (c.startsWith("#") && c.length == 9) return c.substring(1).toLongOrNull(16)?.toInt()?.takeIf { (it ushr 24) != 0 }
        val m = Regex("""^rgba?\(\s*([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)(?:[,/\s]+([\d.]+%?))?\s*\)$""").find(c) ?: return null
        val (r, g, b) = m.groupValues.drop(1).take(3).map { it.toDouble().roundToInt().coerceIn(0, 255) }
        val a = m.groupValues[4].takeIf { it.isNotEmpty() }?.let { if (it.endsWith("%")) it.dropLast(1).toDouble() / 100 else it.toDouble() } ?: 1.0
        if (a <= 0.0) return null
        return (0xff shl 24) or (r shl 16) or (g shl 8) or b
    }

    /**
     * Both readers omit panel labels whose centers fall behind the picker. For one straddling a
     * side, weigh just the visible text. Otherwise a heading on the picker contributes different
     * amounts of ink to the web and native line boxes. Keep the original box for layout and matching.
     * A corner overlap has no single rectangular remainder, so leave it intact.
     */
    private fun uncovered(picker: IntArray?, run: IntArray?): IntArray? {
        if (picker == null || run == null) return null
        val (x, y, w, h) = run
        val (left, top, width, height) = picker
        if (y < top || y + h > top + height) return null
        val right = left + width
        val center = x + w / 2
        return when {
            center < left && x + w > left && x + w <= right -> intArrayOf(x, y, left - x, h)
            center >= right && x < right && x >= left -> intArrayOf(right, y, x + w - right, h)
            else -> null
        }
    }

    /** One side's named chrome regions, in screen px (#2122). */
    fun chromeRegions(dump: JSONObject, toPx: (JSONObject) -> IntArray?): List<ParityGates.ChromeRegion> {
        val out = ArrayList<ParityGates.ChromeRegion>()
        val a = dump.optJSONArray("regions") ?: return out
        for (i in 0 until a.length()) {
            val r = a.optJSONObject(i) ?: continue
            val name = r.optString("name").ifBlank { continue }
            val box = r.optJSONObject("box")?.let(toPx) ?: continue
            out += ParityGates.ChromeRegion(name, box, r.optBoolean("color"))
        }
        return out
    }
}
