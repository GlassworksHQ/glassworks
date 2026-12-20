/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import dev.glassworks.engine.vitro.ui.PageHorizontalScrollView

/**
 * The weather More Info's `.forecast` ([MoreInfoWeatherView]): a row that scrolls sideways, under its `mask-image`,
 * transparent at its ends and opaque from 5 % to 94 % of its width. In a right-to-left page it opens at its right end
 * ([PageHorizontalScrollView]).
 */
internal class ForecastFadeBox(context: Context) : PageHorizontalScrollView(context) {
    private val mask = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private var maskWidth = 0

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
    }

    override fun draw(canvas: Canvas) {
        val w = width.toFloat()
        if (w <= 0f) return super.draw(canvas)
        val sx = scrollX.toFloat()
        val layer = canvas.saveLayer(sx, 0f, sx + w, height.toFloat(), null)
        super.draw(canvas)
        if (maskWidth != width) {
            maskWidth = width
            mask.shader = LinearGradient(0f, 0f, w, 0f, intArrayOf(0, -0x1000000, -0x1000000, 0),
                floatArrayOf(0f, 0.05f, 0.94f, 1f), Shader.TileMode.CLAMP)
        }
        canvas.save()
        canvas.translate(sx, 0f)
        canvas.drawRect(0f, 0f, w, height.toFloat(), mask)
        canvas.restore()
        canvas.restoreToCount(layer)
    }
}
