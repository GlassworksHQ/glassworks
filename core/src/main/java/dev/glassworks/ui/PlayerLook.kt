/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.graphics.Color
import dev.glassworks.theme.Themes

/**
 * The glass the players over the dashboard are made of, in a theme: the video pane's dock, chips and popovers, and the
 * audio halo's tab, peek and sheet both the video and music panes show ([dev.glassworks.ui.halo.AudioHalo]). Everything comes from the theme picked on
 * the Appearance page, so Home Assistant's theme and Custom work too. Status colors stay status: nothing here is
 * green, amber or rose.
 */
open class PlayerLook(val palette: Themes.Palette) {
    val light = !palette.darkGround

    /** The theme's two lights. */
    val a = palette.a
    val b = palette.b

    /** The glass: solid, no blur. */
    private val glassSolid = if (light) Color.rgb(251, 251, 252) else Color.rgb(15, 16, 21)
    val glass = withAlpha(glassSolid, if (light) 0.86f else 0.80f)
    val glassInk = if (light) Themes.INK_DARK else Themes.INK_LIGHT
    val glassMu = Themes.mix(glassInk, glassSolid, 0.35f)
    val glassFa = Themes.mix(glassInk, glassSolid, 0.58f)

    /** The theme's lights where they're drawn on the glass (the rail's fill, the spinner), made to read there. */
    val acc = readableOn(a, glassSolid, 3.0)
    val acc2 = readableOn(b, glassSolid, 3.0)

    /** The glyph on the lit Play/Pause: whichever brand ink reads better on both lights. */
    val onLit: Int = run {
        fun worst(c: Int) = minOf(Themes.contrast(c, a), Themes.contrast(c, b))
        val best = if (worst(Themes.INK_DARK) >= worst(Themes.INK_LIGHT)) Themes.INK_DARK else Themes.INK_LIGHT
        if (worst(best) >= 3.0) best else if (worst(Color.BLACK) >= worst(Color.WHITE)) Color.BLACK else Color.WHITE
    }

    /** A 1 dp rim on the glass, a little stronger on dark because video sits under it. */
    val edge = if (light) Color.argb(26, 16, 20, 32) else Color.argb(36, 255, 255, 255)
    val track = if (light) Color.argb(26, 16, 20, 32) else Color.argb(36, 255, 255, 255)
    /** The loaded part of the rail. */
    val buffered = if (light) withAlpha(Themes.INK_DARK, 0.24f) else Color.argb(77, 255, 255, 255)

    companion object {
        fun withAlpha(c: Int, a: Float) = (c and 0x00ffffff) or ((a.coerceIn(0f, 1f) * 255).toInt() shl 24)

        /** [c] if it reads on [bg] at [min]:1, else mixed toward the ink [bg] wants until it does. */
        fun readableOn(c: Int, bg: Int, min: Double): Int {
            if (Themes.contrast(c, bg) >= min) return c
            val ink = if (Themes.contrast(Themes.INK_DARK, bg) >= Themes.contrast(Themes.INK_LIGHT, bg)) Themes.INK_DARK else Themes.INK_LIGHT
            for (k in 1..20) { val m = Themes.mix(c, ink, k / 20f); if (Themes.contrast(m, bg) >= min) return m }
            return ink
        }
    }
}
