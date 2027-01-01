/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import dev.glassworks.engine.vitro.theme.CssLength
import kotlin.math.ceil

/**
 * The card's `box-shadow`, [css]: [elevationDp] while something fills the card, else drawn round its corners of [radiusDp]
 * ([BoxShadows]), at the card's own place among its neighbours, as CSS paints it. One the card sets itself ([own]) is
 * drawn over a fill too where an elevation can't look like it ([BoxShadow.pastElevation]): a ring, a glow. [insets]: its `inset`
 * layers are drawn too, inside the card's border. [em]: the card's font size, CSS px.
 */
internal fun CardSurface.castShadow(elevationDp: Float, css: String?, radiusDp: Float, currentColor: Int, dp: Float, own: Boolean = false, insets: Boolean = false, corners: SurfaceCorners? = null, em: Float = CssLength.HA_ROOT_FONT_PX) {
    // What it stands on takes it again before the next frame ([CardShadows]): till then the card keeps its layer.
    val elsewhere = shadowSurface?.shadowElsewhere == true
    shadowSurface?.shadowElsewhere = false
    val was = drawsShadow
    val past = elsewhere || was || elevation > 0f
    val layers = if (elevationDp > 0f) BoxShadows.parse(css, currentColor, em = em)?.takeIf { it.isNotEmpty() } else null
    val within = if (insets) BoxShadows.parse(css, currentColor, inset = true, em = em)?.takeIf { it.isNotEmpty() } else null
    if (background == null && (layers != null || within != null)) background = HaCardDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = radiusDp * dp }
    setCorners(corners)
    // Keep the surface when a button-card puts its picture over it. The pane and the card share its one shadow.
    if (corners != null && layers != null) corners.caster = borderSurface ?: HaCardDrawable().apply { surfaceCorners = corners }
    // Percentage corners need the tile size from layout.
    val radius = if (corners == null) radiusDp * dp else corners.css.maxFixed()?.times(dp)
    shadowSurface?.let { surface ->
        surface.boxShadows = layers?.let { BoxShadows(it, dp, radius) }
        if (own && layers?.any { it.pastElevation } == true) surface.drawOpaqueBoxShadows = true
    }
    // Over gradients, too, on the surface that has the border.
    borderSurface?.insetShadows = within?.let { BoxShadows(it, dp, radius, inside = true) }
    elevation = if (drawsShadow || layers != null && (background as? HaCardDrawable)?.seeThrough == true) 0f else elevationDp * dp
    val now = drawsShadow || elevation > 0f
    if (past != now) {
        // What a row or a hardware layer would cut ([LayerPool.spillsPastCard]): Android's own shadow too.
        if (layerType == View.LAYER_TYPE_HARDWARE && now) setLayerType(View.LAYER_TYPE_NONE, null)
        layerHostSpillChanged()
    }
    if (was != drawsShadow) requestLayout()
}

/** Draws [HaCardDrawable.boxShadows] directly even on an opaque fill (e.g. a sections view's footer). */
internal fun CardSurface.drawOpaqueBoxShadow() {
    val bg = background as? HaCardDrawable ?: return
    if (bg.drawOpaqueBoxShadows) return
    val was = drawsShadow
    bg.drawOpaqueBoxShadows = true
    if (drawsShadow) {
        elevation = 0f
        if (layerType == View.LAYER_TYPE_HARDWARE) setLayerType(View.LAYER_TYPE_NONE, null)
        if (!was) layerHostSpillChanged()
    }
    bg.invalidateSelf()
}

/** Whether the card draws its shadow itself, past its edges ([BoxShadows]). */
internal val CardSurface.drawsShadow: Boolean get() = shadowSurface?.drawsShadow == true

internal val CardSurface.shadowSurface: HaCardDrawable? get() = surfaceCorners?.caster ?: background as? HaCardDrawable

/** Whether anything of the card shows past its edges: its content ([CardSurface.contentSpills]) or its shadow. */
internal val CardSurface.paintsPastEdges: Boolean get() = contentSpills || drawsShadow

/** How many px past its bounds the card's own shadow reaches, 0 when it casts none itself. */
internal val CardSurface.shadowReachPx: Int
    get() = maxOf(
        if (drawsShadow) shadowSurface?.boxShadows?.reach ?: 0 else 0,
        if (elevation > 0f) ceil(elevation * 3f).toInt() else 0,
    )

/**
 * Draws the card's content ([draw]). A shadow the card draws itself is past the outline Android would clip the whole card
 * to, so then only the content is clipped to it, where it reaches the corners ([clips]).
 */
internal inline fun CardSurface.insideShadow(canvas: Canvas, clips: () -> Boolean, draw: () -> Unit) {
    val corners = surfaceCorners
    if (!clipsWithPath || corners != null && contentSpills || !clips()) return draw()
    val saved = canvas.save()
    if (corners != null) corners.clip(canvas, this) else (background as? HaCardDrawable)?.clip(canvas)
    draw()
    canvas.restoreToCount(saved)
}
