/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * A pane's line icon, drawn once for both of its places: the panel's Overview ([IconView]) and the Manage page's ([d]).
 * In a box of 24 units, by the pane's id; a pane that has none here gets a plain plate.
 */
class PaneIcon private constructor(private vararg val parts: Part) {
    private sealed interface Part

    /** A line through [xy] (x, y, x, y, …), back to its start when [closed]. */
    private class Line(vararg val xy: Float, val closed: Boolean = false) : Part

    /** Part of a circle, or all of it: from [from] degrees (0 is right, 90 down) over [sweep]. */
    private class Arc(val x: Float, val y: Float, val r: Float, val from: Float = 0f, val sweep: Float = 360f) : Part
    private class Box(val x: Float, val y: Float, val w: Float, val h: Float, val r: Float) : Part

    /** The icon as the data of one SVG path. */
    val d: String get() = parts.joinToString("") { p ->
        when (p) {
            is Line -> "M" + p.xy.toList().chunked(2).joinToString("L") { (x, y) -> "${n(x)},${n(y)}" } + if (p.closed) "z" else ""
            is Box -> {
                val w = n(p.w - 2 * p.r)
                val h = n(p.h - 2 * p.r)
                fun corner(x: Float, y: Float) = "a${n(p.r)},${n(p.r)},0,0,1,${n(x)},${n(y)}"
                "M${n(p.x + p.r)},${n(p.y)}h$w${corner(p.r, p.r)}v$h${corner(-p.r, p.r)}h-$w${corner(-p.r, -p.r)}v-$h${corner(p.r, -p.r)}z"
            }
            is Arc -> {
                fun at(deg: Float) = (deg * PI / 180).let { a -> "${n((p.x + p.r * cos(a)).toFloat())},${n((p.y + p.r * sin(a)).toFloat())}" }
                fun to(from: Float, sweep: Float) = "A${n(p.r)},${n(p.r)},0,${if (sweep > 180f) 1 else 0},1,${at(from + sweep)}"
                // A whole circle is two halves: SVG draws no arc that ends where it starts.
                "M" + at(p.from) + if (p.sweep >= 360f) to(p.from, 180f) + to(p.from + 180f, 180f) else to(p.from, p.sweep)
            }
        }
    }

    private fun n(f: Float) = String.format(Locale.ROOT, "%.2f", f).trimEnd('0').trimEnd('.').let { if (it == "-0") "0" else it }

    private fun path(u: Float) = Path().apply {
        for (p in parts) when (p) {
            is Line -> {
                moveTo(p.xy[0] * u, p.xy[1] * u)
                for (i in 2 until p.xy.size step 2) lineTo(p.xy[i] * u, p.xy[i + 1] * u)
                if (p.closed) close()
            }
            is Box -> addRoundRect(RectF(p.x * u, p.y * u, (p.x + p.w) * u, (p.y + p.h) * u), p.r * u, p.r * u, Path.Direction.CW)
            is Arc -> addArc(RectF((p.x - p.r) * u, (p.y - p.r) * u, (p.x + p.r) * u, (p.y + p.r) * u), p.from, p.sweep)
        }
    }

    /** [icon] in [color], as large as the view, its line [stroke] units wide. */
    class IconView(context: Context, private val icon: PaneIcon, color: Int, private val stroke: Float = STROKE) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            this.color = color
        }
        private var path = Path()
        private var cache: Bitmap? = null

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        override fun hasOverlappingRendering(): Boolean = false

        override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
            val u = min(w, h) / UNITS
            paint.strokeWidth = stroke * u
            path = icon.path(u)
            clearCache()
        }

        override fun onDetachedFromWindow() {
            clearCache()
            super.onDetachedFromWindow()
        }

        private fun clearCache() {
            cache?.recycle()
            cache = null
        }

        override fun onDraw(c: Canvas) {
            val w = width
            val h = height
            if (w <= 0 || h <= 0) return
            if (w <= MAX_CACHE_PX && h <= MAX_CACHE_PX) {
                val bmp = cache?.takeIf { !it.isRecycled && it.width == w && it.height == h } ?: run {
                    clearCache()
                    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                        Canvas(it).drawPath(path, paint)
                        cache = it
                    }
                }
                c.drawBitmap(bmp, 0f, 0f, null)
                return
            }
            c.drawPath(path, paint)
        }
    }

    companion object {
        private const val UNITS = 24f
        private const val STROKE = 1.5f
        private const val MAX_CACHE_PX = 256

        private val PLATE = PaneIcon(Box(4f, 4f, 16f, 16f, 5f))
        private val ALL = mapOf(
            "assist" to PaneIcon(Box(9f, 3f, 6f, 11f, 3f), Arc(12f, 11f, 6.5f, 0f, 180f), Line(12f, 17.5f, 12f, 21f)),
            "sendspin" to PaneIcon(Line(9f, 18f, 9f, 6f, 19f, 4f, 19f, 16f), Arc(6.5f, 18f, 2.5f), Arc(16.5f, 16f, 2.5f)),
            "radio" to PaneIcon(Arc(12f, 12f, 2f), Arc(12f, 12f, 6f, 135f, 90f), Arc(12f, 12f, 6f, 315f, 90f), Arc(12f, 12f, 9.9f, 135f, 90f), Arc(12f, 12f, 9.9f, 315f, 90f)),
            "notifications" to PaneIcon(Line(6f, 11f, 6f, 16f, 4.5f, 18f, 19.5f, 18f, 18f, 16f, 18f, 11f), Arc(12f, 11f, 6f, 180f, 180f), Line(10f, 21f, 14f, 21f)),
            "time-zone" to PaneIcon(Arc(12f, 12f, 8.5f), Line(12f, 7.5f, 12f, 12f, 15f, 14f)),
            "timers" to PaneIcon(Arc(12f, 13.5f, 7.5f), Line(12f, 9.5f, 12f, 13.5f, 14.5f, 15f), Line(9.5f, 3f, 14.5f, 3f)),
            "diagnostics" to PaneIcon(Line(3f, 13f, 7f, 13f, 9.5f, 6f, 13.5f, 18f, 16f, 13f, 21f, 13f)),
            "wall-base" to PaneIcon(Box(4f, 6f, 16f, 12f, 3f), Line(8f, 18f, 8f, 20f), Line(16f, 18f, 16f, 20f), Line(9f, 12f, 15f, 12f)),
            "relay" to PaneIcon(Box(4f, 4f, 16f, 16f, 4f), Line(12f, 8f, 12f, 16f)),
            "video" to PaneIcon(Box(3f, 6f, 13f, 12f, 3f), Line(16f, 11f, 21f, 8f, 21f, 16f, 16f, 13f)),
            "camera" to PaneIcon(Line(4f, 8f, 7f, 8f, 9f, 5.5f, 15f, 5.5f, 17f, 8f, 20f, 8f, 20f, 19f, 4f, 19f, closed = true), Arc(12f, 13f, 3.5f)),
            "bluetooth-proxy" to PaneIcon(Line(7f, 7.5f, 17f, 16.5f, 12f, 21f, 12f, 3f, 17f, 7.5f, 7f, 16.5f)),
        )

        fun of(pane: String): PaneIcon = ALL[pane] ?: PLATE
    }
}
