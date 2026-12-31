/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.ui.BoxShadow
import dev.glassworks.engine.vitro.ui.BoxShadows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.roundToInt

/** `_hideTooltip(500)`: how long a More Info slider's value stays after a key comes up. */
internal const val BUBBLE_AFTER_KEY_MS = 500L

/**
 * `ha-control-slider`'s tooltip (`tooltip-mode="interaction"`): above a tile slider during a drag, or to the left
 * of a vertical More Info slider (#3655), 4 px off the track, level with the value.
 *
 * It's drawn over the whole sheet ([MoreInfoSheet], or the window without one), so neither the slider nor what holds it
 * cuts it. Where the text is wider than the room left of the slider, it moves in from the screen's edge, over the slider.
 */
internal class SliderBubble(ctx: VitroCardContext, slider: View, private val horizontal: Boolean = false) :
    SliderTip(ctx, slider, if (horizontal) PageSize.M else PageSize.XL, FADE_MS) {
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
    private val shadow = BoxShadows(listOf(BoxShadow(0f, 2f, 5f, 0f, 0x33000000)), dp, RADIUS * dp, keep = true)
    private val shadowRadii = FloatArray(8) { RADIUS * dp }
    private val fm = android.graphics.Paint.FontMetrics().also { text.getFontMetrics(it) }
    private var measuredLabel = ""
    private var measuredW = 0f

    init {
        fill.color = ctx.theme.color("clear-background-color")
    }

    /** Shows [value] level with [at] (`--value`: from the bottom vertically, from the left horizontally). */
    fun show(value: String, at: Float, track: Track) {
        level = at
        this.track = track
        reveal(value)
    }

    override fun place(host: ViewGroup, x: Int, y: Int): Float {
        // `--handle-spacing`: two margins of an eighth of the slider's thickness, and the 4 px handle.
        val length = if (horizontal) slider.width else slider.height
        val spacing = (if (horizontal) slider.height else slider.width) / 4f + 4f * dp
        val range = length - if (track.room) spacing else 0f
        // `:dir(rtl)` swaps what `.start` and `.end` take off; the cursor's is the same both ways.
        val side = if (track != Track.CURSOR && pageRtl(slider)) -track.offset else track.offset
        val offset = (level * range + side * spacing).coerceIn(0f, length.toFloat())
        // `padding: 0.2em 0.4em` round a `line-height: normal` line.
        val h = fm.descent - fm.ascent + 0.4f * text.textSize
        if (label != measuredLabel) {
            measuredLabel = label
            measuredW = text.measureText(label)
        }
        val w = measuredW + 0.8f * text.textSize
        val edge = EDGE * dp
        val left = if (horizontal) {
            (x + offset - w / 2f).coerceIn(edge, maxOf(edge, host.width - edge - w))
        } else maxOf(x - 4f * dp, minOf(edge + w, host.width - edge)) - w
        val top = if (horizontal) maxOf(edge, y - 4f * dp - h) else y + slider.height - offset - h / 2f
        at.set(0f, 0f, w, h)
        at.offsetTo(left.roundToInt().toFloat(), top.roundToInt().toFloat())
        return SHADOW * dp
    }

    override fun draw(canvas: Canvas) {
        if (shapeShadows(canvas)) shadow.draw(canvas, at, shadowRadii, alpha = shown, filter = true)
        val alpha = (shown * 255).roundToInt()
        fill.alpha = alpha
        canvas.drawRoundRect(at, RADIUS * dp, RADIUS * dp, fill)
        text.alpha = alpha
        canvas.drawText(label, at.left + 0.4f * text.textSize, at.top + 0.2f * text.textSize - fm.ascent, text)
    }

    private companion object {
        /** `--ha-border-radius-lg`, CSS px. */
        const val RADIUS = 12f

        /** What stays free at the screen's edge, for the shadow, and how far the shadow reaches. */
        const val EDGE = 4f
        const val SHADOW = 12f
        const val FADE_MS = 180L
    }
}
