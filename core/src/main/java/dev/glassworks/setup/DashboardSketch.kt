/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import dev.glassworks.dashboard.DashboardOutline
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.SetupLight
import kotlin.math.min

/**
 * A dashboard in small, for the stack to hold up (#1878): a sketch in the panel's own proportions, of which only the name is
 * the home's own. The real one is only there once it opens. Main thread.
 */
class DashboardSketch(private val context: Context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Glass.TX; typeface = Inter.typeface(context, Inter.MEDIUM, 14f) }
    private val wave = Path()
    // Only the current and previous pictures, even after visiting every dashboard in a long list.
    private val made = android.util.LruCache<String, Bitmap>(2)

    /** They're drawn anew when somebody comes back. */
    fun letGo() = made.evictAll()

    /** Sketch size, at most half the screen and 720 px on the long edge. */
    private var size = 0 to 0

    /**
     * The one called [name], in the screen’s proportions: with the cards of its opening view, by kind and place, where they're
     * known ([DashboardOutline]), else the [seed]th made-up one.
     */
    fun of(name: String, seed: Int, outline: List<String>? = null): Bitmap {
        // Asked for each time: the panel may have turned since.
        val now = context.resources.displayMetrics.let {
            val scale = min(0.5f, 720f / maxOf(it.widthPixels, it.heightPixels))
            (it.widthPixels * scale).toInt().coerceAtLeast(1) to (it.heightPixels * scale).toInt().coerceAtLeast(1)
        }
        if (now != size) { made.evictAll(); size = now }
        val key = "$seed $name $outline"
        return made.get(key) ?: Bitmap.createBitmap(now.first, now.second, Bitmap.Config.ARGB_8888).also {
            draw(Canvas(it), it.width.toFloat(), it.height.toFloat(), name, outline ?: LAYOUTS[Math.floorMod(seed, LAYOUTS.size)])
            made.put(key, it)
        }
    }

    private fun draw(c: Canvas, w: Float, h: Float, name: String, rows: List<String>) {
        val u = min(w, h) / 100f
        words.textSize = 7.5f * u
        val room = w * 0.8f
        val shown = if (words.measureText(name) <= room) name else name.take(words.breakText(name, true, room, null)).trimEnd() + "…"
        c.drawColor(0xFF111113.toInt())
        fill.color = 0xFF18181B.toInt()
        c.drawRect(0f, 0f, w, 15 * u, fill)
        line.color = Glass.MU
        line.strokeWidth = 0.9f * u
        for (i in 0..2) c.drawLine(5 * u, (5.2f + 2.3f * i) * u, 10 * u, (5.2f + 2.3f * i) * u, line)
        c.drawText(shown, 14 * u, 10.2f * u, words)
        // Columns of tiles and a graph or two, as many as the screen is wide.
        val columns = (w / (58 * u)).toInt().coerceIn(1, 3).coerceAtMost(rows.size)
        val gap = 3.4f * u
        val side = 4.5f * u
        val cw = (w - 2 * side - gap * (columns - 1)) / columns
        for (k in 0 until columns) {
            val x = side + k * (cw + gap)
            var y = 21 * u
            fill.color = 0x33FFFFFF
            c.drawRoundRect(x + u, y, x + cw * 0.4f, y + 2.6f * u, 1.3f * u, 1.3f * u, fill)
            y += 6.5f * u
            // On a narrow screen the other columns come below, as in Home Assistant.
            for (kind in rows.filterIndexed { i, _ -> i % columns == k }.joinToString("")) {
                if (y > h) break
                val tall = 14 * u * DashboardOutline.high(kind) + gap * (DashboardOutline.high(kind) - 1)
                val hue = HUES[(k + y.toInt()) % HUES.size]
                when (kind) {
                    DashboardOutline.PAIR -> { tile(c, x, y, (cw - gap) / 2, tall, u, lit = true, k); tile(c, x + (cw + gap) / 2, y, (cw - gap) / 2, tall, u, lit = false, k + 1) }
                    DashboardOutline.TILE, OFF -> tile(c, x, y, cw, tall, u, lit = kind != OFF, k + y.toInt() % 3)
                    else -> { card(c, x, y, cw, tall, u); inside(c, kind, x, y, cw, tall, u, hue) }
                }
                y += tall + gap
            }
        }
    }

    /** What a larger card shows, from afar. */
    private fun inside(c: Canvas, kind: Char, x: Float, y: Float, w: Float, h: Float, u: Float, hue: Int) { when (kind) {
        DashboardOutline.GRAPH -> graph(c, x, y, w, h, u, HUES[(x / w).toInt() % HUES.size])
        DashboardOutline.DIAL -> {
            val r = min(w, h) * 0.36f
            line.strokeWidth = 2.2f * u
            line.color = 0xFF33343A.toInt()
            c.drawArc(x + w / 2 - r, y + h / 2 - r, x + w / 2 + r, y + h / 2 + r, 135f, 270f, false, line)
            line.color = hue
            c.drawArc(x + w / 2 - r, y + h / 2 - r, x + w / 2 + r, y + h / 2 + r, 135f, 160f, false, line)
            bar(c, x + w / 2 - 5 * u, y + h / 2 - 1.4f * u, 10 * u, 2.8f * u, 0x66FFFFFF)
        }
        DashboardOutline.WEATHER -> {
            dot(c, x + 9 * u, y + h * 0.36f, 4 * u, 0xFFFBBF24.toInt())
            bar(c, x + 16 * u, y + h * 0.28f, 14 * u, 2.6f * u, 0x66FFFFFF)
            for (i in 0..3) { dot(c, x + w * (0.16f + 0.225f * i), y + h * 0.72f, 1.5f * u, 0x66FFFFFF); bar(c, x + w * (0.16f + 0.225f * i) - 2.2f * u, y + h * 0.84f, 4.4f * u, 1.4f * u, 0x33FFFFFF) }
        }
        DashboardOutline.MEDIA -> {
            fill.color = SetupLight.fade(hue, 0.55f)
            c.drawRoundRect(x + 3 * u, y + 3 * u, x + h - 3 * u, y + h - 3 * u, 2 * u, 2 * u, fill)
            bar(c, x + h, y + h * 0.28f, w * 0.34f, 2.4f * u, 0x66FFFFFF)
            bar(c, x + h, y + h * 0.48f, w * 0.22f, 2f * u, 0x33FFFFFF)
            bar(c, x + h, y + h * 0.72f, w - h - 5 * u, 1.2f * u, 0x33FFFFFF)
            bar(c, x + h, y + h * 0.72f, (w - h) * 0.4f, 1.2f * u, hue)
        }
        DashboardOutline.PICTURE -> {
            wave.rewind()
            wave.moveTo(x + 2 * u, y + h - 2 * u); wave.lineTo(x + w * 0.36f, y + h * 0.45f); wave.lineTo(x + w * 0.58f, y + h * 0.72f); wave.lineTo(x + w * 0.72f, y + h * 0.56f); wave.lineTo(x + w - 2 * u, y + h - 2 * u); wave.close()
            fill.color = 0xFF2E3440.toInt()
            c.drawPath(wave, fill)
            dot(c, x + w * 0.76f, y + h * 0.26f, 3 * u, 0x66FFFFFF)
        }
        else -> for (i in 0..2) { // a list
            val at = y + h * (0.24f + 0.27f * i)
            dot(c, x + 6 * u, at, 1.9f * u, if (i == 0) hue else 0x55FFFFFF)
            bar(c, x + 11 * u, at - u, w * 0.36f, 2 * u, 0x55FFFFFF)
            bar(c, x + w - 12 * u, at - u, 8 * u, 2 * u, 0x26FFFFFF)
        }
    } }

    private fun bar(c: Canvas, x: Float, y: Float, w: Float, h: Float, color: Int) { fill.color = color; c.drawRoundRect(x, y, x + w, y + h, h / 2, h / 2, fill) }
    private fun dot(c: Canvas, x: Float, y: Float, r: Float, color: Int) { fill.color = color; c.drawCircle(x, y, r, fill) }
    private fun card(c: Canvas, x: Float, y: Float, w: Float, h: Float, u: Float) { fill.color = 0xFF1C1C1F.toInt(); c.drawRoundRect(x, y, x + w, y + h, 3.2f * u, 3.2f * u, fill) }

    private fun tile(c: Canvas, x: Float, y: Float, w: Float, h: Float, u: Float, lit: Boolean, hue: Int) {
        fill.color = 0xFF1C1C1F.toInt()
        c.drawRoundRect(x, y, x + w, y + h, 3.2f * u, 3.2f * u, fill)
        val k = if (lit) HUES[Math.floorMod(hue, HUES.size)] else 0xFF9CA3AF.toInt()
        fill.color = SetupLight.fade(k, 0.22f)
        c.drawCircle(x + 7 * u, y + h / 2, 4 * u, fill)
        fill.color = SetupLight.fade(k, 0.9f)
        c.drawCircle(x + 7 * u, y + h / 2, 1.5f * u, fill)
        fill.color = 0x55FFFFFF
        c.drawRoundRect(x + 13.5f * u, y + h / 2 - 2.6f * u, min(x + w - 3 * u, x + 26 * u), y + h / 2 - 0.6f * u, u, u, fill)
        fill.color = 0x26FFFFFF
        c.drawRoundRect(x + 13.5f * u, y + h / 2 + 0.9f * u, min(x + w - 4 * u, x + 21 * u), y + h / 2 + 2.6f * u, u, u, fill)
    }

    private fun graph(c: Canvas, x: Float, y: Float, w: Float, h: Float, u: Float, hue: Int) {
        wave.rewind()
        wave.moveTo(x + u, y + h * 0.75f)
        wave.cubicTo(x + w * 0.25f, y + h * 0.95f, x + w * 0.4f, y + h * 0.4f, x + w * 0.6f, y + h * 0.5f)
        wave.cubicTo(x + w * 0.75f, y + h * 0.58f, x + w * 0.85f, y + h * 0.75f, x + w - u, y + h * 0.45f)
        line.color = hue
        line.strokeWidth = 0.9f * u
        c.drawPath(wave, line)
    }

    private companion object {
        /** A tile that's off: only the made-up ones know. */
        const val OFF = 't'

        /** Each sketch's columns: `2` two tiles, `o` one that's on, `t` one that's off, `g` a graph. */
        val LAYOUTS = listOf(listOf("22g", "ott", "og"), listOf("222", "og", "gt"), listOf("g2", "gt", "ot"), listOf("ot2", "g2", "to"))
        val HUES = intArrayOf(0xFFFBBF24.toInt(), 0xFF38BDF8.toInt(), 0xFF34D399.toInt(), 0xFFF59E5B.toInt(), 0xFFA78BFA.toInt())
    }
}
