/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.util.Log
import dev.glassworks.platform.Platform
import dev.glassworks.core.R
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Inter (SIL OFL 1.1), bundled as res/font/inter.ttf: the variable font from google/fonts, with weight
 * and optical-size axes. [typeface] picks the weight and, like CSS `font-optical-sizing: auto`, the
 * optical size from the text size (14 to 32), so the views match the HTML prototypes. Characters Inter
 * lacks fall back to the system's sans-serif. Main thread.
 */
object Inter {
    const val LIGHT = 300
    const val REGULAR = 400
    const val MEDIUM = 500
    const val BOLD = 700

    /** Inter's optical size for text of [sizeSp] (1 sp = 1 CSS px at font scale 1), whole steps. */
    fun opticalSize(sizeSp: Float): Int = sizeSp.roundToInt().coerceIn(14, 32)

    /** The `font-variation-settings` string for [weight] at [sizeSp]. */
    fun variation(weight: Int, sizeSp: Float): String =
        String.format(Locale.ROOT, "'wght' %d, 'opsz' %d", weight, opticalSize(sizeSp))

    /** Reads the font file; tests point it at the source tree (Robolectric runs without app resources). */
    var load: (Context) -> ByteArray = { c -> c.resources.openRawResource(R.font.inter).use { it.readBytes() } }
        set(v) { field = v; cache.clear(); byWeightAndSize.clear(); data = null; failed = false }

    private val cache = HashMap<String, Typeface>()

    /** [typeface]'s answers by weight and optical size, without formatting the variation string on every call. */
    private val byWeightAndSize = HashMap<Int, Typeface>()

    /** The file, read once ([buffer]); written under the object's lock, so any thread can read it. */
    @Volatile private var data: ByteBuffer? = null
    private var failed = false

    /**
     * The font file as one direct buffer, read once for everything that needs it: every [typeface], and [fileBytes].
     * Any thread.
     */
    private fun buffer(context: Context): ByteBuffer = data ?: synchronized(this) {
        data ?: run {
            dev.glassworks.OpeningTime.mark("font")
            val bytes = load(context)
            ByteBuffer.allocateDirect(bytes.size).put(bytes).apply { flip() }.also {
                data = it
                dev.glassworks.OpeningTime.mark("fontReady")
            }
        }
    }

    /**
     * The font file's bytes, from the copy [typeface] reads (the file isn't read again for them): for a page that loads
     * Inter itself (Vitro's island pages, `@font-face`). A new array each call, which the caller keeps. Below Android 10
     * ([Platform.hasFontBuilder] false) no typeface reads the copy, so the file is read for each call instead, and no
     * buffer of the whole font is kept that nothing else reads. Any thread.
     */
    fun fileBytes(context: Context): ByteArray {
        if (!Platform.hasFontBuilder) return load(context)
        val src = buffer(context).duplicate()
        src.position(0)
        return ByteArray(src.remaining()).also { src.get(it) }
    }

    /** [weight] at [sizeSp]; [opticalSize] overrides the optical size (the boot's text uses 14 at every size). */
    fun typeface(context: Context, weight: Int, sizeSp: Float, opticalSize: Int? = null): Typeface {
        val opsz = opticalSize ?: opticalSize(sizeSp)
        if (weight !in 0..0xFFFFFF || opsz !in 0..0xFF) return typefaceByKey(context, weight, sizeSp, opticalSize)
        val fast = (weight shl 8) or opsz
        byWeightAndSize[fast]?.let { return it }
        return typefaceByKey(context, weight, sizeSp, opticalSize).also { byWeightAndSize[fast] = it }
    }

    private fun typefaceByKey(context: Context, weight: Int, sizeSp: Float, opticalSize: Int?): Typeface {
        val key = opticalSize?.let { String.format(Locale.ROOT, "'wght' %d, 'opsz' %d", weight, it) } ?: variation(weight, sizeSp)
        cache[key]?.let { return it }
        val tf = build(context, weight, key) ?: fallback(weight)
        cache[key] = tf
        return tf
    }

    private fun build(context: Context, weight: Int, settings: String): Typeface? {
        if (failed || !Platform.hasFontBuilder) return null
        return try {
            // One copy of the file for every instance (Font.Builder(Resources, id) would read it each time).
            val buf = buffer(context)
            val font = Font.Builder(buf).setWeight(weight).setSlant(FontStyle.FONT_SLANT_UPRIGHT)
                .setFontVariationSettings(settings).build()
            Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build())
                .setSystemFallback("sans-serif")
                .setStyle(FontStyle(weight, FontStyle.FONT_SLANT_UPRIGHT))
                .build()
        } catch (t: Throwable) {
            Log.w("Glassworks", "Inter unavailable, using sans-serif", t)
            failed = true
            null
        }
    }

    private fun fallback(weight: Int): Typeface = Typeface.create(
        when {
            weight <= LIGHT -> "sans-serif-light"
            weight >= BOLD -> "sans-serif"
            weight >= MEDIUM -> "sans-serif-medium"
            else -> "sans-serif"
        },
        if (weight >= BOLD) Typeface.BOLD else Typeface.NORMAL,
    )
}
