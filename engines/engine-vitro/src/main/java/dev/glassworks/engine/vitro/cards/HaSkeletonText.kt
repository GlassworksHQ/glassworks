/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import kotlin.math.tan

/**
 * HA's `ha-skeleton-text` (src/components/skeleton/ha-skeleton-text.ts and ha-skeleton.ts, frontend 20261125.1), as
 * `ha-tile-info` draws it in place of a secondary line still loading (`secondaryLoading`): a box the line's height,
 * with a bar 0.75em tall in its middle ([barHeight]), 140 px wide (`--ha-skeleton-text-width`, [maxWidth]) and never
 * wider than the line, from the side text starts on, with `--ha-border-radius-sm` corners, in
 * `--ha-color-fill-neutral-normal-resting`.
 *
 * Its sheen (`effect="sheen"`) is a [waveWidth] (400 px) band of `--ha-color-fill-neutral-normal-hover` fading in and
 * out (`linear-gradient(90deg, transparent, sheen, transparent)`), skewed 20° from its top edge, crossing from just
 * before the bar (`translateX(-100%)`) to the end of the track (the bar's width and its height's lean,
 * `--ha-skeleton-track-width`) every 3 s at an even pace, mirrored right to left. HA runs one wave across all the
 * skeletons on its page; a skeleton alone, as the energy summary's is, has the track to itself, as here. No sheen while
 * animations are off (`prefers-reduced-motion: reduce`).
 */
internal class HaSkeletonTextDrawable(
    fill: Int,
    sheen: Int,
    private val radius: Float,
    private val maxWidth: Float,
    private val barHeight: Float,
    private val waveWidth: Float,
    private val rtl: () -> Boolean,
    /** Whether animations run ([AnimatorScale.animating]): read as a loop of frames starts, never for each frame. */
    private val animating: () -> Boolean,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill }
    private val clear = Color.argb(0, Color.red(sheen), Color.green(sheen), Color.blue(sheen))

    /**
     * The wave, made once and never moved itself: each frame moves the canvas under it ([waveMatrix]). On API 29 a
     * shader whose local matrix changes rebuilds its native shader each time.
     */
    private val wave = LinearGradient(0f, 0f, waveWidth, 0f, intArrayOf(clear, sheen, clear), null, Shader.TileMode.CLAMP)
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = wave }
    private val waveMatrix = Matrix()
    private val rect = RectF()
    private val clip = Path()
    private val started = SystemClock.uptimeMillis()
    private val tick = Runnable { invalidateSelf() }

    /** [animating] as this loop of frames started; null until a draw starts one. */
    private var looping: Boolean? = null

    /** The wave's shader (tests read it). */
    internal val shader: Shader get() = wave

    /** The bar as last drawn. */
    val bar: RectF get() = RectF(rect)

    /**
     * The wave's left edge from the bar's start [elapsedMs] into the sweeps: `-100%` of its width at the start of each,
     * the end of the track ([rect]'s width and its height times tan 20°) at its end.
     */
    fun waveOffset(elapsedMs: Long): Float {
        val track = rect.width() + rect.height() * SLANT
        val t = (elapsedMs % SWEEP_MS) / SWEEP_MS.toFloat()
        return -waveWidth + (track + waveWidth) * t
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val width = minOf(maxWidth, b.width().toFloat())
        val top = b.exactCenterY() - barHeight / 2
        val mirrored = rtl()
        val left = if (mirrored) b.right - width else b.left.toFloat()
        rect.set(left, top, left + width, top + barHeight)
        canvas.drawRoundRect(rect, radius, radius, paint)
        val running = looping ?: animating().also { looping = it }
        if (!running) return
        clip.reset()
        clip.addRoundRect(rect, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        // `:dir(rtl) .indicator { transform: scaleX(-1) }`: the wave enters from the right.
        if (mirrored) canvas.scale(-1f, 1f, rect.centerX(), rect.centerY())
        // `transform-origin: top left; transform: translateX(…) skewX(-20deg)` on HA's 400 px box.
        waveMatrix.reset()
        waveMatrix.setTranslate(rect.left + waveOffset(SystemClock.uptimeMillis() - started), rect.top)
        waveMatrix.preSkew(-SLANT, 0f)
        canvas.concat(waveMatrix)
        canvas.drawRect(0f, 0f, waveWidth, rect.height(), wavePaint)
        canvas.restore()
        scheduleSelf(tick, SystemClock.uptimeMillis() + FRAME_MS)
    }

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        if (!visible) {
            unscheduleSelf(tick)
            looping = null
        }
        return super.setVisible(visible, restart)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        wavePaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        wavePaint.colorFilter = colorFilter
    }

    @Deprecated("Drawable API")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        /** `--ha-skeleton-duration`. */
        const val SWEEP_MS = 3_000L
        const val FRAME_MS = 16L

        /** `WAVE_SLANT`: tan 20°, how far the wave leans. */
        val SLANT = tan(Math.toRadians(20.0)).toFloat()
    }
}
