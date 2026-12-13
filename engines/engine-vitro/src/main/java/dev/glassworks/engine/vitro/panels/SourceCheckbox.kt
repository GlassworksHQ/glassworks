/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.view.View
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext

/** ha-list-item-option delegates the checkbox semantics and touches to the row. Its ha-checkbox
 * draws a 20 px control with a 2 px outline, and scales Web Awesome's 1em (14 px) icon by 0.9.
 * In the icon's 16-unit square the mixed stroke spans 4/7 of the width. The tick's centerline
 * runs from (32,320) through (160,448) to (416,96) in the 448 by 512 check. */
internal class SourceCheckbox(ctx: VitroCardContext, checked: Boolean, mixed: Boolean) : View(ctx.context) {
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
        // At 1.5x the centered 1em SVG starts at a half pixel. GeckoView snaps the origin
        // up and centers the 448-wide tick within its 512-high box. Keep the measured 1x
        // placement and the centered square dash when the icon fits on whole pixels.
        val icon = Math.round(em)
        val snap = tick && em * 0.9f <= inside && (height - icon) % 2 != 0
        val center = if (snap) 0.5f else 0f
        val inset = if (snap) scale else 0f
        canvas.translate(width / 2f + center + inset, height / 2f + center)
        canvas.scale(scale, scale)
        canvas.drawPath(mark, ink)
        canvas.restore()
    }
}
