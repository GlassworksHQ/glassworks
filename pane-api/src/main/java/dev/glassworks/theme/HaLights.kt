/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.theme

import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Derives the two lights for the "Home Assistant" theme ([Themes.HA_PICK]) and Setup's home glow.
 *
 * When the person chose an accent color in their Home Assistant profile (or their active custom Home Assistant theme
 * defines `accent-color`), both colors are kept verbatim. When the accent was never changed from Home Assistant's
 * stock orange — or is unknown from an older build and still stock orange or near-identical to the primary — the
 * second light is rotated +35° from the primary in OKLCH at the same lightness, staying achromatic for grays. Pure.
 */
internal object HaLights {
    internal const val NEIGHBOR_HUE_DEG = 35.0
    internal const val NEARLY_SAME_OKLAB = 0.06
    internal const val GRAY_CHROMA = 0.025

    /** Home Assistant's stock `--accent-color` across Material/Lit frontend releases. */
    private val STOCK_HA_ACCENTS = setOf(0xffff9800.toInt())

    fun isStockHaAccent(color: Int): Boolean = (color or 0xff000000.toInt()) in STOCK_HA_ACCENTS

    fun derive(primary: Int, accent: Int, accentChosen: Boolean? = null): Pair<Int, Int> {
        if (accentChosen == true) return primary to accent
        if (accentChosen == false || isStockHaAccent(accent) || nearlySame(primary, accent)) {
            return primary to neighborHue(primary, NEIGHBOR_HUE_DEG)
        }
        return primary to accent
    }

    /** True when [a] and [b] are indistinguishable or nearly identical in perceptual OKLab distance. */
    internal fun nearlySame(a: Int, b: Int): Boolean {
        val x = rgbToOklab(a)
        val y = rgbToOklab(b)
        val dl = x[0] - y[0]
        val da = x[1] - y[1]
        val db = x[2] - y[2]
        return sqrt(dl * dl + da * da + db * db) < NEARLY_SAME_OKLAB
    }

    /**
     * Rotates [primary] by [degrees] in OKLCH, preserving lightness and bisecting chroma into the sRGB gamut.
     * Near-achromatic primaries (`C < GRAY_CHROMA`) stay strictly achromatic (`C = 0`) with a subtle lightness step
     * so gray homes never pick up a hue.
     */
    internal fun neighborHue(primary: Int, degrees: Double = NEIGHBOR_HUE_DEG): Int {
        val lab = rgbToOklab(primary)
        val l = lab[0]
        val c = hypot(lab[1], lab[2])
        if (c < GRAY_CHROMA) {
            val l2 = (if (l > 0.55) l - 0.12 else l + 0.12).coerceIn(0.08, 0.96)
            return linearToArgb(oklabToLinearRgb(l2, 0.0, 0.0))
        }
        val h = atan2(lab[2], lab[1]) + Math.toRadians(degrees)
        val cosH = cos(h)
        val sinH = sin(h)
        var rgb = oklabToLinearRgb(l, c * cosH, c * sinH)
        if (!inGamut(rgb)) {
            var lo = 0.0
            var hi = c
            repeat(12) {
                val mid = (lo + hi) * 0.5
                val probe = oklabToLinearRgb(l, mid * cosH, mid * sinH)
                if (inGamut(probe)) {
                    lo = mid
                    rgb = probe
                } else {
                    hi = mid
                }
            }
            if (!inGamut(rgb)) rgb = oklabToLinearRgb(l, lo * cosH, lo * sinH)
        }
        return linearToArgb(rgb)
    }

    private fun srgbToLinear(v: Int): Double {
        val x = v / 255.0
        return if (x <= 0.04045) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4)
    }

    private fun linearToSrgb(x: Double): Int {
        val clamped = x.coerceIn(0.0, 1.0)
        val s = if (clamped <= 0.0031308) 12.92 * clamped else 1.055 * clamped.pow(1.0 / 2.4) - 0.055
        return (s * 255.0).roundToInt().coerceIn(0, 255)
    }

    private fun rgbToOklab(argb: Int): DoubleArray {
        val r = srgbToLinear((argb shr 16) and 0xff)
        val g = srgbToLinear((argb shr 8) and 0xff)
        val b = srgbToLinear(argb and 0xff)
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        return doubleArrayOf(
            0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
        )
    }

    private fun oklabToLinearRgb(L: Double, a: Double, b: Double): DoubleArray {
        val l = (L + 0.3963377774 * a + 0.2158037573 * b).let { it * it * it }
        val m = (L - 0.1055613458 * a - 0.0638541728 * b).let { it * it * it }
        val s = (L - 0.0894841775 * a - 1.2914855480 * b).let { it * it * it }
        return doubleArrayOf(
            +4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
            -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
            -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s,
        )
    }

    private fun inGamut(rgb: DoubleArray): Boolean =
        rgb[0] in -1e-6..1.000001 && rgb[1] in -1e-6..1.000001 && rgb[2] in -1e-6..1.000001

    private fun linearToArgb(rgb: DoubleArray): Int =
        (0xff shl 24) or (linearToSrgb(rgb[0]) shl 16) or (linearToSrgb(rgb[1]) shl 8) or linearToSrgb(rgb[2])
}
