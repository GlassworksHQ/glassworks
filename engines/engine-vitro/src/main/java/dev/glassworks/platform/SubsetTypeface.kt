/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.os.Build
import dev.glassworks.engine.vitro.fonts.FontFace
import dev.glassworks.engine.vitro.fonts.Sfnt
import dev.glassworks.engine.vitro.fonts.SfntUnicodeRange
import java.io.File
import java.nio.ByteBuffer

internal class SubsetFont(val face: FontFace, val file: File, val axes: Sfnt.Axes)

/** Android before Pie exposes only the bold bit. */
internal fun typefaceWeight(face: Typeface?): Int {
    if (Build.VERSION.SDK_INT >= 28 && face != null && face.weight > 0) return face.weight
    return if (face?.isBold == true) 700 else 400
}

/** Single-file variable font with CSS variation axes (API 26+). Older Android keeps the file's default face. */
internal fun variableTypeface(file: File, weight: Int, italic: Boolean, variations: String): Typeface? {
    if (Build.VERSION.SDK_INT < 26) return null
    return Typeface.Builder(file)
        .setFontVariationSettings(variations)
        .setWeight(weight)
        .setItalic(italic)
        .build()
}

/** Loader thread only. Each file gets a family so equal weights can cover different scripts. */
internal fun subsetTypeface(
    faces: List<SubsetFont>,
    weight: Int,
    italic: Boolean,
    generic: String,
    size: Float,
): Typeface? {
    if (Build.VERSION.SDK_INT < 29) return null
    val rawFiles = HashMap<File, ByteArray>()
    val restrictedCache = HashMap<Pair<File, List<IntRange>>, ByteBuffer?>()
    val unchangedKeys = HashSet<Pair<File, List<IntRange>>>()
    val families = faces.mapNotNull { source ->
        val face = source.face
        val effective = if (source.axes.weight) source.axes.clampWeight(weight, face.autoWeight, face.weightMin, face.weightMax)
            else weight.coerceIn(face.weightMin, face.weightMax)
        // Restrict cmap in memory so the cached file on disk stays untouched and Android skips extra glyphs.
        // Malformed or unsupported restricted faces (e.g. ttcf) are dropped rather than loaded unrestricted.
        val font = if (face.unicodeRanges.isEmpty()) {
            Font.Builder(source.file)
        } else {
            val cacheKey = source.file to face.unicodeRanges
            when {
                cacheKey in unchangedKeys -> Font.Builder(source.file)
                cacheKey in restrictedCache -> Font.Builder(restrictedCache[cacheKey]?.duplicate() ?: return@mapNotNull null)
                else -> {
                    val raw = rawFiles.getOrPut(source.file) { source.file.readBytes() }
                    val bytes = SfntUnicodeRange.restrict(raw, face.unicodeRanges)
                    when {
                        bytes == null -> {
                            restrictedCache[cacheKey] = null
                            return@mapNotNull null
                        }
                        bytes === raw -> {
                            unchangedKeys += cacheKey
                            Font.Builder(source.file)
                        }
                        else -> {
                            val buf = ByteBuffer.allocateDirect(bytes.size).apply { put(bytes); flip() }
                            restrictedCache[cacheKey] = buf
                            Font.Builder(buf.duplicate())
                        }
                    }
                }
            }
        }
        font.setWeight(effective)
            .setSlant(if (face.italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT)
        val settings = buildList {
            if (source.axes.weight) add("'wght' $effective")
            if (source.axes.opticalSize) add("'opsz' $size")
        }
        if (settings.isNotEmpty()) font.setFontVariationSettings(settings.joinToString(", "))
        runCatching { FontFamily.Builder(font.build()).build() }.getOrNull()
    }
    if (families.isEmpty()) return null
    val builder = Typeface.CustomFallbackBuilder(families.first())
    for (family in families.drop(1)) builder.addCustomFallback(family)
    val slant = if (italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT
    return builder.setSystemFallback(generic).setStyle(FontStyle(weight.coerceIn(1, 1000), slant)).build()
}
