/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import dev.glassworks.engine.vitro.ui.HaWeatherSvg
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.styleVars

/**
 * HA's weather picture for a condition ([HaWeatherSvg], from the frontend's `getWeatherStateSVG`), or for a condition
 * HA has no picture for ("exceptional"), its MDI glyph in [fallbackColor], as HA's `getWeatherStateIcon` does.
 */
class WeatherIconView(context: Context) : View(context) {
    private var condition = ""
    private var night = false
    internal val currentCondition: String get() = condition
    internal val isNight: Boolean get() = night

    /** Theme variables (no `--`), for HA's `--weather-icon-*-color` overrides. */
    var themeVars: Map<String, String> = emptyMap()
    var fallbackColor: Int = 0xFFE1E1E1.toInt()
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyphPath = Path()
    private val glyphMatrix = Matrix()

    /** Weather SVGs use the card's --weather-icon-*-color variables. A fallback glyph inherits its text color. */
    internal fun followColors(ctx: VitroCardContext) {
        themeVars = ctx.scope.colors?.current() ?: ctx.styleVars()
        fallbackColor = ctx.cardInk
        ctx.onColors(this) {
            themeVars = ctx.scope.colors?.current() ?: ctx.styleVars()
            fallbackColor = ctx.cardInk
            invalidate()
        }
    }

    fun setCondition(value: String, nightTime: Boolean = false) {
        if (value == condition && nightTime == night) return
        condition = value
        night = nightTime
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return
        canvas.save()
        canvas.translate((width - size) / 2f, (height - size) / 2f)
        val svg = HaWeatherSvg.forCondition(condition, night, themeVars)
        if (svg != null) {
            svg.draw(canvas, size, size, context)
        } else if (condition.isNotEmpty()) {
            glyphMatrix.setScale(size / 24f, size / 24f)
            glyphPath.set(MdiIcons.pathFor(MdiIcons.weatherIcon(condition).removePrefix("mdi:")))
            glyphPath.transform(glyphMatrix)
            glyph.color = fallbackColor
            canvas.drawPath(glyphPath, glyph)
        }
        canvas.restore()
    }
}
