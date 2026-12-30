/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/** A picture's `aspect_ratio`, as HA reads it. */
internal object PictureAspect {
    /** hui-image's shape before its picture has loaded. */
    const val DEFAULT = 16f / 9f

    private val ASPECT_PERCENT = Regex("""^\s*(\d+(?:\.\d*)?|\.\d+)\s*%\s*$""")
    private val ASPECT_RATIO = Regex("""^\s*(\d+(?:\.\d*)?|\.\d+)\s*(?:[x:]\s*(\d+(?:\.\d*)?|\.\d+)\s*)?$""")

    /**
     * HA's `parseAspectRatio` (`src/common/util/parse-aspect-ratio.ts`), returning `w / h` or null when [raw] isn't
     * a string matching HA's pattern (YAML loads an unquoted `16:9` as the base-60 number 969) or has a non-positive side.
     */
    fun parseOrNull(raw: Any?): Float? {
        val s = raw as? String ?: return null
        val pct = ASPECT_PERCENT.matchEntire(s)
        if (pct != null) {
            val h = pct.groupValues[1].toFloatOrNull() ?: return null
            return (100f / h).takeIf { it.isFinite() && h > 0f }
        }
        val ratio = ASPECT_RATIO.matchEntire(s) ?: return null
        val w = ratio.groupValues[1].toFloatOrNull() ?: return null
        val h = ratio.groupValues[2].takeIf { it.isNotEmpty() }?.toFloatOrNull() ?: 1f
        return (w / h).takeIf { it.isFinite() && w > 0f && h > 0f }
    }

    /** Masonry compares sums as doubles. Rounding an iframe ratio to Float can break an exact column tie. */
    fun percentage(raw: Any?): Double? {
        val s = raw as? String ?: return null
        val percent = ASPECT_PERCENT.matchEntire(s)
        if (percent != null) return percent.groupValues[1].toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }
        val pair = ASPECT_RATIO.matchEntire(s) ?: return null
        val width = pair.groupValues[1].toDouble()
        val height = pair.groups[2]?.value?.toDouble() ?: 1.0
        return (100.0 * height / width).takeIf { it > 0 && it.isFinite() }
    }

    fun parse(raw: String?): Float = parseOrNull(raw) ?: DEFAULT

    /** picture-elements' own reading of `aspect_ratio` (`16:9`, `16x9`, `1.78` or `56%`), as height ÷ width, or null when unset or invalid. */
    fun heightOverWidth(v: String?): Float? {
        val t = v?.trim().orEmpty()
        if (t.isEmpty()) return null
        if (t.endsWith("%")) return t.dropLast(1).trim().toFloatOrNull()?.takeIf { it > 0f }?.div(100f)
        val parts = t.split(':', 'x', 'X')
        if (parts.size == 2) {
            val w = parts[0].trim().toFloatOrNull() ?: return null
            val h = parts[1].trim().toFloatOrNull() ?: return null
            return if (w > 0f && h > 0f) h / w else null
        }
        return t.toFloatOrNull()?.takeIf { it > 0f }?.let { 1f / it }
    }
}
