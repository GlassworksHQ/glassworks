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

/**
 * HA's `mwc-ripple` / `ha-ripple`: a Material ripple clipped to [cornerRadiusPx] (999 for pills and circles), set
 * as the view's foreground so it draws over whatever background the view already has. Cards never scale on press.
 */
internal fun applyHaRipple(view: View, cornerRadiusPx: Float, isDark: Boolean, corners: CssCorners? = null) {
    view.foreground = HaRipple(cornerRadiusPx, isDark, corners?.shape(view.resources.displayMetrics.density))
}

/**
 * [applyHaRipple]'s foreground: the same [RippleDrawable], made the first time the view is touched, focused or hovered
 * (its hotspot set, or a state the ripple shows), so a dashboard's hundreds of tiles and rows don't each build one
 * they may never show. At rest neither draws anything; once made, it's the ripple itself that draws and animates.
 */
internal class HaRipple(
    internal val cornerRadiusPx: Float,
    private val isDark: Boolean,
    /** The view's shape, where a theme gives it corners of its own. */
    private val shape: GradientDrawable? = null,
) : android.graphics.drawable.DrawableWrapper(null) {
    /** The ripple, made now if it isn't yet ([DrawableWrapper.setDrawable] hands it this drawable's bounds and state). */
    internal fun ripple(): android.graphics.drawable.Drawable = drawable ?: RippleDrawable(
        ColorStateList.valueOf(if (isDark) 0x22FFFFFF else 0x1A000000),
        null,
        (shape ?: GradientDrawable().apply { cornerRadius = cornerRadiusPx }).apply { setColor(Color.WHITE) },
    ).also { drawable = it }

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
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
