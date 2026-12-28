/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import kotlin.math.max

/**
 * The glass pill of something that runs for a while: a voice timer and a live activity's badge (#3551) are both drawn
 * with it, so they look the same beside each other. Theme-tinted glass, a soft wash from the edge it is docked at, a
 * diagonal `a → b` rim, and a slim progress bar along the bottom. What is written on it is the caller's. Main thread.
 */
class GlassPill(private val dp: Float) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val box = RectF()
    private val bar = RectF()
    private val radius = RADIUS_DP * dp

    /** The glass, dense enough to stay crisp over bright dashboard tiles, with the light [wash] on it (null: none). */
    fun glass(c: Canvas, w: Float, h: Float, l: OverlayLook, fromTop: Boolean, wash: Int? = l.a, washAlpha: Float = if (l.light) 0.12f else 0.15f) {
        box.set(0.5f * dp, 0.5f * dp, w - 0.5f * dp, h - 0.5f * dp)
        fill.shader = null
        fill.color = l.glass
        fill.alpha = if (l.light) 246 else 242
        c.drawRoundRect(box, radius, radius, fill)
        fill.alpha = 255
        if (wash == null) return
        fill.shader = RadialGradient(
            w / 2f, if (fromTop) 0f else h, max(w * 0.65f, h * 1.4f),
            intArrayOf(OverlayLook.withAlpha(wash, washAlpha), OverlayLook.withAlpha(wash, 0f)),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRoundRect(box, radius, radius, fill)
        fill.shader = null
    }

    /** The rim, after [glass]: `a → b` from corner to corner, or [colors] from corner to corner. */
    fun rim(c: Canvas, w: Float, h: Float, l: OverlayLook, widthDp: Float = 1f, colors: IntArray = resting(l)) {
        stroke.strokeWidth = widthDp * dp
        stroke.color = Color.BLACK // the shader draws at the paint's alpha
        stroke.shader = LinearGradient(0f, 0f, w, h, colors, null, Shader.TileMode.CLAMP)
        c.drawRoundRect(box, radius, radius, stroke)
        stroke.shader = null
    }

    private fun resting(l: OverlayLook) = intArrayOf(
        OverlayLook.withAlpha(l.glowA, if (l.light) 0.44f else 0.42f),
        l.edge,
        OverlayLook.withAlpha(l.glowB, if (l.light) 0.40f else 0.36f),
    )

    private val barMatrix = Matrix()
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var barLook: OverlayLook? = null

    enum class Fill { CENTER, LEFT }

    /** A timer runs down toward the center. A live activity fills from the left, like its open card. */
    fun bar(
        c: Canvas, w: Float, h: Float, look: OverlayLook, fraction: Float, from: Fill,
        hot: Boolean = false, paused: Boolean = false,
    ) {
        val inset = (if (hot) 16f else 14f) * dp
        val barH = 2.5f * dp
        val top = h - (if (hot) 7f else 5.5f) * dp - barH
        val trackW = (w - 2f * inset).coerceAtLeast(1f)
        bar.set(inset, top, inset + trackW, top + barH)
        fill.color = look.track
        c.drawRoundRect(bar, barH / 2, barH / 2, fill)
        if (fraction <= 0f) return
        val fillW = max(trackW * fraction, barH)
        val left = if (from == Fill.CENTER) inset + (trackW - fillW) / 2f else inset
        bar.set(left, top, left + fillW, top + barH)
        if (look !== barLook) {
            barLook = look
            val (a, b) = OverlayStage.lineColors(look.palette, look.glass)
            barPaint.shader = LinearGradient(0f, 0f, 1f, 0f, a, b, Shader.TileMode.CLAMP)
        }
        barMatrix.setScale(fillW.coerceAtLeast(1f), 1f)
        barMatrix.postTranslate(left, top)
        barPaint.shader.setLocalMatrix(barMatrix)
        barPaint.alpha = if (paused) 64 else 255
        c.drawRoundRect(bar, barH / 2, barH / 2, barPaint)
    }

    companion object {
        /** Opaque glass and a single physical pixel of ink, without the timer's wash or progress rim. */
        fun quiet(look: OverlayLook, radius: Float) = GradientDrawable().apply {
            cornerRadius = radius
            setColor(look.glass)
            setStroke(1, OverlayLook.withAlpha(look.glassInk, .22f))
        }

        fun compact(width: Int, height: Int, dp: Float): Boolean {
            val minSide = minOf(width, height)
            return minSide > 0 && (minSide <= (340f * dp).toInt() || (width <= 520 && height <= 520))
        }

        const val TOP_DP = 18f
        const val COMPACT_TOP_DP = 12f
        const val COMPACT_HEIGHT_DP = 42f
        const val COMPACT_RADIUS_DP = 14f
        const val COMPACT_NAME_SP = 10f
        const val COMPACT_NAME_SPACING = 0.13f
        const val COMPACT_NAME_MAX_DP = 96f
        const val COMPACT_GAP_DP = 8f
        const val COMPACT_PAD_H_DP = 12f
        const val COMPACT_BETWEEN_DP = 6f
        const val COMPACT_VALUE_SP = 18f
        const val COMPACT_VALUE_LONG_SP = 15f
        const val RADIUS_DP = 16f
        const val HEIGHT_DP = 52f
        const val PAD_H_DP = 14f
        /** Between the name and the value. */
        const val GAP_DP = 12f
        /** Between two pills in a row. */
        const val BETWEEN_DP = 10f
        /** What the bar takes off the height the words are centred in. */
        const val BAR_RESERVE_DP = 7f
        /** The name: small, spaced capitals. */
        const val NAME_SP = 10.5f
        const val NAME_SPACING = 0.14f
        const val NAME_MAX_DP = 136f
        /** The value: large light digits, smaller when there are many. */
        const val VALUE_SP = 21f
        const val VALUE_LONG_SP = 18f
        const val VALUE_LONG = 5
    }
}
