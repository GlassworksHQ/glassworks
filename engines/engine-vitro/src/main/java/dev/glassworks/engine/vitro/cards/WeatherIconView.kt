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
import dev.glassworks.engine.vitro.ui.WeatherPictures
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
        set(value) {
            field = value
            updatePicture()
        }

    private var picture: HaWeatherSvg.Picture? = null
    private var key: WeatherPictures.Key? = null
    private val values = FloatArray(9)
    var fallbackColor: Int = 0xFFE1E1E1.toInt()
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyphPath = Path()
    private val matrixScratch = Matrix()

    /** Weather SVGs use the card's --weather-icon-*-color variables. A fallback glyph inherits its text color. */
    internal fun followColors(ctx: VitroCardContext) {
        themeVars = ctx.scope.colors?.current() ?: ctx.styleVars()
        fallbackColor = ctx.cardInk
        ctx.onColors(this) {
            themeVars = ctx.scope.colors?.current() ?: ctx.styleVars()
            fallbackColor = ctx.cardInk
        }
    }

    fun setCondition(value: String, nightTime: Boolean = false) {
        if (value == condition && nightTime == night) return
        condition = value
        night = nightTime
        updatePicture()
    }

    private fun updatePicture() {
        picture = HaWeatherSvg.picture(condition, night, themeVars)
        key = null
        invalidate()
    }

    // Off-grid placement changes antialiased edges. A hardware recording canvas may omit the
    // parent card's transform, so check the view chain as well as the local canvas.
    private fun pixelAligned(canvas: Canvas): Boolean {
        canvas.getMatrix(matrixScratch)
        if (!aligned(matrixScratch)) return false
        var view: View? = this
        while (view != null) {
            if (view.animation != null || !aligned(view.matrix)) return false
            view = view.parent as? View
        }
        return true
    }

    private fun aligned(transform: Matrix): Boolean {
        if (transform.isIdentity) return true
        transform.getValues(values)
        return values[Matrix.MSCALE_X] == 1f && values[Matrix.MSCALE_Y] == 1f &&
            values[Matrix.MSKEW_X] == 0f && values[Matrix.MSKEW_Y] == 0f &&
            values[Matrix.MPERSP_0] == 0f && values[Matrix.MPERSP_1] == 0f && values[Matrix.MPERSP_2] == 1f &&
            values[Matrix.MTRANS_X] % 1f == 0f && values[Matrix.MTRANS_Y] % 1f == 0f
    }

    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return
        canvas.save()
        canvas.translate((width - size) / 2f, (height - size) / 2f)
        val current = picture
        if (current != null) {
            if (size <= WeatherPictures.MAX_SIDE && pixelAligned(canvas)) {
                val density = resources.displayMetrics.densityDpi
                val cached = key
                val k = if (cached != null && cached.side == size.toInt() && cached.density == density) cached
                    else WeatherPictures.Key(current.key, size.toInt(), density).also { key = it }
                canvas.drawBitmap(WeatherPictures.get(k, current, context), 0f, 0f, bitmapPaint)
            } else {
                current.svg.draw(canvas, size, size, context)
            }
        } else if (condition.isNotEmpty()) {
            matrixScratch.setScale(size / 24f, size / 24f)
            glyphPath.set(MdiIcons.pathFor(MdiIcons.weatherIcon(condition).removePrefix("mdi:")))
            glyphPath.transform(matrixScratch)
            glyph.color = fallbackColor
            canvas.drawPath(glyphPath, glyph)
        }
        canvas.restore()
    }

    private companion object {
        // A parent can scale this recording later without calling onDraw again.
        val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    }
}
