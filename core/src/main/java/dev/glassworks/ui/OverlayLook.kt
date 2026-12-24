/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.graphics.Color
import dev.glassworks.theme.Themes

/**
 * The glass the timers and the notifications are made of, in the theme picked on the Appearance page, so the two look
 * the same beside each other: a surface tinted from the theme's ground (nearly opaque, no blur on the S1), ink that
 * reads on it, and the theme's two lights. Status colors stay status in every theme.
 */
open class OverlayLook(val palette: Themes.Palette) {
    val light = !palette.darkGround

    /** The theme's two lights. */
    val a = palette.a
    val b = palette.b

    /**
     * The lights along an edge or a rim: on dark grounds they add directly; on light grounds they draw over and are
     * darkened until they reach 3:1 against the ground.
     */
    val glowA = if (light) palette.readable(a, 3.0) else a
    val glowB = if (light) palette.readable(b, 3.0) else b

    /**
     * The glass: tinted from [Themes.Palette.ground] so Dune stays warm, Aurora stays teal-tinted, Dusk stays
     * indigo-tinted, and Home Assistant / Custom match the dashboard. Near the mid-gray light/dark boundary, the tint
     * stays restrained so text on the glass keeps full WCAG contrast.
     */
    val glass = glassFor(palette, light)

    /** Text on the [glass]: the ink that suits the glass itself. At least 4.5:1 even on unusual mid-gray custom grounds. */
    val glassInk = if (light) Themes.INK_DARK else Themes.INK_LIGHT
    val glassMu = readableOn(Themes.mix(glassInk, glass, 0.35f), glass, 4.5)
    val glassFa = Themes.mix(glassInk, glass, 0.56f)

    /** A 1 dp rim on the glass. */
    val edge = withAlpha(glassInk, if (light) 0.12f else 0.14f)

    /** The track under progress arcs and bars. */
    val track = withAlpha(glassInk, if (light) 0.10f else 0.12f)

    /** Light a where it is drawn on the [glass] (the chip's arrow, the peek's arc), made to read there. */
    val glassAccent = readableOn(a, glass, 3.0)

    /** A progress bar's two ends, verified against the [glass] (3:1): visible even on custom mid-gray grounds. */
    val glassProgressA = glassAccent
    val glassProgressB = readableOn(b, glass, 3.0)

    /** Amber text on the [glass]: a timer's last seconds, an important notification. */
    val glassAmber = readableOn(AMBER, glass, 4.5)

    /** The glass under a button or a list's row, where text reads the least: small text is checked against it. */
    private val raised = Themes.mix(glass, glassInk, 0.08f)

    /** Rose text on the [glass]: a critical notification. */
    val glassRose = readableOn(ROSE, raised, 4.5)

    /** Light a as small text on the [glass]. */
    val glassLabel = readableOn(a, raised, 4.5)

    /** [Glass]'s pieces on this glass. */
    val colors = Glass.Colors(
        bg = glass, s1 = withAlpha(glassInk, 0.045f), s2 = withAlpha(glassInk, 0.08f), bd = withAlpha(glassInk, if (light) 0.10f else 0.08f),
        tx = glassInk, mu = readableOn(glassMu, raised, 4.5), fa = readableOn(glassFa, raised, 4.5), primary = glassInk, a = glassProgressA, b = glassProgressB,
    )

    /** [Glass]'s pieces straight on the theme's ground: a full screen alert. */
    val groundColors = palette.ink.let { ink ->
        Glass.Colors(
            bg = palette.ground, s1 = withAlpha(ink, 0.045f), s2 = withAlpha(ink, 0.08f), bd = withAlpha(ink, if (light) 0.10f else 0.08f),
            tx = ink, mu = palette.readable(Themes.mix(ink, palette.ground, 0.35f), 4.5), fa = palette.readable(Themes.mix(ink, palette.ground, 0.58f), 4.5),
            primary = ink, a = glowA, b = glowB,
        )
    }

    /** Rose text on the ground. */
    val groundRose = palette.readable(ROSE, 4.5)

    /**
     * Whether text on the ground still reads where [dev.glassworks.assist.ThemedBackdrop] lights it. Those glows are
     * faint on a dark ground, and up to 0.6 of a light on another: too much for a custom mid-gray with dark lights.
     */
    val groundTakesLights = !light || listOf(a, b).all { Themes.contrast(groundColors.tx, Themes.mix(palette.ground, it, 0.6f)) >= 4.5 }

    companion object {
        const val AMBER = 0xfffbbf24.toInt()
        private const val ROSE = 0xfffb7185.toInt()

        fun withAlpha(c: Int, a: Float) = (c and 0x00ffffff) or ((a.coerceIn(0f, 1f) * 255).toInt() shl 24)

        /** [c] if it reads on [bg] at [min]:1, else mixed toward black or white (whichever [bg] wants) until it does. */
        fun readableOn(c: Int, bg: Int, min: Double): Int {
            if (Themes.contrast(c, bg) >= min) return c
            val ink = if (Themes.contrast(Themes.INK_DARK, bg) >= Themes.contrast(Themes.INK_LIGHT, bg)) Themes.INK_DARK else Themes.INK_LIGHT
            for (k in 1..20) { val m = Themes.mix(c, ink, k / 20f); if (Themes.contrast(m, bg) >= min) return m }
            return ink
        }

        private fun glassFor(palette: Themes.Palette, light: Boolean): Int {
            val lum = Themes.luminance(palette.ground)
            return if (light) {
                if (lum >= 0.65) Themes.mix(palette.ground, Color.WHITE, 0.62f)
                else Themes.mix(Color.rgb(251, 251, 252), palette.ground, 0.14f)
            } else {
                if (lum <= 0.05) Themes.mix(palette.ground, Color.WHITE, 0.045f)
                else Themes.mix(Color.rgb(15, 16, 21), palette.ground, 0.14f)
            }
        }
    }
}
