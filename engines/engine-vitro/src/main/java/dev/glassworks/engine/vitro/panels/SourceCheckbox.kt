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
 * runs from (32,320) through (160,448) to (416,96) in the 448 by 512 check. GeckoView places its left edge at the start
 * of the 16 by 16 SVG, leaving two units on the right. */
internal class SourceCheckbox(ctx: VitroCardContext, checked: Boolean, mixed: Boolean) : View(ctx.context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2f
        color = ThemeResolver.parseColor(ctx.theme.vars["ha-checkbox-checked-icon-color"])
            ?: ThemeResolver.parseColor(ctx.theme.vars["wa-color-brand-on-loud"]) ?: Color.WHITE
    }
    private val mark = Path()
    private val scale = 14f * ctx.dp * ctx.theme.fontScale * 0.9f / 16f

    init {
        val theme = ctx.theme
        val vars = theme.vars
        background = GradientDrawable().apply {
            cornerRadius = 4f * ctx.dp
            if (checked || mixed) {
                setColor(ThemeResolver.parseColor(vars["ha-checkbox-checked-background-color"])
                    ?: ThemeResolver.parseColor(vars["ha-color-fill-primary-loud-resting"]) ?: theme.primaryColor)
            } else {
                val border = ThemeResolver.parseColor(vars["ha-checkbox-border-color"])
                    ?: ThemeResolver.parseColor(vars["ha-color-border-neutral-normal"])
                    ?: if (theme.dark) 0xFF7A7A7A.toInt() else 0xFF989898.toInt()
                setStroke(ctx.px(2f), border)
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
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(scale, scale)
        canvas.drawPath(mark, ink)
        canvas.restore()
    }
}
