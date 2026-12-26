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
    var shadow: BoxShadows? = null

    fun radii(bounds: Rect) = css.radii(bounds.width().toFloat(), bounds.height().toFloat(), dp)

    fun clip(canvas: Canvas, card: CardSurface) {
        (clip ?: RoundClip(card).also { clip = it }).clip(canvas, css, dp)
    }

    fun drawShadow(canvas: Canvas, card: CardSurface) {
        val layers = shadow ?: return
        box.set(0f, 0f, card.width.toFloat(), (card.height - (card.borderSurface?.bottomInset ?: 0)).toFloat())
        layers.draw(canvas, box, css.radii(box.width(), box.height(), dp)) { card.postInvalidateDelayed(BoxShadows.SETTLED_MS) }
    }
}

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
