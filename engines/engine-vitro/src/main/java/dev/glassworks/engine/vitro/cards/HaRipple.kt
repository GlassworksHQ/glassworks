/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import dev.glassworks.engine.vitro.ui.CardSurface

/**
 * HA's `mwc-ripple` / `ha-ripple`: a Material ripple clipped to [cornerRadiusPx] (999 for pills and circles), set
 * as the view's foreground so it draws over whatever background the view already has. Cards never scale on press.
 */
internal fun applyHaRipple(view: View, cornerRadiusPx: Float, isDark: Boolean) {
    view.foreground = HaRipple(cornerRadiusPx, isDark)
}

/**
 * [applyHaRipple] in a card's own color (`--ha-ripple-color`), at `--ha-ripple-pressed-opacity`: [color] is asked as a
 * finger lands, never before, so it's the color the card has then and costs nothing until then. [cardRipple] gives one.
 */
internal fun applyHaRipple(view: View, cornerRadiusPx: Float, isDark: Boolean, color: () -> Int) {
    view.foreground = HaRipple(cornerRadiusPx, isDark, color)
}

/** A press in [color] at [opacity] (HA's cards: 0.12). */
internal fun cardRipple(color: Int, opacity: Float = 0.12f): Int = CardSurface.withAlpha(color, opacity * Color.alpha(color) / 255f)

/**
 * [applyHaRipple]'s foreground: the same [RippleDrawable], made the first time the view is touched, focused or hovered
 * (its hotspot set, or a state the ripple shows), so a dashboard's hundreds of tiles and rows don't each build one
 * they may never show. At rest neither draws anything; once made, it's the ripple itself that draws and animates.
 */
internal class HaRipple(
    internal val cornerRadiusPx: Float,
    private val isDark: Boolean,
    private val pressColor: (() -> Int)? = null,
) : android.graphics.drawable.DrawableWrapper(null) {
    private var pressed = false

    /** The color of the last press (tests); null before one. */
    internal var lastColor: Int? = null
        private set

    private fun color(): Int = (pressColor?.invoke() ?: if (isDark) 0x22FFFFFF else 0x1A000000).also { lastColor = it }

    /** The ripple, made now if it isn't yet ([DrawableWrapper.setDrawable] hands it this drawable's bounds and state). */
    internal fun ripple(): android.graphics.drawable.Drawable = drawable ?: RippleDrawable(
        ColorStateList.valueOf(color()),
        null,
        GradientDrawable().apply {
            cornerRadius = cornerRadiusPx
            setColor(Color.WHITE)
        },
    ).also { drawable = it }

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val was = pressed
        pressed = state.any { it == android.R.attr.state_pressed }
        if (pressed && !was && pressColor != null) (drawable as? RippleDrawable)?.setColor(ColorStateList.valueOf(color()))
        if (drawable == null) {
            if (state.none { it == android.R.attr.state_pressed || it == android.R.attr.state_focused || it == android.R.attr.state_hovered }) return false
            ripple()
            return true
        }
        return super.onStateChange(state)
    }

    // A touch sets the hotspot before the pressed state: the ripple starts from where the finger is.
    override fun setHotspot(x: Float, y: Float) {
        ripple().setHotspot(x, y)
    }

    override fun setHotspotBounds(left: Int, top: Int, right: Int, bottom: Int) {
        ripple().setHotspotBounds(left, top, right, bottom)
    }

    override fun getOpacity(): Int = drawable?.opacity ?: android.graphics.PixelFormat.TRANSPARENT
}
