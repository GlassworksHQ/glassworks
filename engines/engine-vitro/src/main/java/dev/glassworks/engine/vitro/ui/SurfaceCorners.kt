/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.LayerDrawable
import dev.glassworks.engine.vitro.cards.CssCorners
import dev.glassworks.engine.vitro.cards.HaRipple
import dev.glassworks.engine.vitro.cards.RoundClip
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.theme.ResolvedTheme

/** Where a single fixed radius suffices, keep the card's usual round rect and Android outline. */
internal fun CardModStyle.surfaceCorners(theme: ResolvedTheme, dp: Float): SurfaceCorners? {
    val raw = borderRadiusCss ?: if (borderRadiusDp == null) theme.cardBorderRadiusCss else null
    val css = raw?.let { CssCorners.parse(it, CssLength.HA_ROOT_FONT_PX * theme.fontScale) } ?: return null
    return if (css.even != null) null else SurfaceCorners(css, dp)
}

/** The same border box for the fill, stroke, content, shadow and foreground, even when a picture replaces the background. */
internal class SurfaceCorners(val css: CssCorners, val dp: Float) {
    private var clip: RoundClip? = null
    private val box = RectF()
    private var last: FloatArray? = null
    private var even: Float? = null
    var caster: HaCardDrawable? = null

    fun radii(bounds: Rect) = css.radii(bounds.width().toFloat(), bounds.height().toFloat(), dp)

    /** A percentage can make a circle on a square card and an ellipse at the next layout. */
    fun evenAt(w: Int, h: Int): Float? {
        if (w <= 0 || h <= 0) return null
        val values = css.radii(w.toFloat(), h.toFloat(), dp)
        if (values !== last) {
            last = values
            even = values.uniformRadius()
        }
        return even
    }

    fun clip(canvas: Canvas, card: CardSurface) {
        (clip ?: RoundClip(card).also { clip = it }).clip(canvas, css, dp, card.surfaceHeight)
    }

    /** Only when a picture replaced the drawable and the pane hasn't taken its shadow. */
    fun drawReplacedShadow(canvas: Canvas, card: CardSurface) {
        val surface = caster ?: return
        if (!surface.drawsShadow || surface === card.borderSurface) return
        box.set(0f, 0f, card.width.toFloat(), (card.height - surface.bottomInset).toFloat())
        surface.castAt(canvas, box) { card.postInvalidateDelayed(BoxShadows.SETTLED_MS) }
    }
}

internal fun FloatArray.uniformRadius(): Float? = first().takeIf { r -> all { it == r } }

/** An alert's surface can end above the bottom of the grid cell its host fills. */
internal val CardSurface.surfaceHeight: Int get() = (height - (borderSurface?.bottomInset ?: 0)).coerceAtLeast(0)

/** A shadow past the card or an outline Android cannot clip needs a path if content reaches a corner. */
internal val CardSurface.clipsWithPath: Boolean
    get() = drawsShadow || surfaceCorners?.let { it.evenAt(width, surfaceHeight) == null } == true

internal fun CardSurface.setCorners(corners: SurfaceCorners?) {
    if (surfaceCorners == null && corners == null) return
    surfaceCorners = corners
    borderSurface?.surfaceCorners = corners
    val layers = background as? LayerDrawable
    (layers?.getDrawable(0) as? CssBackgroundDrawable)?.surfaceCorners = corners
    (foreground as? HaRipple)?.renew()
    applyOutlineClip()
    invalidate()
}
