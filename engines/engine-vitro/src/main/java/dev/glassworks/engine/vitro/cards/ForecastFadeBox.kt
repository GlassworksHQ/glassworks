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
import android.widget.HorizontalScrollView
import dev.glassworks.engine.vitro.ui.pageRtl

/**
 * The weather More Info's `.forecast` ([MoreInfoWeatherView]): a row that scrolls sideways, under its `mask-image`,
 * transparent at its ends and opaque from 5 % to 94 % of its width. In a right-to-left page it opens at its right end.
 */
internal class ForecastFadeBox(context: Context) : HorizontalScrollView(context) {
    private val mask = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private var maskWidth = 0

    /**
     * In RTL, how far the forecast is scrolled from its right end, px: CSS's `scrollLeft`, which a right-to-left
     * box counts from its right end, so it opens there and keeps that place when the forecast changes.
     */
    private var fromEnd = 0
    private var laying = false

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
    }

    private fun maxScroll() = ((getChildAt(0)?.width ?: 0) - width).coerceAtLeast(0)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // Only the reader's own scroll moves [fromEnd]: the layout's clamping and this placing keep it, so a narrower
        // forecast (or the loading one) gives the wider one back its place.
        laying = true
        try {
            super.onLayout(changed, l, t, r, b)
            if (pageRtl(this)) {
                val max = maxScroll()
                val x = max - fromEnd.coerceAtMost(max)
                if (scrollX != x) scrollTo(x, 0)
            }
        } finally {
            laying = false
        }
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (!laying && pageRtl(this)) fromEnd = maxScroll() - l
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
