/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.platform.Platform
import dev.glassworks.ui.Inter
import kotlin.math.roundToInt

/** `_hideTooltip(500)`: how long a More Info slider's value stays after a key comes up. */
internal const val BUBBLE_AFTER_KEY_MS = 500L

/**
 * `ha-control-slider`'s tooltip (`tooltip-mode="interaction"`) on a More Info slider (#3655): the value beside the
 * slider while a finger drags it, or a key moves it and for half a second after. It stands to the slider's left, in a
 * right-to-left page too (`tooltipPosition ?? "left"` for a vertical one), 4 px off it, level with the value.
 *
 * It's drawn over the whole sheet ([MoreInfoSheet], or the window without one), so neither the slider nor what holds it
 * cuts it. Where the text is wider than the room left of the slider, it moves in from the screen's edge, over the slider.
 */
internal class SliderBubble(private val ctx: VitroCardContext, private val slider: View) {
    /**
     * Where `.tooltip` puts `--value` on the slider: a bar that fills from its start or its end, with or without a
     * handle, or a cursor.
     */
    enum class Track(val room: Boolean, val offset: Float) {
        START(false, -0.5f),
        START_HANDLE(true, -0.5f),
        END_HANDLE(true, 0.5f),
        CURSOR(true, 0.5f),
    }

    private val dp = ctx.dp
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ctx.theme.primaryTextColor
        textSize = SIZE * dp * ctx.theme.fontScale
        typeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, SIZE)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.theme.color("clear-background-color") }
    private val drawable = Bubble()
    private var host: ViewGroup? = null
    private var label = ""
    private var shown = 0f
    private var animator: ValueAnimator? = null
    private val fadeOut = Runnable { fade(0f) }

    /** What it says while it's up, else null. */
    var showing: String? = null
        private set

    /** Whether any of it is drawn, fading out included. */
    val visible: Boolean get() = shown > 0f

    /** Its box in [host]'s px, for the last [show]. */
    val box: RectF get() = RectF(drawable.box)

    /** Shows [value] level with [at] (`--value`: 0 at the bottom, 1 at the top). */
    fun show(value: String, at: Float, track: Track) {
        slider.removeCallbacks(fadeOut)
        val host = host ?: attach() ?: return
        label = value
        place(host, at, track)
        drawable.invalidateSelf()
        if (showing == null) fade(1f)
        showing = value
    }

    /** `_hideTooltip`: at once, or after [delayMs]. One already on its way out goes at once, or as it was going to. */
    fun hide(delayMs: Long = 0) {
        if (showing == null && (delayMs > 0 || !visible)) return
        slider.removeCallbacks(fadeOut)
        showing = null
        if (delayMs > 0) slider.postDelayed(fadeOut, delayMs) else fade(0f)
    }

    /** The slider left the screen: the bubble goes with it. */
    fun remove() {
        slider.removeCallbacks(fadeOut)
        animator?.cancel()
        animator = null
        showing = null
        shown = 0f
        host?.overlay?.remove(drawable)
        host = null
    }

    private fun attach(): ViewGroup? {
        var v: View = slider
        while (v !is MoreInfoSheet) v = v.parent as? View ?: break
        return (v as? ViewGroup)?.also {
            host = it
            it.overlay.add(drawable)
        }
    }

    private fun fade(to: Float) {
        animator?.cancel()
        val from = shown
        animator = HaMotion.run(slider, FADE_MS) { t ->
            shown = HaMotion.lerp(from, to, t)
            drawable.invalidateSelf()
            if (t >= 1f && to == 0f) {
                host?.overlay?.remove(drawable)
                host = null
            }
        }
    }

    private fun place(host: ViewGroup, at: Float, track: Track) {
        val a = IntArray(2).also(slider::getLocationInWindow)
        val b = IntArray(2).also(host::getLocationInWindow)
        // `--handle-spacing`: two margins of an eighth of the slider's thickness, and the 4 px handle.
        val spacing = slider.width / 4f + 4f * dp
        val range = slider.height - if (track.room) spacing else 0f
        // `:dir(rtl)` swaps what `.start` and `.end` take off; the cursor's is the same both ways.
        val side = if (track != Track.CURSOR && pageRtl(slider)) -track.offset else track.offset
        val up = (at * range + side * spacing).coerceIn(0f, slider.height.toFloat())
        val fm = text.fontMetrics
        // `padding: 0.2em 0.4em` round a `line-height: normal` line.
        val h = fm.descent - fm.ascent + 0.4f * text.textSize
        val w = text.measureText(label) + 0.8f * text.textSize
        val edge = EDGE * dp
        val right = maxOf(a[0] - b[0] - 4f * dp, minOf(edge + w, host.width - edge))
        val middle = a[1] - b[1] + slider.height - up
        val left = (right - w).roundToInt().toFloat()
        val top = (middle - h / 2f).roundToInt().toFloat()
        drawable.box.set(left, top, left + w, top + h)
        drawable.setBounds(0, 0, host.width, host.height)
    }

    private inner class Bubble : Drawable() {
        val box = RectF()

        override fun draw(canvas: Canvas) {
            if (shown <= 0f) return
            val alpha = (shown * 255).roundToInt()
            fill.alpha = alpha
            // `0 2px 5px rgba(0, 0, 0, 0.2)`: a blur is twice the deviation, Android's radius a deviation of 0.57735 r + 0.5.
            if (Platform.hasHardwareShapeShadows || !canvas.isHardwareAccelerated) {
                fill.setShadowLayer(((2.5f * dp - 0.5f) / 0.57735f).coerceAtLeast(0.1f), 0f, 2f * dp, Color.argb((0.2f * alpha).roundToInt(), 0, 0, 0))
            }
            canvas.drawRoundRect(box, RADIUS * dp, RADIUS * dp, fill)
            text.alpha = alpha
            canvas.drawText(label, box.left + 0.4f * text.textSize, box.top + 0.2f * text.textSize - text.fontMetrics.ascent, text)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private companion object {
        /** `--ha-font-size-xl` and `--ha-border-radius-lg`, CSS px. */
        const val SIZE = 20f
        const val RADIUS = 12f

        /** What stays free at the screen's edge, for the shadow. */
        const val EDGE = 4f
        const val FADE_MS = 180L
    }
}
