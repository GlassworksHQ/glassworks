/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.graphics.Color
import dev.glassworks.theme.Themes
import dev.glassworks.ui.PlayerLook

/**
 * The player's colors in a theme (the approved mockup's tokens): the glass it shares with the music pane's card
 * ([PlayerLook]), plus the shade over the picture and the error screen. Rose is the error's icon only.
 */
class VideoLook(palette: Themes.Palette) : PlayerLook(palette) {
    val ground = palette.ground

    /** Text on the ground (the error screen), muted and faint. */
    val ink = palette.ink
    val mu = Themes.mix(ink, ground, 0.35f)
    val mu2 = Themes.mix(ink, ground, 0.18f)
    val fa = Themes.mix(ink, ground, 0.58f)

    /**
     * The shade over the picture (the scrims) and the text on it. The bars beside the picture are black, so the shade is
     * the theme's ground when that is dark and near-black when it is light, and the text on it is always light.
     */
    val shade = if (light) Themes.INK_DARK else ground
    val overInk = if (light) Themes.INK_LIGHT else ink
    val overMu = Themes.mix(overInk, shade, 0.18f)
    val overFa = Themes.mix(overInk, shade, 0.5f)

    /** The error icon: rose that reads on the ground. */
    val rose = palette.readable(ROSE, 4.5)

    /** The ghost button (Close on the error screen). */
    val raised = if (light) withAlpha(ink, 0.06f) else Color.argb(20, 255, 255, 255)

    companion object {
        const val ROSE = 0xfffb7185.toInt()

        fun withAlpha(c: Int, a: Float) = PlayerLook.withAlpha(c, a)
    }
}
