/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * HA 2026.12's primary palette for a custom theme (frontend 20261125.1, `apply_themes_on_element.ts`,
 * "Make switches and buttons follow custom theme colors"): a theme that sets `primary-color` and no
 * `ha-color-primary-*` key gets the palette (`--ha-color-primary-05` … `-95`) and the light, dark and darker primary
 * shades generated from that color, its luminance normalized first, so switches, filled buttons and primary borders
 * follow the theme instead of HA's default blue. Before 2026.12 they kept the default palette.
 *
 * The color math is HA's: `normalizeLuminance` and `generateColorPalette` (`common/color/palette.ts`) with culori
 * 4.0.2's OKLCH, sRGB and WCAG luminance, and `labBrighten`/`labDarken` with `convert-color.ts`'s chroma.js Lab.
 */
object HaPalette {
    private val STEPS = intArrayOf(5, 10, 20, 30, 40, 50, 60, 70, 80, 90, 95)
    private const val MIN_LUMINANCE = 0.3
    private const val MAX_LUMINANCE = 0.6

    /**
     * The semantic variables HA's theme derives from the primary palette (`color/semantic.globals.ts`), light then dark
     * overrides: a generated palette reaches them, as the `var()`s in HA's own stylesheet do.
     */
    private val SEMANTIC_LIGHT = mapOf(
        "ha-color-text-link" to "40",
        "ha-color-border-primary-quiet" to "90", "ha-color-border-primary-normal" to "70", "ha-color-border-primary-loud" to "40",
        "ha-color-fill-primary-quiet-resting" to "95", "ha-color-fill-primary-quiet-hover" to "90",
        "ha-color-fill-primary-quiet-active" to "95",
        "ha-color-fill-primary-normal-resting" to "90", "ha-color-fill-primary-normal-hover" to "80",
        "ha-color-fill-primary-normal-active" to "90",
        "ha-color-fill-primary-loud-resting" to "40", "ha-color-fill-primary-loud-hover" to "30",
        "ha-color-fill-primary-loud-active" to "40",
        "ha-color-on-primary-quiet" to "50", "ha-color-on-primary-normal" to "40",
    )
    private val SEMANTIC_DARK = SEMANTIC_LIGHT + mapOf(
        "ha-color-text-link" to "60", "ha-color-border-normal" to "50",
        "ha-color-fill-primary-quiet-resting" to "05", "ha-color-fill-primary-quiet-hover" to "10",
        "ha-color-fill-primary-quiet-active" to "05",
        "ha-color-fill-primary-normal-resting" to "10", "ha-color-fill-primary-normal-hover" to "20",
        "ha-color-fill-primary-normal-active" to "10",
        "ha-color-on-primary-quiet" to "70", "ha-color-on-primary-normal" to "60",
    )

    /**
     * What HA 2026.12 adds for a custom theme's variables [themeVars] (its base and the mode's), or nothing: the
     * palette, the light/dark/darker shades and the semantic variables built on them, for a theme that sets
     * `primary-color` to an opaque color [parse] can read (a `var()` is skipped) and no palette key. The theme's own
     * keys are applied after these, so they still win.
     */
    fun rulesFor(themeVars: Map<String, String>, dark: Boolean, parse: (String) -> Int?): Map<String, String> {
        val primary = themeVars["primary-color"] ?: return emptyMap()
        if (themeVars.keys.any { it.startsWith("ha-color-primary-") }) return emptyMap()
        val argb = parse(primary.trim()) ?: return emptyMap()
        if ((argb ushr 24) != 0xFF) return emptyMap()
        return paletteRules(normalizeLuminance(argb and 0xFFFFFF), dark)
    }

    /** apply_themes_on_element.ts:getUserColorRules. A profile pick uses its original luminance.
     * A custom theme may define just one color or supply its own primary palette (ws-themes.ts).
     */
    internal fun userRules(
        profile: ProfileTheme, theme: Map<String, String>, dark: Boolean, stock: Boolean,
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val primary = profile.primaryColor
        if (primary != null && "primary-color" !in theme && theme.keys.none { it.startsWith("ha-color-primary-") }) {
            val rgb = ThemeResolver.parseColor(primary)?.and(0xffffff)
            if (rgb != null) {
                out.putAll(paletteRules(rgb, dark))
                out["primary-color"] = primary
                out["text-primary-color"] = contrastingText(rgb)
                ThemeResolver.parseColor(out["light-primary-color"])?.let { out["text-light-primary-color"] = contrastingText(it) }
                out["dark-primary-color"]?.let { out["state-icon-color"] = it }
                // hexBlend(primary, "#121212", 8) tints only the default dark header.
                if (stock && dark) out["app-header-background-color"] = "#" + listOf(16, 8, 0).joinToString("") { shift ->
                    val channel = (rgb ushr shift) and 255
                    (18 + (channel - 18) * 0.08).toInt().toString(16).padStart(2, '0')
                }
            }
        }
        val accent = profile.accentColor
        if (accent != null && "accent-color" !in theme) {
            ThemeResolver.parseColor(accent)?.let {
                out["accent-color"] = accent
                out["text-accent-color"] = contrastingText(it)
            }
        }
        return out
    }

    /** HA picks #212121 only at WCAG contrast 6 or higher against that text color. */
    private fun contrastingText(rgb: Int): String {
        fun channel(shift: Int) = toLinear(((rgb ushr shift) and 255) / 255.0)
        val luminance = 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
        val ratio = (luminance + 0.05) / (toLinear(33 / 255.0) + 0.05)
        return if (ratio < 6) "#fff" else "#212121"
    }

    private fun paletteRules(rgb: Int, dark: Boolean): Map<String, String> {
        val out = LinkedHashMap(primaryRules(rgb))
        for ((name, step) in if (dark) SEMANTIC_DARK else SEMANTIC_LIGHT) out[name] = "var(--ha-color-primary-$step)"
        return out
    }

    /** `getPrimaryPaletteRules`: the palette from [rgb], and its Lab light (+18), dark (−18) and darker (−36) shades. */
    fun primaryRules(rgb: Int): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for ((name, color) in palette(rgb)) out[name] = color
        val lab = rgbToLab(rgb)
        labHex(lab[0] + 18, lab[1], lab[2])?.let { out["light-primary-color"] = it }
        labHex(lab[0] - 18, lab[1], lab[2])?.let { out["dark-primary-color"] = it }
        labHex(lab[0] - 36, lab[1], lab[2])?.let { out["darker-primary-color"] = it }
        return out
    }

    /** `labBrighten` ([steps] up) and `labDarken` (down), 18 of Lab's lightness each: the color as `#rrggbb`, null for none. */
    fun shade(rgb: Int, steps: Int): Int? = rgbToLab(rgb).let { labHex(it[0] + 18 * steps, it[1], it[2]) }?.let(::hexToRgb)

    /** `generateColorPalette(color, "primary")`: `ha-color-primary-05` … `-95` around [rgb] at 50. */
    fun palette(rgb: Int): List<Pair<String, String>> {
        val (l, c, h) = toOklch(rgb)
        return STEPS.map { step ->
            val name = "ha-color-primary-${step.toString().padStart(2, '0')}"
            val color = when {
                step == 50 -> oklchHex(l, c, h)
                step < 50 -> {
                    val f = step / 50.0
                    oklchHex(l * f, c * (0.9 + 0.1 * f), h)
                }
                else -> {
                    val f = (step - 50) / 45.0
                    oklchHex(min(1.0, l + (1 - l) * f), c * max(0.0, 1 - f * 0.7), h)
                }
            }
            name to color
        }
    }

    /**
     * `normalizeLuminance`: [rgb] with its OKLCH lightness moved so its WCAG luminance is within 0.3..0.6, found by
     * bisection as HA does (10 steps, 0.01 tolerance); unchanged when already within.
     */
    fun normalizeLuminance(rgb: Int): Int {
        val (l, c, h) = toOklch(rgb)
        val lum = luminance(l, c, h)
        if (lum in MIN_LUMINANCE..MAX_LUMINANCE) return rgb
        val target = if (lum < MIN_LUMINANCE) MIN_LUMINANCE else MAX_LUMINANCE
        var lo = 0.0
        var hi = 1.0
        var found: Double? = null
        for (i in 0 until 10) {
            val mid = (lo + hi) / 2
            val t = luminance(mid, c, h)
            if (abs(t - target) < 0.01) { found = mid; break }
            if (t < target) lo = mid else hi = mid
        }
        return hexToRgb(oklchHex(found ?: ((lo + hi) / 2), c, h))
    }

    /**
     * CSS's `oklch(from <rgb> <lightness> c h)`: [rgb] (0xRRGGBB, alpha ignored) at OKLCH lightness [lightness] (0..1),
     * its chroma and hue kept, each channel clipped into sRGB. Opaque.
     */
    fun withOklchLightness(rgb: Int, lightness: Double): Int {
        val (_, c, h) = toOklch(rgb and 0xFFFFFF)
        return 0xFF000000.toInt() or hexToRgb(oklchHex(lightness, c, h))
    }

    // --- culori 4.0.2: sRGB ⇄ linear sRGB ⇄ OKLab ⇄ OKLCH -------------------------------------------------------

    private fun toLinear(v: Double): Double {
        val a = abs(v)
        return if (a <= 0.04045) v / 12.92 else (if (v < 0) -1.0 else 1.0) * ((a + 0.055) / 1.055).pow(2.4)
    }

    private fun fromLinear(v: Double): Double {
        val a = abs(v)
        return if (a > 0.0031308) (if (v < 0) -1.0 else 1.0) * (1.055 * a.pow(1 / 2.4) - 0.055) else v * 12.92
    }

    /** OKLCH of [rgb] as `l`, `c`, `h` (degrees; NaN when achromatic, as culori leaves it unset). */
    private fun toOklch(rgb: Int): Triple<Double, Double, Double> {
        val r8 = (rgb shr 16) and 0xFF
        val g8 = (rgb shr 8) and 0xFF
        val b8 = rgb and 0xFF
        val r = toLinear(r8 / 255.0)
        val g = toLinear(g8 / 255.0)
        val b = toLinear(b8 / 255.0)
        val lc = cbrt(0.412221469470763 * r + 0.5363325372617348 * g + 0.0514459932675022 * b)
        val mc = cbrt(0.2119034958178252 * r + 0.6806995506452344 * g + 0.1073969535369406 * b)
        val sc = cbrt(0.0883024591900564 * r + 0.2817188391361215 * g + 0.6299787016738222 * b)
        val l = 0.210454268309314 * lc + 0.7936177747023054 * mc - 0.0040720430116193 * sc
        var a = 1.9779985324311684 * lc - 2.4285922420485799 * mc + 0.450593709617411 * sc
        var bb = 0.0259040424655478 * lc + 0.7827717124575296 * mc - 0.8086757549230774 * sc
        // convertRgbToOklab: a grey is exactly achromatic.
        if (r8 == g8 && g8 == b8) { a = 0.0; bb = 0.0 }
        val c = sqrt(a * a + bb * bb)
        val h = if (c != 0.0) ((atan2(bb, a) * 180 / Math.PI) % 360 + 360) % 360 else Double.NaN
        return Triple(l, c, h)
    }

    /** Linear sRGB of an OKLCH color (out of gamut as it comes). */
    private fun oklchToLinear(l: Double, c: Double, h: Double): DoubleArray {
        val hh = if (h.isNaN()) 0.0 else h
        val a = if (c != 0.0) c * cos(hh / 180 * Math.PI) else 0.0
        val b = if (c != 0.0) c * sin(hh / 180 * Math.PI) else 0.0
        val lc = (l + 0.3963377773761749 * a + 0.2158037573099136 * b).pow(3)
        val mc = (l - 0.1055613458156586 * a - 0.0638541728258133 * b).pow(3)
        val sc = (l - 0.0894841775298119 * a - 1.2914855480194092 * b).pow(3)
        return doubleArrayOf(
            4.0767416360759574 * lc - 3.3077115392580616 * mc + 0.2309699031821044 * sc,
            -1.2684379732850317 * lc + 2.6097573492876887 * mc - 0.3413193760026573 * sc,
            -0.0041960761386756 * lc - 0.7034186179359362 * mc + 1.7076146940746117 * sc,
        )
    }

    /** `wcagLuminance` of an OKLCH color: from its linear sRGB, unclamped, as culori computes it. */
    private fun luminance(l: Double, c: Double, h: Double): Double {
        val lin = oklchToLinear(l, c, h)
        // culori goes through gamma-encoded sRGB and back; the round trip is the identity (sign kept).
        val r = toLinear(fromLinear(lin[0]))
        val g = toLinear(fromLinear(lin[1]))
        val b = toLinear(fromLinear(lin[2]))
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /** culori's `formatHex`: each channel clamped to 0..1, then `Math.round(v * 255)`. */
    private fun oklchHex(l: Double, c: Double, h: Double): String {
        val lin = oklchToLinear(l, c, h)
        fun ch(v: Double): Int {
            val s = fromLinear(v)
            val cl = if (s.isNaN()) 0.0 else max(0.0, min(1.0, s))
            return jsRound(cl * 255)
        }
        return "#%02x%02x%02x".format(ch(lin[0]), ch(lin[1]), ch(lin[2]))
    }

    private fun hexToRgb(hex: String): Int = hex.removePrefix("#").toInt(16)

    /** `Math.round`: halves up. */
    private fun jsRound(v: Double): Int = kotlin.math.floor(v + 0.5).toInt()

    // --- HA's convert-color.ts (chroma.js Lab, D65) -----------------------------------------------------------------

    private const val XN = 0.95047
    private const val YN = 1.0
    private const val ZN = 1.08883
    private const val T0 = 0.137931034
    private const val T1 = 0.206896552
    private const val T2 = 0.12841855
    private const val T3 = 0.008856452

    private fun rgbXyz(v: Int): Double {
        val r = v / 255.0
        return if (r <= 0.04045) r / 12.92 else ((r + 0.055) / 1.055).pow(2.4)
    }

    private fun xyzLab(t: Double) = if (t > T3) t.pow(1.0 / 3) else t / T2 + T0

    private fun labXyz(t: Double) = if (t > T1) t * t * t else T2 * (t - T0)

    /** `xyz_rgb`: NaN for a negative linear value, as JavaScript's `**` gives. */
    private fun xyzRgb(r: Double) = 255 * (if (r <= 0.00304) 12.92 * r else 1.055 * r.pow(1 / 2.4) - 0.055)

    private fun rgbToLab(rgb: Int): DoubleArray {
        val r = rgbXyz((rgb shr 16) and 0xFF)
        val g = rgbXyz((rgb shr 8) and 0xFF)
        val b = rgbXyz(rgb and 0xFF)
        val x = xyzLab((0.4124564 * r + 0.3575761 * g + 0.1804375 * b) / XN)
        val y = xyzLab((0.2126729 * r + 0.7151522 * g + 0.072175 * b) / YN)
        val z = xyzLab((0.0193339 * r + 0.119192 * g + 0.9503041 * b) / ZN)
        val l = 116 * y - 16
        return doubleArrayOf(if (l < 0) 0.0 else l, 500 * (x - y), 200 * (y - z))
    }

    /** `lab2hex`, or null where HA's would hold "NaN" (an invalid color, which a `var()` reader can't use either). */
    private fun labHex(l: Double, a: Double, b: Double): String? {
        var y = (l + 16) / 116
        var x = y + a / 500
        var z = y - b / 200
        y = YN * labXyz(y)
        x = XN * labXyz(x)
        z = ZN * labXyz(z)
        val ch = doubleArrayOf(
            xyzRgb(3.2404542 * x - 1.5371385 * y - 0.4985314 * z),
            xyzRgb(-0.969266 * x + 1.8760108 * y + 0.041556 * z),
            xyzRgb(0.0556434 * x - 0.2040259 * y + 1.0572252 * z),
        )
        if (ch.any { it.isNaN() }) return null
        return "#" + ch.joinToString("") { "%02x".format(jsRound(it).coerceIn(0, 255)) }
    }
}
