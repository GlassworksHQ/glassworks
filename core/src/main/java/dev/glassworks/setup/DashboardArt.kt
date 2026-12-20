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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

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

    // Official Vitro "Cast" mark geometry (small cut from site/src/lib/markGeometry.ts, 120×120 canvas).
    private val vitroFacePts = isoRoundRect(60f, 19f, 0f, 0f, 68f, 68f, 10.5f)
    private val vitroEdgePath = pathOf(convexHull(vitroFacePts + vitroFacePts.map { (x, y) -> x to (y + 14f) }))
    private val vitroFacePath = pathOf(vitroFacePts)
    private val vitroCards = listOf(
        pathOf(isoRoundRect(60f, 19f, 9.5f, 9.5f, 21f, 49f, 4f, 6)) to 0x6bffffff,
        pathOf(isoRoundRect(60f, 19f, 37.5f, 9.5f, 21f, 21f, 4f, 6)) to 0x42ffffff,
        pathOf(isoRoundRect(60f, 19f, 37.5f, 37.5f, 21f, 21f, 4f, 6)) to 0x42ffffff,
    )
    private val vitroEdgeShader = LinearGradient(
        6.4f, 60f, 113.6f, 60f,
        intArrayOf(0xff0e7490.toInt(), 0xff4c3d99.toInt(), 0xff6d28d9.toInt()),
        floatArrayOf(0f, 0.5f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val vitroLitShader = LinearGradient(
        6.4f, 22f, 113.6f, 84f,
        Glass.SKY,
        Glass.VIOLET,
        Shader.TileMode.CLAMP,
    )

    fun vitro() = drawing(120, 120) { p, _ ->
        p.style = Paint.Style.FILL
        p.shader = vitroEdgeShader
        drawPath(vitroEdgePath, p)
        p.shader = vitroLitShader
        drawPath(vitroFacePath, p)
        p.shader = null
        for ((cardPath, color) in vitroCards) {
            p.color = color
            drawPath(cardPath, p)
        }
    }

    private fun frost(y: Float, h: Float, top: Int, bottom: Int) =
        LinearGradient(0f, y, 0f, y + h, top, bottom, Shader.TileMode.CLAMP)

    private val sheetFill = frost(13f, 84f, 0x1cffffff, 0x0affffff)
    private val boxTall = frost(21f, 68f, 0x22ffffff, 0x0effffff)
    private val boxTop = frost(21f, 29f, 0x22ffffff, 0x0effffff)
    private val boxBottom = frost(56f, 34f, 0x22ffffff, 0x0effffff)
    private val foldShade = frost(68f, 16f, 0x00000000, 0x33000000)
    private val topStageClip = Path().apply {
        addRoundRect(0f, 0f, 208f, 84f, floatArrayOf(15f, 15f, 15f, 15f, 0f, 0f, 0f, 0f), Path.Direction.CW)
    }

    /** Non-descriptive frosted-gray dashboard sheet tucked behind the bottom fold (matches Kiln's Bento). */
    fun dashboard() = drawing(208, 84) { p, _ ->
        save()
        clipPath(topStageClip)
        p.shader = null
        p.style = Paint.Style.FILL
        p.color = 0x700a0c12
        drawRect(0f, 0f, 208f, 84f, p)

        fun pane(x: Float, y: Float, w: Float, h: Float, r: Float, fill: LinearGradient, stroke: Int) {
            p.style = Paint.Style.FILL
            p.alpha = 255
            p.shader = fill
            drawRoundRect(x, y, x + w, y + h, r, r, p)
            p.shader = null
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1f
            p.color = stroke
            drawRoundRect(x, y, x + w, y + h, r, r, p)
        }

        // Dashboard sheet extending below y = 84 so it sits tucked behind the fold
        pane(15.5f, 13.5f, 177f, 84f, 9.5f, sheetFill, 0x28ffffff)
        pane(23.5f, 21.5f, 55f, 68f, 5.5f, boxTall, 0x1effffff)
        pane(84.5f, 21.5f, 46f, 29f, 5.5f, boxTop, 0x1effffff)
        pane(136.5f, 21.5f, 48f, 29f, 5.5f, boxTop, 0x1effffff)
        pane(84.5f, 56.5f, 100f, 34f, 5.5f, boxBottom, 0x1effffff)

        // Subtle fold shadow + hairline divider along the fold
        p.style = Paint.Style.FILL
        p.alpha = 255
        p.shader = foldShade
        drawRect(0f, 68f, 208f, 84f, p)
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1f
        p.color = 0x1effffff
        drawLine(0f, 83.5f, 208f, 83.5f, p)
        restore()
    }

    private companion object {
        const val COS_30 = 0.8660254f
        const val SIN_30 = 0.5f

        fun isoRoundRect(
            cx: Float, top: Float, x0: Float, y0: Float, w: Float, h: Float, r: Float, seg: Int = 8,
        ): List<Pair<Float, Float>> {
            val pts = ArrayList<Pair<Float, Float>>((seg + 1) * 4)
            fun corner(ox: Float, oy: Float, a0: Double) {
                for (i in 0..seg) {
                    val a = a0 + i * (PI / 2.0) / seg
                    val x = ox + (r * cos(a)).toFloat()
                    val y = oy + (r * sin(a)).toFloat()
                    pts += (cx + COS_30 * (x - y)) to (top + SIN_30 * (x + y))
                }
            }
            corner(x0 + w - r, y0 + r, -PI / 2.0)
            corner(x0 + w - r, y0 + h - r, 0.0)
            corner(x0 + r, y0 + h - r, PI / 2.0)
            corner(x0 + r, y0 + r, PI)
            return pts
        }

        fun convexHull(points: List<Pair<Float, Float>>): List<Pair<Float, Float>> {
            val sorted = points.sortedWith(compareBy<Pair<Float, Float>> { it.first }.thenBy { it.second })
            fun cross(o: Pair<Float, Float>, a: Pair<Float, Float>, b: Pair<Float, Float>) =
                (a.first - o.first) * (b.second - o.second) - (a.second - o.second) * (b.first - o.first)
            val lower = ArrayList<Pair<Float, Float>>()
            for (p in sorted) {
                while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0f) lower.removeAt(lower.lastIndex)
                lower += p
            }
            val upper = ArrayList<Pair<Float, Float>>()
            for (p in sorted.asReversed()) {
                while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0f) upper.removeAt(upper.lastIndex)
                upper += p
            }
            return lower.dropLast(1) + upper.dropLast(1)
        }

        fun pathOf(pts: List<Pair<Float, Float>>): Path = Path().apply {
            pts.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x, y) else lineTo(x, y) }
            close()
        }
    }
}
