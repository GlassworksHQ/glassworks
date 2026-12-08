/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock

/**
 * HA's `ha-skeleton-text` (src/components/skeleton/ha-skeleton-text.ts, frontend 20261125.1), as `ha-tile-info` draws
 * it in place of a secondary line still loading (`secondaryLoading`): a box the line's height, with a bar 0.75em tall
 * in its middle, 140 px wide (`--ha-skeleton-text-width`) and never wider than the line, from the side text starts on,
 * with `--ha-border-radius-sm` corners in `--ha-color-fill-neutral-normal-resting`. A sheen of
 * `--ha-color-fill-neutral-normal-hover` sweeps across it every 3 s (`--ha-skeleton-duration`). HA runs one slanted
 * wave across all the skeletons on its page; Vitro sweeps each on its own. No sweep while animations are off.
 */
internal class HaSkeletonTextDrawable(
    private val fill: Int,
    private val sheen: Int,
    private val radius: Float,
    private val maxWidth: Float,
    private val barHeight: Float,
    private val rtl: () -> Boolean,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val clip = Path()
    private val started = SystemClock.uptimeMillis()
    private val tick = Runnable { invalidateSelf() }

    /** The bar as last drawn (tests read it). */
    val bar: RectF get() = RectF(rect)

    override fun draw(canvas: Canvas) {
        val b = bounds
        val width = minOf(maxWidth, b.width().toFloat())
        val top = b.exactCenterY() - barHeight / 2
        val left = if (rtl()) b.right - width else b.left.toFloat()
        rect.set(left, top, left + width, top + barHeight)
        canvas.drawRoundRect(rect, radius, radius, paint)
        if (!animating()) return
        val t = ((SystemClock.uptimeMillis() - started) % SWEEP_MS) / SWEEP_MS.toFloat()
        val band = width / 2
        val along = -band + (width + band) * t
        val x = if (rtl()) rect.right - along - band else rect.left + along
        val clear = Color.argb(0, Color.red(sheen), Color.green(sheen), Color.blue(sheen))
        sheenPaint.shader = LinearGradient(x, 0f, x + band, 0f, intArrayOf(clear, sheen, clear), null, Shader.TileMode.CLAMP)
        clip.reset()
        clip.addRoundRect(rect, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawRect(rect, sheenPaint)
        canvas.restore()
        scheduleSelf(tick, SystemClock.uptimeMillis() + FRAME_MS)
    }

    private fun animating(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled()

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        if (!visible) unscheduleSelf(tick)
        return super.setVisible(visible, restart)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        sheenPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        sheenPaint.colorFilter = colorFilter
    }

    @Deprecated("Drawable API")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        const val SWEEP_MS = 3_000L
        const val FRAME_MS = 16L
    }
}
