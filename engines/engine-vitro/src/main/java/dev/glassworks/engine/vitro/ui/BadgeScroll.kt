/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.widget.HorizontalScrollView

/**
 * A sections view's badges on one row that scrolls (`badges_wrap: scroll`, hui-view-header.ts). Where the row goes on for more
 * than 1 CSS px past an edge, its last 16 fade out there (`scrollFadeStyles`, scroll-fade-controller.ts).
 */
internal class BadgeScroll(context: Context) : HorizontalScrollView(context) {
    private val dp = resources.displayMetrics.density
    private val mask = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private var fade = 0f

    init {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
    }

    override fun draw(canvas: Canvas) {
        val left = scrollX > dp
        val right = (getChildAt(0)?.width ?: 0) - width - scrollX > dp
        if (width <= 0 || !left && !right) return super.draw(canvas)
        val x = scrollX.toFloat()
        val layer = canvas.saveLayer(x, 0f, x + width, height.toFloat(), null)
        super.draw(canvas)
        val now = minOf(width.toFloat(), FADE_DP * dp)
        if (fade != now) {
            fade = now
            mask.shader = LinearGradient(0f, 0f, now, 0f, Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP)
        }
        canvas.translate(x, 0f)
        if (left) canvas.drawRect(0f, 0f, fade, height.toFloat(), mask)
        if (right) {
            canvas.scale(-1f, 1f, width / 2f, 0f)
            canvas.drawRect(0f, 0f, fade, height.toFloat(), mask)
        }
        canvas.restoreToCount(layer)
    }

    private companion object {
        /** `--ha-space-4`. */
        const val FADE_DP = 16f
    }
}
