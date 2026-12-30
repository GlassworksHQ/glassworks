/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import dev.glassworks.pocket.setup.DashboardOutline.About
import dev.glassworks.pocket.setup.DashboardOutline.Item
import dev.glassworks.pocket.setup.DashboardOutline.Kind
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook

/**
 * Draws a [DashboardOutline] as a phone would show the dashboard, in the home's own colors, in dp from the top left. The
 * canvas is scaled by whoever draws it, so the same picture is a small card, a plate of the stack and the whole screen.
 */
internal class OutlineArt(context: Context, private val title: String, private val outline: DashboardOutline, private val look: HomeLook) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.8f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val words = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val regular = Inter.typeface(context, Inter.REGULAR, 14f)
    private val medium = Inter.typeface(context, Inter.MEDIUM, 14f)
    private val box = RectF()
    private val path = Path()
    private val soft = Themes.mix(look.card, look.text, if (look.dark) 0.12f else 0.10f)
    private val edge = Themes.mix(look.card, look.text, 0.09f)

    private class Placed(val item: Item, val x: Float, val y: Float, val w: Float, val h: Float, val row: Int)
    private var placed = emptyList<Placed>()
    private var laidOutFor = 0f

    /** [w] by [h] of it, in dp. [arrive]: from 0, its cards still on their way up, to 1, in place. */
    fun draw(c: Canvas, w: Float, h: Float, arrive: Float = 1f) {
        if (laidOutFor != w) layOut(w)
        fill.color = look.page
        c.drawRect(0f, 0f, w, h, fill)
        for (p in placed) {
            if (p.y > h) continue
            val k = ((arrive * 1.45f) - p.row * 0.07f).coerceIn(0f, 1f).let { 1f - (1f - it) * (1f - it) * (1f - it) }
            c.save()
            c.translate(p.x, p.y + (1f - k) * 22f)
            draw(c, p)
            c.restore()
        }
        fill.color = look.header
        c.drawRect(0f, 0f, w, HEADER, fill)
        line.color = look.headerText
        for (y in listOf(22f, 28f, 34f)) c.drawLine(18f, y, 34f, y, line)
        text(c, title, 60f, 34f, 18f, look.headerText, medium, w - 76f)
    }

    private fun layOut(w: Float) {
        laidOutFor = w
        val columns = (w / 380f).toInt().coerceIn(1, 3)
        val col = (w - 2 * SIDE - (columns - 1) * 2 * GAP) / columns
        val bottoms = FloatArray(columns) { HEADER + 14f }
        val out = ArrayList<Placed>()
        var at = 0
        var half: Placed? = null
        for ((i, item) in outline.items.withIndex()) {
            if (item.kind == Kind.HEADING && i > 0) { // a new group goes where there's room for it, as Home Assistant's do
                at = bottoms.indices.minByOrNull { bottoms[it] }!!
                half = null
            }
            val x = SIDE + at * (col + 2 * GAP)
            val small = item.kind == Kind.TILE && !item.wide
            val beside = half
            if (small && beside != null) {
                out += Placed(item, x + (col + GAP) / 2, beside.y, (col - GAP) / 2, beside.h, beside.row)
                half = null
                continue
            }
            val height = when (item.kind) {
                Kind.HEADING -> 28f
                Kind.TILE -> 58f
                Kind.GRAPH -> 112f
                Kind.LIST -> 20f + 34f * item.rows.size + if (item.name.isEmpty()) 0f else 26f
                Kind.PICTURE -> col * 0.56f
                Kind.TEXT -> 78f
            }
            val y = bottoms[at] + if (item.kind == Kind.HEADING && bottoms[at] > HEADER + 14f) 8f else 0f
            val p = Placed(item, x, y, if (small) (col - GAP) / 2 else col, height, out.size)
            out += p
            half = p.takeIf { small }
            bottoms[at] = y + height + GAP
        }
        placed = out
    }

    private fun draw(c: Canvas, p: Placed) {
        val item = p.item
        if (item.kind == Kind.HEADING) {
            if (item.name.isEmpty()) bar(c, 4f, 9f, 92f, 11f, Themes.mix(look.page, look.text, 0.2f)) else text(c, item.name, 4f, 20f, 16f, look.text, medium, p.w - 8f)
            return
        }
        box.set(0f, 0f, p.w, p.h)
        fill.color = look.card
        c.drawRoundRect(box, 14f, 14f, fill)
        line.color = edge
        line.strokeWidth = 1f
        c.drawRoundRect(box, 14f, 14f, line)
        line.strokeWidth = 1.8f
        when (item.kind) {
            Kind.TILE -> {
                icon(c, item.about, 11f, p.h / 2 - 18f)
                name(c, item.name, 57f, p.h / 2 - 2.5f, p.w - 66f)
                bar(c, 57f, p.h / 2 + 6f, minOf(44f, p.w - 70f), 7f, soft)
            }
            Kind.GRAPH -> {
                name(c, item.name, 14f, 25f, p.w - 28f)
                bar(c, 14f, 34f, 56f, 10f, soft)
                val color = color(item.about)
                path.reset()
                val base = p.h - 26f
                path.moveTo(0f, base)
                path.cubicTo(p.w * .13f, base + 5f, p.w * .2f, base + 3f, p.w * .3f, base - 7f)
                path.cubicTo(p.w * .4f, base - 18f, p.w * .5f, base - 27f, p.w * .64f, base - 20f)
                path.cubicTo(p.w * .78f, base - 12f, p.w * .87f, base - 10f, p.w, base - 24f)
                line.color = color
                c.drawPath(path, line)
                closeRound(p)
                fill.color = OverlayLook.withAlpha(color, 0.14f)
                c.drawPath(path, fill)
            }
            Kind.LIST -> {
                var y = 10f
                if (item.name.isNotEmpty()) { text(c, item.name, 14f, 27f, 15f, look.text, medium, p.w - 28f); y += 26f }
                for (row in item.rows) {
                    fill.color = soft
                    c.drawCircle(25f, y + 17f, 9f, fill)
                    name(c, row, 46f, y + 22f, p.w - 108f)
                    bar(c, p.w - 48f, y + 13f, 34f, 8f, soft)
                    y += 34f
                }
            }
            Kind.PICTURE -> {
                path.reset()
                path.moveTo(0f, p.h * .78f); path.lineTo(p.w * .3f, p.h * .45f); path.lineTo(p.w * .52f, p.h * .7f)
                path.lineTo(p.w * .7f, p.h * .52f); path.lineTo(p.w, p.h * .8f)
                closeRound(p)
                fill.color = soft
                c.drawPath(path, fill)
                c.drawCircle(p.w * .78f, p.h * .27f, 11f, fill)
                if (item.name.isNotEmpty()) text(c, item.name, 14f, 25f, 13.5f, look.text, medium, p.w * .6f)
            }
            else -> {
                if (item.name.isNotEmpty()) text(c, item.name, 14f, 25f, 15f, look.text, medium, p.w - 28f) else bar(c, 14f, 16f, p.w * .5f, 9f, soft)
                bar(c, 14f, 38f, p.w - 40f, 8f, soft)
                bar(c, 14f, 54f, p.w * .6f, 8f, soft)
            }
        }
    }

    /** Down the right side of the card and back along its bottom, with its corners. */
    private fun closeRound(p: Placed) = path.run {
        lineTo(p.w, p.h - 14f); quadTo(p.w, p.h, p.w - 14f, p.h); lineTo(14f, p.h); quadTo(0f, p.h, 0f, p.h - 14f); close()
    }

    private fun name(c: Canvas, s: String, x: Float, y: Float, w: Float) =
        if (s.isEmpty()) bar(c, x, y - 9f, minOf(w, 78f), 9f, Themes.mix(look.card, look.text, 0.24f)) else text(c, s, x, y, 13.5f, look.text, medium, w)

    private fun bar(c: Canvas, x: Float, y: Float, w: Float, h: Float, color: Int) {
        if (w <= 0f) return
        box.set(x, y, x + w, y + h)
        fill.color = color
        c.drawRoundRect(box, h / 2, h / 2, fill)
    }

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, face: android.graphics.Typeface?, w: Float) {
        if (w <= 0f) return
        words.textSize = size
        words.color = color
        words.typeface = face ?: regular
        c.drawText(TextUtils.ellipsize(s, words, w, TextUtils.TruncateAt.END).toString(), x, y, words)
    }

    private fun color(about: About) = when (about) {
        About.LIGHT, About.POWER -> 0xFFFBBF24.toInt()
        About.COVER -> 0xFFA78BFA.toInt()
        About.CLIMATE -> 0xFFF59E5B.toInt()
        About.MEDIA, About.WEATHER, About.CAMERA -> 0xFF38BDF8.toInt()
        About.LOCK, About.PERSON -> 0xFF34D399.toInt()
        About.SWITCH, About.OTHER -> if (Themes.contrast(look.primary, look.card) >= 2.0) look.primary else look.accent
    }

    /** 36 dp, a circle with the outline of what it's about, on a 24-unit grid. */
    private fun icon(c: Canvas, about: About, x: Float, y: Float) {
        val color = color(about)
        fill.color = OverlayLook.withAlpha(color, 0.2f)
        c.drawCircle(x + 18f, y + 18f, 18f, fill)
        c.save()
        c.translate(x + 7f, y + 7f)
        c.scale(22f / 24f, 22f / 24f)
        line.color = color
        path.reset()
        fun rect(l: Float, t: Float, r: Float, b: Float, k: Float = 0f) { box.set(l, t, r, b); path.addRoundRect(box, k, k, Path.Direction.CW) }
        fun lines(vararg v: Float) { for (i in v.indices step 4) { path.moveTo(v[i], v[i + 1]); path.lineTo(v[i + 2], v[i + 3]) } }
        when (about) {
            About.LIGHT -> { path.addArc(6f, 3f, 18f, 15f, 125f, 290f); lines(9f, 14.5f, 9.5f, 16f, 15f, 14.5f, 14.5f, 16f, 9f, 18f, 15f, 18f, 10f, 21f, 14f, 21f) }
            About.COVER -> { rect(6f, 4f, 18f, 18f); lines(4f, 4f, 20f, 4f, 6f, 9f, 18f, 9f, 6f, 13f, 18f, 13f, 12f, 18f, 12f, 21f) }
            About.CLIMATE -> { path.moveTo(14f, 14f); path.lineTo(14f, 5f); path.arcTo(10f, 3f, 14f, 7f, 0f, -180f, false); path.lineTo(10f, 14f); path.arcTo(8f, 13.5f, 16f, 21.5f, 240f, -300f, false) }
            About.MEDIA -> { path.moveTo(7f, 5f); path.lineTo(19f, 12f); path.lineTo(7f, 19f); path.close() }
            About.LOCK -> { rect(5f, 11f, 19f, 20f, 2f); path.moveTo(8f, 11f); path.lineTo(8f, 8f); path.arcTo(8f, 4f, 16f, 12f, 180f, 180f, false); path.lineTo(16f, 11f) }
            About.SWITCH -> { rect(3f, 7f, 21f, 17f, 5f); path.addCircle(16f, 12f, 2.2f, Path.Direction.CW) }
            About.POWER -> { path.moveTo(13f, 3f); path.lineTo(5f, 14f); path.lineTo(11f, 14f); path.lineTo(10f, 21f); path.lineTo(18f, 10f); path.lineTo(12f, 10f); path.close() }
            About.CAMERA -> { rect(3f, 7f, 15f, 17f, 2f); path.moveTo(15f, 11f); path.lineTo(21f, 8f); path.lineTo(21f, 16f); path.lineTo(15f, 13f) }
            About.WEATHER -> { path.addCircle(12f, 12f, 4f, Path.Direction.CW); lines(12f, 3f, 12f, 5f, 12f, 19f, 12f, 21f, 3f, 12f, 5f, 12f, 19f, 12f, 21f, 12f) }
            About.PERSON -> { path.addCircle(12f, 8f, 4f, Path.Direction.CW); path.addArc(5f, 14f, 19f, 28f, 180f, 180f) }
            About.OTHER -> { rect(5f, 5f, 19f, 19f, 3f); lines(9f, 12f, 15f, 12f) }
        }
        c.drawPath(path, line)
        c.restore()
    }

    companion object {
        /** Home Assistant's own header. */
        const val HEADER = 56f
        private const val SIDE = 12f
        private const val GAP = 9f
    }
}
