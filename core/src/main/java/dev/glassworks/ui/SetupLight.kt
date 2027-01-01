/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.graphics.Color
import dev.glassworks.theme.Themes
import kotlin.math.max

/**
 * The light setup's screens are drawn in (#1878): [a] and [b], and [middle] between them. The brand's sky to violet,
 * until the panel is signed in to a Home Assistant whose default theme has colors of its own.
 */
data class SetupLight(val a: Int, val middle: Int, val b: Int) {
    companion object {
        val BRAND = SetupLight(Glass.SKY, Glass.INDIGO, Glass.VIOLET)

        /** The one in use. The setup screen sets it, and its tiles read it as they draw. Main thread. */
        var now = BRAND

        /**
         * A theme's `primary-color` and `accent-color` as a light, or null where they don't make one: a theme that says
         * neither, or colors too dark or too gray to glow on night.
         */
        fun of(primary: String?, accent: String?): SetupLight? = fromColors(color(primary), color(accent))

        /**
         * Home Assistant's primary and accent as a setup light, sharing [Themes.haLights] with the overlays: an
         * untouched stock accent becomes a +35° OKLCH neighbor of [primary], while an explicitly chosen accent is kept.
         */
        fun forHome(primary: Int?, accent: Int?, accentChosen: Boolean? = null): SetupLight? {
            if (primary == null) return fromColors(null, accent)
            val (a, b) = Themes.haLights(primary, accent ?: primary, accentChosen)
            return fromColors(a, b)
        }

        fun forHome(primary: String?, accent: String?, accentChosen: Boolean? = null): SetupLight? =
            forHome(color(primary), color(accent), accentChosen)

        /** Pocket has already resolved the colors of the signed-in person's theme. */
        internal fun fromColors(primary: Int?, accent: Int?): SetupLight? {
            val p = primary?.takeIf(::glows)
            val q = accent?.takeIf(::glows)
            val a = p ?: q ?: return null
            val b = q ?: a
            return SetupLight(a, middle(a, b), b)
        }

        /**
         * The color between [a] and [b]: their mix where they're near each other. Two that are far apart would only make mud,
         * and Home Assistant's own blue and orange are: there it's [a] once more, a little deeper. From 60 to 90 degrees of hue
         * the one turns into the other. Everything that is lit in setup takes it from here.
         */
        fun middle(a: Int, b: Int): Int {
            val x = FloatArray(3).also { Color.colorToHSV(a, it) }
            val y = FloatArray(3).also { Color.colorToHSV(b, it) }
            // A gray has no hue to be far from.
            if (x[1] < GRAY || y[1] < GRAY) return mix(a, b, 0.5f)
            val far = Math.abs(x[0] - y[0]).let { minOf(it, 360f - it) }
            val k = ((far - 60f) / 30f).coerceIn(0f, 1f)
            return mix(mix(a, b, 0.5f), UplightMath.deepened(a, DEEPER), k * k * (3 - 2 * k))
        }

        private const val GRAY = 0.12f
        private const val DEEPER = 1.7

        /** `#rgb`, `#rrggbb` (with or without its alpha) and `rgb(r, g, b)`: what themes write. Anything else is null. */
        private fun color(css: String?): Int? {
            val s = css?.trim()?.lowercase() ?: return null
            HEX.matchEntire(s)?.groupValues?.get(1)?.let { h ->
                val six = if (h.length <= 4) h.take(3).map { "$it$it" }.joinToString("") else h.take(6)
                return Color.BLACK or six.toInt(16)
            }
            val (r, g, b) = RGB.find(s)?.destructured ?: return null
            return Color.rgb(r.toInt().coerceAtMost(255), g.toInt().coerceAtMost(255), b.toInt().coerceAtMost(255))
        }

        internal fun glows(c: Int): Boolean {
            val top = max(Color.red(c), max(Color.green(c), Color.blue(c)))
            val low = minOf(Color.red(c), Color.green(c), Color.blue(c))
            return top >= 110 && top - low >= 40
        }

        /** [x] on its way to [y], [t] of it there. */
        fun between(x: SetupLight, y: SetupLight, t: Float) = SetupLight(mix(x.a, y.a, t), mix(x.middle, y.middle, t), mix(x.b, y.b, t))

        fun mix(x: Int, y: Int, t: Float): Int {
            fun part(shift: Int) = (((x ushr shift) and 0xFF) + (((y ushr shift) and 0xFF) - ((x ushr shift) and 0xFF)) * t + 0.5f).toInt() shl shift
            return part(24) or part(16) or part(8) or part(0)
        }

        fun fade(c: Int, alpha: Float) = (c and 0xFFFFFF) or ((alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt() shl 24)

        private val HEX = Regex("#([0-9a-f]{3,4}|[0-9a-f]{6}|[0-9a-f]{8})")
        private val RGB = Regex("^rgba?\\(\\s*(\\d{1,3})[\\s,]+(\\d{1,3})[\\s,]+(\\d{1,3})")
    }
}
