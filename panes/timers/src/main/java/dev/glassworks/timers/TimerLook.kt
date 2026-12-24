/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.graphics.Color
import dev.glassworks.theme.Themes
import dev.glassworks.ui.OverlayLook

/**
 * The timers' colors in a theme: the glass they share with the notifications ([OverlayLook]), plus what only the timers
 * draw. The theme's two lights run along the edge beam and progress bars/rings (a to b), and text takes
 * contrast-verified ink. Amber stays the last 10 seconds' color in every theme: it is a status color, as
 * green (done) and rose (errors) are. On a light ground the edge lights and amber text are darkened until they read
 * ([Themes.Palette.readable]).
 */
class TimerLook(palette: Themes.Palette) : OverlayLook(palette) {
    /** The edge light's amber and its brightest core (shared EdgeGlow.profile rules). */
    val glowAmber = if (light) palette.readable(AMBER, 3.0) else AMBER
    val glowHot = if (light) palette.readable(Themes.mix(a, b, 0.5f), 3.0) else Color.WHITE

    /** Text on the ground: the ground's ink, then muted and faint mixes of it toward the ground. */
    val ink = palette.ink
    val mu = Themes.mix(ink, palette.ground, 0.35f)
    val fa = Themes.mix(ink, palette.ground, 0.58f)

    /** The top highlight on the chip's glass. */
    val sheen = if (light) Color.argb(150, 255, 255, 255) else Color.argb(15, 255, 255, 255)

    /** The Edge Glow Timer Done caption card fill: dense theme ground so busy dashboard text never bleeds through. */
    val caption = withAlpha(palette.ground, if (light) 0.94f else 0.92f)
    val captionEdge = Themes.mix(palette.ground, ink, 0.12f)

    /** The name tag's and the drag tag's pill: the ground, nearly opaque. */
    val tag = withAlpha(palette.ground, if (light) 0.92f else 0.84f)

    /** The dark round under each orb (Orb mode) that keeps it apart from a busy page: the ground. */
    val halo = palette.ground and 0xffffff

    /** The last 10 seconds: amber on the ring/bar, and amber text that reads on the ground or glass. */
    val hotRing = AMBER
    val hotText = palette.readable(AMBER, 4.5)
    val hotGlassText = glassAmber

    /** The last 10 seconds' digits, large and on the [glass]: amber that reads there. */
    val hotDigits = readableOn(AMBER, glass, 3.0)

    /** Light a where it is drawn on the ground (the drag guide's target), made to read there. */
    val accent = palette.readable(palette.a, 3.0)

    /** The last 10 seconds' progress bar, on the [glass]. */
    val glassHotBar = hotDigits

    /** The guide's veil over the page while the group is dragged. */
    val veil = withAlpha(palette.ground, if (light) 0.55f else 0.42f)

    companion object {
        const val AMBER = OverlayLook.AMBER
        const val AMBER_DEEP = 0xfff59e0b.toInt()

        /** Glassworks, dark: the default. */
        val DEFAULT = TimerLook(Themes.DEFAULT.palette)

        fun withAlpha(c: Int, a: Float) = OverlayLook.withAlpha(c, a)
    }
}
