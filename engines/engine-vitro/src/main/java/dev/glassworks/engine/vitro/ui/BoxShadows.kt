/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.platform.Platform

/** One outer layer of a CSS `box-shadow`, its lengths in CSS px. */
internal data class BoxShadow(val dx: Float, val dy: Float, val blur: Float, val spread: Float, val color: Int) {
    /** An elevation has neither a ring round the card nor a color: its shade is a dark one. */
    val pastElevation: Boolean get() = spread > 0f || maxOf(Color.red(color), Color.green(color), Color.blue(color)) > DARK

    private companion object {
        const val DARK = 0x40
    }
}

/**
 * The `box-shadow` of a card nothing fills (#3533), as CSS draws it: only outside the border box, so nothing of it shows
 * through the card. An Android elevation casts none there, for it's as strong as the card's fill.
 * [dev.glassworks.engine.vitro.cards.DialogShadow] is close, but its shape is painted over its shadow in the dialog's
 * color: here that would show, with no dialog over it. So the shape stays out of sight and only its shadow is drawn in
 * place. Android 9 and later on a hardware canvas ([Platform.hasHardwareShapeShadows]).
 */
internal class BoxShadows(private val layers: List<BoxShadow>, private val dp: Float) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outside = Path()
    private val shape = Path()
    private val rect = RectF()

    /** Around [box], whose corners are [radii] (x and y of each, clockwise from the top left). */
    fun draw(canvas: Canvas, box: RectF, radii: FloatArray) {
        if (canvas.isHardwareAccelerated && !Platform.hasHardwareShapeShadows) return
        val saved = canvas.save()
        outside.reset()
        outside.addRoundRect(box, radii, Path.Direction.CW)
        outside.fillType = Path.FillType.INVERSE_WINDING
        canvas.clipPath(outside)
        // The first layer is on top.
        for (l in layers.asReversed()) {
            val spread = l.spread * dp
            rect.set(box)
            rect.inset(-spread, -spread)
            if (rect.width() <= 0f || rect.height() <= 0f) continue
            val (dx, dy) = l.dx * dp to l.dy * dp
            // A CSS blur radius is twice the deviation; Android's shadow radius r is a deviation of 0.57735 r + 0.5.
            val sigma = l.blur * dp / 2f
            if (sigma > 0f) {
                rect.offset(-AWAY, 0f)
                paint.color = Color.BLACK
                paint.setShadowLayer(((sigma - 0.5f) / 0.57735f).coerceAtLeast(0.1f), AWAY + dx, dy, l.color)
            } else {
                rect.offset(dx, dy)
                paint.color = l.color
                paint.clearShadowLayer()
            }
            shape.reset()
            shape.addRoundRect(rect, FloatArray(8) { spreadRadius(radii[it], spread) }, Path.Direction.CW)
            canvas.drawPath(shape, paint)
        }
        canvas.restoreToCount(saved)
    }

    companion object {
        /** Further than any screen is wide. */
        private const val AWAY = 10_000f

        /** A corner of the shadow's shape (CSS Backgrounds 3, §6.1.1): a square one stays square, a small one grows less. */
        private fun spreadRadius(r: Float, spread: Float): Float = when {
            spread <= 0f || r >= spread -> (r + spread).coerceAtLeast(0f)
            else -> (1f - r / spread).let { r + spread * (1f - it * it * it) }
        }

        private val TOKEN = Regex("""[a-z-]+\([^)]*\)|[^\s,]+|,""", RegexOption.IGNORE_CASE)
        private val LENGTH = Regex("""([+-]?(?:\d+\.?\d*|\.\d+))(px)?""", RegexOption.IGNORE_CASE)

        /** The outer layers of [css] that show, or null when it isn't one Vitro reads. A color left out is [currentColor]. */
        fun parse(css: String?, currentColor: Int): List<BoxShadow>? {
            val value = css?.trim().orEmpty()
            if (value.isEmpty() || value.equals("none", ignoreCase = true)) return emptyList()
            val layers = ArrayList<List<String>>()
            var layer = ArrayList<String>().also(layers::add)
            for (t in TOKEN.findAll(value)) if (t.value == ",") layer = ArrayList<String>().also(layers::add) else layer += t.value
            return layers.mapNotNull { tokens ->
                val lengths = tokens.mapNotNull { LENGTH.matchEntire(it)?.takeIf { m -> m.groupValues[2].isNotEmpty() || m.groupValues[1].toFloat() == 0f }?.groupValues?.get(1)?.toFloat() }
                val words = tokens.filterNot { LENGTH.matches(it) || it.equals("inset", ignoreCase = true) }
                if (lengths.size !in 2..4 || words.size > 1 || lengths.getOrElse(2) { 0f } < 0f) return null
                val color = words.firstOrNull()?.takeUnless { it.equals("currentcolor", ignoreCase = true) }?.let { CssColors.parse(it) ?: return null } ?: currentColor
                if (Color.alpha(color) == 0 || tokens.any { it.equals("inset", ignoreCase = true) }) null
                else BoxShadow(lengths[0], lengths[1], lengths.getOrElse(2) { 0f }, lengths.getOrElse(3) { 0f }, color)
            }
        }
    }
}

/**
 * The card's `box-shadow`, [css]: [elevationDp] while something fills the card, else drawn round its corners of [radiusDp]
 * ([BoxShadows]), at the card's own place among its neighbours, as CSS paints it. One the card sets itself ([own]) is
 * drawn over a fill too where an elevation can't look like it ([BoxShadow.pastElevation]): a ring, a glow.
 */
internal fun CardSurface.castShadow(elevationDp: Float, css: String?, radiusDp: Float, currentColor: Int, dp: Float, own: Boolean = false) {
    val was = drawsShadow
    val layers = if (elevationDp > 0f) BoxShadows.parse(css, currentColor)?.takeIf { it.isNotEmpty() } else null
    if (background == null && layers != null) background = HaCardDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = radiusDp * dp }
    (background as? HaCardDrawable)?.let { surface ->
        surface.boxShadows = layers?.let { BoxShadows(it, dp) }
        if (own && layers?.any { it.pastElevation } == true) surface.drawOpaqueBoxShadows = true
    }
    elevation = if (drawsShadow) 0f else elevationDp * dp
    if (was == drawsShadow) return
    // What a row or a hardware layer would cut ([LayerPool.spillsPastCard]).
    if (layerType == View.LAYER_TYPE_HARDWARE && drawsShadow) setLayerType(View.LAYER_TYPE_NONE, null)
    layerHostSpillChanged()
    requestLayout()
}

/** Draws [HaCardDrawable.boxShadows] directly even on an opaque fill (Android 9+, e.g. sections view footer). */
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
internal val CardSurface.drawsShadow: Boolean get() = (background as? HaCardDrawable)?.drawsShadow == true

/** Whether anything of the card shows past its edges: its content ([CardSurface.contentSpills]) or its shadow. */
internal val CardSurface.paintsPastEdges: Boolean get() = contentSpills || drawsShadow

/**
 * Draws the card's content ([draw]). A shadow the card draws itself is past the outline Android would clip the whole card
 * to, so then only the content is clipped to it, where it reaches the corners ([clips]).
 */
internal inline fun CardSurface.insideShadow(canvas: Canvas, clips: () -> Boolean, draw: () -> Unit) {
    val surface = (background as? HaCardDrawable)?.takeIf { it.drawsShadow }
    if (surface == null || !clips()) return draw()
    val saved = canvas.save()
    surface.clip(canvas)
    draw()
    canvas.restoreToCount(saved)
}
