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
import java.io.File

internal class SubsetFont(val face: FontFace, val file: File, val axes: Sfnt.Axes)

/** Loader thread only. Each file gets a family so equal weights can cover different scripts. */
internal fun subsetTypeface(
    faces: List<SubsetFont>,
    weight: Int,
    italic: Boolean,
    generic: String,
    size: Float,
): Typeface? {
    if (Build.VERSION.SDK_INT < 29) return null
    val families = faces.map { source ->
        val face = source.face
        val effective = if (source.axes.weight && face.autoWeight) weight.coerceIn(1, 1000)
            else weight.coerceIn(face.weightMin, face.weightMax)
        val font = Font.Builder(source.file).setWeight(effective)
            .setSlant(if (face.italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT)
        val settings = buildList {
            if (source.axes.weight) add("'wght' $effective")
            if (source.axes.opticalSize) add("'opsz' $size")
        }
        if (settings.isNotEmpty()) font.setFontVariationSettings(settings.joinToString(", "))
        FontFamily.Builder(font.build()).build()
    }
    val builder = Typeface.CustomFallbackBuilder(families.first())
    for (family in families.drop(1)) builder.addCustomFallback(family)
    val slant = if (italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT
    return builder.setSystemFallback(generic).setStyle(FontStyle(weight.coerceIn(1, 1000), slant)).build()
}
