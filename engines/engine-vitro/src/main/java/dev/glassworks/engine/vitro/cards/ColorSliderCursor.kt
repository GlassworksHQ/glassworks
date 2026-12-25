/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.platform.Platform

/**
 * Draws a white cursor band with HA's `0 2px 5px rgba(0, 0, 0, 0.2)` shadow: a blurred shadow layer where the canvas
 * draws shape shadows (any software canvas, and hardware canvases from API 28), else a 2 dp offset band in the shadow
 * color under the pill (as [HaSlider] does on pre-API 28 hardware panels).
 */
internal class CursorBandPaint(private val dp: Float) {
    private val band = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val fallback = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = CURSOR_SHADOW
    }
    private var cachedBlur: Boolean? = null

    fun draw(canvas: Canvas, rect: RectF, radius: Float) {
        val useBlur = Platform.hasHardwareShapeShadows || !canvas.isHardwareAccelerated
        if (cachedBlur != useBlur) {
            cachedBlur = useBlur
            if (useBlur) band.setShadowLayer(2.89f * dp, 0f, 2f * dp, CURSOR_SHADOW) else band.clearShadowLayer()
        }
        if (!useBlur) {
            canvas.drawRoundRect(rect.left, rect.top + 2f * dp, rect.right, rect.bottom + 2f * dp, radius, radius, fallback)
        }
        canvas.drawRoundRect(rect, radius, radius, band)
    }

    companion object {
        /** `rgba(0, 0, 0, 0.2)`. */
        const val CURSOR_SHADOW = 0x33000000
    }
}

/** The inset shadow and optional cursor of HA's color temperature and saturation sliders. */
internal class ColorSliderCursor(private val ctx: VitroCardContext) {
    private val cursorBand = CursorBandPaint(ctx.dp)
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val insetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = INSET_SHADOW
    }
    private var insetBlur: BlurMaskFilter? = null
    private var insetBlurRadius = -1f
    private val clipPath = Path()
    private val insetPath = Path()
    private val bounds = RectF()
    private val cursorRect = RectF()

    fun draw(
        canvas: Canvas, w: Float, h: Float, fraction: Float?,
        trackStart: Double = 0.0, exactWidth: Double = Double.NaN, thickness: Float = h,
        drawInset: Boolean = true, mirrored: Boolean = false,
    ) {
        val corners = ctx.featureCorners().let { if (mirrored) it.flipped() else it }
        val cursorCorners = corners.atMost(4f)
        bounds.set(0f, 0f, w, h)
        corners.path(bounds, ctx.dp, clipPath)
        canvas.save()
        canvas.clipPath(clipPath)
        // `--control-slider-inset-shadow`: the shadow the slider's outside casts into it, 1 px down, blurred 3 px.
        // Drawn with BlurMaskFilter at 8% black (rather than an opaque black shape + setShadowLayer) so hardware
        // Skia never bleeds a 50% black fringe along y = 0 inside the clipPath.
        val shadows = Platform.hasHardwareShapeShadows || !canvas.isHardwareAccelerated
        if (drawInset && shadows) {
            val pad = 8f * ctx.dp
            insetPath.reset()
            insetPath.fillType = Path.FillType.EVEN_ODD
            insetPath.addRect(-pad, -pad, w + pad, h + pad, Path.Direction.CW)
            corners.add(insetPath, bounds, ctx.dp)
            val blur = 1.73f * ctx.dp
            if (blur != insetBlurRadius) {
                insetBlurRadius = blur
                insetBlur = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
            }
            insetPaint.maskFilter = insetBlur
            canvas.save()
            canvas.translate(0f, 1f * ctx.dp)
            canvas.drawPath(insetPath, insetPaint)
            canvas.restore()
        }
        if (fraction != null) {
            // `.slider-track-cursor`: --cursor-size = thickness / 4, left = value · (100% − cursor).
            val cs = thickness / 4f
            // The tile snaps the white cursor and its centered bar separately from the same CSS box.
            val snap = !exactWidth.isNaN()
            val value = fraction.coerceIn(0f, 1f)
            val left = if (snap) trackStart + value * (exactWidth - cs) else (value * (w - cs)).toDouble()
            fun edge(x: Double) = if (snap) ExactOrigin.roundHalfUp(x).toFloat() else x.toFloat()
            cursorRect.set(edge(left), 0f, edge(left + cs), h)
            // `border-radius: min(var(--handle-size), var(--control-slider-border-radius))`.
            cursorBand.draw(canvas, cursorRect, cursorCorners.even?.times(ctx.dp) ?: cursorCorners.radii(cursorRect.width(), h, ctx.dp)[0])
            // `:after`: 4 px wide, half the height, centered, in --secondary-text-color.
            val hs = 4f * ctx.dp
            barPaint.color = ctx.theme.secondaryTextColor
            val cx = if (snap) left + cs / 2 else cursorRect.centerX().toDouble()
            canvas.drawRoundRect(edge(cx - hs / 2), h / 4f, edge(cx + hs / 2), h * 3f / 4f, hs, hs, barPaint)
        }
        canvas.restore()
    }

    companion object {
        /** `rgba(0, 0, 0, 0.08)`. */
        private const val INSET_SHADOW = 0x14000000
    }
}
