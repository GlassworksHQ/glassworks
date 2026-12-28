/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.graphics.Color
import dev.glassworks.theme.Themes
import dev.glassworks.ui.OverlayLook
import dev.glassworks.ui.OverlayStage

/**
 * The timers' colors in a theme: the quiet opaque glass they share with the other overlays ([OverlayLook]), plus what
 * only the timers draw. Running timers stay in the theme's own ink and accent line — including the last 10 seconds,
 * which grow larger without switching to amber or lighting the screen edges.
 */
class TimerLook(palette: Themes.Palette) : OverlayLook(palette) {
    /** Text on the ground: the ground's ink, then muted and faint mixes of it toward the ground. */
    val ink = palette.ink
    val mu = Themes.mix(ink, palette.ground, 0.35f)
    val fa = Themes.mix(ink, palette.ground, 0.58f)

    /** Stronger hairline border on quiet opaque timer pills and the board. */
    val edgeStrong = withAlpha(glassInk, if (light) 0.20f else 0.18f)

    /** Progress bar endpoints on [glass], contrast-checked and opposite-hue safe (never muddy). */
    val progressA: Int
    val progressB: Int

    /** The top highlight on the hide chip's glass. */
    val sheen = if (light) Color.argb(150, 255, 255, 255) else Color.argb(15, 255, 255, 255)

    /** The drag tag's pill: the ground, nearly opaque. */
    val tag = withAlpha(palette.ground, if (light) 0.92f else 0.84f)

    /** Light a where it is drawn on the ground (the drag guide's target), made to read there. */
    val accent = palette.readable(palette.a, 3.0)

    /** The guide's veil over the page while the group is dragged. */
    val veil = withAlpha(palette.ground, if (light) 0.55f else 0.42f)

    init {
        val pair = OverlayStage.lineColors(palette, glass)
        progressA = pair.first
        progressB = pair.second
    }

    companion object {
        /** Glassworks, dark: the default. */
        val DEFAULT = TimerLook(Themes.DEFAULT.palette)

        fun withAlpha(c: Int, a: Float) = OverlayLook.withAlpha(c, a)
    }
}
