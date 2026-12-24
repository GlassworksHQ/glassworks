/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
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
internal class SliderBubble(ctx: VitroCardContext, slider: View) : SliderTip(ctx, slider, SIZE, FADE_MS) {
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

    private var level = 0f
    private var track = Track.START

    init {
        fill.color = ctx.theme.color("clear-background-color")
    }

    /** Shows [value] level with [at] (`--value`: 0 at the bottom, 1 at the top). */
    fun show(value: String, at: Float, track: Track) {
        level = at
        this.track = track
        reveal(value)
    }

    override fun place(host: ViewGroup, x: Int, y: Int): Float {
        // `--handle-spacing`: two margins of an eighth of the slider's thickness, and the 4 px handle.
        val spacing = slider.width / 4f + 4f * dp
        val range = slider.height - if (track.room) spacing else 0f
        // `:dir(rtl)` swaps what `.start` and `.end` take off; the cursor's is the same both ways.
        val side = if (track != Track.CURSOR && pageRtl(slider)) -track.offset else track.offset
        val up = (level * range + side * spacing).coerceIn(0f, slider.height.toFloat())
        val fm = text.fontMetrics
        // `padding: 0.2em 0.4em` round a `line-height: normal` line.
        val h = fm.descent - fm.ascent + 0.4f * text.textSize
        val w = text.measureText(label) + 0.8f * text.textSize
        val edge = EDGE * dp
        val right = maxOf(x - 4f * dp, minOf(edge + w, host.width - edge))
        val middle = y + slider.height - up
        val left = (right - w).roundToInt().toFloat()
        val top = (middle - h / 2f).roundToInt().toFloat()
        at.set(left, top, left + w, top + h)
        return SHADOW * dp
    }

    override fun draw(canvas: Canvas) {
        val alpha = (shown * 255).roundToInt()
        fill.alpha = alpha
        // `0 2px 5px rgba(0, 0, 0, 0.2)`: a blur is twice the deviation, Android's radius a deviation of 0.57735 r + 0.5.
        if (shapeShadows(canvas)) {
            fill.setShadowLayer(((2.5f * dp - 0.5f) / 0.57735f).coerceAtLeast(0.1f), 0f, 2f * dp, Color.argb((0.2f * alpha).roundToInt(), 0, 0, 0))
        }
        canvas.drawRoundRect(at, RADIUS * dp, RADIUS * dp, fill)
        text.alpha = alpha
        canvas.drawText(label, at.left + 0.4f * text.textSize, at.top + 0.2f * text.textSize - text.fontMetrics.ascent, text)
    }

    private companion object {
        /** `--ha-font-size-xl` and `--ha-border-radius-lg`, CSS px. */
        const val SIZE = 20f
        const val RADIUS = 12f

        /** What stays free at the screen's edge, for the shadow, and how far the shadow reaches. */
        const val EDGE = 4f
        const val SHADOW = 12f
        const val FADE_MS = 180L
    }
}
