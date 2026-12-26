/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * The line icons of setup's screens (#1878), on a grid of 24, as SVG paths: moves, lines, curves and round arcs. Drawn from
 * here and not from drawables, so a pane's module needs no resources of the core's.
 */
enum class LineIcon(private val d: String) {
    WIFI("M3 10a13 13 0 0 1 18 0M6.5 13.5a8 8 0 0 1 11 0M10 17a3 3 0 0 1 4 0"),
    PHONE("M9 3h6a2 2 0 0 1 2 2v14a2 2 0 0 1 -2 2h-6a2 2 0 0 1 -2 -2v-14a2 2 0 0 1 2 -2z M11 18h2"),
    HOME("M4 11l8-7 8 7M6 10v10h12V10"),
    MIC("M9 6a3 3 0 0 1 6 0v5a3 3 0 0 1 -6 0z M5 11a7 7 0 0 0 14 0M12 18v3"),
    PLAY("M7 5l12 7-12 7z"),
    MUSIC("M9 17.5V6l10-2v11.500M9 17.5a2.5 2.5 0 1 1 -5 0a2.5 2.5 0 0 1 5 0z M19 15.5a2.5 2.5 0 1 1 -5 0a2.5 2.5 0 0 1 5 0z"),
    PLUS("M12 5v14M5 12h14"),
    BLUETOOTH("M7 8l10 8-5 5V3l5 5-10 8"),
    CAMERA("M5.5 7h8a2.5 2.5 0 0 1 2.5 2.5v5a2.5 2.5 0 0 1 -2.5 2.5h-8a2.5 2.5 0 0 1 -2.5 -2.5v-5a2.5 2.5 0 0 1 2.5 -2.5z M16 11l5-3v8l-5-3"),
    PERSON("M12 3.5a3.5 3.5 0 1 1 0 7a3.5 3.5 0 0 1 0 -7z M5 20a7 7 0 0 1 14 0"),
    ZIGBEE("M8 8h8L8 16h8 M12 3a9 9 0 1 1 0 18a9 9 0 0 1 0 -18z"),
    THREAD("M6 4.5a2.5 2.5 0 1 1 0 5a2.5 2.5 0 0 1 0 -5z M18 6.5a2.5 2.5 0 1 1 0 5a2.5 2.5 0 0 1 0 -5z M10 15.5a2.5 2.5 0 1 1 0 5a2.5 2.5 0 0 1 0 -5z M8.4 7.6l7.2 1M7 9.3l2.3 6.3M16.2 10.8L11.7 16"),
    PHOTOS("M6.5 5h11a2.5 2.5 0 0 1 2.5 2.5v9a2.5 2.5 0 0 1 -2.5 2.5h-11a2.5 2.5 0 0 1 -2.5 -2.5v-9a2.5 2.5 0 0 1 2.5 -2.5z M5 17l5-5 4 4 2-2 3 3M15 9h.1"),
    CALL("M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4a1 1 0 0 1-1 1A15 15 0 0 1 4 5a1 1 0 0 1 1-1z"),
    MOON("M19 14.5A8 8 0 0 1 9.5 5a7.5 7.5 0 1 0 9.5 9.5z"),
    DOWNLOAD("M12 4v11M7.5 10.5L12 15l4.5-4.5M5 20h14"),
    BELL("M6 16v-5a6 6 0 0 1 12 0v5l1.5 2h-15z M10 21h4"),
    SWITCH("M8 3h8a2 2 0 0 1 2 2v14a2 2 0 0 1 -2 2h-8a2 2 0 0 1 -2 -2v-14a2 2 0 0 1 2 -2z M10 8h4v8h-4z M10 12h4"),
    VIDEO("M6 5h12a2.5 2.5 0 0 1 2.5 2.5v9a2.5 2.5 0 0 1 -2.5 2.5h-12a2.5 2.5 0 0 1 -2.5 -2.5v-9a2.5 2.5 0 0 1 2.5 -2.5z M10 9l5 3-5 3z"),
    BROWSER("M5.5 5h13a2.5 2.5 0 0 1 2.5 2.5v9a2.5 2.5 0 0 1 -2.5 2.5h-13a2.5 2.5 0 0 1 -2.5 -2.5v-9a2.5 2.5 0 0 1 2.5 -2.5z M3 9.5h18M6.5 7.3h.1M9 7.3h.1"),
    VITRO("M12 4l9 5-9 5-9-5z M3 9v4l9 5 9-5V9"),
    PLATES("M12 4l8 4.5-8 4.5-8-4.5z M4 12.5l8 4.5 8-4.5M4 16.5l8 4.5 8-4.5"),
    BACK("M15 5l-7 7 7 7"),
    NEXT("M9 5l7 7-7 7"),
    LOCK("M7.5 11h9a1.5 1.5 0 0 1 1.5 1.5v6a1.5 1.5 0 0 1 -1.5 1.5h-9a1.5 1.5 0 0 1 -1.5 -1.5v-6a1.5 1.5 0 0 1 1.5 -1.5z M8.5 11V8a3.5 3.5 0 0 1 7 0v3"),
    EYE("M2.5 12c2.2-4 5.5-6 9.5-6s7.3 2 9.5 6c-2.2 4-5.5 6-9.5 6s-7.3-2-9.5-6z M12 9a3 3 0 1 1 0 6a3 3 0 0 1 0 -6z"),
    EYE_OFF("M2.5 12c2.2-4 5.5-6 9.5-6s7.3 2 9.5 6c-2.2 4-5.5 6-9.5 6s-7.3-2-9.5-6z M12 9a3 3 0 1 1 0 6a3 3 0 0 1 0 -6z M4 20L20 4"),
    BULB("M9 18h6M10 21h4M9.4 16c-.1-1-.3-1.6-1-2.2A6 6 0 1 1 15.6 13.8c-.7.6-.9 1.2-1 2.2z"),
    WARM("M14 14V5a2 2 0 0 0 -4 0v9a4 4 0 1 0 4 0z"),
    BLIND("M4 4h16M6 4v14h12V4M6 9h12M6 13h12M12 18v3"),
    DOOR("M6 21V4a1 1 0 0 1 1 -1h10a1 1 0 0 1 1 1v17M4 21h16M14.5 12h.1"),
    CHECK("M5 12.5l4.5 4.5L19 7.5"),
    COG("M15.2 12a3.2 3.2 0 1 1 -6.4 0a3.2 3.2 0 0 1 6.4 0z M12 3v3M12 18v3M3 12h3M18 12h3M5.6 5.6l2.1 2.1M16.3 16.3l2.1 2.1M5.6 18.4l2.1-2.1M16.3 7.7l2.1-2.1"),
    MAP("M9 5L4 7v12l5-2 6 2 5-2V5l-5 2z M9 5v12M15 7v12"),
    BOLT("M13 3L5 14h6l-1 7 8-11h-6z"),
    PUZZLE("M4 8h4a2 2 0 1 1 4 0h4v4a2 2 0 1 1 0 4v4H4z"),
    CLOCK("M12 7v5l3.5 2M21 12a9 9 0 1 1 -18 0a9 9 0 0 1 18 0z");

    private val path by lazy { parse(d) }

    /** It, in [color], as large as it's laid out. */
    fun drawable(color: Int): Tinted = Tinted(path, color)

    class Tinted internal constructor(private val icon: Path, color: Int) : Drawable() {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; this.color = color }
        private val fitted = Path()
        private val fit = Matrix()

        var color: Int
            get() = ink.color
            set(v) { if (ink.color != v) { ink.color = v; invalidateSelf() } }

        override fun onBoundsChange(bounds: Rect) {
            val s = minOf(bounds.width(), bounds.height()) / GRID
            fit.setScale(s, s)
            fit.postTranslate(bounds.exactCenterX() - 12f * s, bounds.exactCenterY() - 12f * s)
            icon.transform(fit, fitted)
            ink.strokeWidth = 1.8f * s
        }

        override fun draw(canvas: Canvas) = canvas.drawPath(fitted, ink)
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    companion object {
        private const val GRID = 24f

        /** A pane's icon, from the one its Home Assistant switch has. */
        fun ofPane(mdi: String): LineIcon = when (mdi.removePrefix("mdi:")) {
            "microphone-message", "microphone" -> MIC
            "music", "speaker" -> MUSIC
            "bluetooth" -> BLUETOOTH
            "cctv", "camera" -> CAMERA
            "bell-outline" -> BELL
            "light-switch", "electric-switch" -> SWITCH
            "play-box-outline" -> VIDEO
            "zigbee" -> THREAD
            else -> PLATES
        }

        private val TOKEN = Regex("[MmLlHhVvCcSsAaZz]|-?(?:\\d+\\.?\\d*|\\.\\d+)")

        /** Each icon's path is written above and drawn in LineIconTest: no error to handle, and an arc is a circle's. */
        private fun parse(d: String): Path {
            val t = TOKEN.findAll(d).map { it.value }.toList()
            val out = Path()
            var i = 0
            var x = 0f; var y = 0f; var x0 = 0f; var y0 = 0f
            var bx = 0f; var by = 0f // the last curve's second handle, which a smooth one mirrors
            var op = 'M'
            var was = ' '
            fun n() = t[i++].toFloat()
            while (i < t.size) {
                if (t[i][0].isLetter()) op = t[i++][0]
                val rel = op.isLowerCase()
                val ox = if (rel) x else 0f
                val oy = if (rel) y else 0f
                val shape = op.lowercaseChar()
                when (shape) {
                    'm' -> { x = ox + n(); y = oy + n(); x0 = x; y0 = y; out.moveTo(x, y); op = if (rel) 'l' else 'L' }
                    'l' -> { x = ox + n(); y = oy + n(); out.lineTo(x, y) }
                    'h' -> { x = ox + n(); out.lineTo(x, y) }
                    'v' -> { y = oy + n(); out.lineTo(x, y) }
                    'c' -> {
                        val a = ox + n(); val b = oy + n(); val c = ox + n(); val e = oy + n()
                        x = ox + n(); y = oy + n()
                        out.cubicTo(a, b, c, e, x, y)
                        bx = c; by = e
                    }
                    's' -> {
                        val a = if (was in "cs") 2 * x - bx else x; val b = if (was in "cs") 2 * y - by else y
                        val c = ox + n(); val e = oy + n()
                        x = ox + n(); y = oy + n()
                        out.cubicTo(a, b, c, e, x, y)
                        bx = c; by = e
                    }
                    'a' -> {
                        val r = n(); n(); n()
                        val large = n() != 0f; val sweep = n() != 0f
                        val tx = ox + n(); val ty = oy + n()
                        arc(out, x, y, r, large, sweep, tx, ty)
                        x = tx; y = ty
                    }
                    else -> { out.close(); x = x0; y = y0 }
                }
                was = shape
            }
            return out
        }

        /** The circle of radius [r] through both ends, the way round SVG says. */
        private fun arc(out: Path, x: Float, y: Float, r: Float, large: Boolean, sweep: Boolean, tx: Float, ty: Float) {
            val dx = (tx - x) / 2f; val dy = (ty - y) / 2f
            val half = dx * dx + dy * dy
            val rr = maxOf(r * r, half)
            val k = sqrt((rr - half) / half) * if (large == sweep) -1f else 1f
            val cx = x + dx - k * dy; val cy = y + dy + k * dx
            val from = Math.toDegrees(atan2((y - cy).toDouble(), (x - cx).toDouble()))
            val to = Math.toDegrees(atan2((ty - cy).toDouble(), (tx - cx).toDouble()))
            var by = to - from
            if (sweep && by <= 0) by += 360.0 else if (!sweep && by >= 0) by -= 360.0
            val q = sqrt(rr)
            out.arcTo(RectF(cx - q, cy - q, cx + q, cy + q), from.toFloat(), by.toFloat(), false)
        }
    }
}
