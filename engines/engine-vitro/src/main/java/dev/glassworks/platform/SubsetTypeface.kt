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
import java.io.File

/** Loader thread only. Each file gets a family so equal weights can cover different scripts. */
internal fun subsetTypeface(
    faces: List<Pair<FontFace, File>>,
    weight: Int,
    italic: Boolean,
    generic: String,
): Typeface? {
    if (Build.VERSION.SDK_INT < 29) return null
    val families = faces.map { (face, file) ->
        val effective = weight.coerceIn(face.weightMin, face.weightMax)
        val font = Font.Builder(file).setWeight(effective)
            .setSlant(if (face.italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT)
        if (face.variable) font.setFontVariationSettings("'wght' $effective")
        FontFamily.Builder(font.build()).build()
    }
    val builder = Typeface.CustomFallbackBuilder(families.first())
    for (family in families.drop(1)) builder.addCustomFallback(family)
    val slant = if (italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT
    return builder.setSystemFallback(generic).setStyle(FontStyle(weight.coerceIn(1, 1000), slant)).build()
}
