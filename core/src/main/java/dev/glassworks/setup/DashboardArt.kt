/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View
import dev.glassworks.ui.Glass

internal class DashboardArt(private val g: Glass) {
    private fun drawing(w: Int, h: Int, draw: Canvas.(Paint, Boolean) -> Unit) = object : View(g.context) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            canvas.save()
            canvas.scale(width.toFloat() / w, height.toFloat() / h)
            canvas.draw(ink, isSelected)
            canvas.restore()
        }
    }

    fun check() = drawing(20, 20) { p, selected ->
        p.color = if (selected) Glass.SKY else Glass.FA
        p.style = if (selected) Paint.Style.FILL else Paint.Style.STROKE
        p.strokeWidth = 1.3f
        drawCircle(10f, 10f, 9f, p)
        if (selected) {
            p.color = Glass.BG
            p.strokeWidth = 1.9f
            drawLine(6f, 10f, 9f, 13f, p)
            drawLine(9f, 13f, 14f, 7f, p)
        }
    }

    fun browser() = drawing(36, 36) { p, _ ->
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.7f
        p.color = Glass.TX
        drawRoundRect(3f, 5f, 33f, 30f, 5f, 5f, p)
        drawLine(4f, 13f, 32f, 13f, p)
        for (x in 8..16 step 4) drawPoint(x.toFloat(), 9f, p)
    }

    private val gradient = LinearGradient(1f, 5f, 33f, 29f, Glass.SKY, Glass.VIOLET, Shader.TileMode.CLAMP)
    private val layer = Path().apply {
        moveTo(0f, 15f)
        lineTo(18f, 5f)
        lineTo(36f, 15f)
        lineTo(18f, 25f)
        close()
    }
    private val highlight = Path().apply {
        moveTo(7f, 15f)
        lineTo(18f, 9f)
        lineTo(24f, 12f)
        lineTo(13f, 18f)
        close()
    }

    fun vitro() = drawing(36, 36) { p, _ ->
        p.shader = gradient
        p.alpha = 170
        translate(0f, 5f)
        drawPath(layer, p)
        translate(0f, -5f)
        p.alpha = 240
        drawPath(layer, p)
        p.shader = null
        p.color = 0x77ffffff
        drawPath(highlight, p)
    }

    private val accents = intArrayOf(0xffffb653.toInt(), Glass.SKY, Glass.GREEN, Glass.VIOLET)
    private val bars = intArrayOf(2, 3, 5, 4, 9, 12, 8, 7, 10, 6, 3, 4, 6, 10, 14, 12, 9, 7, 3, 2)

    fun dashboard() = drawing(208, 96) { p, _ ->
        val surface = 0xff232832.toInt()
        val muted = 0xff606875.toInt()
        fun box(x: Int, y: Int, w: Int, h: Int, color: Int, radius: Float = 5f) {
            p.color = color
            drawRoundRect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), radius, radius, p)
        }
        box(0, 0, 208, 96, 0xff11141b.toInt(), 9f)
        accents.forEachIndexed { i, color ->
            val y = 6 + i * 22
            box(6, y, 63, 18, surface)
            p.color = color
            drawCircle(16f, y + 9f, 4f, p)
            box(25, y + 7, 21, 3, muted)
            box(53, y + 7, 10, 5, color)
        }
        box(73, 6, 66, 84, surface)
        box(91, 14, 30, 3, muted)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 5f
        drawArc(83f, 27f, 129f, 73f, 130f, 280f, false, p)
        p.color = accents[0]
        drawArc(83f, 27f, 129f, 73f, 130f, 178f, false, p)
        p.style = Paint.Style.FILL
        drawCircle(106f, 50f, 6f, p)
        box(92, 78, 28, 4, muted)
        box(143, 6, 59, 35, surface)
        p.color = accents[0]
        drawCircle(156f, 20f, 7f, p)
        box(168, 17, 26, 3, muted)
        box(168, 24, 18, 3, muted)
        box(143, 45, 59, 45, surface)
        bars.forEachIndexed { i, n ->
            val height = 31 * n / 16
            box(151 + i * 43 / bars.size, 83 - height, 1, height, Glass.SKY, 1f)
        }
    }
}
