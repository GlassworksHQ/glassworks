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
internal fun applyHaRipple(view: View, cornerRadiusPx: Float, isDark: Boolean, corners: (() -> CssCorners?)? = null) {
    view.foreground = HaRipple(cornerRadiusPx, isDark, view.resources.displayMetrics.density, corners ?: view.cardCorners())
}

/**
 * [applyHaRipple] in a card's own color (`--ha-ripple-color`), at `--ha-ripple-pressed-opacity`: [color] is asked as a
 * finger lands, never before, so it's the color the card has then and costs nothing until then. [cardRipple] gives one.
 */
internal fun applyCardRipple(view: View, cornerRadiusPx: Float, isDark: Boolean, color: () -> Int) {
    view.foreground = HaRipple(cornerRadiusPx, isDark, view.resources.displayMetrics.density, view.cardCorners(), pressColor = color)
}

private fun View.cardCorners(): (() -> CssCorners?)? {
    if (this !is CardSurface) return null
    return { surfaceCorners?.css }
}

/** A press in [color] at [opacity] (HA's cards: 0.12). */
internal fun cardRipple(color: Int, opacity: Float = 0.12f): Int =
    (color and 0xFFFFFF) or (Math.round(Color.alpha(color) * opacity) shl 24)

/**
 * [applyHaRipple]'s foreground: the same [RippleDrawable], made the first time the view is touched, focused or hovered
 * (its hotspot set, or a state the ripple shows), so a dashboard's hundreds of tiles and rows don't each build one
 * they may never show. At rest neither draws anything; once made, it's the ripple itself that draws and animates.
 */
internal class HaRipple(
    private val radiusPx: Float,
    private val isDark: Boolean,
    private val dp: Float = 1f,
    /** The view's own corners, where a theme can set them: [radiusPx] while it doesn't. */
    private val corners: (() -> CssCorners?)? = null,
    /** The card's own color, asked at each press ([applyCardRipple]); null for the grey one. */
    private val pressColor: (() -> Int)? = null,
) : android.graphics.drawable.DrawableWrapper(null) {
    private var pressed = false

    /**
     * The view gives new bounds as it draws, so asking for a redraw then would draw it twice (#4784). The ripple itself asks
     * too, through [invalidateDrawable]. One that's running asks for its next step from its animation, after this.
     */
    private var resizing = false

    override fun setBounds(left: Int, top: Int, right: Int, bottom: Int) {
        resizing = true
        super.setBounds(left, top, right, bottom)
        resizing = false
    }

    override fun invalidateSelf() {
        if (!resizing) super.invalidateSelf()
    }

    override fun invalidateDrawable(who: android.graphics.drawable.Drawable) {
        if (!resizing) super.invalidateDrawable(who)
    }

    /** The color of the last press (tests); null before one. */
    internal var lastColor: Int? = null
        private set

    private fun color(): Int = (pressColor?.invoke() ?: if (isDark) 0x22FFFFFF else 0x1A000000).also { lastColor = it }

    /** A ripple already masked to the card's own shape needs no second clip. */
    internal fun follows(css: CssCorners, scale: Float) = corners?.invoke() === css && dp == scale

    /** The radius it's masked to, 0 when its corners differ. */
    internal val cornerRadiusPx: Float get() = corners?.invoke().let { if (it == null) radiusPx else (it.even ?: 0f) * dp }

    /** The view's corners changed: the next touch makes the ripple in the new ones. */
    internal fun renew() {
        if (corners != null) drawable = null
    }

    // View asks on detach. DrawableWrapper doesn't forward this, leaving Android 8's focus fade
    // posting frames forever if its weak target is collected before the fade ends.
    override fun jumpToCurrentState() {
        drawable?.jumpToCurrentState()
    }

    /** Stops an in-flight ripple behind a newly opened modal overlay so it stops invalidating the shell layer. */
    internal fun cancelAnimation() {
        drawable?.let {
            it.setVisible(false, false)
            it.jumpToCurrentState()
        }
        drawable = null
    }

    /** The ripple, made now if it isn't yet ([DrawableWrapper.setDrawable] hands it this drawable's bounds and state). */
    internal fun ripple(): android.graphics.drawable.Drawable = drawable ?: RippleDrawable(
        ColorStateList.valueOf(color()),
        null,
        (if (corners?.invoke() != null) CornerShape(dp, corners) else GradientDrawable().apply { cornerRadius = radiusPx }).apply { setColor(Color.WHITE) },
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
