/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.fonts

import android.graphics.Typeface
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.platform.Platform
import java.io.File

/** CSS face matching and the synthesized styles of single-file faces. */
internal object FontVariants {
    private val variants = HashMap<String, Typeface>()

    fun clear() = variants.clear()

    /**
     * The faces to match from: all of them where a font can be drawn at a variation ([canVary]), else the static
     * ones, so the nearest static weight is drawn rather than a variable font's default instance (all of them when
     * the family is only variable).
     */
    fun candidates(faces: List<FontFace>, canVary: Boolean): List<FontFace> =
        if (canVary) faces else faces.filter { !it.variable }.ifEmpty { faces }

    /**
     * The face a browser picks for [weight] and [italic] (CSS Fonts 4, 5.2): the style first (an italic face for
     * italic, else a normal one to slant), then the weight: an exact match or a range holding it; for 400–500 the
     * nearest heavier up to 500, then lighter, then heavier; below 400 lighter first; above 500 heavier first.
     */
    fun match(faces: List<FontFace>, weight: Int, italic: Boolean): FontFace? {
        if (faces.isEmpty()) return null
        val styled = faces.filter { it.italic == italic }.ifEmpty { faces }
        val latin = styled.filter { it.coversLatin }.ifEmpty { styled }
        // Of two rules with the same descriptors, the later one wins, as in the browser.
        latin.lastOrNull { weight in it.weightMin..it.weightMax }?.let { return it }
        // Sorts are stable: from the reversed list, the later of two faces at the same weight comes first.
        val lighter = latin.asReversed().filter { it.weightMax < weight }.sortedByDescending { it.weightMax }
        val heavier = latin.asReversed().filter { it.weightMin > weight }.sortedBy { it.weightMin }
        return when {
            weight in 400..500 -> heavier.firstOrNull { it.weightMin <= 500 } ?: lighter.firstOrNull() ?: heavier.firstOrNull()
            weight < 400 -> lighter.firstOrNull() ?: heavier.firstOrNull()
            else -> heavier.firstOrNull() ?: lighter.firstOrNull()
        }
    }

    fun variant(base: Typeface, file: File, url: String, face: FontFace, weight: Int, italic: Boolean): Typeface {
        // A variable font that can't be varied draws its default instance, taken to be the regular one.
        val varies = face.variable && Platform.hasTypefaceBuilder
        val effective = if (face.variable && !varies) 400 else weight.coerceIn(face.weightMin, face.weightMax)
        // The browser's font-synthesis: bold when 600+ is asked of a lighter face, a slant when no italic face exists.
        val fakeBold = weight >= 600 && effective < 600
        val fakeItalic = italic && !face.italic
        // Everything that builds the Typeface: one file can be a static alias and a variable family at once.
        val key = "$url|$effective|$varies|${face.italic}|$fakeBold|$fakeItalic"
        variants[key]?.let { return it }
        var tf = base
        if (varies) {
            tf = runCatching {
                Typeface.Builder(file).setFontVariationSettings("'wght' $effective").setWeight(effective)
                    .setItalic(face.italic).build()
            }.getOrNull()?.takeUnless { it === Typeface.DEFAULT } ?: tf
        }
        val style = (if (fakeBold) Typeface.BOLD else 0) or (if (fakeItalic) Typeface.ITALIC else 0)
        if (style != 0) tf = Typeface.create(tf, style)
        if (tf !== base) CssLineBoxSpan.inheritWebFace(base, tf)
        variants[key] = tf
        return tf
    }
}
