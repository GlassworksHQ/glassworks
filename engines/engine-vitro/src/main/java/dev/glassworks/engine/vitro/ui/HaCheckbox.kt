/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.view.View
import dev.glassworks.engine.vitro.theme.ThemeResolver

/** ha-list-item-option delegates the checkbox semantics and touches to the row. Its ha-checkbox
 * draws a 20 px control with a 2 px outline, and scales Web Awesome's 1em (14 px) icon by 0.9.
 * In the icon's 16-unit square the mixed stroke spans 4/7 of the width. The tick's centerline
 * runs from (32,320) through (160,448) to (416,96) in the 448 by 512 check. */
internal class HaCheckbox(ctx: VitroCardContext, checked: Boolean, mixed: Boolean) : View(ctx.context) {
    private val vars = ctx.theme.vars
    private fun color(key: String): Int? = vars[key]?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, vars, 0)) }

    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2f
        color = color("ha-checkbox-checked-icon-color")
            ?: color("wa-color-brand-on-loud") ?: Color.WHITE
    }
    /** Unrounded top minus the view's integer top, for rows laid out at fractional positions. */
    var topRemainder: Float = 0f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val mark = Path()
    private val em = 14f * ctx.dp * ctx.theme.fontScale
    private val tick = checked && !mixed
    private val borderWidth = ctx.px(2f)

    init {
        val theme = ctx.theme
        background = GradientDrawable().apply {
            cornerRadius = 4f * ctx.dp
            if (checked || mixed) {
                setColor(color("ha-checkbox-checked-background-color")
                    ?: color("ha-color-fill-primary-loud-resting") ?: theme.primaryColor)
            } else {
                val border = color("ha-checkbox-border-color")
                    ?: color("ha-color-border-neutral-normal")
                    ?: color(if (theme.dark) "ha-color-neutral-50" else "ha-color-neutral-60")
                    ?: if (theme.dark) 0xFF7A7A7A.toInt() else 0xFF989898.toInt()
                setStroke(borderWidth, border)
            }
        }
        if (mixed) {
            mark.moveTo(-32f / 7, 0f)
            mark.lineTo(32f / 7, 0f)
        } else if (checked) {
            mark.moveTo(-7f, 2f)
            mark.lineTo(-3f, 6f)
            mark.lineTo(5f, -5f)
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (mark.isEmpty) return
        // The control is 20 CSS px even at 200% text size. Fit the entire SVG inside the border.
        val inside = minOf(width, height) - 2 * borderWidth
        if (inside <= 0) return
        val scale = minOf(em * 0.9f, inside.toFloat()) / 16f
        canvas.save()
        // Snap a half-pixel origin (e.g. 21 px inside 30 px), centering the 448-wide tick
        // within its 512-high box. Rounding em first would also move nearby fractional sizes.
        val snap = tick && em * 0.9f <= inside && (height - em) % 2f == 1f
        val center = if (snap) 0.5f else 0f
        val inset = if (snap) scale else 0f
        // If the box rounded down the screen, the icon's half-pixel origin was
        // just short of the tie. Snap it up the screen instead (594.82 + 4.5 → 599).
        val vertical = if (snap && topRemainder < 0f) -0.5f else center
        canvas.translate(width / 2f + center + inset, height / 2f + vertical)
        canvas.scale(scale, scale)
        canvas.drawPath(mark, ink)
        canvas.restore()
    }
}
