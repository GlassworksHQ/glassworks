/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.SetupLight
import kotlin.math.min

/**
 * A dashboard in small, for the stack to hold up (#1878): a sketch in the panel's own proportions, of which only the name is
 * the home's own. The real one is only there once it opens. Main thread.
 */
class DashboardSketch(context: Context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Glass.TX; typeface = Inter.typeface(context, Inter.MEDIUM, 14f) }
    private val wave = Path()
    private val made = HashMap<String, Bitmap>()
    private val screen = context.resources.displayMetrics

    /** The one called [name], the [seed]th of them, half as large as the screen. */
    fun of(name: String, seed: Int): Bitmap = made.getOrPut("$seed $name") {
        Bitmap.createBitmap((screen.widthPixels / 2).coerceAtLeast(1), (screen.heightPixels / 2).coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { draw(Canvas(it), it.width.toFloat(), it.height.toFloat(), name, LAYOUTS[Math.floorMod(seed, LAYOUTS.size)]) }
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
        val columns = (w / (58 * u)).toInt().coerceIn(1, 3)
        val gap = 3.4f * u
        val side = 4.5f * u
        val cw = (w - 2 * side - gap * (columns - 1)) / columns
        for (k in 0 until columns) {
            val x = side + k * (cw + gap)
            var y = 21 * u
            fill.color = 0x33FFFFFF
            c.drawRoundRect(x + u, y, x + cw * 0.4f, y + 2.6f * u, 1.3f * u, 1.3f * u, fill)
            y += 6.5f * u
            for (kind in rows[k]) {
                val tall = if (kind == 'g') 28 * u else 14 * u
                if (kind == '2') { tile(c, x, y, (cw - gap) / 2, tall, u, lit = true, k); tile(c, x + (cw + gap) / 2, y, (cw - gap) / 2, tall, u, lit = false, k + 1) }
                else tile(c, x, y, cw, tall, u, lit = kind == 'o', k + y.toInt() % 3)
                if (kind == 'g') graph(c, x, y, cw, tall, u, HUES[k % HUES.size])
                y += tall + gap
            }
        }
    }

    private fun tile(c: Canvas, x: Float, y: Float, w: Float, h: Float, u: Float, lit: Boolean, hue: Int) {
        fill.color = 0xFF1C1C1F.toInt()
        c.drawRoundRect(x, y, x + w, y + h, 3.2f * u, 3.2f * u, fill)
        if (h > 20 * u) return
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
        /** Each sketch's columns: `2` two tiles, `o` one that's on, `t` one that's off, `g` a graph. */
        val LAYOUTS = listOf(listOf("22g", "ott", "og"), listOf("222", "og", "gt"), listOf("g2", "gt", "ot"), listOf("ot2", "g2", "to"))
        val HUES = intArrayOf(0xFFFBBF24.toInt(), 0xFF38BDF8.toInt(), 0xFF34D399.toInt(), 0xFFF59E5B.toInt(), 0xFFA78BFA.toInt())
    }
}
