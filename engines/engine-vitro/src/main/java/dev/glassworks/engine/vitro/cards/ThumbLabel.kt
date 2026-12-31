/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.roundToInt

/**
 * `ha-slider`'s label (`withTooltip`): Web Awesome's tooltip over the thumb while a finger drags the slider, or while it
 * has a keyboard's focus. Measured on HA's page in 2026.10, 2026.11 and 2026.12, where it's the same (#3881): centered
 * 8 px over the thumb, moved in where the page ends, and 8 px under the thumb where there's no room over it.
 */
internal class ThumbLabel(ctx: VitroCardContext, slider: View) : SliderTip(ctx, slider, PageSize.S, SHOW_MS) {
    private var value = Double.NaN
    private var said = ""
    private var saidIn = ""
    private var width = 0f
    private var thumb = 0f
    private var over = true

    init {
        ctx.cssVarColor("ha-tooltip-text-color")?.let { text.color = it }
        fill.color = ctx.cssVarColor("ha-tooltip-background-color") ?: ctx.theme.color("secondary-background-color")
    }

    private val textAlpha = text.color ushr 24
    private val fillAlpha = fill.color ushr 24
    private val fm = android.graphics.Paint.FontMetrics().also { text.getFontMetrics(it) }

    override fun drawVersion(): Int = if (over) 1 else 0

    /** Shows [value] at the thumb, whose middle is [x] px from the slider's left. */
    fun show(value: Double, x: Float) {
        val language = HaLocale.current.language
        if (value != this.value || language != saidIn) {
            this.value = value
            saidIn = language
            // `localize.number`: as the page's language writes it, whatever the user's number format, and without a unit.
            said = HaFormat.formatNumber(value, HaLocale.current.copy(numberFormat = "language"))
            width = text.measureText(said)
        }
        thumb = x
        reveal(said)
    }

    override fun place(host: ViewGroup, x: Int, y: Int): Float {
        // `padding: 0.25em 0.5em` round a line of 1.2.
        val em = text.textSize
        val w = width + em
        val h = 1.7f * em
        val left = (x + thumb - w / 2f).coerceIn(0f, (host.width - w).coerceAtLeast(0f)).roundToInt().toFloat()
        val away = (THUMB / 2f + DISTANCE) * dp
        val middle = y + slider.height / 2f
        over = middle - away - h >= 0f
        val top = (if (over) middle - away - h else middle + away).roundToInt().toFloat()
        at.set(left, top, left + w, top + h)
        return 0f
    }

    override fun draw(canvas: Canvas) {
        // `show-with-scale`: from 80 %, out of the side the thumb is on.
        val scale = 0.8f + 0.2f * shown
        val saved = canvas.save()
        canvas.scale(scale, scale, at.centerX(), if (over) at.bottom else at.top)
        fill.alpha = (fillAlpha * shown).roundToInt()
        canvas.drawRoundRect(at, RADIUS * dp, RADIUS * dp, fill)
        text.alpha = (textAlpha * shown).roundToInt()
        canvas.drawText(said, at.left + 0.5f * text.textSize, at.centerY() - (fm.ascent + fm.descent) / 2f, text)
        canvas.restoreToCount(saved)
    }

    private companion object {
        /** `--ha-border-radius-sm`, the thumb of `size="s"`, and `tooltipDistance`, CSS px. */
        const val RADIUS = 4f
        const val THUMB = 16f
        const val DISTANCE = 8f

        /** `--wa-transition-fast`. */
        const val SHOW_MS = 75L
    }
}
